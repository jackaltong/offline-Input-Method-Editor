package com.minime.ime;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * MENC-Seal v2 container format & streaming decryption:
 *   - Header (big-endian):
 *       MENC(4) | ver=2(1) | flags(1) | chunkSize(i32) | totalLen(i64) |
 *       nameLen(u16) | name(utf8) | salt(16) | wrapNonce(12) |
 *       wrappedDEK(48 = 32B DEK + 16B GCM tag) | baseChunkNonce(12)
 *   - 3-Factor KDF:
 *       F_env = SHA-256("MENC-v2-ENV|" || report[8])  (clean baseline E0: report = 0x00*8)
 *       IKM   = F_mk(32) || [F_cert(32)] || F_env(32)
 *       KEK   = HKDF-SHA256(salt16, IKM, info="MENC-v2-SEAL|" || name_utf8)
 *   - Production Android path ({@link #openNativeMencStream}):
 *       All key assembly, signing certificate reading, 3-checkpoint Frida probe,
 *       HKDF-SHA256, DEK unwrap, and chunk AES-256-GCM decryption execute exclusively
 *       inside hidden-symbol native C ({@code libminime_lm.so}). MK, KEK, and DEK
 *       NEVER enter Java heap memory.
 *   - Pure-JDK {@link #encryptV2} is used at build time by {@code MencPacker} and
 *     in cross-verification unit tests.
 */
public final class ProtectedAssetStore {

    public static final byte[] MAGIC = {'M', 'E', 'N', 'C'};
    public static final byte VERSION_V2 = 2;
    public static final byte FLAG_CERT_BOUND = 0x01;
    public static final int DEFAULT_CHUNK_SIZE = 65536;
    public static final int KEY_LEN = 32;
    public static final int SALT_LEN = 16;
    public static final int NONCE_LEN = 12;
    public static final int GCM_TAG_LEN = 16;
    private static final int GCM_TAG_BITS = 128;
    private static final byte[] KEK_INFO_V2 = "MENC-v2-SEAL|".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ENV_INFO_V2 = "MENC-v2-ENV|".getBytes(StandardCharsets.UTF_8);

    private ProtectedAssetStore() {}

    /** Computes clean-device environment baseline E0 = SHA-256("MENC-v2-ENV|" || 0x00*8). */
    public static byte[] cleanEnvFactor() throws GeneralSecurityException {
        return envFactorFromReport(new byte[8]);
    }

    /** Computes F_env = SHA-256("MENC-v2-ENV|" || report8). */
    public static byte[] envFactorFromReport(byte[] report8) throws GeneralSecurityException {
        if (report8 == null || report8.length != 8) {
            throw new IllegalArgumentException("report must be 8 bytes");
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(ENV_INFO_V2);
        md.update(report8);
        return md.digest();
    }

    /** RFC 5869 HKDF-Extract using HMAC-SHA256. */
    public static byte[] hkdfExtract(byte[] salt, byte[] ikm) throws GeneralSecurityException {
        byte[] key = (salt == null || salt.length == 0) ? new byte[32] : salt;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(ikm);
    }

    /** RFC 5869 HKDF-Expand using HMAC-SHA256. */
    public static byte[] hkdfExpand(byte[] prk, byte[] info, int outLen) throws GeneralSecurityException {
        if (outLen <= 0 || outLen > 255 * 32) {
            throw new IllegalArgumentException("Invalid HKDF output length: " + outLen);
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        byte[] out = new byte[outLen];
        byte[] prev = new byte[0];
        int written = 0;
        int counter = 1;
        while (written < outLen) {
            mac.reset();
            mac.update(prev);
            if (info != null && info.length > 0) mac.update(info);
            mac.update((byte) counter);
            prev = mac.doFinal();
            int copy = Math.min(prev.length, outLen - written);
            System.arraycopy(prev, 0, out, written, copy);
            written += copy;
            counter++;
        }
        return out;
    }

    /** Derives MENC-Seal v2 32-byte KEK from MK, optional cert32, env32, salt16, and asset name. */
    public static byte[] deriveKekV2(byte[] mk32, byte[] certSha256, byte[] env32,
                                     byte[] salt16, byte[] assetNameUtf8)
            throws GeneralSecurityException {
        if (mk32 == null || mk32.length != KEY_LEN) {
            throw new IllegalArgumentException("MK must be 32 bytes");
        }
        if (certSha256 != null && certSha256.length != KEY_LEN) {
            throw new IllegalArgumentException("certSha256 must be 32 bytes when provided");
        }
        if (env32 == null || env32.length != KEY_LEN) {
            throw new IllegalArgumentException("env32 must be 32 bytes");
        }
        byte[] ikm = new byte[KEY_LEN + (certSha256 != null ? KEY_LEN : 0) + KEY_LEN];
        byte[] prk = null;
        try {
            int off = 0;
            System.arraycopy(mk32, 0, ikm, off, KEY_LEN); off += KEY_LEN;
            if (certSha256 != null) {
                System.arraycopy(certSha256, 0, ikm, off, KEY_LEN); off += KEY_LEN;
            }
            System.arraycopy(env32, 0, ikm, off, KEY_LEN);

            prk = hkdfExtract(salt16, ikm);
            byte[] info = new byte[KEK_INFO_V2.length + assetNameUtf8.length];
            System.arraycopy(KEK_INFO_V2, 0, info, 0, KEK_INFO_V2.length);
            System.arraycopy(assetNameUtf8, 0, info, KEK_INFO_V2.length, assetNameUtf8.length);
            return hkdfExpand(prk, info, KEY_LEN);
        } finally {
            Arrays.fill(ikm, (byte) 0);
            if (prk != null) Arrays.fill(prk, (byte) 0);
        }
    }

    /** Encrypts {@code plain} into a MENC-Seal v2 container written to {@code out} (build-time packer). */
    public static void encryptV2(byte[] plain, OutputStream out, String assetName,
                                 byte[] mk32, byte[] certSha256, byte[] env32,
                                 int chunkSize, SecureRandom rng) throws IOException {
        if (chunkSize <= 0 || chunkSize > 4 * 1024 * 1024) {
            throw new IllegalArgumentException("Invalid chunk size: " + chunkSize);
        }
        byte[] nameBytes = assetName.getBytes(StandardCharsets.UTF_8);
        if (nameBytes.length == 0 || nameBytes.length > 512) {
            throw new IllegalArgumentException("Invalid asset name length");
        }
        byte flags = (certSha256 != null) ? FLAG_CERT_BOUND : 0;
        byte[] salt = new byte[SALT_LEN];
        byte[] wrapNonce = new byte[NONCE_LEN];
        byte[] baseNonce = new byte[NONCE_LEN];
        byte[] dek = new byte[KEY_LEN];
        rng.nextBytes(salt);
        rng.nextBytes(wrapNonce);
        rng.nextBytes(baseNonce);
        rng.nextBytes(dek);

        byte[] kek = null;
        try {
            byte[] envFactor = (env32 != null) ? env32 : cleanEnvFactor();
            ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream(64 + nameBytes.length);
            DataOutputStream hdos = new DataOutputStream(hdrBuf);
            hdos.write(MAGIC);
            hdos.writeByte(VERSION_V2);
            hdos.writeByte(flags);
            hdos.writeInt(chunkSize);
            hdos.writeLong(plain.length);
            hdos.writeShort(nameBytes.length);
            hdos.write(nameBytes);
            hdos.write(salt);
            hdos.write(wrapNonce);
            hdos.flush();
            byte[] headerPrefix = hdrBuf.toByteArray();

            kek = deriveKekV2(mk32, certSha256, envFactor, salt, nameBytes);
            Cipher wrapCipher = Cipher.getInstance("AES/GCM/NoPadding");
            wrapCipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(kek, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, wrapNonce));
            wrapCipher.updateAAD(headerPrefix);
            byte[] wrappedDek = wrapCipher.doFinal(dek); // 32 + 16 = 48 bytes

            DataOutputStream dos = new DataOutputStream(out);
            dos.write(headerPrefix);
            dos.write(wrappedDek);
            dos.write(baseNonce);

            SecretKeySpec dekSpec = new SecretKeySpec(dek, "AES");
            Cipher chunkCipher = Cipher.getInstance("AES/GCM/NoPadding");
            int offset = 0;
            int chunkIndex = 0;
            do {
                int len = Math.min(chunkSize, plain.length - offset);
                boolean isFinal = (offset + len >= plain.length);
                byte[] nonce = deriveChunkNonce(baseNonce, chunkIndex);
                byte[] aad = buildChunkAad(VERSION_V2, flags, chunkIndex, len, isFinal);
                chunkCipher.init(Cipher.ENCRYPT_MODE, dekSpec, new GCMParameterSpec(GCM_TAG_BITS, nonce));
                chunkCipher.updateAAD(aad);
                byte[] ctWithTag = chunkCipher.doFinal(plain, offset, len);
                dos.writeInt(len);
                dos.write(ctWithTag);
                offset += len;
                chunkIndex++;
            } while (offset < plain.length);
            dos.flush();
        } catch (GeneralSecurityException ex) {
            throw new IOException("MENC v2 encrypt failed: " + ex.getMessage(), ex);
        } finally {
            Arrays.fill(dek, (byte) 0);
            if (kek != null) Arrays.fill(kek, (byte) 0);
        }
    }

    /**
     * Production Android & host-native entry point (Stage B — zero key material in Java):
     * Reads the MENC-Seal v2 header, opens an opaque native decrypt handle in {@code libminime_lm.so},
     * and returns a streaming {@link InputStream} whose chunks are authenticated and decrypted
     * exclusively inside native memory.
     */
    public static InputStream openNativeMencStream(Object context, InputStream raw, String expectedAssetName)
            throws IOException {
        DataInputStream dis = new DataInputStream(raw);
        byte[] fixed = new byte[20];
        dis.readFully(fixed);
        if (fixed[0] != MAGIC[0] || fixed[1] != MAGIC[1] || fixed[2] != MAGIC[2] || fixed[3] != MAGIC[3]) {
            throw new IOException("MENC: invalid magic");
        }
        if (fixed[4] != VERSION_V2) {
            throw new IOException("MENC: unsupported version " + (fixed[4] & 0xFF));
        }
        int chunkSize = ((fixed[6] & 0xFF) << 24) | ((fixed[7] & 0xFF) << 16)
                | ((fixed[8] & 0xFF) << 8) | (fixed[9] & 0xFF);
        long totalLen = 0;
        for (int i = 0; i < 8; i++) {
            totalLen = (totalLen << 8) | (fixed[10 + i] & 0xFFL);
        }
        int nameLen = ((fixed[18] & 0xFF) << 8) | (fixed[19] & 0xFF);
        if (chunkSize <= 0 || chunkSize > 4 * 1024 * 1024 || totalLen < 0 || nameLen <= 0 || nameLen > 512) {
            throw new IOException("MENC: invalid header bounds");
        }

        int restLen = nameLen + SALT_LEN + NONCE_LEN + (KEY_LEN + GCM_TAG_LEN) + NONCE_LEN;
        byte[] fullHeader = new byte[20 + restLen];
        System.arraycopy(fixed, 0, fullHeader, 0, 20);
        dis.readFully(fullHeader, 20, restLen);

        long handle = NeuralReranker.mencOpen(context, fullHeader, expectedAssetName);
        if (handle == 0L) {
            throw new IOException("MENC: native seal rejected for " + expectedAssetName);
        }
        return new NativeMencInputStream(dis, handle, chunkSize, totalLen);
    }

    /** Computes lowercase hex SHA-256 of all remaining bytes from {@code in}. */
    public static String sha256Hex(InputStream in) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) md.update(buf, 0, n);
            }
            return toHex(md.digest());
        } catch (GeneralSecurityException ex) {
            throw new IOException("SHA-256 unavailable", ex);
        }
    }

    public static String toHex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    public static byte[] fromHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) {
            throw new IllegalArgumentException("Invalid hex string");
        }
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("Non-hex char");
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static byte[] deriveChunkNonce(byte[] baseNonce, int chunkIndex) {
        byte[] nonce = Arrays.copyOf(baseNonce, NONCE_LEN);
        nonce[8] ^= (byte) (chunkIndex >>> 24);
        nonce[9] ^= (byte) (chunkIndex >>> 16);
        nonce[10] ^= (byte) (chunkIndex >>> 8);
        nonce[11] ^= (byte) chunkIndex;
        return nonce;
    }

    private static byte[] buildChunkAad(byte version, byte flags, int chunkIndex, int chunkLen, boolean isFinal) {
        byte[] aad = new byte[15];
        System.arraycopy(MAGIC, 0, aad, 0, 4);
        aad[4] = version;
        aad[5] = flags;
        aad[6] = (byte) (chunkIndex >>> 24);
        aad[7] = (byte) (chunkIndex >>> 16);
        aad[8] = (byte) (chunkIndex >>> 8);
        aad[9] = (byte) chunkIndex;
        aad[10] = (byte) (chunkLen >>> 24);
        aad[11] = (byte) (chunkLen >>> 16);
        aad[12] = (byte) (chunkLen >>> 8);
        aad[13] = (byte) chunkLen;
        aad[14] = (byte) (isFinal ? 1 : 0);
        return aad;
    }

    /**
     * Streaming InputStream backed by an opaque native C handle (DEK stays in native RAM).
     */
    private static final class NativeMencInputStream extends InputStream {
        private final DataInputStream dis;
        private long handle;
        private final int chunkSize;
        private final long totalLen;
        private byte[] ctBuf;
        private byte[] plainBuf;
        private int plainPos;
        private int plainLen;
        private long bytesRead;
        private int chunkIndex;
        private boolean eof;
        private boolean closed;

        NativeMencInputStream(DataInputStream dis, long handle, int chunkSize, long totalLen) {
            this.dis = dis;
            this.handle = handle;
            this.chunkSize = chunkSize;
            this.totalLen = totalLen;
            this.ctBuf = new byte[chunkSize + GCM_TAG_LEN];
            this.plainBuf = new byte[chunkSize];
        }

        private void releaseNative() {
            if (handle != 0L) {
                long h = handle;
                handle = 0L;
                NeuralReranker.mencClose(h);
            }
        }

        private boolean fillChunk() throws IOException {
            if (eof) return false;
            if (bytesRead > totalLen) {
                releaseNative();
                throw new IOException("MENC: length overflow");
            }
            if (bytesRead == totalLen && chunkIndex > 0) {
                if (dis.read() != -1) {
                    releaseNative();
                    throw new IOException("MENC: trailing bytes after final chunk");
                }
                eof = true;
                releaseNative();
                return false;
            }
            int expectedPlainLen;
            try {
                expectedPlainLen = dis.readInt();
            } catch (EOFException ex) {
                releaseNative();
                throw new IOException("MENC: unexpected EOF before chunk " + chunkIndex, ex);
            }
            if (expectedPlainLen < 0 || expectedPlainLen > chunkSize
                    || bytesRead + expectedPlainLen > totalLen) {
                releaseNative();
                throw new IOException("MENC: invalid chunk length " + expectedPlainLen);
            }
            boolean isFinal = (bytesRead + expectedPlainLen == totalLen);
            if (!isFinal && expectedPlainLen != chunkSize) {
                releaseNative();
                throw new IOException("MENC: short non-final chunk");
            }
            try {
                dis.readFully(ctBuf, 0, expectedPlainLen + GCM_TAG_LEN);
            } catch (EOFException ex) {
                releaseNative();
                throw new IOException("MENC: truncated chunk " + chunkIndex, ex);
            }
            int decLen = NeuralReranker.mencDecryptChunk(
                    handle, chunkIndex, ctBuf, expectedPlainLen, plainBuf, isFinal);
            if (decLen != expectedPlainLen) {
                releaseNative();
                throw new IOException("MENC: native chunk GCM authentication failed at chunk " + chunkIndex);
            }
            plainPos = 0;
            plainLen = decLen;
            bytesRead += decLen;
            chunkIndex++;
            if (isFinal) {
                if (dis.read() != -1) {
                    releaseNative();
                    throw new IOException("MENC: trailing garbage after final chunk");
                }
                eof = true;
                releaseNative();
            }
            return plainLen > 0;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return (n < 0) ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (closed) throw new IOException("Stream closed");
            if (len == 0) return 0;
            while (plainPos >= plainLen) {
                if (!fillChunk()) return -1;
            }
            int copy = Math.min(len, plainLen - plainPos);
            System.arraycopy(plainBuf, plainPos, b, off, copy);
            plainPos += copy;
            return copy;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            releaseNative();
            if (plainBuf != null) Arrays.fill(plainBuf, (byte) 0);
            if (ctBuf != null) Arrays.fill(ctBuf, (byte) 0);
            dis.close();
        }
    }
}
