package com.minime.ime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java offline dictionary importer supporting:
 *   - Plain text (.txt / .tsv / .csv) with automatic UTF-8 / UTF-16 / GB18030 charset detection
 *     and flexible column layouts (word-only, word+pinyin[+freq], pinyin+word[+freq])
 *   - Sogou cell dictionary (.scel) binary format with defensive bounds checking
 *   - Rime dictionary (.dict.yaml / .yaml / .yml)
 *
 * Performs technical cleaning only (2..12 CJK chars, valid pinyin syllables, main-dict exact
 * duplicate skipping while preserving missing alternative readings, and automatic frequency
 * presence detection + pack-internal log-normalization).
 */
public final class DictImporter {

    public static final String FORMAT_TXT = "txt";
    public static final String FORMAT_SCEL = "scel";
    public static final String FORMAT_YAML = "yaml";

    public static final int MIN_WORD_LEN = 2;
    public static final int MAX_WORD_LEN = 12;
    public static final int MAX_FILE_BYTES = 32 * 1024 * 1024;
    public static final int MAX_TOTAL_ENTRIES = 300_000;

    public static final class ParsedEntry {
        public final String word;
        public final String key;
        /** Pack-internal normalized score in [0..10000] (log-freq when hasFreq, else order prior). */
        public final int normScoreQ;

        public ParsedEntry(String word, String key, int normScoreQ) {
            this.word = word;
            this.key = key;
            this.normScoreQ = normScoreQ;
        }
    }

    public static final class ParseResult {
        public final String format;
        public final String suggestedName;
        public final boolean hasFreq;
        public final List<ParsedEntry> entries;
        public final int skippedExisting;
        public final int skippedDuplicate;
        public final int skippedInvalid;
        public final int skippedTruncated;

        ParseResult(String format, String suggestedName, boolean hasFreq, List<ParsedEntry> entries,
                    int skippedExisting, int skippedDuplicate, int skippedInvalid, int skippedTruncated) {
            this.format = format;
            this.suggestedName = suggestedName;
            this.hasFreq = hasFreq;
            this.entries = entries;
            this.skippedExisting = skippedExisting;
            this.skippedDuplicate = skippedDuplicate;
            this.skippedInvalid = skippedInvalid;
            this.skippedTruncated = skippedTruncated;
        }
    }

    private static final class RawRow {
        final String word;
        String pinyin; // null if missing and needs offline annotation
        final long rawFreq;

        RawRow(String word, String pinyin, long rawFreq) {
            this.word = word;
            this.pinyin = pinyin;
            this.rawFreq = rawFreq;
        }
    }

    private DictImporter() {}

    /** Reads up to {@link #MAX_FILE_BYTES} from {@code in} without risking OOM. */
    public static byte[] readBounded(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(32768);
        byte[] buf = new byte[16384];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > MAX_FILE_BYTES) {
                throw new IOException("词库文件过大（上限 32 MB）");
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    /** Parses raw file bytes into cleaned, deduplicated, normalized entries ready to pack. */
    public static ParseResult parse(byte[] raw, String fileName, Dict mainDict, int remainingCapacity)
            throws IOException {
        if (raw == null || raw.length == 0) {
            throw new IOException("文件为空");
        }
        if (remainingCapacity <= 0) {
            throw new IOException("导入词库已达总量上限（30 万条），请先删除或清理部分词包");
        }
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        String baseName = stripExtension(fileName == null ? "导入词包" : fileName);

        String format;
        String suggestedName = baseName;
        List<RawRow> rawRows = new ArrayList<>();
        int[] invalidCounter = {0};

        if (isScelMagic(raw) || lower.endsWith(".scel")) {
            if (!isScelMagic(raw)) {
                throw new IOException("不支持或已损坏的 .scel 文件，建议先转为 .txt 后导入");
            }
            format = FORMAT_SCEL;
            String scelName = parseScel(raw, rawRows, invalidCounter);
            if (scelName != null && !scelName.isEmpty()) suggestedName = scelName;
        } else {
            String text = decodeText(raw);
            if (lower.endsWith(".yaml") || lower.endsWith(".yml") || looksLikeRimeYaml(text)) {
                format = FORMAT_YAML;
                String yamlName = parseRimeYaml(text, rawRows, invalidCounter);
                if (yamlName != null && !yamlName.isEmpty()) suggestedName = yamlName;
            } else {
                format = FORMAT_TXT;
                parsePlainText(text, rawRows, invalidCounter);
            }
        }

        // Fill missing pinyin offline using mainDict (zero extra assets / RAM outside import)
        int missingPy = 0;
        for (RawRow r : rawRows) {
            if (r.pinyin == null) missingPy++;
        }
        if (missingPy > 0 && mainDict != null && mainDict.isLoaded()) {
            annotateMissingPinyin(rawRows, mainDict);
        }

        // Clean, validate, dedup within pack & against mainDict exact (word, pinyin) pairs
        int skippedInvalid = invalidCounter[0];
        int skippedExisting = 0;
        int skippedDuplicate = 0;
        int skippedTruncated = 0;

        LinkedHashMap<String, RawRow> dedup = new LinkedHashMap<>(Math.min(rawRows.size(), remainingCapacity));
        for (RawRow r : rawRows) {
            if (!isValidWord(r.word) || r.pinyin == null || r.pinyin.isEmpty()) {
                skippedInvalid++;
                continue;
            }
            int chars = r.word.codePointCount(0, r.word.length());
            if (!isValidPinyinForWord(r.pinyin, chars)) {
                skippedInvalid++;
                continue;
            }
            if (mainDict != null && mainDict.isLoaded() && mainDict.hasWordReading(r.word, r.pinyin)) {
                skippedExisting++;
                continue;
            }
            String pairKey = r.word + "\0" + r.pinyin;
            RawRow prev = dedup.get(pairKey);
            if (prev != null) {
                skippedDuplicate++;
                if (r.rawFreq > prev.rawFreq) {
                    dedup.put(pairKey, r);
                }
                continue;
            }
            if (dedup.size() >= remainingCapacity) {
                skippedTruncated++;
                continue;
            }
            dedup.put(pairKey, r);
        }

        int n = dedup.size();
        if (n == 0) {
            return new ParseResult(format, suggestedName, false, new ArrayList<ParsedEntry>(),
                    skippedExisting, skippedDuplicate, skippedInvalid, skippedTruncated);
        }

        // Automatically detect whether the pack carries meaningful frequencies
        int withFreq = 0;
        long minFreq = Long.MAX_VALUE;
        long maxFreq = Long.MIN_VALUE;
        for (RawRow r : dedup.values()) {
            if (r.rawFreq > 0) {
                withFreq++;
                if (r.rawFreq < minFreq) minFreq = r.rawFreq;
                if (r.rawFreq > maxFreq) maxFreq = r.rawFreq;
            }
        }
        boolean hasFreq = (withFreq * 2 >= n) && (maxFreq > minFreq);

        List<ParsedEntry> entries = new ArrayList<>(n);
        if (hasFreq) {
            double logMin = Math.log1p(Math.max(0L, minFreq));
            double logMax = Math.log1p(Math.max(1L, maxFreq));
            double span = Math.max(1e-6, logMax - logMin);
            for (RawRow r : dedup.values()) {
                double norm = r.rawFreq > 0
                        ? (Math.log1p(r.rawFreq) - logMin) / span
                        : 0.25;
                int q = clampQ((int) Math.round(norm * 10000.0));
                entries.add(new ParsedEntry(r.word, r.pinyin, q));
            }
        } else {
            int idx = 0;
            double denom = Math.max(1.0, n - 1.0);
            for (RawRow r : dedup.values()) {
                // Gentle order prior in [0.50 .. 1.00]: earlier lines in hand-crafted lists win ties
                double prior = 1.0 - 0.5 * (idx / denom);
                entries.add(new ParsedEntry(r.word, r.pinyin, clampQ((int) Math.round(prior * 10000.0))));
                idx++;
            }
        }

        return new ParseResult(format, suggestedName, hasFreq, entries,
                skippedExisting, skippedDuplicate, skippedInvalid, skippedTruncated);
    }

    private static int clampQ(int v) {
        return v < 0 ? 0 : (v > 10000 ? 10000 : v);
    }

    // --------------------------------------------------------- charset decoding

    public static String decodeText(byte[] raw) {
        if (raw.length >= 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB && (raw[2] & 0xFF) == 0xBF) {
            return new String(raw, 3, raw.length - 3, StandardCharsets.UTF_8);
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xFE) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
        }
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFE && (raw[1] & 0xFF) == 0xFF) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16BE);
        }
        int probeLen = Math.min(raw.length, 65536);
        // Trim incomplete trailing UTF-8 multibyte sequence on probe boundary
        while (probeLen > 0 && probeLen < raw.length && (raw[probeLen] & 0xC0) == 0x80) {
            probeLen--;
        }
        try {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            CharBuffer cb = dec.decode(ByteBuffer.wrap(raw, 0, probeLen));
            if (cb.length() >= 0) {
                return new String(raw, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            // Fall through to GB18030 / GBK
        }
        try {
            return new String(raw, Charset.forName("GB18030"));
        } catch (Exception ignored) {
            return new String(raw, StandardCharsets.UTF_8);
        }
    }

    // --------------------------------------------------------- .scel parser

    static boolean isScelMagic(byte[] raw) {
        if (raw == null || raw.length < 0x2630) return false;
        return (raw[0] & 0xFF) == 0x40 && (raw[1] & 0xFF) == 0x15
                && (raw[2] & 0xFF) == 0x00 && (raw[3] & 0xFF) == 0x00;
    }

    private static String parseScel(byte[] raw, List<RawRow> out, int[] invalid) throws IOException {
        String name = readUtf16Z(raw, 0x130, 0x338);
        int pyStart = 0x1540;
        if (pyStart + 4 > raw.length || u16le(raw, pyStart) != 0x019D) {
            throw new IOException("不支持或已损坏的 .scel 拼音表头");
        }
        Map<Integer, String> pyTable = new HashMap<>(512);
        int pos = pyStart + 4;
        int pyLimit = Math.min(raw.length, 0x2628);
        while (pos + 4 <= pyLimit) {
            int idx = u16le(raw, pos);
            int byteLen = u16le(raw, pos + 2);
            pos += 4;
            if (byteLen <= 0 || byteLen > 64 || pos + byteLen > pyLimit) break;
            String syl = new String(raw, pos, byteLen, StandardCharsets.UTF_16LE);
            pos += byteLen;
            String norm = normalizePinyin(syl);
            if (norm != null && !norm.isEmpty()) {
                pyTable.put(idx, norm);
            }
            if (pyTable.size() > 1024) break;
        }
        if (pyTable.isEmpty()) {
            throw new IOException(".scel 拼音表为空");
        }

        pos = 0x2628;
        int len = raw.length;
        while (pos + 4 <= len) {
            int same = u16le(raw, pos);
            int pyBytes = u16le(raw, pos + 2);
            pos += 4;
            if (same <= 0 || same > 256 || pyBytes < 2 || (pyBytes & 1) != 0 || pyBytes > 64) {
                break;
            }
            if (pos + pyBytes > len) break;
            int sylCount = pyBytes / 2;
            StringBuilder pySb = new StringBuilder(sylCount * 4);
            boolean pyOk = true;
            for (int i = 0; i < sylCount; i++) {
                int idx = u16le(raw, pos + i * 2);
                String s = pyTable.get(idx);
                if (s == null) {
                    pyOk = false;
                } else {
                    pySb.append(s);
                }
            }
            pos += pyBytes;
            String fullPy = pyOk ? pySb.toString() : null;

            boolean groupOk = true;
            for (int i = 0; i < same; i++) {
                if (pos + 2 > len) { groupOk = false; break; }
                int wordBytes = u16le(raw, pos);
                pos += 2;
                if (wordBytes < 2 || (wordBytes & 1) != 0 || wordBytes > 128 || pos + wordBytes > len) {
                    groupOk = false;
                    break;
                }
                String word = new String(raw, pos, wordBytes, StandardCharsets.UTF_16LE);
                pos += wordBytes;
                if (pos + 2 > len) { groupOk = false; break; }
                int extBytes = u16le(raw, pos);
                pos += 2;
                if (extBytes < 0 || extBytes > 128 || pos + extBytes > len) {
                    groupOk = false;
                    break;
                }
                long freq = extBytes >= 2 ? u16le(raw, pos) : 0L;
                pos += extBytes;
                if (fullPy != null && isValidWord(word)) {
                    out.add(new RawRow(word, fullPy, freq));
                } else {
                    invalid[0]++;
                }
            }
            if (!groupOk) break;
        }
        return name;
    }

    private static int u16le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static String readUtf16Z(byte[] raw, int start, int end) {
        if (start >= raw.length) return "";
        int lim = Math.min(end, raw.length);
        int actualEnd = start;
        while (actualEnd + 1 < lim) {
            if (raw[actualEnd] == 0 && raw[actualEnd + 1] == 0) break;
            actualEnd += 2;
        }
        if (actualEnd <= start) return "";
        return new String(raw, start, actualEnd - start, StandardCharsets.UTF_16LE).trim();
    }

    // --------------------------------------------------------- .dict.yaml parser

    private static boolean looksLikeRimeYaml(String text) {
        int lim = Math.min(text.length(), 2048);
        String head = text.substring(0, lim);
        return (head.contains("\n...") || head.startsWith("---"))
                && (head.contains("name:") || head.contains("version:") || head.contains("sort:"));
    }

    private static String parseRimeYaml(String text, List<RawRow> out, int[] invalid) {
        String name = null;
        boolean inHeader = false;
        int start = 0;
        int n = text.length();
        // Check if YAML header delimiter "..." exists in first 64 lines
        boolean hasDocEnd = false;
        int lineCount = 0;
        for (int i = 0; i < n && lineCount < 64; ) {
            int nl = text.indexOf('\n', i);
            int end = nl < 0 ? n : nl;
            String ln = text.substring(i, end).trim();
            if (ln.equals("...")) { hasDocEnd = true; break; }
            if (ln.startsWith("name:") && name == null) {
                name = ln.substring(5).trim().replace("\"", "").replace("'", "");
            }
            lineCount++;
            if (nl < 0) break;
            i = nl + 1;
        }
        inHeader = hasDocEnd;

        while (start < n) {
            int nl = text.indexOf('\n', start);
            int end = nl < 0 ? n : nl;
            String line = text.substring(start, end).trim();
            start = nl < 0 ? n : nl + 1;
            if (inHeader) {
                if (line.equals("...")) inHeader = false;
                continue;
            }
            if (line.isEmpty() || line.charAt(0) == '#') continue;
            parseDelimitedLine(line, out, invalid);
        }
        return name;
    }

    // --------------------------------------------------------- plain text parser

    private static void parsePlainText(String text, List<RawRow> out, int[] invalid) {
        int start = 0;
        int n = text.length();
        while (start < n) {
            int nl = text.indexOf('\n', start);
            int end = nl < 0 ? n : nl;
            String line = text.substring(start, end).trim();
            start = nl < 0 ? n : nl + 1;
            if (line.isEmpty() || line.charAt(0) == '#' || line.startsWith("//") || line.charAt(0) == ';') {
                continue;
            }
            parseDelimitedLine(line, out, invalid);
        }
    }

    private static void parseDelimitedLine(String line, List<RawRow> out, int[] invalid) {
        // 1. Tab-separated (most reliable: word \t pinyin [\t freq] OR pinyin \t word [\t freq])
        if (line.indexOf('\t') >= 0) {
            String[] cols = line.split("\t");
            parseColumns(cols, out, invalid);
            return;
        }
        // 2. Comma-separated (.csv)
        if (line.indexOf(',') >= 0) {
            String[] cols = line.split(",");
            parseColumns(cols, out, invalid);
            return;
        }
        // 3. Space-separated or bare word
        String[] parts = line.split("\\s+");
        if (parts.length == 1) {
            String w = parts[0];
            if (isValidWord(w)) out.add(new RawRow(w, null, 0L));
            else invalid[0]++;
            return;
        }
        // Find which token is the Han word (either first or after pinyin)
        if (isValidWord(parts[0])) {
            String word = parts[0];
            long freq = 0L;
            int pyEnd = parts.length;
            if (parts.length >= 3 && isPositiveLong(parts[parts.length - 1])) {
                freq = parseLongSafe(parts[parts.length - 1]);
                pyEnd = parts.length - 1;
            } else if (parts.length == 2 && isPositiveLong(parts[1])) {
                // word + freq (no pinyin)
                out.add(new RawRow(word, null, parseLongSafe(parts[1])));
                return;
            }
            StringBuilder py = new StringBuilder();
            for (int i = 1; i < pyEnd; i++) py.append(parts[i]);
            String norm = normalizePinyin(py.toString());
            if (norm != null && !norm.isEmpty()) out.add(new RawRow(word, norm, freq));
            else invalid[0]++;
            return;
        }
        // Pinyin first, then Han word [optional freq]
        int wordIdx = -1;
        for (int i = 1; i < parts.length; i++) {
            if (isValidWord(parts[i])) { wordIdx = i; break; }
        }
        if (wordIdx > 0) {
            StringBuilder py = new StringBuilder();
            for (int i = 0; i < wordIdx; i++) py.append(parts[i]);
            String norm = normalizePinyin(py.toString());
            long freq = (wordIdx + 1 < parts.length && isPositiveLong(parts[wordIdx + 1]))
                    ? parseLongSafe(parts[wordIdx + 1]) : 0L;
            if (norm != null && !norm.isEmpty()) out.add(new RawRow(parts[wordIdx], norm, freq));
            else invalid[0]++;
            return;
        }
        invalid[0]++;
    }

    private static void parseColumns(String[] cols, List<RawRow> out, int[] invalid) {
        for (int i = 0; i < cols.length; i++) cols[i] = cols[i].trim();
        if (cols.length == 0) return;
        String c0 = cols[0];
        if (isValidWord(c0)) {
            if (cols.length == 1 || cols[1].isEmpty()) {
                out.add(new RawRow(c0, null, 0L));
            } else if (isPositiveLong(cols[1]) && (cols.length < 3 || cols[2].isEmpty())) {
                out.add(new RawRow(c0, null, parseLongSafe(cols[1])));
            } else {
                String norm = normalizePinyin(cols[1]);
                long freq = (cols.length >= 3 && isPositiveLong(cols[2])) ? parseLongSafe(cols[2]) : 0L;
                if (norm != null && !norm.isEmpty()) out.add(new RawRow(c0, norm, freq));
                else invalid[0]++;
            }
            return;
        }
        if (cols.length >= 2 && isValidWord(cols[1])) {
            String norm = normalizePinyin(c0);
            long freq = (cols.length >= 3 && isPositiveLong(cols[2])) ? parseLongSafe(cols[2]) : 0L;
            if (norm != null && !norm.isEmpty()) out.add(new RawRow(cols[1], norm, freq));
            else invalid[0]++;
            return;
        }
        invalid[0]++;
    }

    // --------------------------------------------------------- offline pinyin annotation

    private static void annotateMissingPinyin(List<RawRow> rows, Dict mainDict) {
        Set<String> needed = new HashSet<>();
        for (RawRow r : rows) {
            if (r.pinyin != null || !isValidWord(r.word)) continue;
            String w = r.word;
            int len = w.length();
            needed.add(w);
            // Collect 2..4 char subwords so multi-character compounds get accurate polyphone readings
            for (int i = 0; i < len; i++) {
                int maxL = Math.min(4, len - i);
                for (int l = 2; l <= maxL; l++) {
                    needed.add(w.substring(i, i + l));
                }
            }
        }
        Map<Integer, String> charReadings = new HashMap<>(16384);
        Map<String, String> wordReadings = new HashMap<>(Math.min(needed.size(), 65536));
        mainDict.buildReadingTables(needed, charReadings, wordReadings);

        for (RawRow r : rows) {
            if (r.pinyin != null || !isValidWord(r.word)) continue;
            r.pinyin = annotateWord(r.word, wordReadings, charReadings);
        }
    }

    private static String annotateWord(String word, Map<String, String> wordReadings,
                                       Map<Integer, String> charReadings) {
        String whole = wordReadings.get(word);
        if (whole != null) return whole;
        StringBuilder sb = new StringBuilder(word.length() * 4);
        int i = 0;
        int n = word.length();
        while (i < n) {
            String hit = null;
            int hitLen = 0;
            int maxL = Math.min(4, n - i);
            for (int l = maxL; l >= 2; l--) {
                String sub = word.substring(i, i + l);
                String py = wordReadings.get(sub);
                if (py != null) {
                    hit = py;
                    hitLen = l;
                    break;
                }
            }
            if (hit != null) {
                sb.append(hit);
                i += hitLen;
            } else {
                int cp = word.codePointAt(i);
                String cy = charReadings.get(cp);
                if (cy == null) return null;
                sb.append(cy);
                i += Character.charCount(cp);
            }
        }
        return sb.toString();
    }

    // --------------------------------------------------------- normalization & validation

    public static boolean isValidWord(String s) {
        if (s == null || s.isEmpty()) return false;
        int count = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (!isHan(cp)) return false;
            count++;
            if (count > MAX_WORD_LEN) return false;
            i += Character.charCount(cp);
        }
        return count >= MIN_WORD_LEN;
    }

    private static boolean isHan(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF);
    }

    public static String normalizePinyin(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= 'A' && c <= 'Z') c = (char) (c + ('a' - 'A'));
            if (c >= 'a' && c <= 'z') {
                sb.append(c);
                continue;
            }
            if (c == ' ' || c == '\'' || c == '’' || c == '-' || c == '_' || (c >= '1' && c <= '5')) {
                continue;
            }
            char mapped = stripTone(c);
            if (mapped != 0) {
                sb.append(mapped);
                continue;
            }
            return null;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static char stripTone(char c) {
        switch (c) {
            case 'ā': case 'á': case 'ǎ': case 'à': return 'a';
            case 'ē': case 'é': case 'ě': case 'è': return 'e';
            case 'ī': case 'í': case 'ǐ': case 'ì': return 'i';
            case 'ō': case 'ó': case 'ǒ': case 'ò': return 'o';
            case 'ū': case 'ú': case 'ǔ': case 'ù': return 'u';
            case 'ü': case 'ǖ': case 'ǘ': case 'ǚ': case 'ǜ': return 'v';
            case 'ń': case 'ň': case 'ǹ': return 'n';
            case 'ḿ': return 'm';
            default: return 0;
        }
    }

    private static boolean isValidPinyinForWord(String pinyin, int charCount) {
        if (pinyin == null || pinyin.length() < charCount || pinyin.length() > charCount * Syllables.MAX_LEN) {
            return false;
        }
        List<String> parts = Syllables.split(pinyin, charCount);
        if (parts.size() != charCount) return false;
        for (String p : parts) {
            if (!Syllables.isSyllable(p)) return false;
        }
        return true;
    }

    private static boolean isPositiveLong(String s) {
        if (s == null || s.isEmpty() || s.length() > 15) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static long parseLongSafe(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static String stripExtension(String name) {
        String base = name;
        int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
        if (slash >= 0) base = base.substring(slash + 1);
        String lower = base.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".dict.yaml")) base = base.substring(0, base.length() - 10);
        else if (lower.endsWith(".dict.yml")) base = base.substring(0, base.length() - 9);
        else {
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
        }
        base = base.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
        return base.isEmpty() ? "导入词包" : (base.length() > 40 ? base.substring(0, 40) : base);
    }
}
