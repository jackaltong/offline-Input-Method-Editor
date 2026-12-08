package com.minime.ime;

import java.io.*;
import java.util.*;

/** Small, immutable-after-load offline supplements, independent of Chinese learning. */
public final class CompletionLexicon {
    public static final class Entry {
        public final String word, key, digits;
        public final int weight;
        Entry(String word, String key, int weight) {
            this.word = word; this.key = key; this.weight = weight;
            this.digits = Dict.digitsOf(key);
        }
    }
    private static final class Index {
        final List<Entry> full, nine;
        Index(List<Entry> entries) {
            full = new ArrayList<>(entries);
            nine = new ArrayList<>(entries);
            Collections.sort(full, (a, b) -> a.key.compareTo(b.key));
            Collections.sort(nine, (a, b) -> a.digits.compareTo(b.digits));
        }
    }
    // Publish both sorted views together; loading never exposes a partial index.
    private volatile Index index = new Index(Collections.emptyList());

    public void load(InputStream source) throws IOException {
        List<Entry> next = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(source, "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] row = line.split("\t");
                if (row.length < 3 || row[0].isEmpty() || !row[1].matches("[a-z]{1,80}"))
                    throw new IOException("Invalid completion record");
                int weight;
                try { weight = Integer.parseInt(row[2]); }
                catch (NumberFormatException e) { throw new IOException("Invalid weight", e); }
                if (weight <= 0 || !seen.add(row[0] + "\t" + row[1]))
                    throw new IOException("Duplicate entry or invalid weight");
                next.add(new Entry(row[0], row[1], weight));
            }
        }
        index = new Index(next);
    }

    public int size() { return index.full.size(); }

    private List<Entry> range(String input, boolean nineKey, boolean exact) {
        List<Entry> sorted = nineKey ? index.nine : index.full;
        int lo = 0, hi = sorted.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            String key = nineKey ? sorted.get(mid).digits : sorted.get(mid).key;
            if (key.compareTo(input) < 0) lo = mid + 1; else hi = mid;
        }
        List<Entry> result = new ArrayList<>();
        for (int i = lo; i < sorted.size(); i++) {
            Entry e = sorted.get(i);
            String key = nineKey ? e.digits : e.key;
            if (exact ? !key.equals(input) : !key.startsWith(input)) break;
            result.add(e);
        }
        return result;
    }

    /** Complete equity codes only: never flood everyday short prefixes. */
    public List<Entry> exact(String input, boolean nineKey) {
        if (input.isEmpty()) return new ArrayList<>();
        return range(input, nineKey, true);
    }

    /** Exact matches first, then prefix completions by corpus weight and spelling. */
    public List<Entry> matches(String prefix, boolean nineKey, int limit) {
        if (prefix.isEmpty() || limit <= 0) return new ArrayList<>();
        List<Entry> result = range(prefix, nineKey, false);
        Collections.sort(result, (a, b) -> {
            String ak = nineKey ? a.digits : a.key, bk = nineKey ? b.digits : b.key;
            int c = Boolean.compare(bk.equals(prefix), ak.equals(prefix));
            if (c == 0) c = Integer.compare(b.weight, a.weight);
            if (c == 0) c = Integer.compare(ak.length(), bk.length());
            return c == 0 ? a.word.compareTo(b.word) : c;
        });
        if (result.size() > limit) return new ArrayList<>(result.subList(0, limit));
        return result;
    }

    /** Always offer the actual typed spelling; completion never silently replaces it. */
    public List<String> english(String typed, int limit) {
        List<String> result = new ArrayList<>();
        if (typed.isEmpty() || limit <= 0) return result;
        String lower = typed.toLowerCase(Locale.ROOT);
        // Standalone English pronoun "i" and contractions ("i'", "i'm", "i'll", "i've", "i'd"):
        // promote capitalized form to #1 while keeping the typed literal immediately selectable.
        String normLower = lower.replace('’', '\'');
        if (normLower.equals("i")) {
            result.add("I");
            if (result.size() < limit && !result.contains(typed)) result.add(typed);
        } else if (normLower.equals("i'")) {
            for (String c : new String[]{"I'm", "I'll", "I've", "I'd"}) {
                if (result.size() < limit) result.add(c);
            }
            if (result.size() < limit && !result.contains(typed)) result.add(typed);
            return result;
        } else if (normLower.equals("i'm")) {
            result.add("I'm");
            if (result.size() < limit && !result.contains(typed)) result.add(typed);
            return result;
        } else if (normLower.equals("i'll") || normLower.equals("i'l")) {
            result.add("I'll");
            if (result.size() < limit && !result.contains(typed)) result.add(typed);
            return result;
        } else if (normLower.equals("i've") || normLower.equals("i'v")) {
            result.add("I've");
            if (result.size() < limit && !result.contains(typed)) result.add(typed);
            return result;
        } else if (normLower.equals("i'd")) {
            result.add("I'd");
            if (result.size() < limit && !result.contains(typed)) result.add(typed);
            return result;
        } else {
            result.add(typed);
        }
        if (result.size() >= limit) return result;
        boolean caps = typed.length() > 1 && typed.equals(typed.toUpperCase(Locale.ROOT));
        boolean title = Character.isUpperCase(typed.charAt(0))
                && typed.substring(1).equals(typed.substring(1).toLowerCase(Locale.ROOT));
        for (Entry e : matches(lower, false, limit)) {
            String word = e.word;
            if (caps) word = word.toUpperCase(Locale.ROOT);
            else if (title) word = Character.toUpperCase(word.charAt(0)) + word.substring(1);
            else if (!typed.equals(lower)) word = typed + word.substring(typed.length());
            if (!result.contains(word)) result.add(word);
            if (result.size() == limit) break;
        }
        return result;
    }

    public static final class InlineEnglish {
        public final List<String> words;
        public final boolean promoteFirst;
        InlineEnglish(List<String> words, boolean promoteFirst) {
            this.words = words;
            this.promoteFirst = promoteFirst;
        }
    }

    private static final Map<String, String> TECH_TOKENS = new HashMap<>();
    static {
        String[][] pairs = {
                {"ok", "OK"}, {"wifi", "WiFi"}, {"ppt", "PPT"}, {"pdf", "PDF"},
                {"iphone", "iPhone"}, {"ipad", "iPad"}, {"ios", "iOS"}, {"macos", "macOS"},
                {"github", "GitHub"}, {"wechat", "WeChat"}, {"alipay", "Alipay"}, {"tiktok", "TikTok"},
                {"excel", "Excel"}, {"word", "Word"}, {"android", "Android"},
                {"java", "Java"}, {"python", "Python"}, {"api", "API"}, {"sdk", "SDK"},
                {"ui", "UI"}, {"ux", "UX"}, {"vip", "VIP"}, {"usb", "USB"}, {"gps", "GPS"},
                {"cpu", "CPU"}, {"gpu", "GPU"}, {"url", "URL"}, {"html", "HTML"},
                {"css", "CSS"}, {"sql", "SQL"}, {"json", "JSON"}, {"qq", "QQ"}, {"vs", "VS"}
        };
        for (String[] p : pairs) TECH_TOKENS.put(p[0], p[1]);
    }

    /**
     * Inline English candidates for 26-key Chinese mode so everyday words like ok, wifi,
     * app, excel, hello, pdf, ppt can be tapped directly without switching keyboards,
     * while never hijacking clean Chinese full-pinyin or single-word jianpin matches.
     */
    public InlineEnglish inlineEnglishForChinese(String raw, boolean cleanChineseMatch,
                                                 boolean topSingleChineseWord, boolean chineseEmpty) {
        if (raw == null || raw.length() < 2) {
            return new InlineEnglish(Collections.<String>emptyList(), false);
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c < 'a' || c > 'z') {
                return new InlineEnglish(Collections.<String>emptyList(), false);
            }
        }
        String tech = TECH_TOKENS.get(lower);
        List<Entry> exactEn = exact(lower, false);
        boolean isExact = tech != null || !exactEn.isEmpty();
        if (!isExact && cleanChineseMatch) {
            return new InlineEnglish(Collections.<String>emptyList(), false);
        }
        if (cleanChineseMatch && lower.length() < 3) {
            // Keep 2-letter valid pinyin syllables (me/he/ai/an/ni/wo) pure Chinese.
            return new InlineEnglish(Collections.<String>emptyList(), false);
        }
        List<String> out = new ArrayList<>();
        if (tech != null) {
            out.add(tech);
            if (!tech.equals(lower)) out.add(lower);
        } else if (!exactEn.isEmpty()) {
            out.add(exactEn.get(0).word);
        }
        if (!cleanChineseMatch && lower.length() >= 4) {
            for (Entry e : matches(lower, false, 3)) {
                if (!out.contains(e.word)) out.add(e.word);
                if (out.size() >= 3) break;
            }
        }
        if (out.isEmpty() && chineseEmpty) {
            out.add(lower);
        }
        boolean promoteFirst = !cleanChineseMatch && (tech != null || (isExact && (chineseEmpty || !topSingleChineseWord)));
        return new InlineEnglish(out, promoteFirst);
    }

    /**
     * Extracts the active English word prefix immediately before the cursor from
     * already-committed editor text, supporting contractions ("i'", "i'm", "i'll", "don't")
     * while returning empty for email/URL/domain/code identifier tokens
     * (e.g. "@qq", ".com", "https://api", "user_name", "a1b").
     */
    public static String extractEnglishPrefix(CharSequence textBeforeCursor) {
        if (textBeforeCursor == null || textBeforeCursor.length() == 0) return "";
        int end = textBeforeCursor.length();
        int start = end;
        boolean seenApostrophe = false;
        while (start > 0 && end - start < 40) {
            char c = textBeforeCursor.charAt(start - 1);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                start--;
            } else if ((c == '\'' || c == '’') && !seenApostrophe && start >= 2) {
                char beforeApos = textBeforeCursor.charAt(start - 2);
                if ((beforeApos >= 'a' && beforeApos <= 'z') || (beforeApos >= 'A' && beforeApos <= 'Z')) {
                    seenApostrophe = true;
                    start--;
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        if (start == end) return "";
        if (start > 0) {
            char prev = textBeforeCursor.charAt(start - 1);
            // Suppress English word completions inside emails, domains, URLs, paths,
            // snake_case/kebab-case identifiers, hashtags, and alphanumeric codes.
            if ((prev >= '0' && prev <= '9')
                    || prev == '@' || prev == '.' || prev == '/' || prev == '\\'
                    || prev == '_' || prev == '-' || prev == ':' || prev == '#'
                    || prev == '%' || prev == '=' || prev == '?' || prev == '&'
                    || prev == '+' || (prev >= 'a' && prev <= 'z') || (prev >= 'A' && prev <= 'Z')) {
                return "";
            }
        }
        return textBeforeCursor.subSequence(start, end).toString();
    }
}
