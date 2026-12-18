package com.minime.ime;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;

/**
 * Unified asset opening facade (MENC-Seal v2):
 *
 *   - Open-licensed assets (dict.bin, bigram.bgq, reranker-4m.safetensors, next_phrases.tsv,
 *     english.tsv, stocks.tsv): shipped in plain standard format with zero DRM/encryption to
 *     strictly honor CC BY-SA 4.0 / CC BY 4.0 / ODC-By / Apache-2.0 anti-TPM clauses.
 *   - Original proprietary assets (skins/*.jpg, mixed.tsv): encrypted at build time into
 *     {@code <name>.menc} using MENC-Seal v2 (3-factor native-only AES-256-GCM + HKDF-SHA256 +
 *     native JNI signing cert + 3-checkpoint high-confidence Frida probe + randomized MK shares).
 *     MK, KEK, and DEK never enter Java heap memory.
 */
public final class AssetCodec {

    private static final String TAG = "Menc";
    private static final String MENC_SUFFIX = ".menc";

    private AssetCodec() {}

    /**
     * Android runtime entry point: prefers {@code <assetName>.menc} when packaged as a
     * MENC-Seal v2 proprietary container, otherwise opens {@code <assetName>} directly in plaintext.
     */
    public static InputStream open(Context context, String assetName) throws IOException {
        AssetManager assets = context.getAssets();
        try {
            InputStream rawMenc = assets.open(assetName + MENC_SUFFIX);
            try {
                return ProtectedAssetStore.openNativeMencStream(context, rawMenc, assetName);
            } catch (IOException ex) {
                try { rawMenc.close(); } catch (IOException ignored) {}
                Log.w(TAG, "seal degrade for " + assetName);
                throw ex;
            }
        } catch (java.io.FileNotFoundException notMenc) {
            return assets.open(assetName);
        }
    }
}
