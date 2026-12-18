package com.minime.ime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java hidden/premium skin redeem code registry & unlock-state codec.
 *
 * Registered easter-egg / hidden dynamic skins (matched via salted SHA-256, never plaintext):
 *   - ocean_ferris : 🎡 海面摩天轮
 *
 * Designed as an extensible offline foundation for future hidden / premium skins.
 */
public final class SkinRedeemStore {

    public static final String PREF_UNLOCKED_SKINS = "unlocked_hidden_skins";
    public static final String SKIN_OCEAN_FERRIS = "ocean_ferris";

    private static final String SALT_PREFIX = "miniime-skin-redeem-v1|";

    /** Maps salted SHA-256(code) -> hidden skin ID. */
    private static final Map<String, String> CODE_HASH_TO_SKIN;
    /** Ordered registry of hidden skin ID -> display label in Settings -> Background. */
    private static final Map<String, String> HIDDEN_SKIN_LABELS;

    static {
        Map<String, String> codes = new LinkedHashMap<String, String>();
        codes.put("b29a46187f0491b5961dbe5d24a700274a89ab39ba58240e0918b82546750f24", SKIN_OCEAN_FERRIS);
        CODE_HASH_TO_SKIN = Collections.unmodifiableMap(codes);

        Map<String, String> labels = new LinkedHashMap<String, String>();
        labels.put(SKIN_OCEAN_FERRIS, "🎡 海面摩天轮");
        HIDDEN_SKIN_LABELS = Collections.unmodifiableMap(labels);
    }

    private SkinRedeemStore() {}

    /** Normalizes user-entered redeem code (trim + lowercase ASCII). */
    public static String normalize(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    /** Resolves a redeem code to its hidden skin ID, or {@code null} if invalid. */
    public static String resolveSkinId(String rawCode) {
        String norm = normalize(rawCode);
        if (norm.isEmpty()) return null;
        return CODE_HASH_TO_SKIN.get(sha256Hex(SALT_PREFIX + norm));
    }

    public static boolean isHiddenSkin(String skinId) {
        return skinId != null && HIDDEN_SKIN_LABELS.containsKey(skinId);
    }

    public static boolean isScenicHiddenSkin(String skinId) {
        return SKIN_OCEAN_FERRIS.equals(skinId);
    }

    public static String labelFor(String skinId) {
        return skinId == null ? null : HIDDEN_SKIN_LABELS.get(skinId);
    }

    /** Ordered hidden skin IDs registered in the app. */
    public static String[] allHiddenSkinIds() {
        return HIDDEN_SKIN_LABELS.keySet().toArray(new String[0]);
    }

    /** Parses comma-separated unlocked hidden skin IDs from SharedPreferences. */
    public static Set<String> parseUnlocked(String savedCsv) {
        Set<String> out = new LinkedHashSet<String>();
        if (savedCsv == null || savedCsv.isEmpty()) return out;
        String[] parts = savedCsv.split(",");
        for (String p : parts) {
            String id = p.trim();
            if (HIDDEN_SKIN_LABELS.containsKey(id)) out.add(id);
        }
        return out;
    }

    /** Serializes unlocked hidden skin IDs back to a canonical comma-separated string. */
    public static String serializeUnlocked(Set<String> unlocked) {
        if (unlocked == null || unlocked.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String id : HIDDEN_SKIN_LABELS.keySet()) {
            if (unlocked.contains(id)) {
                if (sb.length() > 0) sb.append(',');
                sb.append(id);
            }
        }
        return sb.toString();
    }

    /** Adds {@code skinId} into {@code savedCsv} and returns the updated CSV string. */
    public static String unlockInCsv(String savedCsv, String skinId) {
        Set<String> set = parseUnlocked(savedCsv);
        if (isHiddenSkin(skinId)) set.add(skinId);
        return serializeUnlocked(set);
    }

    static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray();
            char[] out = new char[hash.length * 2];
            for (int i = 0; i < hash.length; i++) {
                int v = hash[i] & 0xFF;
                out[i * 2] = hex[v >>> 4];
                out[i * 2 + 1] = hex[v & 0x0F];
            }
            return new String(out);
        } catch (Exception e) {
            return "";
        }
    }
}
