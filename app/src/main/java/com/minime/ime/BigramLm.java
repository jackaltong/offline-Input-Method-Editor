package com.minime.ime;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;

/**
 * Compact offline word-level 2-gram language model (BGQ1 CSR quantized format).
 *
 * Uses Pointwise Mutual Information (PMI = log(P(curr|prev) / P_cont(curr))) so
 * it combines cleanly with MiniIME's unigram word scores without double-counting
 * high-frequency function words.
 */
public final class BigramLm {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    static final double PMI_WEIGHT = 0.55;
    static final double MISS_PENALTY = 1.1;
    static final double CONTEXT_WEIGHT = 0.45;
    private static final double PMI_MIN = -2.0;
    private static final double PMI_MAX = 4.5;

    private int vocabSize;
    private int edgeCount;
    private Map<String, Integer> tokenIds = new HashMap<String, Integer>();
    private String[] idToToken = new String[0];
    private int[] rowOff = new int[0];
    private short[] nextIds = new short[0];
    private byte[] scores = new byte[0];
    private float[] lambdas = new float[0];
    private float[] unigram = new float[0];
    private double[] pow2 = new double[256];
    private volatile boolean loaded;

    public boolean isLoaded() {
        return loaded;
    }

    public int vocabSize() {
        return vocabSize;
    }

    public int edgeCount() {
        return edgeCount;
    }

    public void load(InputStream in) throws IOException {
        loaded = false;
        DataInputStream din = new DataInputStream(new BufferedInputStream(in, 1 << 16));
        byte[] hdr = new byte[24];
        din.readFully(hdr);
        if (hdr[0] != 'B' || hdr[1] != 'G' || hdr[2] != 'Q' || hdr[3] != '1') {
            throw new IOException("bad BGQ1 magic");
        }
        ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        int v = hb.getInt(4);
        int n = hb.getInt(8);
        int textLen = hb.getInt(12);
        int scale = hb.getInt(16);
        if (v <= 0 || v > 65535 || n < 0 || textLen < 0 || scale <= 0) {
            throw new IOException("bad BGQ1 header: V=" + v + " N=" + n + " scale=" + scale);
        }

        int[] vocabOff = readInts(din, v + 1);
        byte[] vocabBytes = new byte[textLen];
        din.readFully(vocabBytes);
        Map<String, Integer> ids = new HashMap<String, Integer>(v * 4 / 3 + 16);
        String[] reverse = new String[v];
        for (int i = 0; i < v; i++) {
            int start = vocabOff[i];
            int len = vocabOff[i + 1] - start;
            if (start < 0 || len < 0 || start + len > textLen) {
                throw new IOException("bad BGQ1 vocab offset at " + i);
            }
            String tok = new String(vocabBytes, start, len, UTF8);
            ids.put(tok, i);
            reverse[i] = tok;
        }

        int[] rOff = readInts(din, v + 1);
        short[] nIds = readShorts(din, n);
        byte[] sc = new byte[n];
        din.readFully(sc);
        float[] lam = readFloats(din, v);
        float[] uni = readFloats(din, v);
        din.close();

        double[] p2 = new double[256];
        for (int q = 0; q < 256; q++) {
            p2[q] = Math.pow(2.0, -q / (double) scale);
        }

        this.vocabSize = v;
        this.edgeCount = n;
        this.tokenIds = ids;
        this.idToToken = reverse;
        this.rowOff = rOff;
        this.nextIds = nIds;
        this.scores = sc;
        this.lambdas = lam;
        this.unigram = uni;
        this.pow2 = p2;
        this.loaded = true;
    }

    /** True if (prev, curr) is an explicit bigram edge in the static table. */
    public boolean hasExplicit(String prev, String curr) {
        if (!loaded || prev == null || curr == null) return false;
        Integer iObj = tokenIds.get(prev);
        Integer jObj = tokenIds.get(curr);
        if (iObj == null || jObj == null) return false;
        return findEdge(iObj, jObj) >= 0;
    }

    /**
     * Additive log-domain transition bonus for (prevWord -> currWord) inside a
     * multi-word sentence path. Explicit collocations receive a bounded PMI
     * bonus; unattested transitions receive a mild penalty to suppress nonsense
     * word concatenations (e.g. 高大+哦, 好+大额).
     */
    public double transitionBonus(String prev, String curr) {
        if (!loaded || prev == null || curr == null || prev.isEmpty() || curr.isEmpty()) {
            return 0.0;
        }
        Integer iObj = tokenIds.get(prev);
        Integer jObj = tokenIds.get(curr);
        if (iObj == null || jObj == null) {
            return -MISS_PENALTY;
        }
        int i = iObj;
        int j = jObj;
        float pu = unigram[j];
        if (pu <= 1e-12f) {
            return -MISS_PENALTY;
        }
        int edge = findEdge(i, j);
        if (edge < 0) {
            return -MISS_PENALTY;
        }
        double p = pow2[scores[edge] & 0xFF] + lambdas[i] * (double) pu;
        double pmi = Math.log(p / (double) pu);
        if (pmi < PMI_MIN) pmi = PMI_MIN;
        else if (pmi > PMI_MAX) pmi = PMI_MAX;
        return PMI_WEIGHT * pmi;
    }

    /**
     * Positive-only bonus for the first word conditioned on already-committed
     * preceding context text (never penalizes OOV or fresh topics).
     */
    public double contextBonus(String prevContext, String firstWord) {
        if (!loaded || prevContext == null || firstWord == null
                || prevContext.isEmpty() || firstWord.isEmpty()) {
            return 0.0;
        }
        Integer iObj = tokenIds.get(prevContext);
        Integer jObj = tokenIds.get(firstWord);
        if (iObj == null || jObj == null) return 0.0;
        int i = iObj;
        int j = jObj;
        float pu = unigram[j];
        if (pu <= 1e-12f) return 0.0;
        int edge = findEdge(i, j);
        if (edge < 0) return 0.0;
        double p = pow2[scores[edge] & 0xFF] + lambdas[i] * (double) pu;
        double pmi = Math.log(p / (double) pu);
        if (pmi <= 0.0) return 0.0;
        if (pmi > 4.0) pmi = 4.0;
        return CONTEXT_WEIGHT * pmi;
    }

    /**
     * Returns top outgoing next-word predictions for {@code prevWord} from the CSR
     * table in O(out-degree), balancing conditional probability and PMI with a mild
     * preference for multi-character content words.
     */
    public java.util.List<String> topSuccessors(String prevWord, int limit) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (!loaded || limit <= 0 || prevWord == null || prevWord.isEmpty()) return out;
        Integer iObj = tokenIds.get(prevWord);
        if (iObj == null) return out;
        int row = iObj;
        int lo = rowOff[row];
        int hi = rowOff[row + 1];
        if (lo >= hi) return out;
        int count = hi - lo;
        final String[] words = new String[count];
        final double[] vals = new double[count];
        int n = 0;
        double lam = lambdas[row];
        for (int e = lo; e < hi; e++) {
            int nextId = nextIds[e] & 0xFFFF;
            if (nextId >= idToToken.length) continue;
            String w = idToToken[nextId];
            if (w == null || w.isEmpty() || w.equals(prevWord) || !isHanWord(w)) continue;
            float pu = unigram[nextId];
            if (pu <= 1e-12f) continue;
            double p = pow2[scores[e] & 0xFF] + lam * (double) pu;
            double pmi = Math.log(p / (double) pu);
            if (pmi < -1.0) pmi = -1.0;
            else if (pmi > 3.5) pmi = 3.5;
            double lenBonus = w.length() >= 2 ? 0.35 : 0.0;
            words[n] = w;
            vals[n] = Math.log(Math.max(1e-12, p)) + 0.30 * pmi + lenBonus;
            n++;
        }
        int take = Math.min(limit, n);
        for (int k = 0; k < take; k++) {
            int best = k;
            for (int j = k + 1; j < n; j++) {
                if (vals[j] > vals[best]) best = j;
            }
            if (best != k) {
                double tv = vals[k]; vals[k] = vals[best]; vals[best] = tv;
                String tw = words[k]; words[k] = words[best]; words[best] = tw;
            }
            out.add(words[k]);
        }
        return out;
    }

    private static boolean isHanWord(String s) {
        if (s.length() > 8) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x4E00 || c > 0x9FFF) return false;
        }
        return true;
    }

    private int findEdge(int row, int target) {
        int lo = rowOff[row];
        int hi = rowOff[row + 1];
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            int k = nextIds[mid] & 0xFFFF;
            if (k < target) lo = mid + 1;
            else if (k > target) hi = mid;
            else return mid;
        }
        return -1;
    }

    private static int[] readInts(DataInputStream din, int count) throws IOException {
        byte[] buf = new byte[count * 4];
        din.readFully(buf);
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[count];
        for (int i = 0; i < count; i++) out[i] = bb.getInt();
        return out;
    }

    private static short[] readShorts(DataInputStream din, int count) throws IOException {
        byte[] buf = new byte[count * 2];
        din.readFully(buf);
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        short[] out = new short[count];
        for (int i = 0; i < count; i++) out[i] = bb.getShort();
        return out;
    }

    private static float[] readFloats(DataInputStream din, int count) throws IOException {
        byte[] buf = new byte[count * 4];
        din.readFully(buf);
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        float[] out = new float[count];
        for (int i = 0; i < count; i++) out[i] = bb.getFloat();
        return out;
    }
}
