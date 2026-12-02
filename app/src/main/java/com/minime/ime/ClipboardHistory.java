package com.minime.ime;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;

/** Local text-only history. Never reads the editor or dereferences clipboard URIs. */
final class ClipboardHistory {
    static final int LIMIT = 20;
    static final int MAX_TEXT = 10000;
    private final SharedPreferences preferences;
    private final List<String> entries = new ArrayList<>();
    private String lastSeen;

    ClipboardHistory(SharedPreferences preferences) {
        this.preferences = preferences;
        lastSeen = preferences.getString("last_seen", "");
        try {
            JSONArray saved = new JSONArray(preferences.getString("entries", "[]"));
            for (int i = 0; i < saved.length() && entries.size() < LIMIT; i++) {
                Object item = saved.get(i);
                if (item instanceof String && valid((String)item) && !entries.contains(item))
                    entries.add((String)item);
            }
        } catch (org.json.JSONException ignored) { }
    }

    private static boolean valid(String text) {
        return text != null && !text.isEmpty() && text.length() <= MAX_TEXT;
    }

    private static String fingerprint(String text) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes("UTF-8"));
            StringBuilder value = new StringBuilder();
            for (byte b : digest) value.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return value.toString();
        } catch (java.security.NoSuchAlgorithmException | java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    /** newCopy distinguishes an actual clipboard event from reopening the panel. */
    void observe(String text, boolean newCopy, boolean retain) {
        if (text == null) return;
        String hash = fingerprint(text);
        if (!newCopy && hash.equals(lastSeen)) return;
        lastSeen = hash;
        if (retain && valid(text)) {
            entries.remove(text);
            entries.add(0, text);
            if (entries.size() > LIMIT) entries.remove(entries.size() - 1);
        }
        save();
    }

    List<String> entries() { return new ArrayList<>(entries); }

    void remove(String text) { entries.remove(text); save(); }

    void clear() {
        entries.clear();
        // Keep only a fingerprint so an unchanged primary clip isn't restored
        // immediately on reopening, including after the service restarts.
        save();
    }

    private void save() {
        JSONArray saved = new JSONArray();
        for (String entry : entries) saved.put(entry);
        preferences.edit().putString("entries", saved.toString()).putString("last_seen", lastSeen).apply();
    }
}
