package com.minime.ime;

import java.nio.charset.StandardCharsets;

/**
 * Salted compile-time obfuscated internal constants (Tier-B string protection).
 * Decoded once at class initialization (< 0.05 ms total) and cached as static final Strings;
 * zero per-keystroke decoding cost and zero plain-text keyword exposure in classes.dex.
 */
final class AppStrings {
    private AppStrings() {}

    private static String d(int seed, byte[] data) {
        byte[] out = new byte[data.length];
        int st = seed;
        for (int i = 0; i < data.length; i++) {
            st = st * 1664525 + 1013904223;
            int k = ((st >>> 16) ^ (i * 31 + 17)) & 0xFF;
            out[i] = (byte) ((data[i] & 0xFF) ^ k);
        }
        return new String(out, StandardCharsets.UTF_8);
    }

    static final String NATIVE_LIB = d(0x13579BDF, new byte[]{-65, -85, 89, -94, 87, -28, -112, -3, 50});
    static final String ASSET_DICT = d(0x37C048C0, new byte[]{-102, 60, 98, 93, 48, 32, 85, -26});
    static final String ASSET_BIGRAM = d(0x5C28F5A1, new byte[]{105, -127, 13, -11, -126, 113, 14, -62, 92, -45});
    static final String ASSET_CHAR_LM = d(0x7E4B16D0, new byte[]{-41, -52, -101, 122, -87, -56, -43, 95, 69, -39});
    static final String ASSET_POS_LM = d(0x5A3C9E21, new byte[]{-36, 63, -105, -107, 118, 112, -92, -47, -63});
    static final String ASSET_RERANKER = d(0x0091A282, new byte[]{38, 30, -58, -124, -86, -75, 112, -87, 4, -79, -34, 40, -2, 13, -31, 105, 59, -115, 19, 81, 1, 51, -28});
    static final String ASSET_NEXT_PHRASES = d(0x24FA4F63, new byte[]{14, -21, -27, 55, -9, -17, 113, -128, 102, -118, -106, -84, -40, 112, -91, -36});
    static final String ASSET_ENGLISH = d(0x4962FC44, new byte[]{-24, 111, -128, -51, -28, 42, 102, 59, -127, -81, 68});
    static final String ASSET_MIXED = d(0x6DCBA925, new byte[]{-76, -3, 73, 122, 50, 53, 6, 126, -107});
    static final String ASSET_STOCKS = d(0x12345606, new byte[]{-111, 83, 117, 30, 81, -89, 72, 80, -94, 101});
    static final String SKIN_GOLD = d(0x369D02E7, new byte[]{125, -47, 13, -75, 108, -71, 8, 55, -67, 30, -126, 12, -9, 58, -22, 19, -23, -88, 88, 58, -72, 24, -127, -59});
    static final String SKIN_CLASSIC = d(0x5B05AFC8, new byte[]{40, -90, 36, 87, -112, 127, 60, 31, -50, -61, 67, 106, 98, 18, -100, -70, 87, -95, -57, 55, 115, 75, -120, 83, 29, -80, 64});
    static final String SKIN_PINK = d(0x7F6E5CA9, new byte[]{23, 43, -2, -7, -73, 62, 47, 6, -40, -25, 3, -61, 29, 107, 77, -35, -86, -67, 121, 0, 92, 120, -99, 106});
    static final String KEYSTORE_PROVIDER = d(0x23D7098A, new byte[]{-15, -67, -123, -121, -58, -70, -44, -54, -3, -101, -20, 56, -118, 80, 104});
    static final String VAULT_KEY_ALIAS = d(0x483FB66B, new byte[]{-80, 15, -92, 58, -32, -120, -6, -50, 23, -80, -109, -111, 17, -111, 57, -102, 118, 86, 75});
    static final String CIPHER_AES_GCM = d(0x6CA8634C, new byte[]{-88, -68, 71, -98, 17, -19, -28, -1, 42, 86, 110, -38, -41, -10, -37, -31, -87});
    static final String VAULT_DATA_FILE = d(0x1111102D, new byte[]{68, 109, 8, -125, 79, 70, -5, -91, 49});
    static final String QUICK_REPLY_FILE = d(0x3579BD0E, new byte[]{47, -21, 46, 46, 116, 117, -16, -121, 48, 28, -44, -116, -6, 111, -92, -114, 107});
    static final String PREFS_NAME = d(0x59E269EF, new byte[]{6, 120, -1, -61, -115, -114});
}
