package com.minime.ime;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Local-only persistent store for user-defined quick reply phrases.
 *
 * Stored in the app's private files directory as UTF-8 TSV (`quick_replies.tsv`)
 * using atomic temp-file write + replace so partial writes never corrupt user phrases.
 */
public final class QuickReplyStore {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String HEADER = "# MiniIME quick replies v1";
    private static final int MAX_ENTRIES = 100;
    private static final int MAX_LENGTH = 500;
    private static final String[] STARTER_PHRASES = {
        "好的，收到",
        "稍等一下，我马上处理",
        "现在不方便接电话，稍后回你"
    };

    public static final class Entry {
        public final String id;
        public final String text;
        public final boolean pinned;

        public Entry(String id, String text, boolean pinned) {
            this.id = id;
            this.text = text;
            this.pinned = pinned;
        }
    }

    private final File file;
    private final List<Entry> items = new ArrayList<Entry>();
    private long nextSeq = 1L;
    private boolean loaded;

    public QuickReplyStore(File dir) {
        this.file = new File(dir, AppStrings.QUICK_REPLY_FILE);
    }

    public synchronized void load() {
        items.clear();
        nextSeq = 1L;
        loaded = true;
        if (!file.exists()) {
            for (String starter : STARTER_PHRASES) {
                items.add(new Entry(nextId(), starter, false));
            }
            saveAtomic();
            return;
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), UTF8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\t", 3);
                if (parts.length < 3) continue;
                String id = parts[0].trim();
                boolean pinned = "1".equals(parts[1].trim());
                String text = unescape(parts[2]);
                if (id.isEmpty() || text.trim().isEmpty()) continue;
                if (text.length() > MAX_LENGTH) text = text.substring(0, MAX_LENGTH);
                items.add(new Entry(id, text, pinned));
                long num = parseSeq(id);
                if (num >= nextSeq) nextSeq = num + 1L;
                if (items.size() >= MAX_ENTRIES) break;
            }
        } catch (Exception ignored) {
        }
        sortPinnedFirst();
    }

    public synchronized List<Entry> entries() {
        if (!loaded) load();
        return Collections.unmodifiableList(new ArrayList<Entry>(items));
    }

    public synchronized Entry findById(String id) {
        if (!loaded) load();
        if (id == null) return null;
        for (Entry e : items) {
            if (id.equals(e.id)) return e;
        }
        return null;
    }

    public synchronized boolean containsText(String rawText) {
        if (!loaded) load();
        String text = sanitize(rawText);
        if (text == null) return false;
        for (Entry e : items) {
            if (e.text.equals(text)) return true;
        }
        return false;
    }

    /** Adds a new phrase (deduped by exact content). Returns the saved entry or null if invalid/duplicate. */
    public synchronized Entry add(String rawText) {
        if (!loaded) load();
        String text = sanitize(rawText);
        if (text == null) return null;
        for (Entry e : items) {
            if (e.text.equals(text)) return null;
        }
        Entry created = new Entry(nextId(), text, false);
        // Insert right after pinned entries so newly created phrases appear near the top.
        int insertAt = 0;
        while (insertAt < items.size() && items.get(insertAt).pinned) insertAt++;
        items.add(insertAt, created);
        while (items.size() > MAX_ENTRIES) items.remove(items.size() - 1);
        saveAtomic();
        return created;
    }

    /** Updates an existing phrase's text by id. Returns true if updated and persisted. */
    public synchronized boolean update(String id, String rawText) {
        if (!loaded) load();
        String text = sanitize(rawText);
        if (id == null || text == null) return false;
        int targetIdx = -1;
        for (int i = 0; i < items.size(); i++) {
            Entry e = items.get(i);
            if (id.equals(e.id)) targetIdx = i;
            else if (e.text.equals(text)) return false;
        }
        if (targetIdx < 0) return false;
        Entry old = items.get(targetIdx);
        items.set(targetIdx, new Entry(old.id, text, old.pinned));
        return saveAtomic();
    }

    public synchronized boolean remove(String id) {
        if (!loaded) load();
        if (id == null) return false;
        for (int i = 0; i < items.size(); i++) {
            if (id.equals(items.get(i).id)) {
                items.remove(i);
                return saveAtomic();
            }
        }
        return false;
    }

    public synchronized boolean togglePin(String id) {
        if (!loaded) load();
        if (id == null) return false;
        for (int i = 0; i < items.size(); i++) {
            Entry e = items.get(i);
            if (id.equals(e.id)) {
                items.set(i, new Entry(e.id, e.text, !e.pinned));
                sortPinnedFirst();
                return saveAtomic();
            }
        }
        return false;
    }

    private void sortPinnedFirst() {
        List<Entry> pinned = new ArrayList<Entry>();
        List<Entry> regular = new ArrayList<Entry>();
        for (Entry e : items) {
            if (e.pinned) pinned.add(e);
            else regular.add(e);
        }
        items.clear();
        items.addAll(pinned);
        items.addAll(regular);
    }

    private String nextId() {
        return "qr_" + (nextSeq++);
    }

    private static long parseSeq(String id) {
        if (id != null && id.startsWith("qr_")) {
            try {
                return Long.parseLong(id.substring(3));
            } catch (NumberFormatException ignored) {
            }
        }
        return 0L;
    }

    private static String sanitize(String raw) {
        if (raw == null) return null;
        String t = raw.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (t.isEmpty()) return null;
        if (t.length() > MAX_LENGTH) t = t.substring(0, MAX_LENGTH);
        return t;
    }

    private boolean saveAtomic() {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(tmp), UTF8)) {
                w.write(HEADER);
                w.write('\n');
                for (Entry e : items) {
                    w.write(e.id);
                    w.write('\t');
                    w.write(e.pinned ? '1' : '0');
                    w.write('\t');
                    w.write(escape(e.text));
                    w.write('\n');
                }
                w.flush();
            }
            if (tmp.renameTo(file)) return true;
            if (file.exists() && file.delete() && tmp.renameTo(file)) return true;
            tmp.delete();
            return false;
        } catch (Exception ignored) {
            tmp.delete();
            return false;
        }
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\t') sb.append("\\t");
            else sb.append(c);
        }
        return sb.toString();
    }

    static String unescape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char next = s.charAt(++i);
                if (next == 'n') sb.append('\n');
                else if (next == 't') sb.append('\t');
                else sb.append(next);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
