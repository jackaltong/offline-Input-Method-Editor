package com.minime.ime;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pinyin syllable helpers for the 9-key layout.
 *
 * The 9-key keyboard only produces digits (abc = 2 ... wxyz = 9), so the raw
 * input cannot be turned back into letters without a syllable table. This class
 * provides the three things the UI needs:
 *
 *   code(syllable)  - "nihao" -> "64426", one digit per letter
 *   split(pinyin)   - "nihaoma" -> [ni, hao, ma] (whole-string parsing)
 *   neighbours(key) - neighbouring keys including diagonals
 */
public final class Syllables {

    /** Longest syllable in the table ("zhuang"/"chuang"). */
    public static final int MAX_LEN = 6;

    /** Standard full-pinyin syllables, shared by T9 and manual segmentation. */
    private static final String SYLLABLES =
            "a ai an ang ao e ei en eng er o ou "
            + "ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu "
            + "ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou "
            + "chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo "
            + "da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo "
            + "fa fan fang fei fen feng fiao fo fou fu "
            + "ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo "
            + "ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo "
            + "ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun "
            + "ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo "
            + "la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou "
            + "lu luan lun luo lv lve "
            + "ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu "
            + "na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou "
            + "nu nuan nuo nv nve "
            + "pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu "
            + "qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun "
            + "ran rang rao re ren reng ri rong rou ru ruan rui run ruo "
            + "sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi "
            + "shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo "
            + "ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo "
            + "wa wai wan wang wei wen weng wo wu "
            + "xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun "
            + "ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun "
            + "za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng "
            + "zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo";
    private static final String[] LIST = SYLLABLES.trim().split("\\s+");
    private static final Set<String> VALID = new HashSet<String>();
    private static final int[][] TRIE_NEXT;
    private static final boolean[] TRIE_END;
    private static final int[][] T9_NEXT;
    private static final boolean[] T9_END;
    private static final boolean[] T9_HAS_CHILD;
    private static final boolean[] VALID_INITIAL = new boolean[26];

    private static final String[] NEIGHBOURS = new String[10];

    static {
        int[][] next = new int[700][26];
        boolean[] end = new boolean[700];
        int nodeCount = 1;
        for (String s : LIST) {
            VALID.add(s);
            if (!s.isEmpty()) {
                int c0 = s.charAt(0) - 'a';
                if (c0 >= 0 && c0 < 26) VALID_INITIAL[c0] = true;
            }
            int node = 0;
            for (int i = 0; i < s.length(); i++) {
                int c = s.charAt(i) - 'a';
                int child = next[node][c];
                if (child == 0) {
                    if (nodeCount >= next.length) {
                        next = java.util.Arrays.copyOf(next, next.length * 2);
                        for (int k = nodeCount; k < next.length; k++) next[k] = new int[26];
                        end = java.util.Arrays.copyOf(end, next.length);
                    }
                    child = nodeCount++;
                    next[node][c] = child;
                }
                node = child;
            }
            end[node] = true;
        }
        TRIE_NEXT = java.util.Arrays.copyOf(next, nodeCount);
        TRIE_END = java.util.Arrays.copyOf(end, nodeCount);
        int[][] dNext = new int[256][10];
        boolean[] dEnd = new boolean[256];
        boolean[] dChild = new boolean[256];
        int dNodes = 1;
        for (String s : LIST) {
            int dNode = 0;
            for (int i = 0; i < s.length(); i++) {
                int d = digitOf(s.charAt(i)) - '0';
                if (d < 2 || d > 9) { dNode = -1; break; }
                dChild[dNode] = true;
                int ch = dNext[dNode][d];
                if (ch == 0) {
                    if (dNodes >= dNext.length) {
                        dNext = java.util.Arrays.copyOf(dNext, dNext.length * 2);
                        for (int k = dNodes; k < dNext.length; k++) dNext[k] = new int[10];
                        dEnd = java.util.Arrays.copyOf(dEnd, dNext.length);
                        dChild = java.util.Arrays.copyOf(dChild, dNext.length);
                    }
                    ch = dNodes++;
                    dNext[dNode][d] = ch;
                }
                dNode = ch;
            }
            if (dNode > 0) dEnd[dNode] = true;
        }
        T9_NEXT = java.util.Arrays.copyOf(dNext, dNodes);
        T9_END = java.util.Arrays.copyOf(dEnd, dNodes);
        T9_HAS_CHILD = java.util.Arrays.copyOf(dChild, dNodes);
        // 1 2 3
        // 4 5 6
        // 7 8 9
        //   0
        NEIGHBOURS[1] = "245";
        NEIGHBOURS[2] = "13456";
        NEIGHBOURS[3] = "256";
        NEIGHBOURS[4] = "12578";
        NEIGHBOURS[5] = "12346789";
        NEIGHBOURS[6] = "23589";
        NEIGHBOURS[7] = "4580";
        NEIGHBOURS[8] = "456790";
        NEIGHBOURS[9] = "5680";
        NEIGHBOURS[0] = "789";
    }

    private Syllables() {
    }

    public static boolean isSyllable(String text) {
        return text != null && VALID.contains(text);
    }

    /** True if {@code c} can begin at least one valid Mandarin pinyin syllable (a..z except i, u, v). */
    public static boolean isInitialChar(char c) {
        return c >= 'a' && c <= 'z' && VALID_INITIAL[c - 'a'];
    }

    /** True if {@code s} is one of the three two-letter Mandarin initials zh/ch/sh. */
    public static boolean isDigraphInitial(String s) {
        return "zh".equals(s) || "ch".equals(s) || "sh".equals(s);
    }

    /** True if {@code text} is a prefix of at least one complete pinyin syllable. */
    public static boolean isSyllablePrefix(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_LEN) return false;
        int node = 0;
        for (int i = 0; i < text.length(); i++) {
            int c = text.charAt(i) - 'a';
            if (c < 0 || c >= 26) return false;
            node = TRIE_NEXT[node][c];
            if (node == 0) return false;
        }
        return true;
    }

    /** True if {@code digits} is the exact 9-key code of at least one complete pinyin syllable. */
    public static boolean isT9SyllableCode(String digits) {
        int node = t9Node(digits);
        return node > 0 && T9_END[node];
    }

    /** True if {@code digits} is a strict proper prefix of at least one longer pinyin syllable's 9-key code. */
    public static boolean isT9ProperPrefix(String digits) {
        int node = t9Node(digits);
        return node > 0 && T9_HAS_CHILD[node];
    }

    private static int t9Node(String digits) {
        if (digits == null || digits.isEmpty() || digits.length() > MAX_LEN) return 0;
        int node = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(i) - '0';
            if (d < 2 || d > 9) return 0;
            node = T9_NEXT[node][d];
            if (node == 0) return 0;
        }
        return node;
    }

    /**
     * Zero-allocation extraction of syllable-initial letters from a full-pinyin byte slice
     * (e.g. "zenme", 2 -> "zm"; "xian", 2 -> "xa"). Writes into {@code out[outPos..]} and
     * returns the number of bytes written.
     */
    public static int extractInitials(byte[] keyData, int off, int len, int charCount,
                                      byte[] out, int outPos) {
        if (len <= 0 || charCount <= 0) return 0;
        if (charCount == 1) {
            out[outPos] = keyData[off];
            return 1;
        }
        if (charCount <= len && charCount <= 30
                && (dfsInitials(keyData, off, len, 0, charCount, 0, out, outPos, false)
                        || dfsInitials(keyData, off, len, 0, charCount, 0, out, outPos, true))) {
            return charCount;
        }
        String key = new String(keyData, off, len, java.nio.charset.StandardCharsets.US_ASCII);
        List<String> parts = split(key, charCount);
        int written = 0;
        for (int i = 0; i < parts.size() && written < 30; i++) {
            String p = parts.get(i);
            if (!p.isEmpty()) out[outPos + written++] = (byte) p.charAt(0);
        }
        return written;
    }

    private static boolean dfsInitials(byte[] keyData, int off, int len, int pos,
                                       int charCount, int depth, byte[] out, int outPos,
                                       boolean allowEng) {
        if (depth == charCount) return pos == len;
        int remChars = charCount - depth;
        int remBytes = len - pos;
        if (remBytes < remChars || remBytes > remChars * MAX_LEN) return false;
        int node = 0;
        int validMask = 0;
        int maxL = Math.min(MAX_LEN, remBytes);
        for (int l = 1; l <= maxL; l++) {
            int c = (keyData[off + pos + l - 1] & 0xFF) - 'a';
            if (c < 0 || c >= 26) break;
            node = TRIE_NEXT[node][c];
            if (node == 0) break;
            if (TRIE_END[node]) validMask |= (1 << l);
        }
        if (validMask == 0) return false;
        if (!allowEng && (validMask & (1 << 3)) != 0
                && keyData[off + pos] == 'e' && keyData[off + pos + 1] == 'n'
                && keyData[off + pos + 2] == 'g') {
            validMask &= ~(1 << 3);
            if (validMask == 0) return false;
        }
        out[outPos + depth] = keyData[off + pos];
        for (int l = maxL; l >= 1; l--) {
            if ((validMask & (1 << l)) != 0
                    && dfsInitials(keyData, off, len, pos + l, charCount, depth + 1, out, outPos, allowEng)) {
                return true;
            }
        }
        return false;
    }

    /** Convenience string form of {@link #extractInitials} for small collections like UserLexicon. */
    public static String initialsOf(String pinyin, int charCount) {
        if (pinyin == null || pinyin.isEmpty() || charCount <= 0) return "";
        byte[] bytes = pinyin.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        byte[] out = new byte[Math.min(32, Math.max(charCount, pinyin.length()))];
        int n = extractInitials(bytes, 0, bytes.length, charCount, out, 0);
        return new String(out, 0, n, java.nio.charset.StandardCharsets.US_ASCII);
    }

    /**
     * Zero-allocation check whether a full-pinyin byte slice can be partitioned into
     * {@code tokens.size()} valid syllables where each syllable matches the corresponding token:
     *   - 1-letter initial or digraph ("zh"/"ch"/"sh"): syllable starts with token
     *   - complete syllable (len >= 2): syllable equals token exactly
     */
    public static boolean matchesTokens(byte[] keyData, int off, int len, List<String> tokens) {
        int k = tokens.size();
        if (k == 0 || len < k || len > k * MAX_LEN) return false;
        String first = tokens.get(0);
        if (first.isEmpty() || (keyData[off] & 0xFF) != first.charAt(0)) return false;
        if (first.length() >= 2 && !regionMatchesAscii(keyData, off, len, 0, first)) return false;
        String last = tokens.get(k - 1);
        if (last.length() >= 2 && !isDigraphInitial(last)) {
            int start = len - last.length();
            if (start < 0 || !regionMatchesAscii(keyData, off, len, start, last)) return false;
        }
        return dfsMatchTokens(keyData, off, len, 0, tokens, 0);
    }

    private static boolean dfsMatchTokens(byte[] keyData, int off, int len, int pos,
                                          List<String> tokens, int idx) {
        int k = tokens.size();
        if (idx == k) return pos == len;
        int remToks = k - idx;
        int remBytes = len - pos;
        if (remBytes < remToks || remBytes > remToks * MAX_LEN) return false;
        String tok = tokens.get(idx);
        int tl = tok.length();
        if (remBytes < tl || !regionMatchesAscii(keyData, off, len, pos, tok)) return false;
        if (tl >= 2 && !isDigraphInitial(tok)) {
            return dfsMatchTokens(keyData, off, len, pos + tl, tokens, idx + 1);
        }
        int node = 0;
        int validMask = 0;
        int maxL = Math.min(MAX_LEN, remBytes);
        for (int l = 1; l <= maxL; l++) {
            int c = (keyData[off + pos + l - 1] & 0xFF) - 'a';
            if (c < 0 || c >= 26) break;
            node = TRIE_NEXT[node][c];
            if (node == 0) break;
            if (l >= tl && TRIE_END[node]) validMask |= (1 << l);
        }
        if (validMask == 0) return false;
        for (int l = maxL; l >= tl; l--) {
            if ((validMask & (1 << l)) != 0
                    && dfsMatchTokens(keyData, off, len, pos + l, tokens, idx + 1)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Zero-allocation check whether a dictionary entry's pinyin/T9 slices partition into
     * {@code tokens.size()} valid Mandarin syllables where syllable {@code j} matches
     * {@code tokens.get(j)} exactly (when {@code !prefixMode[j]}) or as a strict proper
     * digit prefix of length {@code > tokens.get(j).length()} (when {@code prefixMode[j]}).
     */
    public static boolean matchesT9Tokens(byte[] keyData, byte[] t9Data, int keyOff, int t9Off,
                                          int len, List<String> tokens, boolean[] prefixMode) {
        int k = tokens.size();
        if (k == 0 || prefixMode == null || prefixMode.length != k || len < k || len > k * MAX_LEN) {
            return false;
        }
        String first = tokens.get(0);
        if (first.isEmpty() || !regionMatchesAscii(t9Data, t9Off, len, 0, first)) return false;
        if (!prefixMode[k - 1]) {
            String last = tokens.get(k - 1);
            int start = len - last.length();
            if (start < 0 || !regionMatchesAscii(t9Data, t9Off, len, start, last)) return false;
        }
        return dfsMatchT9Tokens(keyData, t9Data, keyOff, t9Off, len, 0, tokens, prefixMode, 0);
    }

    private static boolean dfsMatchT9Tokens(byte[] keyData, byte[] t9Data, int keyOff, int t9Off,
                                            int len, int pos, List<String> tokens,
                                            boolean[] prefixMode, int idx) {
        int k = tokens.size();
        if (idx == k) return pos == len;
        int remToks = k - idx;
        int remBytes = len - pos;
        if (remBytes < remToks || remBytes > remToks * MAX_LEN) return false;
        String tok = tokens.get(idx);
        int tl = tok.length();
        boolean isPref = prefixMode[idx];
        if (isPref ? (remBytes <= tl) : (remBytes < tl)) return false;
        if (!regionMatchesAscii(t9Data, t9Off, len, pos, tok)) return false;
        if (!isPref) {
            int node = 0;
            for (int i = 0; i < tl; i++) {
                int c = (keyData[keyOff + pos + i] & 0xFF) - 'a';
                if (c < 0 || c >= 26) return false;
                node = TRIE_NEXT[node][c];
                if (node == 0) return false;
            }
            if (!TRIE_END[node]) return false;
            return dfsMatchT9Tokens(keyData, t9Data, keyOff, t9Off, len, pos + tl, tokens, prefixMode, idx + 1);
        }
        int node = 0;
        int validMask = 0;
        int maxL = Math.min(MAX_LEN, remBytes);
        for (int l = 1; l <= maxL; l++) {
            int c = (keyData[keyOff + pos + l - 1] & 0xFF) - 'a';
            if (c < 0 || c >= 26) break;
            node = TRIE_NEXT[node][c];
            if (node == 0) break;
            if (l > tl && TRIE_END[node]) validMask |= (1 << l);
        }
        if (validMask == 0) return false;
        for (int l = maxL; l > tl; l--) {
            if ((validMask & (1 << l)) != 0
                    && dfsMatchT9Tokens(keyData, t9Data, keyOff, t9Off, len, pos + l, tokens, prefixMode, idx + 1)) {
                return true;
            }
        }
        return false;
    }

    private static boolean regionMatchesAscii(byte[] data, int off, int len, int pos, String s) {
        int sl = s.length();
        if (pos < 0 || pos + sl > len) return false;
        for (int i = 0; i < sl; i++) {
            if ((data[off + pos + i] & 0xFF) != s.charAt(i)) return false;
        }
        return true;
    }

    static String[] allSyllables() {
        return LIST;
    }

    private static final String INITIALS = "b p m f d t n l g k h j q x zh ch sh r z c s y w";
    private static final String[] INITIAL_LIST = INITIALS.split(" ");

    /** True for single-letter or digraph Mandarin pinyin initials (b..w, zh/ch/sh). */
    public static boolean isInitial(String s) {
        if (s == null || s.isEmpty() || s.length() > 2) return false;
        for (String init : INITIAL_LIST) if (init.equals(s)) return true;
        return false;
    }

    /** First-character choices: complete syllables, initials, then literal digit. */
    public static List<String> leadingReadings(String digits) {
        return sidebarReadings(digits, true);
    }

    /**
     * Sidebar choices for a 9-key digit suffix: complete syllables (longest first),
     * followed by matching initials (digraphs zh/ch/sh then single letters b/c/d/...),
     * and optionally the literal leading digit (for the first position only).
     */
    public static List<String> sidebarReadings(String digits, boolean includeLiteralDigit) {
        List<String> out = readings(digits, 0, null);
        java.util.Collections.sort(out, (a, b) -> {
            int d = Integer.compare(b.length(), a.length());
            return d == 0 ? a.compareTo(b) : d;
        });
        if (digits == null || digits.isEmpty()) return out;
        List<String> initials = new ArrayList<>();
        for (String s : INITIAL_LIST)
            if (digits.startsWith(code(s)) && !out.contains(s)) initials.add(s);
        java.util.Collections.sort(initials, (a, b) -> {
            int d = Integer.compare(b.length(), a.length());
            return d == 0 ? a.compareTo(b) : d;
        });
        out.addAll(initials);
        if (includeLiteralDigit) out.add(digits.substring(0, 1));
        return out;
    }

    /** Complete syllables plus matching initials at {@code offset} for chip reading pickers. */
    public static List<String> readingsWithInitials(String digits, int offset, String current) {
        List<String> out = readings(digits, offset, current);
        if (digits == null || offset < 0 || offset >= digits.length()) return out;
        String tail = digits.substring(offset);
        List<String> initials = new ArrayList<>();
        for (String s : INITIAL_LIST)
            if (tail.startsWith(code(s)) && !out.contains(s)) initials.add(s);
        java.util.Collections.sort(initials, (a, b) -> {
            if (a.equals(current)) return b.equals(current) ? 0 : -1;
            if (b.equals(current)) return 1;
            int d = Integer.compare(b.length(), a.length());
            return d == 0 ? a.compareTo(b) : d;
        });
        if (current != null && initials.contains(current)) {
            out.add(0, current);
            initials.remove(current);
        }
        out.addAll(initials);
        return out;
    }

    /**
     * Longest valid pinyin syllable or prefix starting with {@code initial} whose 9-key
     * code matches the start of {@code tailDigits} (e.g. ("2","b")->"b", ("22","b")->"ba",
     * ("2264","b")->"bang").
     */
    public static String bestPrefixWithInitial(String tailDigits, String initial) {
        if (tailDigits == null || initial == null || initial.isEmpty()) return initial;
        String initCode = code(initial);
        if (initCode == null || !tailDigits.startsWith(initCode)) return initial;
        int maxLen = Math.min(MAX_LEN, tailDigits.length());
        for (int len = maxLen; len > initial.length(); len--) {
            String target = tailDigits.substring(0, len);
            for (String s : LIST) {
                if (s.length() == len && s.startsWith(initial) && target.equals(code(s))) {
                    return s;
                }
            }
        }
        for (int len = maxLen; len > initial.length(); len--) {
            String target = tailDigits.substring(0, len);
            String best = null;
            int bestRank = Integer.MAX_VALUE;
            for (String s : LIST) {
                if (s.length() < len || !s.startsWith(initial)) continue;
                String pref = s.substring(0, len);
                if (!target.equals(code(pref))) continue;
                int rank = partialPrefixRank(pref);
                if (rank < bestRank) {
                    bestRank = rank;
                    best = pref;
                }
            }
            if (best != null) return best;
        }
        return initial;
    }

    public static List<String> startingWith(String initial) {
        List<String> out = new ArrayList<>();
        for (String s : LIST) if (s.startsWith(initial)) out.add(s);
        return out;
    }

    /** All literal readings at this offset, even if no word contains them. */
    public static List<String> readings(String digits, int offset, String current) {
        List<String> out = new ArrayList<>();
        if (offset < 0 || offset >= digits.length()) return out;
        for (String s : LIST) if (digits.startsWith(code(s), offset)) out.add(s);
        java.util.Collections.sort(out, (a, b) -> {
            if (a.equals(current)) return b.equals(current) ? 0 : -1;
            if (b.equals(current)) return 1;
            int len = current == null ? 0 : current.length();
            int d = Integer.compare(Math.abs(a.length() - len), Math.abs(b.length() - len));
            return d == 0 ? a.compareTo(b) : d;
        });
        return out;
    }

    /** Dictionary-independent parse: minimize unknown keys, then syllable count. */
    public static List<String> splitDigits(String digits) {
        int n = digits.length();
        int[] cost = new int[n + 1];
        String[] next = new String[n];
        for (int i = n - 1; i >= 0; i--) {
            cost[i] = cost[i + 1] + 100;
            next[i] = digits.substring(i, i + 1);
            for (String s : LIST) {
                if (digits.startsWith(code(s), i) && cost[i + s.length()] + 1 < cost[i]) {
                    cost[i] = cost[i + s.length()] + 1;
                    next[i] = s;
                }
            }
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i += next[i].length()) out.add(next[i]);
        return out;
    }

    /** Display state per editing cell in the 9-key composing bar. */
    public static final byte CELL_NORMAL = 0;
    public static final byte CELL_PARTIAL = 1;
    public static final byte CELL_WARN = 2;

    /** Default representative pinyin initial for a single 9-key digit ('2'..'9'). */
    private static final String DEFAULT_DIGIT_LETTER = "cdhlnstz";

    /**
     * One fixed-width single-character display cell per ORIGINAL key.
     * Complete syllables render as normal letters; incomplete valid pinyin
     * prefixes resolve to a single representative letter (from the top
     * candidate's matching prefix or common pinyin prefix, never expanding into
     * disruptive "[jkl]" brackets); unresolvable or auto-corrected typo keys
     * are flagged with {@link #CELL_WARN} so mistakes stand out immediately.
     */
    public static List<String> editingCells(String digits, List<String> syllables, String selectedLeading) {
        return editingCells(digits, syllables, selectedLeading, null, false, null);
    }

    public static List<String> editingCells(String digits, List<String> syllables, String selectedLeading,
                                            String topKey, boolean topEdited, byte[] outStates) {
        int n = digits.length();
        String[] arr = new String[n];
        byte[] states = new byte[n];
        for (int i = 0; i < n; i++) states[i] = CELL_WARN;

        int offset = 0;
        if (syllables != null) {
            for (String s : syllables) {
                String encoded = code(s);
                if (encoded != null && digits.startsWith(encoded, offset)) {
                    for (int i = 0; i < s.length(); i++) {
                        arr[offset + i] = s.substring(i, i + 1);
                        states[offset + i] = CELL_NORMAL;
                    }
                }
                offset += s.length();
            }
        }
        // The sidebar can select a full reading or just an initial. It is not
        // stored in lockedSyllables, but must also be reflected in the editor.
        String selectedCode = selectedLeading == null ? null : code(selectedLeading);
        if (selectedCode != null && digits.startsWith(selectedCode)) {
            for (int i = 0; i < selectedLeading.length(); i++) {
                arr[i] = selectedLeading.substring(i, i + 1);
                states[i] = CELL_NORMAL;
            }
        }

        // Resolve any remaining unresolved spans cleanly to single letters without "[jkl]" jumps.
        int i = 0;
        while (i < n) {
            if (arr[i] != null) { i++; continue; }
            int end = i;
            while (end < n && arr[end] == null) end++;
            if (topKey != null && topKey.length() >= end) {
                String subKey = topKey.substring(i, end);
                String subCode = code(subKey);
                if (subCode != null && subCode.equals(digits.substring(i, end))) {
                    for (int k = i; k < end; k++) {
                        arr[k] = topKey.substring(k, k + 1);
                        states[k] = CELL_PARTIAL;
                    }
                    i = end;
                    continue;
                }
            }
            int pos = i;
            while (pos < end) {
                String prefix = bestPartialPrefix(digits.substring(pos, end));
                if (prefix != null && !prefix.isEmpty()) {
                    for (int k = 0; k < prefix.length(); k++) {
                        arr[pos + k] = prefix.substring(k, k + 1);
                        states[pos + k] = CELL_PARTIAL;
                    }
                    pos += prefix.length();
                } else {
                    arr[pos] = digits.substring(pos, pos + 1);
                    states[pos] = CELL_WARN;
                    pos++;
                }
            }
            i = end;
        }

        // Flag mistyped positions when the #1 candidate is a T9 typo correction.
        if (topEdited && topKey != null && !topKey.isEmpty()) {
            if (topKey.length() == n) {
                for (int k = 0; k < n; k++) {
                    if (digitOf(topKey.charAt(k)) != digits.charAt(k)) {
                        states[k] = CELL_WARN;
                    }
                }
            } else {
                int minLen = Math.min(n, topKey.length());
                int diff = minLen;
                for (int k = 0; k < minLen; k++) {
                    if (digitOf(topKey.charAt(k)) != digits.charAt(k)) { diff = k; break; }
                }
                if (diff < n) states[diff] = CELL_WARN;
                else if (n > 0) states[n - 1] = CELL_WARN;
            }
        }

        if (outStates != null && outStates.length >= n) {
            System.arraycopy(states, 0, outStates, 0, n);
        }
        List<String> cells = new ArrayList<>(n);
        for (int k = 0; k < n; k++) cells.add(arr[k]);
        return cells;
    }

    /**
     * Finds the longest valid pinyin syllable prefix matching the start of {@code tailDigits},
     * preferring common Chinese initials/digraphs (zh/ch/sh, l/s/d/z/c/n/h/t) so unfinished
     * 9-key input stays a calm single letter per key instead of "[jkl]".
     */
    private static String bestPartialPrefix(String tailDigits) {
        if (tailDigits == null || tailDigits.isEmpty()) return null;
        int lim = Math.min(MAX_LEN, tailDigits.length());
        for (int len = lim; len >= 2; len--) {
            String target = tailDigits.substring(0, len);
            String best = null;
            int bestRank = Integer.MAX_VALUE;
            for (String s : LIST) {
                if (s.length() < len) continue;
                String pref = s.substring(0, len);
                String encoded = code(pref);
                if (!target.equals(encoded)) continue;
                int rank = partialPrefixRank(pref);
                if (rank < bestRank) {
                    bestRank = rank;
                    best = pref;
                }
            }
            if (best != null) return best;
        }
        char c = tailDigits.charAt(0);
        if (c >= '2' && c <= '9') {
            return String.valueOf(DEFAULT_DIGIT_LETTER.charAt(c - '2'));
        }
        return null;
    }

    private static int partialPrefixRank(String pref) {
        if (pref.equals("zh") || pref.equals("ch") || pref.equals("sh")) return 0;
        if (pref.length() == 2) {
            char c0 = pref.charAt(0);
            int idx = "sldzchnytwjbmgqxpkfraeo".indexOf(c0);
            return idx >= 0 ? 10 + idx : 50;
        }
        return 100;
    }

    public static List<List<String>> options(String input, boolean digits, int limit) {
        List<List<String>> out = new ArrayList<>();
        // Breadth by syllable count keeps xian and xi'an reachable in T9.
        for (int count = 1; count <= Math.min(6, input.length()) && out.size() < limit; count++) {
            collect(input, 0, digits, count, new ArrayList<String>(), out, limit);
        }
        return out;
    }

    private static void collect(String input, int at, boolean digits, int remaining,
                                List<String> path, List<List<String>> out, int limit) {
        if (out.size() >= limit) return;
        if (remaining == 0) {
            if (at == input.length()) out.add(new ArrayList<>(path));
            return;
        }
        if (input.length() - at < remaining || input.length() - at > remaining * MAX_LEN) return;
        for (String syllable : LIST) {
            String key = digits ? code(syllable) : syllable;
            if (key != null && input.startsWith(key, at)) {
                path.add(syllable);
                collect(input, at + key.length(), digits, remaining - 1, path, out, limit);
                path.remove(path.size() - 1);
            }
        }
    }

    /** Keypad digit of a latin letter, 0 when the char is not a letter. */
    public static char digitOf(char letter) {
        if (letter < 'a' || letter > 'z') {
            return 0;
        }
        switch (letter) {
            case 'a':
            case 'b':
            case 'c':
                return '2';
            case 'd':
            case 'e':
            case 'f':
                return '3';
            case 'g':
            case 'h':
            case 'i':
                return '4';
            case 'j':
            case 'k':
            case 'l':
                return '5';
            case 'm':
            case 'n':
            case 'o':
                return '6';
            case 'p':
            case 'q':
            case 'r':
            case 's':
                return '7';
            case 't':
            case 'u':
            case 'v':
                return '8';
            default:
                return '9';
        }
    }

    /** Digit form of a syllable: "nihao" -> "64426". */
    public static String code(String syllable) {
        StringBuilder sb = new StringBuilder(syllable.length());
        for (int i = 0; i < syllable.length(); i++) {
            char d = digitOf(syllable.charAt(i));
            if (d == 0) {
                return null;
            }
            sb.append(d);
        }
        return sb.toString();
    }

    /**
     * Minimize unmatched letters across the whole string, then syllable count.
     * For example, "hanguo" becomes "han|guo", not "hang|u|o".
     * Unmatched letters are retained so every typed key stays deletable.
     */
    public static List<String> split(String pinyin) {
        return split(pinyin, 0);
    }

    /** Prefer the expected character count when the dictionary supplies it. */
    public static List<String> split(String pinyin, int count) {
        List<String> out = new ArrayList<String>();
        if (pinyin == null || pinyin.isEmpty()) {
            return out;
        }
        int n = pinyin.length();
        int[][] cost = new int[n + 1][n + 1];
        int[][] back = new int[n + 1][n + 1];
        for (int[] row : cost) java.util.Arrays.fill(row, 100000);
        cost[n][0] = 0;
        for (int i = n - 1; i >= 0; i--) {
            for (int len = Math.min(MAX_LEN, n - i); len >= 1; len--) {
                String seg = pinyin.substring(i, i + len);
                boolean valid = VALID.contains(seg);
                if (!valid && len != 1) continue;
                int segCost = valid ? ("eng".equals(seg) ? 5 : 0) : 100;
                for (int k = 1; k <= n; k++) {
                    int c = cost[i + len][k - 1] + segCost;
                    if (c < cost[i][k]) {
                        cost[i][k] = c;
                        back[i][k] = len;
                    }
                }
            }
        }
        int best = 1;
        for (int k = 2; k <= n; k++) {
            if (cost[0][k] < cost[0][best]) best = k;
        }
        if (count > 0 && count <= n && cost[0][count] == 0) best = count;
        for (int i = 0; i < n;) {
            int len = back[i][best--];
            if (len == 0) len = 1;
            out.add(pinyin.substring(i, i + len));
            i += len;
        }
        return out;
    }

    /** Adjacent keypad keys, including diagonals. */
    public static String neighbours(char digit) {
        int d = digit - '0';
        if (d < 0 || d > 9) {
            return "";
        }
        return NEIGHBOURS[d];
    }
}
