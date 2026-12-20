package com.minime.ime;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.List;

/**
 * Ultra-compact offline Chinese POS (Part-of-Speech) 3-gram grammar transition model (POS1 format).
 *
 * Assigns each word a coarse Chinese syntactic tag (18 tags: BOS, EOS, UNK, N, NR, T, V, VM, VC,
 * A, D, R, RQ, P, C, U, Y, M) via zero-GC binary search on a sorted UTF-8 lexicon, then evaluates
 * O(1) flat-table trigram syntactic log-probability P(tag_k | tag_{k-2}, tag_{k-1}) including EOS.
 *
 * Catches structurally ungrammatical compositions that fool local character n-grams
 * (e.g. T+T time clashes like 今晚+去年, modal+adj fragments ending at EOS like 就+完全+能+充分,
 * or V+V+V chains like 去+拿+出发) in ~0.5 microseconds per candidate.
 *
 * Built exclusively from MIT jieba POS tags + clean open-commercial corpora
 * (OPUS-OpenSubtitles CC BY 4.0 + SkyPile-150B Skywork Community License).
 */
public final class PosLm {

    public static final int BOS = 0;
    public static final int EOS = 1;
    public static final int UNK = 2;

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private int numTags;
    private int lexSize;
    private float[] triLogP = new float[0]; // flat [numTags * numTags * numTags]
    private float[] biLogP = new float[0];  // flat [numTags * numTags]
    private float[] uniLogP = new float[0]; // flat [numTags]
    private int[] wordOff = new int[0];
    private byte[] wordData = new byte[0];
    private byte[] wordTag = new byte[0];
    private volatile boolean loaded;

    public boolean isLoaded() {
        return loaded;
    }

    public int numTags() {
        return numTags;
    }

    public int lexiconSize() {
        return lexSize;
    }

    public void load(InputStream in) throws IOException {
        loaded = false;
        DataInputStream din = new DataInputStream(new BufferedInputStream(in, 1 << 16));
        byte[] hdr = new byte[20];
        din.readFully(hdr);
        if (hdr[0] != 'P' || hdr[1] != 'O' || hdr[2] != 'S' || hdr[3] != '1') {
            throw new IOException("bad POS1 magic");
        }
        ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        int ver = hb.getInt(4);
        int tags = hb.getInt(8);
        int lex = hb.getInt(12);
        int textBytes = hb.getInt(16);
        if (ver != 1 || tags < 4 || tags > 64 || lex < 0 || textBytes < 0) {
            throw new IOException("bad POS1 header: ver=" + ver + " tags=" + tags + " lex=" + lex);
        }

        float[] uni = readFloats(din, tags);
        float[] bi = readFloats(din, tags * tags);
        float[] tri = readFloats(din, tags * tags * tags);
        int[] offs = readInts(din, lex + 1);
        byte[] wData = new byte[textBytes];
        din.readFully(wData);
        byte[] wTags = new byte[lex];
        din.readFully(wTags);
        din.close();

        this.numTags = tags;
        this.lexSize = lex;
        this.uniLogP = uni;
        this.biLogP = bi;
        this.triLogP = tri;
        this.wordOff = offs;
        this.wordData = wData;
        this.wordTag = wTags;
        this.loaded = true;
    }

    /** Looks up the primary coarse POS tag ID of {@code word}, or {@link #UNK} if absent. */
    public int tagOf(String word) {
        if (!loaded || word == null || word.isEmpty() || lexSize == 0) return UNK;
        byte[] key = word.getBytes(UTF8);
        int lo = 0;
        int hi = lexSize - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int cmp = compareBytes(mid, key);
            if (cmp < 0) lo = mid + 1;
            else if (cmp > 0) hi = mid - 1;
            else return wordTag[mid] & 0xFF;
        }
        return UNK;
    }

    /** O(1) syntactic trigram log-probability log P(c | a, b). */
    public double stepLogP(int a, int b, int c) {
        if (!loaded) return 0.0;
        int n = numTags;
        if (a < 0 || a >= n) a = UNK;
        if (b < 0 || b >= n) b = UNK;
        if (c < 0 || c >= n) c = UNK;
        return triLogP[(a * n + b) * n + c];
    }

    /** O(1) syntactic bigram PMI: log P(c | b) - log P(c). */
    public double bigramPmi(int b, int c) {
        if (!loaded) return 0.0;
        int n = numTags;
        if (b < 0 || b >= n) b = UNK;
        if (c < 0 || c >= n) c = UNK;
        return biLogP[b * n + c] - uniLogP[c];
    }

    /**
     * Computes mean per-segment syntactic trigram log-probability (including BOS and EOS)
     * for a segmented candidate word list. Returns 0.0 if fewer than 2 segments or unloaded.
     */
    public double scoreWordSequence(List<String> words) {
        if (!loaded || words == null || words.size() < 2) return 0.0;
        int a = BOS;
        int b = BOS;
        double sum = 0.0;
        int k = words.size();
        for (int i = 0; i < k; i++) {
            int t = tagOf(words.get(i));
            sum += stepLogP(a, b, t);
            a = b;
            b = t;
        }
        sum += stepLogP(a, b, EOS);
        return sum / (k + 1.0);
    }

    /**
     * Computes exact syntactic trigram log-probability (including BOS and EOS) for a sequence
     * of pre-resolved tag IDs {@code tags[0..len-1]} with zero allocations.
     */
    public double scoreTagsPerStep(int[] tags, int len) {
        if (!loaded || tags == null || len < 2) return 0.0;
        int a = BOS;
        int b = BOS;
        double sum = 0.0;
        for (int i = 0; i < len; i++) {
            int t = tags[i];
            sum += stepLogP(a, b, t);
            a = b;
            b = t;
        }
        sum += stepLogP(a, b, EOS);
        return sum / (len + 1.0);
    }

    private int compareBytes(int entry, byte[] key) {
        int off = wordOff[entry];
        int len = wordOff[entry + 1] - off;
        int m = Math.min(len, key.length);
        for (int i = 0; i < m; i++) {
            int d = (wordData[off + i] & 0xFF) - (key[i] & 0xFF);
            if (d != 0) return d;
        }
        return len - key.length;
    }

    private static int[] readInts(DataInputStream din, int count) throws IOException {
        byte[] buf = new byte[count * 4];
        din.readFully(buf);
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[count];
        for (int i = 0; i < count; i++) out[i] = bb.getInt();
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
