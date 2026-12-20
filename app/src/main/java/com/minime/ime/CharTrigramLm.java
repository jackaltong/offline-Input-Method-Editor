package com.minime.ime;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Ultra-compact offline Chinese character trigram language model (CTL2 format).
 *
 * Uses sorted primitive CSR arrays + 1-byte quantized Stupid-Backoff log-probabilities
 * and a flat {@code short[65536]} BMP char-to-ID table:
 *   - ~0.5–0.7 MB compressed inside APK
 *   - ~1.7–2.2 MB resident Java heap (zero boxed objects)
 *   - ~15–25 ms cold load time via bulk buffered reads
 *   - Zero allocations per candidate score call
 *
 * Trained exclusively on clean, zero-ShareAlike modern Simplified Chinese corpora
 * (OPUS-OpenSubtitles CC BY 4.0 + FineWeb-2 cmn_Hani ODC-By 1.0).
 */
public final class CharTrigramLm {

    public static final int BOS = 0;
    public static final int EOS = 1;
    public static final int UNK = 2;

    private int vocabSize;
    private int biCount;
    private int ctxCount;
    private int triCount;
    private float invScale;
    private short[] charToId = new short[0];
    private char[] idToChar = new char[0];
    private float[] uniLogP = new float[0];
    private int[] biRowOff = new int[0];
    private short[] biNext = new short[0];
    private byte[] biQuant = new byte[0];
    private int[] triCtxKeys = new int[0];
    private int[] triRowOff = new int[0];
    private short[] triNext = new short[0];
    private byte[] triQuant = new byte[0];
    private volatile boolean loaded;

    public boolean isLoaded() {
        return loaded;
    }

    public int vocabSize() {
        return vocabSize;
    }

    public int bigramCount() {
        return biCount;
    }

    public int trigramCount() {
        return triCount;
    }

    public void load(InputStream in) throws IOException {
        loaded = false;
        DataInputStream din = new DataInputStream(new BufferedInputStream(in, 1 << 16));
        byte[] hdr = new byte[28];
        din.readFully(hdr);
        if (hdr[0] != 'C' || hdr[1] != 'T' || hdr[2] != 'L' || hdr[3] != '2') {
            throw new IOException("bad CTL2 magic");
        }
        ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        int version = hb.getInt(4);
        int v = hb.getInt(8);
        int nBi = hb.getInt(12);
        int nCtx = hb.getInt(16);
        int nTri = hb.getInt(20);
        int scale = hb.getInt(24);
        if (version != 2 || v <= 3 || v > 4096 || nBi < 0 || nCtx < 0 || nTri < 0 || scale <= 0) {
            throw new IOException("bad CTL2 header: ver=" + version + " V=" + v);
        }

        short[] vocabU16 = readShorts(din, v);
        float[] uLogP = readFloats(din, v);
        int[] bRow = readInts(din, v + 1);
        short[] bNext = readShorts(din, nBi);
        byte[] bQuant = new byte[nBi];
        din.readFully(bQuant);
        int[] tCtx = readInts(din, nCtx);
        int[] tRow = readInts(din, nCtx + 1);
        short[] tNext = readShorts(din, nTri);
        byte[] tQuant = new byte[nTri];
        din.readFully(tQuant);
        din.close();

        short[] c2id = new short[65536];
        char[] id2c = new char[v];
        Arrays.fill(c2id, (short) UNK);
        for (int i = 3; i < v; i++) {
            int code = vocabU16[i] & 0xFFFF;
            c2id[code] = (short) i;
            id2c[i] = (char) code;
        }

        this.vocabSize = v;
        this.biCount = nBi;
        this.ctxCount = nCtx;
        this.triCount = nTri;
        this.invScale = -1.0f / scale;
        this.charToId = c2id;
        this.idToChar = id2c;
        this.uniLogP = uLogP;
        this.biRowOff = bRow;
        this.biNext = bNext;
        this.biQuant = bQuant;
        this.triCtxKeys = tCtx;
        this.triRowOff = tRow;
        this.triNext = tNext;
        this.triQuant = tQuant;
        this.loaded = true;
    }

    /**
     * Mean per-character Stupid-Backoff log-probability of {@code text} from
     * sentence start {@code (BOS, BOS)} through {@code EOS}, with zero heap allocations.
     */
    public double scorePerChar(String text) {
        if (!loaded || text == null || text.isEmpty()) return 0.0;
        int len = text.length();
        return scoreTotal(text, true) / (len + 1.0);
    }

    /**
     * Total Stupid-Backoff log-probability of {@code text}, optionally including
     * the trailing {@code EOS} transition.
     */
    public double scoreTotal(String text, boolean includeEos) {
        if (!loaded || text == null || text.isEmpty()) return 0.0;
        int a = BOS;
        int b = BOS;
        double sum = 0.0;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            int c = charToId[text.charAt(i)] & 0xFFFF;
            sum += stepLogP(a, b, c);
            a = b;
            b = c;
        }
        if (includeEos) {
            sum += stepLogP(a, b, EOS);
        }
        return sum;
    }

    /**
     * Pointwise Mutual Information at internal word-stitch boundary {@code boundary}
     * ({@code 1 <= boundary < text.length()}):
     * {@code log P(c_k | c_{k-2}, c_{k-1}) - log P(c_k)}.
     *
     * Eliminates high-frequency unigram hijacking (e.g. 您|不, 问|那, 怎么|起, 吃饭了|马):
     * genuine collocations yield strongly positive PMI, while mechanically stitched
     * high-frequency characters yield negative or near-zero PMI. Zero allocations.
     */
    public double seamPmi(String text, int boundary) {
        if (!loaded || text == null || boundary <= 0 || boundary >= text.length()) return 0.0;
        int a = (boundary >= 2) ? (charToId[text.charAt(boundary - 2)] & 0xFFFF) : BOS;
        int b = charToId[text.charAt(boundary - 1)] & 0xFFFF;
        int c = charToId[text.charAt(boundary)] & 0xFFFF;
        return stepLogP(a, b, c) - uniLogP[c];
    }

    /**
     * Conditional log-probability at internal stitch boundary {@code boundary}
     * (lower = sharper surprisal spike across the segment seam). Zero allocations.
     */
    public double seamLogP(String text, int boundary) {
        if (!loaded || text == null || boundary <= 0 || boundary >= text.length()) return 0.0;
        int a = (boundary >= 2) ? (charToId[text.charAt(boundary - 2)] & 0xFFFF) : BOS;
        int b = charToId[text.charAt(boundary - 1)] & 0xFFFF;
        int c = charToId[text.charAt(boundary)] & 0xFFFF;
        return stepLogP(a, b, c);
    }

    /** Maps a BMP character to its internal vocabulary ID ({@link #UNK} if OOV). Zero allocations. */
    public int charId(char ch) {
        return loaded ? (charToId[ch] & 0xFFFF) : UNK;
    }

    /** Maps an internal vocabulary ID ({@code 3 <= id < vocabSize}) back to its BMP character, or 0. */
    public char idToChar(int id) {
        return (loaded && id >= 3 && id < vocabSize) ? idToChar[id] : 0;
    }

    /**
     * Incremental Stupid-Backoff log-probability for appending {@code word} immediately
     * after character IDs {@code (prev2Id, prev1Id)}, optionally including the trailing
     * {@code EOS} transition. Summed across segments of a DP path, this equals
     * {@link #scoreTotal(String, boolean)} bit-for-bit with zero heap allocations.
     */
    public double scoreSegment(int prev2Id, int prev1Id, String word, boolean includeEos) {
        if (!loaded || word == null || word.isEmpty()) return 0.0;
        int a = prev2Id;
        int b = prev1Id;
        double sum = 0.0;
        int len = word.length();
        for (int i = 0; i < len; i++) {
            int c = charToId[word.charAt(i)] & 0xFFFF;
            sum += stepLogP(a, b, c);
            a = b;
            b = c;
        }
        if (includeEos) {
            sum += stepLogP(a, b, EOS);
        }
        return sum;
    }

    /**
     * Seam PMI for starting the next word with {@code firstChar} right after
     * {@code (prev2Id, prev1Id)}. Zero allocations.
     */
    public double seamPmiAt(int prev2Id, int prev1Id, char firstChar) {
        if (!loaded) return 0.0;
        int c = charToId[firstChar] & 0xFFFF;
        return stepLogP(prev2Id, prev1Id, c) - uniLogP[c];
    }

    /**
     * Collects up to {@code maxOut} highest-probability next characters given
     * {@code (prev2Id, prev1Id)} whose precomputed initial bitmask matches {@code initBit}.
     * Scans only the compact CSR trigram and bigram rows of the current context with zero allocations.
     */
    public int topMatchingNextChars(int prev2Id, int prev1Id, int[] vocabInitMask, int initBit,
                                    char[] outChars, double[] scratchScores, int maxOut) {
        if (!loaded || vocabInitMask == null || maxOut <= 0 || initBit == 0) return 0;
        int count = 0;
        int ctxKey = (prev2Id << 12) | prev1Id;
        int ctxIdx = binarySearchInt(triCtxKeys, ctxKey);
        if (ctxIdx >= 0) {
            int lo = triRowOff[ctxIdx];
            int hi = triRowOff[ctxIdx + 1];
            for (int e = lo; e < hi; e++) {
                int id = triNext[e] & 0xFFFF;
                if (id < 3 || id >= vocabInitMask.length || (vocabInitMask[id] & initBit) == 0) continue;
                double lp = (triQuant[e] & 0xFF) * (double) invScale;
                count = insertTopChar(idToChar[id], lp, outChars, scratchScores, count, maxOut);
            }
        }
        if (prev1Id >= 0 && prev1Id < vocabSize) {
            int lo = biRowOff[prev1Id];
            int hi = biRowOff[prev1Id + 1];
            for (int e = lo; e < hi; e++) {
                int id = biNext[e] & 0xFFFF;
                if (id < 3 || id >= vocabInitMask.length || (vocabInitMask[id] & initBit) == 0) continue;
                char ch = idToChar[id];
                boolean dup = false;
                for (int k = 0; k < count; k++) {
                    if (outChars[k] == ch) { dup = true; break; }
                }
                if (dup) continue;
                double lp = (biQuant[e] & 0xFF) * (double) invScale;
                count = insertTopChar(ch, lp, outChars, scratchScores, count, maxOut);
            }
        }
        return count;
    }

    private static int insertTopChar(char ch, double score, char[] outChars, double[] outScores,
                                     int count, int maxOut) {
        if (count == maxOut && score <= outScores[count - 1]) return count;
        int pos = count < maxOut ? count++ : maxOut - 1;
        while (pos > 0 && score > outScores[pos - 1]) {
            outChars[pos] = outChars[pos - 1];
            outScores[pos] = outScores[pos - 1];
            pos--;
        }
        outChars[pos] = ch;
        outScores[pos] = score;
        return count;
    }

    public double stepLogP(int a, int b, int c) {
        int ctxKey = (a << 12) | b;
        int ctxIdx = binarySearchInt(triCtxKeys, ctxKey);
        if (ctxIdx >= 0) {
            int edge = binarySearchShort(triNext, triRowOff[ctxIdx], triRowOff[ctxIdx + 1], c);
            if (edge >= 0) {
                return (triQuant[edge] & 0xFF) * (double) invScale;
            }
        }
        int biEdge = binarySearchShort(biNext, biRowOff[b], biRowOff[b + 1], c);
        if (biEdge >= 0) {
            return (biQuant[biEdge] & 0xFF) * (double) invScale;
        }
        return uniLogP[c];
    }

    private static int binarySearchInt(int[] arr, int key) {
        int lo = 0;
        int hi = arr.length - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int v = arr[mid];
            if (v < key) lo = mid + 1;
            else if (v > key) hi = mid - 1;
            else return mid;
        }
        return -1;
    }

    private static int binarySearchShort(short[] arr, int lo, int hi, int target) {
        int l = lo;
        int h = hi - 1;
        while (l <= h) {
            int mid = (l + h) >>> 1;
            int v = arr[mid] & 0xFFFF;
            if (v < target) l = mid + 1;
            else if (v > target) h = mid - 1;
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
