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
        result.add(typed);
        if (limit == 1) return result;
        String lower = typed.toLowerCase(Locale.ROOT);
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
}
