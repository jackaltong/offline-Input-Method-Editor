package com.minime.ime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Offline character-level neural LM reranker for msime/pinyin-ime-reranker-4M
 * (chinese-ime-lm int8 safetensors format, 6x192, 4 heads, vocab=8192, ctx=64).
 *
 * Uses a ~30 KB native C/ARM-NEON JNI library (libminime_lm.so) for synchronous
 * single-frame execution (~3-8 ms on Android ARM64), with an automatic pure-Java
 * fallback when the native library is unavailable (e.g. JVM unit tests).
 */
public final class NeuralReranker {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int BOS_ID = 2;
    private static final int UNK_ID = 1;
    private static final float LN_EPS = 1e-5f;

    private static final boolean NATIVE_AVAILABLE;
    static {
        boolean ok = false;
        try {
            System.loadLibrary(AppStrings.NATIVE_LIB);
            ok = true;
        } catch (UnsatisfiedLinkError ignored) {
        }
        NATIVE_AVAILABLE = ok;
    }

    private static native long nativeCreate(
            byte[] data, int dataBase, int dataLen,
            int vocab, int nLayer, int nHead, int nEmbd, int maxCtx,
            int[] offsets);
    private static native void nativeDestroy(long handle);
    private static native boolean nativeHasNeon();
    private static native double[] nativeScoreBatch(
            long handle, int[] ctxTokens, int[] flatCandTokens, int[] candOffsets, long budgetMs);
    private static native boolean nativeVerifyApp(Object context);
    private static native long nativeMencOpen(Object context, byte[] headerBytes, String expectedName);
    private static native int nativeMencDecryptChunk(
            long handle, int chunkIndex, byte[] ctWithTag, int plainLen, byte[] plainOut, boolean isFinal);
    private static native void nativeMencClose(long handle);
    /* Host-only test hooks (registered ONLY when compiled with -DMINIIME_HOST_TEST). */
    private static native void nativeHostSetTestEnv(byte[] cert32, String mapsPath);
    private static native int nativeHostSelftestCrypto();

    /**
     * Verifies release APK signing certificate inside native code:
     *   - Release APK (BuildFlags.REQUIRE_NATIVE_INTEGRITY == true): fails closed if .so is missing
     *     or signing cert definitely mismatches; tolerates rare ROM PackageManager API exceptions.
     *   - Debug / Fork / JVM builds (REQUIRE_NATIVE_INTEGRITY == false): passes through cleanly.
     */
    static boolean verifyAppIntegrity(Object context) {
        if (!NATIVE_AVAILABLE) return !BuildFlags.REQUIRE_NATIVE_INTEGRITY;
        try {
            return nativeVerifyApp(context);
        } catch (Throwable t) {
            return !BuildFlags.REQUIRE_NATIVE_INTEGRITY;
        }
    }

    /** Opens a Stage-B native MENC-Seal v2 streaming decrypt handle (DEK never leaves C). */
    static long mencOpen(Object context, byte[] headerBytes, String expectedName) {
        if (!NATIVE_AVAILABLE) return 0L;
        try {
            return nativeMencOpen(context, headerBytes, expectedName);
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** Authenticates and decrypts one sequential MENC-Seal v2 chunk inside native C. */
    static int mencDecryptChunk(long handle, int chunkIndex, byte[] ctWithTag,
                                int plainLen, byte[] plainOut, boolean isFinal) {
        if (!NATIVE_AVAILABLE || handle == 0L) return -1;
        try {
            return nativeMencDecryptChunk(handle, chunkIndex, ctWithTag, plainLen, plainOut, isFinal);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Securely wipes native DEK state and frees handle. */
    static void mencClose(long handle) {
        if (!NATIVE_AVAILABLE || handle == 0L) return;
        try {
            nativeMencClose(handle);
        } catch (Throwable ignored) {}
    }

    /** Host-JVM test helper ONLY (stripped by R8 in release APK). */
    public static void hostSetMencTestEnv(byte[] cert32, String mapsPath) {
        if (NATIVE_AVAILABLE) nativeHostSetTestEnv(cert32, mapsPath);
    }

    /** Host-JVM test helper ONLY (stripped by R8 in release APK). */
    public static int hostSelftestCrypto() {
        return NATIVE_AVAILABLE ? nativeHostSelftestCrypto() : -99;
    }

    private int vocabSize, nLayer, nHead, nEmbd, headDim, maxCtx, ffnDim;
    private final Map<Character, Integer> charToId = new HashMap<Character, Integer>(16384);
    private long nativeHandle;
    private volatile boolean loaded;

    // Pure-Java fallback weights (allocated ONLY when nativeHandle == 0)
    private byte[] tokWeight;
    private float[] tokScale, posWeight, lnFW, lnFB;
    private Block[] blocks;
    private float[][][] kCache, vCache;
    private float[] xBuf, normBuf, qkvBuf, attnOutBuf, projOutBuf, ffnMidBuf, ffnOutBuf, logitsBuf;

    private static final class Block {
        float[] ln1W, ln1B, ln2W, ln2B;
        byte[] qkvW, projW, fcW, outW;
        float[] qkvS, qkvB, projS, projB, fcS, fcB, outS, outB;
    }

    public boolean isLoaded() {
        return loaded;
    }

    public boolean isNativeAccelerated() {
        return loaded && nativeHandle != 0;
    }

    public boolean hasNeon() {
        return isNativeAccelerated() && nativeHasNeon();
    }

    public int vocabSize() { return vocabSize; }
    public int maxContext() { return maxCtx; }
    public boolean isLargeModel() { return nLayer >= 8 || nEmbd >= 256; }
    public int getLayerCount() { return nLayer; }
    public int getEmbedDim() { return nEmbd; }

    /** Returns true when every BMP char in {@code s} is directly in the model vocabulary (no UNK). */
    public boolean hasAllChars(String s) {
        if (!loaded || s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!charToId.containsKey(s.charAt(i))) return false;
        }
        return true;
    }

    public synchronized void load(InputStream in) throws IOException {
        load(in, true);
    }

    /** Loads model weights; {@code allowNative=false} forces the pure-Java reference path (useful for parity tests). */
    public synchronized void load(InputStream in, boolean allowNative) throws IOException {
        close();
        byte[] all = readAllBytes(in);
        if (all.length < 16) throw new IOException("truncated safetensors");
        int hdrLen = (int) ByteBuffer.wrap(all, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        if (hdrLen <= 0 || 8 + hdrLen >= all.length) throw new IOException("bad safetensors header length");
        int dataBase = 8 + hdrLen;
        int dataLen = all.length - dataBase;

        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) JsonMini.parse(new String(all, 8, hdrLen, UTF8));
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) root.get("__metadata__");
        @SuppressWarnings("unchecked")
        Map<String, Object> cfg = (Map<String, Object>) JsonMini.parse((String) meta.get("config"));
        @SuppressWarnings("unchecked")
        List<Object> vocabList = (List<Object>) JsonMini.parse((String) meta.get("vocab"));

        this.vocabSize = ((Number) cfg.get("vocab")).intValue();
        this.nLayer = ((Number) cfg.get("n_layer")).intValue();
        this.nHead = ((Number) cfg.get("n_head")).intValue();
        this.nEmbd = ((Number) cfg.get("n_embd")).intValue();
        this.maxCtx = ((Number) cfg.get("context")).intValue();
        this.headDim = nEmbd / nHead;
        this.ffnDim = nEmbd * 4;

        charToId.clear();
        for (int i = 0; i < vocabList.size(); i++) {
            String tok = (String) vocabList.get(i);
            if (tok.length() == 1) charToId.put(tok.charAt(0), i);
        }

        int[] offs = new int[5 + nLayer * 16];
        offs[0] = offsetStart(root, "tok.weight", dataLen);
        offs[1] = offsetStart(root, "tok.weight.scale", dataLen);
        offs[2] = offsetStart(root, "pos.weight", dataLen);
        offs[3] = offsetStart(root, "ln_f.weight", dataLen);
        offs[4] = offsetStart(root, "ln_f.bias", dataLen);
        for (int l = 0; l < nLayer; l++) {
            String p = "blocks." + l + ".";
            int b = 5 + l * 16;
            offs[b + 0] = offsetStart(root, p + "ln1.weight", dataLen);
            offs[b + 1] = offsetStart(root, p + "ln1.bias", dataLen);
            offs[b + 2] = offsetStart(root, p + "ln2.weight", dataLen);
            offs[b + 3] = offsetStart(root, p + "ln2.bias", dataLen);
            offs[b + 4] = offsetStart(root, p + "qkv.weight", dataLen);
            offs[b + 5] = offsetStart(root, p + "qkv.weight.scale", dataLen);
            offs[b + 6] = offsetStart(root, p + "qkv.bias", dataLen);
            offs[b + 7] = offsetStart(root, p + "proj.weight", dataLen);
            offs[b + 8] = offsetStart(root, p + "proj.weight.scale", dataLen);
            offs[b + 9] = offsetStart(root, p + "proj.bias", dataLen);
            offs[b + 10] = offsetStart(root, p + "fc.weight", dataLen);
            offs[b + 11] = offsetStart(root, p + "fc.weight.scale", dataLen);
            offs[b + 12] = offsetStart(root, p + "fc.bias", dataLen);
            offs[b + 13] = offsetStart(root, p + "out.weight", dataLen);
            offs[b + 14] = offsetStart(root, p + "out.weight.scale", dataLen);
            offs[b + 15] = offsetStart(root, p + "out.bias", dataLen);
        }

        if (allowNative && NATIVE_AVAILABLE) {
            nativeHandle = nativeCreate(all, dataBase, dataLen, vocabSize, nLayer, nHead, nEmbd, maxCtx, offs);
        }
        if (nativeHandle == 0) {
            loadJavaFallback(all, dataBase, root);
        }
        loaded = true;
    }

    public synchronized void close() {
        loaded = false;
        if (nativeHandle != 0) {
            nativeDestroy(nativeHandle);
            nativeHandle = 0;
        }
        tokWeight = null; tokScale = null; posWeight = null; lnFW = null; lnFB = null;
        blocks = null; kCache = null; vCache = null;
    }

    private int tokenId(char c) {
        Integer id = charToId.get(c);
        return id == null ? UNK_ID : id;
    }

    /**
     * Batch-score candidate strings given preceding committed context text.
     * Returns null if budgetMs is exceeded before completion (graceful fallback).
     */
    public synchronized double[] scoreBatch(String context, List<String> candidates, long budgetMs) {
        if (!loaded || candidates == null || candidates.isEmpty()) return null;
        int maxCandLen = 0;
        int totalCandChars = 0;
        for (String c : candidates) {
            if (c.length() > maxCandLen) maxCandLen = c.length();
            totalCandChars += c.length();
        }
        int maxPrefix = Math.max(0, maxCtx - 1 - Math.min(maxCandLen, maxCtx - 2));
        String ctx = context == null ? "" : context;
        if (ctx.length() > maxPrefix) ctx = ctx.substring(ctx.length() - maxPrefix);

        if (nativeHandle != 0) {
            int[] ctxToks = new int[ctx.length()];
            for (int i = 0; i < ctx.length(); i++) ctxToks[i] = tokenId(ctx.charAt(i));
            int[] flat = new int[totalCandChars];
            int[] coffs = new int[candidates.size() + 1];
            int p = 0;
            for (int i = 0; i < candidates.size(); i++) {
                coffs[i] = p;
                String s = candidates.get(i);
                for (int j = 0; j < s.length(); j++) flat[p++] = tokenId(s.charAt(j));
            }
            coffs[candidates.size()] = p;
            return nativeScoreBatch(nativeHandle, ctxToks, flat, coffs, budgetMs);
        }
        long deadlineNs = budgetMs > 0 ? (System.nanoTime() + budgetMs * 1_000_000L) : Long.MAX_VALUE;
        return scoreBatchJava(ctx, candidates, deadlineNs);
    }

    // ------------------------------------------------------ pure-Java fallback

    private void loadJavaFallback(byte[] all, int dataBase, Map<String, Object> root) throws IOException {
        tokWeight = readI8(all, dataBase, root, "tok.weight");
        tokScale = readF32(all, dataBase, root, "tok.weight.scale");
        posWeight = readF32(all, dataBase, root, "pos.weight");
        lnFW = readF32(all, dataBase, root, "ln_f.weight");
        lnFB = readF32(all, dataBase, root, "ln_f.bias");
        blocks = new Block[nLayer];
        for (int l = 0; l < nLayer; l++) {
            String p = "blocks." + l + ".";
            Block b = new Block();
            b.ln1W = readF32(all, dataBase, root, p + "ln1.weight");
            b.ln1B = readF32(all, dataBase, root, p + "ln1.bias");
            b.ln2W = readF32(all, dataBase, root, p + "ln2.weight");
            b.ln2B = readF32(all, dataBase, root, p + "ln2.bias");
            b.qkvW = readI8(all, dataBase, root, p + "qkv.weight");
            b.qkvS = readF32(all, dataBase, root, p + "qkv.weight.scale");
            b.qkvB = readF32(all, dataBase, root, p + "qkv.bias");
            b.projW = readI8(all, dataBase, root, p + "proj.weight");
            b.projS = readF32(all, dataBase, root, p + "proj.weight.scale");
            b.projB = readF32(all, dataBase, root, p + "proj.bias");
            b.fcW = readI8(all, dataBase, root, p + "fc.weight");
            b.fcS = readF32(all, dataBase, root, p + "fc.weight.scale");
            b.fcB = readF32(all, dataBase, root, p + "fc.bias");
            b.outW = readI8(all, dataBase, root, p + "out.weight");
            b.outS = readF32(all, dataBase, root, p + "out.weight.scale");
            b.outB = readF32(all, dataBase, root, p + "out.bias");
            blocks[l] = b;
        }
        kCache = new float[nLayer][maxCtx][nEmbd];
        vCache = new float[nLayer][maxCtx][nEmbd];
        xBuf = new float[nEmbd];
        normBuf = new float[nEmbd];
        qkvBuf = new float[nEmbd * 3];
        attnOutBuf = new float[nEmbd];
        projOutBuf = new float[nEmbd];
        ffnMidBuf = new float[ffnDim];
        ffnOutBuf = new float[nEmbd];
        logitsBuf = new float[vocabSize];
    }

    private static final class TrieNode {
        int[] childToks = new int[4];
        TrieNode[] children = new TrieNode[4];
        int childCount;
        int[] candIndices;

        TrieNode getOrAdd(int tokId) {
            for (int i = 0; i < childCount; i++) if (childToks[i] == tokId) return children[i];
            if (childCount == childToks.length) {
                childToks = Arrays.copyOf(childToks, childCount * 2);
                children = Arrays.copyOf(children, childCount * 2);
            }
            TrieNode n = new TrieNode();
            childToks[childCount] = tokId;
            children[childCount] = n;
            childCount++;
            return n;
        }

        void addCand(int idx) {
            if (candIndices == null) candIndices = new int[]{idx};
            else {
                candIndices = Arrays.copyOf(candIndices, candIndices.length + 1);
                candIndices[candIndices.length - 1] = idx;
            }
        }
    }

    private double[] scoreBatchJava(String ctx, List<String> candidates, long deadlineNs) {
        int pos = 0;
        if (!stepHiddenJava(BOS_ID, pos++, deadlineNs)) return null;
        for (int i = 0; i < ctx.length(); i++) {
            if (!stepHiddenJava(tokenId(ctx.charAt(i)), pos++, deadlineNs)) return null;
        }
        TrieNode root = new TrieNode();
        int maxAllowed = maxCtx - pos;
        for (int idx = 0; idx < candidates.size(); idx++) {
            String cand = candidates.get(idx);
            TrieNode cur = root;
            int lim = Math.min(cand.length(), maxAllowed);
            for (int i = 0; i < lim; i++) cur = cur.getOrAdd(tokenId(cand.charAt(i)));
            cur.addCand(idx);
        }
        double[] scores = new double[candidates.size()];
        Arrays.fill(scores, Double.NaN);
        return dfsJava(root, pos, 0.0, scores, deadlineNs) ? scores : null;
    }

    private boolean dfsJava(TrieNode node, int pos, double acc, double[] scores, long deadlineNs) {
        if (node.candIndices != null) {
            for (int idx : node.candIndices) scores[idx] = acc;
        }
        if (node.childCount == 0 || pos >= maxCtx) return System.nanoTime() <= deadlineNs;
        if (System.nanoTime() > deadlineNs) return false;
        float[] lps = new float[node.childCount];
        if (!computeLogProbsJava(node.childToks, node.childCount, lps, deadlineNs)) return false;
        for (int i = 0; i < node.childCount; i++) {
            TrieNode ch = node.children[i];
            double nextAcc = acc + lps[i];
            if (ch.childCount == 0) {
                if (ch.candIndices != null) for (int idx : ch.candIndices) scores[idx] = nextAcc;
            } else {
                if (!stepHiddenJava(node.childToks[i], pos, deadlineNs)) return false;
                if (!dfsJava(ch, pos + 1, nextAcc, scores, deadlineNs)) return false;
            }
        }
        return System.nanoTime() <= deadlineNs;
    }

    private boolean stepHiddenJava(int tokenId, int pos, long deadlineNs) {
        final int D = nEmbd;
        int tokOff = tokenId * D, posOff = pos * D;
        float tScale = tokScale[tokenId];
        for (int i = 0; i < D; i++) xBuf[i] = tokWeight[tokOff + i] * tScale + posWeight[posOff + i];
        final float invSqrtHd = (float) (1.0 / Math.sqrt(headDim));
        float[] scores = new float[pos + 1];
        for (int l = 0; l < nLayer; l++) {
            if (System.nanoTime() > deadlineNs) return false;
            Block b = blocks[l];
            layerNorm(xBuf, b.ln1W, b.ln1B, normBuf, D);
            matVecI8(b.qkvW, b.qkvS, b.qkvB, normBuf, qkvBuf, D * 3, D);
            System.arraycopy(qkvBuf, D, kCache[l][pos], 0, D);
            System.arraycopy(qkvBuf, D * 2, vCache[l][pos], 0, D);
            Arrays.fill(attnOutBuf, 0f);
            for (int h = 0; h < nHead; h++) {
                int hOff = h * headDim;
                float maxS = Float.NEGATIVE_INFINITY;
                for (int t = 0; t <= pos; t++) {
                    float[] kt = kCache[l][t];
                    float dot = 0f;
                    for (int d = 0; d < headDim; d++) dot += qkvBuf[hOff + d] * kt[hOff + d];
                    float s = dot * invSqrtHd;
                    scores[t] = s;
                    if (s > maxS) maxS = s;
                }
                float sumExp = 0f;
                for (int t = 0; t <= pos; t++) {
                    float e = (float) Math.exp(scores[t] - maxS);
                    scores[t] = e;
                    sumExp += e;
                }
                float invSum = 1f / sumExp;
                for (int t = 0; t <= pos; t++) {
                    float w = scores[t] * invSum;
                    float[] vt = vCache[l][t];
                    for (int d = 0; d < headDim; d++) attnOutBuf[hOff + d] += w * vt[hOff + d];
                }
            }
            matVecI8(b.projW, b.projS, b.projB, attnOutBuf, projOutBuf, D, D);
            for (int i = 0; i < D; i++) xBuf[i] += projOutBuf[i];
            layerNorm(xBuf, b.ln2W, b.ln2B, normBuf, D);
            matVecI8(b.fcW, b.fcS, b.fcB, normBuf, ffnMidBuf, ffnDim, D);
            for (int i = 0; i < ffnDim; i++) {
                float v = ffnMidBuf[i];
                float c = 0.7978845608f * (v + 0.044715f * v * v * v);
                ffnMidBuf[i] = 0.5f * v * (1f + (float) Math.tanh(c));
            }
            matVecI8(b.outW, b.outS, b.outB, ffnMidBuf, ffnOutBuf, D, ffnDim);
            for (int i = 0; i < D; i++) xBuf[i] += ffnOutBuf[i];
        }
        layerNorm(xBuf, lnFW, lnFB, normBuf, D);
        return true;
    }

    private boolean computeLogProbsJava(int[] queryIds, int count, float[] out, long deadlineNs) {
        final int D = nEmbd;
        float maxL = Float.NEGATIVE_INFINITY;
        for (int v = 0; v < vocabSize; v++) {
            if ((v & 1023) == 0 && System.nanoTime() > deadlineNs) return false;
            int off = v * D;
            float s0 = 0f, s1 = 0f, s2 = 0f, s3 = 0f;
            for (int i = 0; i < D; i += 4) {
                s0 += tokWeight[off + i] * normBuf[i];
                s1 += tokWeight[off + i + 1] * normBuf[i + 1];
                s2 += tokWeight[off + i + 2] * normBuf[i + 2];
                s3 += tokWeight[off + i + 3] * normBuf[i + 3];
            }
            float val = (s0 + s1 + s2 + s3) * tokScale[v];
            logitsBuf[v] = val;
            if (val > maxL) maxL = val;
        }
        if (System.nanoTime() > deadlineNs) return false;
        double sumExp = 0.0;
        for (int v = 0; v < vocabSize; v++) sumExp += Math.exp(logitsBuf[v] - maxL);
        float lse = maxL + (float) Math.log(sumExp);
        for (int i = 0; i < count; i++) out[i] = logitsBuf[queryIds[i]] - lse;
        return System.nanoTime() <= deadlineNs;
    }

    private static void layerNorm(float[] x, float[] w, float[] b, float[] out, int n) {
        float sum = 0f;
        for (int i = 0; i < n; i++) sum += x[i];
        float mean = sum / n, var = 0f;
        for (int i = 0; i < n; i++) { float d = x[i] - mean; var += d * d; }
        float invStd = (float) (1.0 / Math.sqrt(var / n + LN_EPS));
        for (int i = 0; i < n; i++) out[i] = (x[i] - mean) * invStd * w[i] + b[i];
    }

    private static void matVecI8(byte[] w, float[] scale, float[] bias, float[] x, float[] out, int rows, int cols) {
        for (int r = 0; r < rows; r++) {
            int off = r * cols;
            float s0 = 0f, s1 = 0f, s2 = 0f, s3 = 0f;
            for (int c = 0; c < cols; c += 4) {
                s0 += w[off + c] * x[c];
                s1 += w[off + c + 1] * x[c + 1];
                s2 += w[off + c + 2] * x[c + 2];
                s3 += w[off + c + 3] * x[c + 3];
            }
            out[r] = (s0 + s1 + s2 + s3) * scale[r] + bias[r];
        }
    }

    // -------------------------------------------------------- safetensors IO

    private static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 20);
        byte[] buf = new byte[1 << 16];
        int r;
        while ((r = in.read(buf)) >= 0) bos.write(buf, 0, r);
        return bos.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static int[] offsets(Map<String, Object> root, String name) throws IOException {
        Map<String, Object> t = (Map<String, Object>) root.get(name);
        if (t == null) throw new IOException("missing tensor: " + name);
        List<Object> offs = (List<Object>) t.get("data_offsets");
        return new int[]{((Number) offs.get(0)).intValue(), ((Number) offs.get(1)).intValue()};
    }

    private static int offsetStart(Map<String, Object> root, String name, int dataLen) throws IOException {
        int[] o = offsets(root, name);
        if (o[0] < 0 || o[1] > dataLen || o[0] > o[1]) throw new IOException("bad offset for " + name);
        return o[0];
    }

    private static byte[] readI8(byte[] all, int base, Map<String, Object> root, String name) throws IOException {
        int[] o = offsets(root, name);
        return Arrays.copyOfRange(all, base + o[0], base + o[1]);
    }

    private static float[] readF32(byte[] all, int base, Map<String, Object> root, String name) throws IOException {
        int[] o = offsets(root, name);
        int count = (o[1] - o[0]) / 4;
        ByteBuffer bb = ByteBuffer.wrap(all, base + o[0], o[1] - o[0]).order(ByteOrder.LITTLE_ENDIAN);
        float[] out = new float[count];
        for (int i = 0; i < count; i++) out[i] = bb.getFloat();
        return out;
    }

    private static final class JsonMini {
        private final String s;
        private int p;
        private JsonMini(String s) { this.s = s; }
        static Object parse(String s) { return new JsonMini(s).value(); }
        private void ws() { while (p < s.length() && s.charAt(p) <= ' ') p++; }
        private Object value() {
            ws();
            char c = s.charAt(p);
            if (c == '{') return obj();
            if (c == '[') return arr();
            if (c == '"') return str();
            if (c == 't') { p += 4; return Boolean.TRUE; }
            if (c == 'f') { p += 5; return Boolean.FALSE; }
            if (c == 'n') { p += 4; return null; }
            int start = p;
            while (p < s.length() && "0123456789+-eE.".indexOf(s.charAt(p)) >= 0) p++;
            String num = s.substring(start, p);
            return (num.indexOf('.') >= 0 || num.indexOf('e') >= 0 || num.indexOf('E') >= 0)
                    ? (Object) Double.parseDouble(num) : (Object) Long.parseLong(num);
        }
        private Map<String, Object> obj() {
            p++;
            Map<String, Object> m = new HashMap<String, Object>();
            ws();
            if (s.charAt(p) == '}') { p++; return m; }
            while (true) {
                ws(); String k = str(); ws(); p++;
                m.put(k, value());
                ws();
                if (s.charAt(p++) == '}') return m;
            }
        }
        private List<Object> arr() {
            p++;
            List<Object> l = new ArrayList<Object>();
            ws();
            if (s.charAt(p) == ']') { p++; return l; }
            while (true) {
                l.add(value());
                ws();
                if (s.charAt(p++) == ']') return l;
            }
        }
        private String str() {
            p++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = s.charAt(p++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    char e = s.charAt(p++);
                    if (e == '"' || e == '\\' || e == '/') sb.append(e);
                    else if (e == 'n') sb.append('\n');
                    else if (e == 'r') sb.append('\r');
                    else if (e == 't') sb.append('\t');
                    else if (e == 'b') sb.append('\b');
                    else if (e == 'f') sb.append('\f');
                    else if (e == 'u') { sb.append((char) Integer.parseInt(s.substring(p, p + 4), 16)); p += 4; }
                } else sb.append(c);
            }
        }
    }
}
