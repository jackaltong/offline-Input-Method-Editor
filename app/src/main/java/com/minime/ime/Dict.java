package com.minime.ime;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact read-only pinyin dictionary.
 *
 * Storage is packed into byte arrays (no per-entry objects) so that a 145k word
 * dictionary costs roughly 8 MB of heap instead of 30 MB of Java objects.
 *
 * Three parallel indexes are built at load time, all plain binary searches:
 *   MODE_FULL  - full pinyin, e.g. "nihao"
 *   MODE_T9    - digit form of the same key, e.g. "64426" (9-key layout)
 *   MODE_FUZZY - loose form (zh/z, ch/c, sh/s, n/l, ang/an, eng/en, ing/in)
 */
public final class Dict {

    public static final int MODE_FULL = 0;
    public static final int MODE_T9 = 1;
    public static final int MODE_FUZZY = 2;
    public static final int MODE_INITIALS = 3;
    public static final int MODE_T9_INITIALS = 4;

    public static final class Entry {
        public final String word;
        public final String key;
        public final int freq;

        Entry(String word, String key, int freq) {
            this.word = word;
            this.key = key;
            this.freq = freq;
        }
    }

    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private byte[] keyData = new byte[0];
    private int[] keyOff = new int[1];
    private byte[] wordData = new byte[0];
    private int[] wordOff = new int[1];
    private int[] freq = new int[0];
    private int size;
    private volatile boolean loaded;

    private int[] sortedFull = new int[0];
    private int[] sortedT9 = new int[0];
    private int[] sortedFuzzy = new int[0];
    private int[] sortedInit = new int[0];
    private int[] sortedT9Init = new int[0];
    private byte[] t9Data = new byte[0];
    private int[] t9Off = new int[1];
    private byte[] fzData = new byte[0];
    private int[] fzOff = new int[1];
    private byte[] initData = new byte[0];
    private byte[] t9InitData = new byte[0];
    private int[] initOff = new int[1];
    private Map<Character, String[]> charReadings = Collections.emptyMap();
    private final boolean[] t9Lengths = new boolean[64];
    private final boolean[] initLengths = new boolean[32];

    public boolean isLoaded() {
        return loaded;
    }

    public int size() {
        return size;
    }

    /** True if the dictionary contains at least one entry with T9/pinyin key length {@code len}. */
    public boolean hasKeyLength(int len) {
        return len > 0 && len < t9Lengths.length && t9Lengths[len];
    }

    /** True if the dictionary contains at least one entry with {@code len} syllable initials. */
    public boolean hasInitLength(int len) {
        return len > 0 && len < initLengths.length && initLengths[len];
    }

    /** Loads the asset produced by tools/build_dict.py. */
    public void load(InputStream in) throws IOException {
        loaded = false;
        DataInputStream din = new DataInputStream(new java.io.BufferedInputStream(in, 1 << 16));
        byte[] magic = new byte[5];
        din.readFully(magic);
        if (magic[0] != 'M' || magic[1] != 'I' || magic[2] != 'M' || magic[3] != 'E' || magic[4] != '1') {
            throw new IOException("bad dictionary magic");
        }
        int count = Integer.reverseBytes(din.readInt());
        if (count <= 0 || count > 2_000_000) {
            throw new IOException("bad dictionary count: " + count);
        }
        readRows(din, count);
        buildAuxIndexes();
        sortedFull = sortBy(keyData, keyOff);
        sortedT9 = sortBy(t9Data, t9Off);
        sortedFuzzy = sortBy(fzData, fzOff);
        sortedInit = sortByWithFreq(initData, initOff, freq);
        sortedT9Init = sortByWithFreq(t9InitData, initOff, freq);
        loaded = true;
    }

    /** End the temporary buffers' lifetime before building the three indexes. */
    private void readRows(DataInputStream din, int count) throws IOException {
        byte[] kd = new byte[count * 32];
        byte[] wd = new byte[count * 24];
        int[] ko = new int[count + 1];
        int[] wo = new int[count + 1];
        int[] fq = new int[count];
        int kp = 0;
        int wp = 0;

        byte[] tmp = new byte[4];
        for (int i = 0; i < count; i++) {
            int kl = din.readUnsignedByte();
            if (kp + kl > kd.length) {
                kd = Arrays.copyOf(kd, Math.max(kd.length * 2, kp + kl + 64));
            }
            ko[i] = kp;
            din.readFully(kd, kp, kl);
            kp += kl;

            int wl = din.readUnsignedByte();
            if (wp + wl > wd.length) {
                wd = Arrays.copyOf(wd, Math.max(wd.length * 2, wp + wl + 64));
            }
            wo[i] = wp;
            din.readFully(wd, wp, wl);
            wp += wl;

            din.readFully(tmp, 0, 4);
            fq[i] = (tmp[0] & 0xFF) | (tmp[1] & 0xFF) << 8 | (tmp[2] & 0xFF) << 16 | (tmp[3] & 0xFF) << 24;
        }
        ko[count] = kp;
        wo[count] = wp;
        din.close();

        keyData = Arrays.copyOf(kd, kp);
        wordData = Arrays.copyOf(wd, wp);
        keyOff = ko;
        wordOff = wo;
        freq = fq;
        size = count;

    }

    /** Builds T9, fuzzy, and syllable-initial blobs; sorting starts after temporary buffers expire. */
    private void buildAuxIndexes() {
        Arrays.fill(t9Lengths, false);
        Arrays.fill(initLengths, false);
        buildCharReadings();
        byte[] t9d = new byte[keyData.length];
        int[] t9o = new int[size + 1];
        byte[] fzd = new byte[keyData.length];
        int[] fzo = new int[size + 1];
        byte[] id = new byte[size * 3 + 64];
        int[] io = new int[size + 1];
        int tp = 0;
        int fp = 0;
        int ip = 0;
        for (int i = 0; i < size; i++) {
            int off = keyOff[i];
            int len = keyOff[i + 1] - off;
            if (len < t9Lengths.length) t9Lengths[len] = true;
            t9o[i] = tp;
            fzo[i] = fp;
            io[i] = ip;
            for (int j = 0; j < len; j++) {
                char c = (char) (keyData[off + j] & 0xFF);
                t9d[tp++] = (byte) ('0' + digitOf(c));
            }
            String f = fuzzyKey(new String(keyData, off, len, ASCII));
            byte[] fb = f.getBytes(ASCII);
            if (fp + fb.length > fzd.length) {
                fzd = Arrays.copyOf(fzd, Math.max(fzd.length * 2, fp + fb.length + 32));
            }
            System.arraycopy(fb, 0, fzd, fp, fb.length);
            fp += fb.length;

            int wStart = wordOff[i], wEnd = wordOff[i + 1];
            int charCount = 0;
            for (int k = wStart; k < wEnd; k++) {
                if ((wordData[k] & 0xC0) != 0x80) charCount++;
            }
            if (ip + 32 > id.length) {
                id = Arrays.copyOf(id, Math.max(id.length * 2, ip + 64));
            }
            int il;
            if (charCount >= 2 && mightBeAmbiguous(keyData, off, len)) {
                String w = new String(wordData, wStart, wEnd - wStart, UTF8);
                String kStr = new String(keyData, off, len, ASCII);
                List<String> exactSyls = splitWordSyllables(w, kStr);
                if (exactSyls.size() == charCount && exactSyls.size() <= 30) {
                    il = 0;
                    for (int s = 0; s < exactSyls.size(); s++) {
                        String seg = exactSyls.get(s);
                        if (!seg.isEmpty()) id[ip + il++] = (byte) seg.charAt(0);
                    }
                } else {
                    il = Syllables.extractInitials(keyData, off, len, charCount, id, ip);
                }
            } else {
                il = Syllables.extractInitials(keyData, off, len, charCount, id, ip);
            }
            if (il > 0 && il < initLengths.length) initLengths[il] = true;
            ip += il;
        }
        t9o[size] = tp;
        fzo[size] = fp;
        io[size] = ip;
        // T9 has exactly one byte per pinyin letter; no compacting copy needed.
        t9Data = t9d;
        t9Off = t9o;
        fzData = Arrays.copyOf(fzd, fp);
        fzOff = fzo;
        initData = Arrays.copyOf(id, ip);
        initOff = io;
        byte[] t9i = new byte[ip];
        for (int i = 0; i < ip; i++) {
            t9i[i] = (byte) ('0' + digitOf((char) (initData[i] & 0xFF)));
        }
        t9InitData = t9i;
    }

    /** Builds a compact char -> valid-syllables table from single-char dict.bin entries (~3ms). */
    private void buildCharReadings() {
        Map<Character, List<String>> tmp = new HashMap<>(8192);
        Map<String, String> intern = new HashMap<>(512);
        for (int i = 0; i < size; i++) {
            int wStart = wordOff[i], wEnd = wordOff[i + 1];
            int charCount = 0;
            for (int k = wStart; k < wEnd; k++) {
                if ((wordData[k] & 0xC0) != 0x80) charCount++;
                if (charCount > 1) break;
            }
            if (charCount != 1) continue;
            String w = new String(wordData, wStart, wEnd - wStart, UTF8);
            if (w.length() != 1) continue;
            char ch = w.charAt(0);
            int kOff = keyOff[i], kLen = keyOff[i + 1] - kOff;
            if (kLen <= 0 || kLen > Syllables.MAX_LEN) continue;
            String kStr = new String(keyData, kOff, kLen, ASCII);
            if (!Syllables.isSyllable(kStr)) continue;
            String canonical = intern.get(kStr);
            if (canonical == null) {
                canonical = kStr;
                intern.put(canonical, canonical);
            }
            List<String> list = tmp.get(ch);
            if (list == null) {
                list = new ArrayList<>(2);
                tmp.put(ch, list);
            }
            if (!list.contains(canonical)) list.add(canonical);
        }
        Map<Character, String[]> compact = new HashMap<>(tmp.size() * 4 / 3 + 16);
        for (Map.Entry<Character, List<String>> e : tmp.entrySet()) {
            List<String> l = e.getValue();
            compact.put(e.getKey(), l.toArray(new String[l.size()]));
        }
        charReadings = compact;
    }

    private static boolean isVowelByte(int c) {
        return c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'v';
    }

    /** Fast scan for pinyin seams that can split two ways (-ng/-n+g, -n+vowel, vowel+vowel). */
    private static boolean mightBeAmbiguous(byte[] data, int off, int len) {
        for (int i = 0; i < len - 1; i++) {
            int a = data[off + i] & 0xFF;
            int b = data[off + i + 1] & 0xFF;
            if (a == 'n' && (b == 'g' || isVowelByte(b))) return true;
            if (isVowelByte(a) && isVowelByte(b)) return true;
        }
        return false;
    }

    private static boolean mightBeAmbiguousAscii(String s) {
        int len = s.length();
        for (int i = 0; i < len - 1; i++) {
            char a = s.charAt(i);
            char b = s.charAt(i + 1);
            if (a == 'n' && (b == 'g' || isVowelByte(b))) return true;
            if (isVowelByte(a) && isVowelByte(b)) return true;
        }
        return false;
    }

    private boolean charHasReading(char ch, String syl) {
        String[] rs = charReadings.get(ch);
        if (rs == null) return false;
        for (String r : rs) {
            if (r.equals(syl)) return true;
        }
        return false;
    }

    private boolean matchesAllCharReadings(String word, List<String> syls) {
        if (word.length() != syls.size()) return false;
        for (int i = 0; i < word.length(); i++) {
            if (!charHasReading(word.charAt(i), syls.get(i))) return false;
        }
        return true;
    }

    private boolean findCharAlignedSplit(String word, String key, int ci, int pos, List<String> out) {
        int n = word.length();
        if (ci == n) return pos == key.length();
        int remChars = n - ci;
        int remLen = key.length() - pos;
        if (remLen < remChars || remLen > remChars * Syllables.MAX_LEN) return false;
        String[] rs = charReadings.get(word.charAt(ci));
        if (rs != null) {
            for (String r : rs) {
                int rl = r.length();
                if (rl <= remLen && key.startsWith(r, pos)) {
                    out.add(r);
                    if (findCharAlignedSplit(word, key, ci + 1, pos + rl, out)) return true;
                    out.remove(out.size() - 1);
                }
            }
            return false;
        }
        // Fallback for rare/unindexed character: allow any valid syllable segment
        int maxL = Math.min(Syllables.MAX_LEN, remLen - (remChars - 1));
        for (int l = 1; l <= maxL; l++) {
            String seg = key.substring(pos, pos + l);
            if (Syllables.isSyllable(seg)) {
                out.add(seg);
                if (findCharAlignedSplit(word, key, ci + 1, pos + l, out)) return true;
                out.remove(out.size() - 1);
            }
        }
        return false;
    }

    /**
     * Splits {@code key} into character-verified pinyin syllables for {@code word}.
     * Disambiguates greedy-split collisions such as 蛋糕 (dan'gao vs dang'ao),
     * 严格 (yan'ge vs yang'e), 审稿 (shen'gao vs sheng'ao), 河南 (he'nan vs hen'an),
     * 方案 (fang'an) vs 反感 (fan'gan), and 西安 (xi'an vs xian).
     */
    public List<String> splitWordSyllables(String word, String key) {
        if (key == null || key.isEmpty()) return Collections.emptyList();
        int charCount = (word == null || word.isEmpty()) ? 0 : word.codePointCount(0, word.length());
        if (charCount == 1) return Collections.singletonList(key);
        List<String> greedy = Syllables.split(key, charCount);
        if (charCount < 2 || word.length() != charCount || charReadings.isEmpty()
                || !mightBeAmbiguousAscii(key) || matchesAllCharReadings(word, greedy)) {
            return greedy;
        }
        List<String> aligned = new ArrayList<>(charCount);
        if (findCharAlignedSplit(word, key, 0, 0, aligned)) {
            return aligned;
        }
        return greedy;
    }

    /** Phone keypad digit for an ascii pinyin letter (0 when not a letter). */
    public static int digitOf(char c) {
        switch (c) {
            case 'a': case 'b': case 'c': return 2;
            case 'd': case 'e': case 'f': return 3;
            case 'g': case 'h': case 'i': return 4;
            case 'j': case 'k': case 'l': return 5;
            case 'm': case 'n': case 'o': return 6;
            case 'p': case 'q': case 'r': case 's': return 7;
            case 't': case 'u': case 'v': return 8;
            case 'w': case 'x': case 'y': case 'z': return 9;
            default: return 0;
        }
    }

    /** Digits of a full pinyin key: "nihao" -> "64426". */
    public static String digitsOf(String pinyin) {
        StringBuilder sb = new StringBuilder(pinyin.length());
        for (int i = 0; i < pinyin.length(); i++) {
            sb.append((char) ('0' + digitOf(pinyin.charAt(i))));
        }
        return sb.toString();
    }

    /**
     * Loose form used by the fuzzy index: zh/ch/sh collapse to z/c/s, n merges
     * into l, and the nasal finals ang/eng/ing collapse to an/en/in.
     */
    public static String fuzzyKey(String pinyin) {
        StringBuilder sb = new StringBuilder(pinyin.length());
        for (int i = 0; i < pinyin.length(); i++) {
            char c = pinyin.charAt(i);
            if (c == 'h' && i > 0) {
                char p = pinyin.charAt(i - 1);
                if (p == 'z' || p == 'c' || p == 's') {
                    continue;
                }
            }
            sb.append(c == 'l' ? 'n' : c);
        }
        String s = sb.toString();
        if (s.indexOf('g') >= 0) {
            s = s.replace("ang", "an").replace("eng", "en").replace("ing", "in");
        }
        return s;
    }

    // ---------------------------------------------------------------- indexes

    /**
     * Sort free index array by the blob comparison. Primitive int[] + hand
     * written quicksort on purpose: with 380k entries the boxed
     * Arrays.sort(Integer[], Comparator) costs seconds and a lot of garbage.
     */
    private static int[] sortBy(final byte[] data, final int[] off) {
        int n = off.length - 1;
        int[] idx = new int[n];
        for (int i = 0; i < n; i++) {
            idx[i] = i;
        }
        quickSort(idx, 0, n - 1, data, off);
        return idx;
    }

    private static void quickSort(int[] a, int lo, int hi, byte[] data, int[] off) {
        while (lo < hi) {
            if (hi - lo < 12) {
                for (int i = lo + 1; i <= hi; i++) {
                    int v = a[i];
                    int j = i - 1;
                    while (j >= lo && compareEntries(data, off, a[j], v) > 0) {
                        a[j + 1] = a[j];
                        j--;
                    }
                    a[j + 1] = v;
                }
                return;
            }
            int mid = lo + ((hi - lo) >>> 1);
            if (compareEntries(data, off, a[mid], a[lo]) < 0) swap(a, mid, lo);
            if (compareEntries(data, off, a[hi], a[lo]) < 0) swap(a, hi, lo);
            if (compareEntries(data, off, a[hi], a[mid]) < 0) swap(a, hi, mid);
            int pivot = a[mid];
            int i = lo;
            int j = hi;
            while (i <= j) {
                while (compareEntries(data, off, a[i], pivot) < 0) i++;
                while (compareEntries(data, off, a[j], pivot) > 0) j--;
                if (i <= j) {
                    swap(a, i, j);
                    i++;
                    j--;
                }
            }
            // recurse into the smaller half, loop on the larger one
            if (j - lo < hi - i) {
                quickSort(a, lo, j, data, off);
                lo = i;
            } else {
                quickSort(a, i, hi, data, off);
                hi = j;
            }
        }
    }

    private static void swap(int[] a, int i, int j) {
        int t = a[i];
        a[i] = a[j];
        a[j] = t;
    }

    private static int compareEntries(byte[] data, int[] off, int a, int b) {
        int ao = off[a], bo = off[b];
        int al = off[a + 1] - ao, bl = off[b + 1] - bo;
        int m = Math.min(al, bl);
        for (int i = 0; i < m; i++) {
            int d = (data[ao + i] & 0xFF) - (data[bo + i] & 0xFF);
            if (d != 0) {
                return d;
            }
        }
        return al - bl;
    }

    private static int[] sortByWithFreq(final byte[] data, final int[] off, final int[] freq) {
        int n = off.length - 1;
        int[] idx = new int[n];
        for (int i = 0; i < n; i++) {
            idx[i] = i;
        }
        quickSortWithFreq(idx, 0, n - 1, data, off, freq);
        return idx;
    }

    private static void quickSortWithFreq(int[] a, int lo, int hi, byte[] data, int[] off, int[] freq) {
        while (lo < hi) {
            if (hi - lo < 12) {
                for (int i = lo + 1; i <= hi; i++) {
                    int v = a[i];
                    int j = i - 1;
                    while (j >= lo && compareEntriesWithFreq(data, off, freq, a[j], v) > 0) {
                        a[j + 1] = a[j];
                        j--;
                    }
                    a[j + 1] = v;
                }
                return;
            }
            int mid = lo + ((hi - lo) >>> 1);
            if (compareEntriesWithFreq(data, off, freq, a[mid], a[lo]) < 0) swap(a, mid, lo);
            if (compareEntriesWithFreq(data, off, freq, a[hi], a[lo]) < 0) swap(a, hi, lo);
            if (compareEntriesWithFreq(data, off, freq, a[hi], a[mid]) < 0) swap(a, hi, mid);
            int pivot = a[mid];
            int i = lo;
            int j = hi;
            while (i <= j) {
                while (compareEntriesWithFreq(data, off, freq, a[i], pivot) < 0) i++;
                while (compareEntriesWithFreq(data, off, freq, a[j], pivot) > 0) j--;
                if (i <= j) {
                    swap(a, i, j);
                    i++;
                    j--;
                }
            }
            if (j - lo < hi - i) {
                quickSortWithFreq(a, lo, j, data, off, freq);
                lo = i;
            } else {
                quickSortWithFreq(a, i, hi, data, off, freq);
                hi = j;
            }
        }
    }

    private static int compareEntriesWithFreq(byte[] data, int[] off, int[] freq, int a, int b) {
        int d = compareEntries(data, off, a, b);
        if (d != 0) return d;
        d = Integer.compare(freq[b], freq[a]);
        return d != 0 ? d : Integer.compare(a, b);
    }

    private byte[] blobOf(int mode) {
        return mode == MODE_T9 ? t9Data : mode == MODE_FUZZY ? fzData
                : mode == MODE_INITIALS ? initData
                : mode == MODE_T9_INITIALS ? t9InitData : keyData;
    }

    private int[] offOf(int mode) {
        return mode == MODE_T9 ? t9Off : mode == MODE_FUZZY ? fzOff
                : (mode == MODE_INITIALS || mode == MODE_T9_INITIALS) ? initOff : keyOff;
    }

    private int[] indexOf(int mode) {
        return mode == MODE_T9 ? sortedT9 : mode == MODE_FUZZY ? sortedFuzzy
                : mode == MODE_INITIALS ? sortedInit
                : mode == MODE_T9_INITIALS ? sortedT9Init : sortedFull;
    }

    private int compareWith(int mode, int entry, String target) {
        byte[] d = blobOf(mode);
        int[] off = offOf(mode);
        int o = off[entry];
        int len = off[entry + 1] - o;
        int n = Math.min(len, target.length());
        for (int i = 0; i < n; i++) {
            int c = (d[o + i] & 0xFF) - target.charAt(i);
            if (c != 0) {
                return c;
            }
        }
        return len - target.length();
    }

    private int lowerBound(int mode, String target) {
        int[] idx = indexOf(mode);
        int lo = 0, hi = size;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (compareWith(mode, idx[mid], target) < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private String auxString(int mode, int entry) {
        byte[] d = blobOf(mode);
        int[] off = offOf(mode);
        return new String(d, off[entry], off[entry + 1] - off[entry], ASCII);
    }

    private String keyOf(int entry) {
        return new String(keyData, keyOff[entry], keyOff[entry + 1] - keyOff[entry], ASCII);
    }

    private String wordOf(int entry) {
        return new String(wordData, wordOff[entry], wordOff[entry + 1] - wordOff[entry], UTF8);
    }

    // ---------------------------------------------------------------- lookups

    /** All words matching {@code target} in the given mode. */
    public List<Entry> exact(String target, int mode) {
        List<Entry> out = new ArrayList<>(4);
        if (size == 0 || target == null || target.isEmpty()) {
            return out;
        }
        int[] idx = indexOf(mode);
        int lo = lowerBound(mode, target);
        for (int i = lo; i < size; i++) {
            int e = idx[i];
            if (compareWith(mode, e, target) != 0) {
                break;
            }
            out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
        }
        return out;
    }

    /**
     * Top {@code limit} words matching {@code target} in {@code mode}, ranked by
     * frequency (with multi-char bonus matching PinyinEngine.makeWord) without
     * allocating UTF-8/ASCII Strings for low-frequency tail entries.
     */
    public List<Entry> exactTop(String target, int mode, int limit) {
        if (size == 0 || limit <= 0 || target == null || target.isEmpty()) {
            return Collections.emptyList();
        }
        int[] idx = indexOf(mode);
        int lo = lowerBound(mode, target);
        if (lo >= size || compareWith(mode, idx[lo], target) != 0) {
            return Collections.emptyList();
        }
        if (mode == MODE_INITIALS || mode == MODE_T9_INITIALS) {
            // sortedInit / sortedT9Init are pre-ordered by (key ASC, freq DESC), so
            // taking the first `limit` entries is O(limit) with zero scanning.
            List<Entry> out = new ArrayList<>(Math.min(limit, 16));
            for (int i = lo; i < size && out.size() < limit; i++) {
                int e = idx[i];
                if (compareWith(mode, e, target) != 0) break;
                out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
            }
            return out;
        }
        int[] topIdx = new int[limit];
        long[] topRank = new long[limit];
        int count = 0;
        for (int i = lo; i < size; i++) {
            int e = idx[i];
            if (compareWith(mode, e, target) != 0) {
                break;
            }
            int chars = (wordOff[e + 1] - wordOff[e]) / 3;
            int shift = chars > 1 ? Math.min(20, (chars - 1) * 2) : 0;
            long rank = ((long) Math.max(1, freq[e])) << shift;
            if (count == limit && rank <= topRank[limit - 1]) {
                continue;
            }
            int pos = count < limit ? count++ : limit - 1;
            while (pos > 0 && rank > topRank[pos - 1]) {
                topIdx[pos] = topIdx[pos - 1];
                topRank[pos] = topRank[pos - 1];
                pos--;
            }
            topIdx[pos] = e;
            topRank[pos] = rank;
        }
        List<Entry> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int e = topIdx[i];
            out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
        }
        return out;
    }

    /**
     * Top {@code limit} distinct-word entries matching {@code target} in {@code MODE_INITIALS},
     * skipping duplicate polyphonic readings (e.g. 那=na/nei, 哪=na/nei, 的=de/di) so polyphonic
     * characters never consume multiple top-N slots.
     */
    public List<Entry> exactTopUniqueInitials(String target, int limit) {
        if (size == 0 || limit <= 0 || target == null || target.isEmpty()) {
            return Collections.emptyList();
        }
        int lo = lowerBound(MODE_INITIALS, target);
        if (lo >= size || compareWith(MODE_INITIALS, sortedInit[lo], target) != 0) {
            return Collections.emptyList();
        }
        List<Entry> out = new ArrayList<>(Math.min(limit, 24));
        java.util.Set<String> seen = new java.util.HashSet<>(limit * 2);
        for (int i = lo; i < size && out.size() < limit; i++) {
            int e = sortedInit[i];
            if (compareWith(MODE_INITIALS, e, target) != 0) break;
            String w = wordOf(e);
            if (seen.add(w)) {
                out.add(new Entry(w, keyOf(e), freq[e]));
            }
        }
        return out;
    }

    /** 26-bit mask of valid syllable initial letters ('a'..'z') for single Han character {@code ch}. */
    public int charInitialMask(char ch) {
        String[] rs = charReadings.get(ch);
        if (rs == null) return 0;
        int mask = 0;
        for (String r : rs) {
            if (!r.isEmpty()) {
                int bit = r.charAt(0) - 'a';
                if (bit >= 0 && bit < 26) mask |= (1 << bit);
            }
        }
        return mask;
    }

    /**
     * Returns the highest-frequency dictionary entry for single Han character {@code ch}
     * whose pinyin reading begins with {@code init}, or null if none exists.
     */
    public Entry bestCharEntryWithInitial(char ch, char init) {
        String[] rs = charReadings.get(ch);
        if (rs == null) return null;
        String targetWord = String.valueOf(ch);
        Entry best = null;
        for (String r : rs) {
            if (r.isEmpty() || r.charAt(0) != init) continue;
            int lo = lowerBound(MODE_FULL, r);
            for (int i = lo; i < size; i++) {
                int e = sortedFull[i];
                if (compareWith(MODE_FULL, e, r) != 0) break;
                if (wordOf(e).equals(targetWord)) {
                    if (best == null || freq[e] > best.freq) {
                        best = new Entry(targetWord, r, freq[e]);
                    }
                    break;
                }
            }
        }
        return best;
    }

    /**
     * Finds dictionary entries whose 26-key syllable initials equal {@code initKey}
     * and whose Han word equals one of {@code targetWords} (e.g. top BigramLm
     * successors of a preceding decoded word). Uses binary search on {@code sortedInit}
     * plus a 64-bit bloom prefilter.
     */
    public List<Entry> matchInitialsWords(String initKey, List<String> targetWords) {
        if (size == 0 || initKey == null || initKey.isEmpty()
                || !hasInitLength(initKey.length())
                || targetWords == null || targetWords.isEmpty()) {
            return Collections.emptyList();
        }
        int tCount = targetWords.size();
        byte[][] targetBytes = new byte[tCount][];
        int valid = 0;
        int lenMask = 0;
        long bloom = 0L;
        for (int i = 0; i < tCount; i++) {
            String w = targetWords.get(i);
            if (w == null || w.isEmpty()) continue;
            byte[] b = w.getBytes(UTF8);
            if (b.length < 3 || b.length > 24) continue;
            targetBytes[valid++] = b;
            lenMask |= (1 << b.length);
            int h = ((b[1] & 0xFF) ^ ((b[2] & 0xFF) * 31) ^ (b[b.length - 1] & 0xFF)) & 63;
            bloom |= (1L << h);
        }
        if (valid == 0) return Collections.emptyList();

        int lo = lowerBound(MODE_INITIALS, initKey);
        if (lo >= size || compareWith(MODE_INITIALS, sortedInit[lo], initKey) != 0) {
            return Collections.emptyList();
        }
        List<Entry> out = new ArrayList<>(Math.min(valid, 16));
        final int maxScan = 4096;
        for (int i = lo, scanned = 0; i < size && scanned < maxScan; i++, scanned++) {
            int e = sortedInit[i];
            if (compareWith(MODE_INITIALS, e, initKey) != 0) break;
            int ws = wordOff[e];
            int wlen = wordOff[e + 1] - ws;
            if (wlen < 3 || wlen > 24 || (lenMask & (1 << wlen)) == 0) continue;
            int h = ((wordData[ws + 1] & 0xFF) ^ ((wordData[ws + 2] & 0xFF) * 31)
                    ^ (wordData[ws + wlen - 1] & 0xFF)) & 63;
            if ((bloom & (1L << h)) == 0L) continue;
            for (int t = 0; t < valid; t++) {
                byte[] tb = targetBytes[t];
                if (tb.length != wlen) continue;
                boolean eq = true;
                for (int k = 0; k < wlen; k++) {
                    if (wordData[ws + k] != tb[k]) {
                        eq = false;
                        break;
                    }
                }
                if (eq) {
                    out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
                    break;
                }
            }
        }
        return out;
    }

    /**
     * Top {@code limit} entries whose syllables match {@code tokens} (each token is a
     * single initial letter, a digraph initial zh/ch/sh, or a complete pinyin syllable).
     * Uses the frequency-sorted initials index so top hits are found in microseconds.
     */
    public List<Entry> matchMixed(List<String> tokens, int limit) {
        if (size == 0 || limit <= 0 || tokens == null || tokens.isEmpty() || !hasInitLength(tokens.size())) {
            return Collections.emptyList();
        }
        int k = tokens.size();
        boolean allSingle = true;
        StringBuilder initSb = new StringBuilder(k);
        for (int i = 0; i < k; i++) {
            String t = tokens.get(i);
            if (t == null || t.isEmpty()) return Collections.emptyList();
            if (t.length() != 1) allSingle = false;
            initSb.append(t.charAt(0));
        }
        String initKey = initSb.toString();
        if (allSingle) {
            return exactTop(initKey, MODE_INITIALS, limit);
        }
        int lo = lowerBound(MODE_INITIALS, initKey);
        if (lo >= size || compareWith(MODE_INITIALS, sortedInit[lo], initKey) != 0) {
            return Collections.emptyList();
        }
        List<Entry> out = new ArrayList<>(Math.min(limit, 16));
        int scanned = 0;
        final int maxScan = k <= 2 ? 4096 : 2048;
        for (int i = lo; i < size && out.size() < limit && scanned < maxScan; i++, scanned++) {
            int e = sortedInit[i];
            if (compareWith(MODE_INITIALS, e, initKey) != 0) break;
            int off = keyOff[e];
            int len = keyOff[e + 1] - off;
            if (Syllables.matchesTokens(keyData, off, len, tokens)) {
                out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
            }
        }
        return out;
    }

    /**
     * Top {@code limit} entries whose syllable initials map to T9 {@code digits}
     * (e.g. "55" -> 来了/流量/看看/姐姐, "76" -> 什么/上面/人民, "2539" -> 北京大学),
     * optionally filtered by leading sidebar initial locks (e.g. ["l"] or ["l","l"]).
     */
    public List<Entry> matchT9Initials(String digits, List<String> locks, int limit) {
        if (size == 0 || limit <= 0 || digits == null || digits.length() < 2
                || !hasInitLength(digits.length())) {
            return Collections.emptyList();
        }
        if (locks == null || locks.isEmpty()) {
            return exactTop(digits, MODE_T9_INITIALS, limit);
        }
        int lockCount = locks.size();
        if (lockCount > digits.length()) return Collections.emptyList();
        // Fast path: every digit position is locked to a single-char initial -> exact MODE_INITIALS!
        if (lockCount == digits.length()) {
            boolean allSingle = true;
            StringBuilder sb = new StringBuilder(lockCount);
            for (int i = 0; i < lockCount; i++) {
                String t = locks.get(i);
                if (t == null || t.length() != 1) { allSingle = false; break; }
                sb.append(t.charAt(0));
            }
            if (allSingle) {
                return exactTop(sb.toString(), MODE_INITIALS, limit);
            }
        }
        int lo = lowerBound(MODE_T9_INITIALS, digits);
        if (lo >= size || compareWith(MODE_T9_INITIALS, sortedT9Init[lo], digits) != 0) {
            return Collections.emptyList();
        }
        List<Entry> out = new ArrayList<>(Math.min(limit, 16));
        int scanned = 0;
        final int maxScan = 8192;
        for (int i = lo; i < size && out.size() < limit && scanned < maxScan; i++, scanned++) {
            int e = sortedT9Init[i];
            if (compareWith(MODE_T9_INITIALS, e, digits) != 0) break;
            int ioff = initOff[e];
            int ilen = initOff[e + 1] - ioff;
            if (ilen != digits.length()) continue;
            boolean ok = true;
            for (int k = 0; k < lockCount; k++) {
                String tok = locks.get(k);
                if (tok == null || tok.isEmpty() || (initData[ioff + k] & 0xFF) != tok.charAt(0)) {
                    ok = false;
                    break;
                }
            }
            if (ok) out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
        }
        return out;
    }

    /**
     * Finds dictionary entries whose T9 syllable initials equal {@code t9Initials}
     * and whose Han word equals one of {@code targetWords} (e.g. top BigramLm
     * successors of a preceding decoded word). Uses binary search on
     * {@code sortedT9Init} plus a 64-bit bloom prefilter, rescuing high-PMI
     * collocations (e.g. 怎么+47->回事, 今天+97->晚上/早上, 没有+23->办法,
     * 早点+75->睡觉, 注意+27->安全) in microseconds.
     */
    public List<Entry> matchT9InitialsWords(String t9Initials, List<String> targetWords) {
        if (size == 0 || t9Initials == null || t9Initials.length() < 2
                || !hasInitLength(t9Initials.length())
                || targetWords == null || targetWords.isEmpty()) {
            return Collections.emptyList();
        }
        int tCount = targetWords.size();
        byte[][] targetBytes = new byte[tCount][];
        int valid = 0;
        int lenMask = 0;
        long bloom = 0L;
        for (int i = 0; i < tCount; i++) {
            String w = targetWords.get(i);
            if (w == null || w.isEmpty()) continue;
            byte[] b = w.getBytes(UTF8);
            if (b.length < 3 || b.length > 24) continue;
            targetBytes[valid++] = b;
            lenMask |= (1 << b.length);
            int h = ((b[1] & 0xFF) ^ ((b[2] & 0xFF) * 31) ^ (b[b.length - 1] & 0xFF)) & 63;
            bloom |= (1L << h);
        }
        if (valid == 0) return Collections.emptyList();

        int lo = lowerBound(MODE_T9_INITIALS, t9Initials);
        if (lo >= size || compareWith(MODE_T9_INITIALS, sortedT9Init[lo], t9Initials) != 0) {
            return Collections.emptyList();
        }
        List<Entry> out = new ArrayList<>(Math.min(valid, 16));
        final int maxScan = 8192;
        for (int i = lo, scanned = 0; i < size && scanned < maxScan; i++, scanned++) {
            int e = sortedT9Init[i];
            if (compareWith(MODE_T9_INITIALS, e, t9Initials) != 0) break;
            int ws = wordOff[e];
            int wlen = wordOff[e + 1] - ws;
            if (wlen < 3 || wlen > 24 || (lenMask & (1 << wlen)) == 0) continue;
            int h = ((wordData[ws + 1] & 0xFF) ^ ((wordData[ws + 2] & 0xFF) * 31)
                    ^ (wordData[ws + wlen - 1] & 0xFF)) & 63;
            if ((bloom & (1L << h)) == 0L) continue;
            for (int t = 0; t < valid; t++) {
                byte[] tb = targetBytes[t];
                if (tb.length != wlen) continue;
                boolean eq = true;
                for (int k = 0; k < wlen; k++) {
                    if (wordData[ws + k] != tb[k]) {
                        eq = false;
                        break;
                    }
                }
                if (eq) {
                    out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
                    break;
                }
            }
        }
        return out;
    }

    /**
     * Top {@code limit} entries whose syllables match 9-key {@code digitTokens}
     * (covering both trailing unfinished syllables like ["546","8*"] -> 今天 and
     * intra-word mixed initial+full tokens like ["5*","8426"] -> 今天, ["9*","6*","226"] -> 怎么办).
     * Scans the frequency-ordered {@code sortedT9Init} bucket in microseconds with zero extra RAM.
     */
    public List<Entry> matchT9Mixed(List<String> digitTokens, boolean[] prefixMode, int limit) {
        if (size == 0 || limit <= 0 || digitTokens == null || digitTokens.isEmpty()
                || prefixMode == null || prefixMode.length != digitTokens.size()
                || !hasInitLength(digitTokens.size())) {
            return Collections.emptyList();
        }
        int k = digitTokens.size();
        StringBuilder initSb = new StringBuilder(k);
        int minKeyLen = 0;
        for (int i = 0; i < k; i++) {
            String t = digitTokens.get(i);
            if (t == null || t.isEmpty()) return Collections.emptyList();
            initSb.append(t.charAt(0));
            minKeyLen += t.length() + (prefixMode[i] ? 1 : 0);
        }
        String t9InitKey = initSb.toString();
        int lo = lowerBound(MODE_T9_INITIALS, t9InitKey);
        if (lo >= size || compareWith(MODE_T9_INITIALS, sortedT9Init[lo], t9InitKey) != 0) {
            return Collections.emptyList();
        }
        List<Entry> out = new ArrayList<>(Math.min(limit, 16));
        int scanned = 0;
        final int maxScan = k <= 2 ? 6144 : 3072;
        for (int i = lo; i < size && out.size() < limit && scanned < maxScan; i++, scanned++) {
            int e = sortedT9Init[i];
            if (compareWith(MODE_T9_INITIALS, e, t9InitKey) != 0) break;
            int koff = keyOff[e];
            int len = keyOff[e + 1] - koff;
            if (len < minKeyLen) continue;
            if (Syllables.matchesT9Tokens(keyData, t9Data, koff, t9Off[e], len, digitTokens, prefixMode)) {
                out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
            }
        }
        return out;
    }

    public boolean hasExact(String target, int mode) {
        if (size == 0 || target == null || target.isEmpty()) {
            return false;
        }
        int lo = lowerBound(mode, target);
        return lo < size && compareWith(mode, indexOf(mode)[lo], target) == 0;
    }

    /** True if the dictionary already contains the exact (word, fullPinyin) pair. */
    public boolean hasWordReading(String word, String fullPinyin) {
        return exactWordFreq(word, fullPinyin) > 0;
    }

    /** Returns the dictionary frequency for exact (word, fullPinyin), or 0 if absent. */
    public int exactWordFreq(String word, String fullPinyin) {
        if (size == 0 || word == null || fullPinyin == null || fullPinyin.isEmpty()) return 0;
        int lo = lowerBound(MODE_FULL, fullPinyin);
        for (int i = lo; i < size; i++) {
            int e = sortedFull[i];
            if (compareWith(MODE_FULL, e, fullPinyin) != 0) break;
            if (wordOf(e).equals(word)) return freq[e];
        }
        return 0;
    }

    /**
     * Resolves the highest-frequency concatenated full-pinyin key for a short Han word
     * (1–4 chars) using the loaded single-character reading table, or null if unknown.
     */
    public String primaryPinyinOf(String word) {
        if (size == 0 || word == null || word.isEmpty() || word.length() > 4) return null;
        StringBuilder sb = new StringBuilder(word.length() * 4);
        for (int i = 0; i < word.length(); i++) {
            char ch = word.charAt(i);
            String[] rs = charReadings.get(ch);
            if (rs == null || rs.length == 0) return null;
            String bestR = rs[0];
            if (rs.length > 1) {
                String cs = String.valueOf(ch);
                int bestF = exactWordFreq(cs, bestR);
                for (int j = 1; j < rs.length; j++) {
                    int f = exactWordFreq(cs, rs[j]);
                    if (f > bestF) {
                        bestF = f;
                        bestR = rs[j];
                    }
                }
            }
            sb.append(bestR);
        }
        return sb.toString();
    }

    /**
     * Populates highest-frequency readings for every single Han character and any requested
     * multi-char words in a single linear pass over the loaded dictionary (used only during
     * offline import of pinyin-less plain-text word lists; zero persistent RAM overhead).
     */
    public void buildReadingTables(java.util.Set<String> multiWords,
                                   java.util.Map<Integer, String> charReadingOut,
                                   java.util.Map<String, String> wordReadingOut) {
        if (size == 0) return;
        java.util.Map<Integer, Integer> charBestFreq = new java.util.HashMap<>(16384);
        java.util.Map<String, Integer> wordBestFreq = multiWords == null || multiWords.isEmpty()
                ? null : new java.util.HashMap<String, Integer>(Math.min(multiWords.size(), 65536));
        for (int e = 0; e < size; e++) {
            int chars = countChars(e);
            int f = freq[e];
            if (chars == 1) {
                String w = wordOf(e);
                int cp = w.codePointAt(0);
                Integer prev = charBestFreq.get(cp);
                if (prev == null || f > prev) {
                    String k = keyOf(e);
                    if (Syllables.isSyllable(k)) {
                        charBestFreq.put(cp, f);
                        charReadingOut.put(cp, k);
                    }
                }
            } else if (wordBestFreq != null && chars >= 2 && chars <= 12) {
                String w = wordOf(e);
                if (multiWords.contains(w)) {
                    Integer prev = wordBestFreq.get(w);
                    if (prev == null || f > prev) {
                        wordBestFreq.put(w, f);
                        wordReadingOut.put(w, keyOf(e));
                    }
                }
            }
        }
    }

    /** True if any dictionary entry starts with {@code prefix} in {@code mode}. */
    public boolean hasPrefix(String prefix, int mode) {
        if (size == 0 || prefix == null || prefix.isEmpty()) {
            return false;
        }
        int lo = lowerBound(mode, prefix);
        if (lo >= size) return false;
        int entry = indexOf(mode)[lo];
        byte[] d = blobOf(mode);
        int[] off = offOf(mode);
        int o = off[entry];
        int len = off[entry + 1] - o;
        if (len < prefix.length()) return false;
        for (int i = 0; i < prefix.length(); i++) {
            if ((d[o + i] & 0xFF) != prefix.charAt(i)) return false;
        }
        return true;
    }

    /** Words starting with {@code prefix} in the given mode, best frequencies first. */
    public List<Entry> prefix(String prefix, int limit, int mode) {
        return prefix(prefix, limit, mode, false);
    }

    /** Words starting with {@code prefix}; when {@code properOnly} is true, excludes exact-length hits. */
    public List<Entry> prefix(String prefix, int limit, int mode, boolean properOnly) {
        List<Entry> out = new ArrayList<>();
        if (limit <= 0 || size == 0 || prefix == null || prefix.isEmpty()) {
            return out;
        }
        limit = Math.min(limit, size);
        final int typed = prefix.length();
        final int[] offsets = offOf(mode);
        // Scan the complete matching range, retaining only the best `limit`
        // entries. The old 4000-entry cutoff favoured alphabetically early
        // readings and made frequent late entries unreachable.
        java.util.Comparator<Integer> worstFirst = new java.util.Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                int ca = countChars(a);
                int cb = countChars(b);
                double remScale = mode == MODE_T9 ? 0.55 : 1.0;
                double bonusA = mode == MODE_T9 ? 1.2 * Math.max(0, ca - 1) : 0.0;
                double bonusB = mode == MODE_T9 ? 1.2 * Math.max(0, cb - 1) : 0.0;
                double sa = Math.log1p(Math.max(0, freq[a])) + bonusA - remScale * (offsets[a + 1] - offsets[a] - typed);
                double sb = Math.log1p(Math.max(0, freq[b])) + bonusB - remScale * (offsets[b + 1] - offsets[b] - typed);
                int d = Double.compare(sa, sb);
                return d != 0 ? d : Integer.compare(b, a);
            }
        };
        java.util.PriorityQueue<Integer> best = new java.util.PriorityQueue<>(limit, worstFirst);
        int[] idx = indexOf(mode);
        int lo = lowerBound(mode, prefix);
        int hi = lowerBound(mode, prefix + '\uffff');
        for (int i = lo; i < hi; i++) {
            int e = idx[i];
            if (properOnly && (offsets[e + 1] - offsets[e]) <= typed) continue;
            if (best.size() < limit) best.add(e);
            else if (worstFirst.compare(e, best.peek()) > 0) {
                best.poll();
                best.add(e);
            }
        }
        List<Integer> ordered = new ArrayList<>(best);
        java.util.Collections.sort(ordered, java.util.Collections.reverseOrder(worstFirst));
        for (int e : ordered) out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
        return out;
    }

    /**
     * Finds dictionary entries whose key in {@code mode} strictly extends {@code prefix}
     * and whose Han word equals one of {@code targetWords} (e.g. top BigramLm successors
     * of the preceding committed/decoded word). Uses zero-allocation UTF-8 byte matching
     * with a 64-bit bloom + length-bitmask prefilter.
     */
    public List<Entry> prefixMatchingWords(String prefix, int mode, List<String> targetWords) {
        if (size == 0 || prefix == null || prefix.isEmpty()
                || targetWords == null || targetWords.isEmpty()) {
            return Collections.emptyList();
        }
        int tCount = targetWords.size();
        byte[][] targetBytes = new byte[tCount][];
        int valid = 0;
        int lenMask = 0;
        long bloom = 0L;
        for (int i = 0; i < tCount; i++) {
            String w = targetWords.get(i);
            if (w == null || w.isEmpty()) continue;
            byte[] b = w.getBytes(UTF8);
            if (b.length < 3 || b.length > 24) continue;
            targetBytes[valid++] = b;
            lenMask |= (1 << b.length);
            int h = ((b[1] & 0xFF) ^ ((b[2] & 0xFF) * 31) ^ (b[b.length - 1] & 0xFF)) & 63;
            bloom |= (1L << h);
        }
        if (valid == 0) return Collections.emptyList();

        int typed = prefix.length();
        int[] offsets = offOf(mode);
        int[] idx = indexOf(mode);
        int lo = lowerBound(mode, prefix);
        int hi = lowerBound(mode, prefix + '\uffff');
        List<Entry> out = new ArrayList<>(Math.min(valid, 16));
        for (int i = lo; i < hi; i++) {
            int e = idx[i];
            if ((offsets[e + 1] - offsets[e]) <= typed) continue;
            int ws = wordOff[e];
            int wlen = wordOff[e + 1] - ws;
            if (wlen < 3 || wlen > 24 || (lenMask & (1 << wlen)) == 0) continue;
            int h = ((wordData[ws + 1] & 0xFF) ^ ((wordData[ws + 2] & 0xFF) * 31)
                    ^ (wordData[ws + wlen - 1] & 0xFF)) & 63;
            if ((bloom & (1L << h)) == 0L) continue;
            for (int t = 0; t < valid; t++) {
                byte[] tb = targetBytes[t];
                if (tb.length != wlen) continue;
                boolean eq = true;
                for (int k = 0; k < wlen; k++) {
                    if (wordData[ws + k] != tb[k]) {
                        eq = false;
                        break;
                    }
                }
                if (eq) {
                    out.add(new Entry(wordOf(e), keyOf(e), freq[e]));
                    break;
                }
            }
        }
        return out;
    }

    private int countChars(int entry) {
        int s = wordOff[entry], e = wordOff[entry + 1], c = 0;
        for (int k = s; k < e; k++) {
            if ((wordData[k] & 0xC0) != 0x80) c++;
        }
        return c;
    }
}
