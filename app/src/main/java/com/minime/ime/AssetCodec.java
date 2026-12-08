package com.minime.ime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Transparent streaming reader for Tier-B protected APK assets.
 *
 * Envelope formats (written at APK build time by tools/lock_assets.py):
 *   - MNB1 + uint32 LE maskedLen + masked prefix bytes + raw remainder
 *     (used for binary files: full-file masking for already-compressed skin JPGs,
 *      64 KB header+index masking for dict.bin / bigram.bgq / reranker-4m.safetensors
 *      so ZIP deflate still compresses the remaining 99% with ~0 KB APK overhead).
 *   - MNB2 + uint32 LE rawLen + fully-masked zlib-compressed payload
 *     (used for text TSVs: english.tsv / next_phrases.tsv / mixed.tsv / stocks.tsv
 *      so 100% of text is unreadable on unzip while keeping ~0 KB APK overhead).
 *   - Any stream without MNB1/MNB2 magic passes through untouched (JVM tests & raw assets).
 */
public final class AssetCodec {
    private static final int HEADER_LEN = 8;

    private AssetCodec() {}

    /** FNV-1a 64-bit per-asset salt (matches tools/lock_assets.py bit-for-bit). */
    public static long saltFor(String assetPath) {
        long h = 0xCBF29CE484222325L;
        if (assetPath != null) {
            for (int i = 0; i < assetPath.length(); i++) {
                h ^= (assetPath.charAt(i) & 0xFFL);
                h *= 0x100000001B3L;
            }
        }
        return h;
    }

    public static InputStream open(InputStream raw, String assetPath) throws IOException {
        if (raw == null) return null;
        byte[] hdr = new byte[HEADER_LEN];
        int got = 0;
        while (got < HEADER_LEN) {
            int n = raw.read(hdr, got, HEADER_LEN - got);
            if (n < 0) break;
            got += n;
        }
        if (got < HEADER_LEN) {
            raw.close();
            return new ByteArrayInputStream(hdr, 0, got);
        }
        boolean isMnb1 = hdr[0] == 'M' && hdr[1] == 'N' && hdr[2] == 'B' && hdr[3] == '1';
        boolean isMnb2 = hdr[0] == 'M' && hdr[1] == 'N' && hdr[2] == 'B' && hdr[3] == '2';
        if (!isMnb1 && !isMnb2) {
            return new SequenceInputStream(new ByteArrayInputStream(hdr, 0, HEADER_LEN), raw);
        }
        long salt = saltFor(assetPath);
        if (isMnb1) {
            int maskedLen = (hdr[4] & 0xFF)
                    | ((hdr[5] & 0xFF) << 8)
                    | ((hdr[6] & 0xFF) << 16)
                    | ((hdr[7] & 0xFF) << 24);
            if (maskedLen <= 0 || maskedLen > 8 * 1024 * 1024) {
                raw.close();
                throw new IOException("corrupt MNB1 header");
            }
            byte[] prefix = new byte[maskedLen];
            readFully(raw, prefix, maskedLen);
            NeuralReranker.unmaskAsset(prefix, 0, maskedLen, salt);
            return new SequenceInputStream(new ByteArrayInputStream(prefix), raw);
        } else {
            byte[] payload = readAll(raw);
            raw.close();
            NeuralReranker.unmaskAsset(payload, 0, payload.length, salt);
            return new InflaterInputStream(new ByteArrayInputStream(payload));
        }
    }

    private static void readFully(InputStream in, byte[] dst, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(dst, off, len - off);
            if (n < 0) throw new EOFException("truncated MNB1 payload");
            off += n;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
