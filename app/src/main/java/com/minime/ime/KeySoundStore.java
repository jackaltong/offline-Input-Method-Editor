package com.minime.ime;

import java.util.Locale;

/**
 * Pure-Java keystroke sound-pack redeem registry & 44.1 kHz studio-quality DSP PCM synthesizer.
 *
 *   - New installs default strictly silent ({@link #SOUND_NONE}); unlocked via salted SHA-256
 *     redeem code inside Settings -> long-press "体验".
 *   - Synthesizes rich 44,100 Hz 16-bit mono PCM arrays directly in RAM (zero audio file bloat
 *     and zero disk/codec dependencies) for 2 distinct sound packs:
 *       1. Bubble pop ({@link #SOUND_BUBBLE}): Minnaert liquid-droplet upward resonance + snap
 *       2. Crisp tactile click ({@link #SOUND_MECHANICAL}): crisp keycap click + PBT thock + upstroke clack
 */
public final class KeySoundStore {

    public static final String PREF_SOUND_UNLOCKED = "unlocked_key_sounds";
    public static final String PREF_SOUND_PACK = "key_sound_pack";

    public static final String SOUND_NONE = "none";
    public static final String SOUND_BUBBLE = "bubble";
    public static final String SOUND_MECHANICAL = "mechanical";

    public static final String[] SOUND_IDS = {
            SOUND_NONE, SOUND_BUBBLE, SOUND_MECHANICAL
    };
    public static final String[] SOUND_LABELS = {
            "🔇 关闭音效", "🫧 气泡音", "✨ 清脆音"
    };

    public static final int SAMPLE_RATE = 44100;

    private static final String SALT_PREFIX = "miniime-sound-redeem-v1|";
    private static final String EXPECTED_CODE_HASH =
            "632d3eb3c3d160c86ad74510c269df2f2b578823776c3b22262a0107e64f34ab";

    private KeySoundStore() {}

    public static String normalize(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    /** Returns true iff {@code rawCode} matches the hidden key-sound redeem code. */
    public static boolean isValidRedeemCode(String rawCode) {
        String norm = normalize(rawCode);
        if (norm.isEmpty()) return false;
        return EXPECTED_CODE_HASH.equals(SkinRedeemStore.sha256Hex(SALT_PREFIX + norm));
    }

    public static boolean isValidSoundId(String id) {
        if (id == null) return false;
        for (String known : SOUND_IDS) if (known.equals(id)) return true;
        return false;
    }

    public static String labelFor(String id) {
        for (int i = 0; i < SOUND_IDS.length; i++) {
            if (SOUND_IDS[i].equals(id)) return SOUND_LABELS[i];
        }
        return SOUND_LABELS[0];
    }

    // --------------------------------------------------- 44.1 kHz studio DSP synthesis

    /** 1. Liquid water-bubble pop (~88 ms, variant 0..2 for organic musicality). */
    public static short[] synthesizeBubblePcm(int variant) {
        int n = (int) (SAMPLE_RATE * 0.088);
        double[] pcm = new double[n];
        double baseF0 = (variant == 1) ? 395.0 : (variant == 2) ? 445.0 : 350.0;
        double sweepSpan = (variant == 1) ? 740.0 : (variant == 2) ? 790.0 : 680.0;
        double phase = 0.0;
        int seed = 0x41c64e6d + variant * 1337;
        double prevN = 0.0;

        for (int i = 0; i < n; i++) {
            double t = i / (double) SAMPLE_RATE;
            double u = i / (double) n;

            // Smooth Minnaert-inspired exponential pitch rise ("bloop!")
            double freq = baseF0 + sweepSpan * (1.0 - Math.exp(-u * 3.8));
            phase += 2.0 * Math.PI * freq / SAMPLE_RATE;

            // Crisp liquid meniscus snap during first 2.5 ms
            seed = seed * 1664525 + 1013904223;
            double wn = ((seed >> 16) & 0x7FFF) / 16384.0 - 1.0;
            double hp = wn - 0.85 * prevN;
            prevN = wn;
            double snap = hp * 0.22 * Math.exp(-t * 1400.0);

            // Rich liquid resonance body + warm 2nd harmonic shimmer
            double atk = Math.min(1.0, t / 0.0028);
            double env = Math.exp(-t * 34.0);
            double tailFade = (u > 0.82) ? (1.0 - (u - 0.82) / 0.18) : 1.0;
            double body = Math.sin(phase)
                    + 0.28 * Math.sin(phase * 2.0 + 0.4) * Math.exp(-t * 20.0)
                    + 0.09 * Math.sin(phase * 3.0) * Math.exp(-t * 45.0);
            pcm[i] = (body * atk * env + snap) * tailFade;
        }
        return normalizePcm16(pcm, 0.90);
    }

    /**
     * 2. Creamy Hi-Fi Mechanical Keyboard Switch ("麻将音 / 雨滴轴", ~78 ms):
     *    - Tactile leaf snap + rich PBT keycap bottom-out thock + subtle upstroke clack.
     *    - {@code deepKey = true} produces deeper stabilized Spacebar/Enter/Backspace thock.
     */
    public static short[] synthesizeMechanicalPcm(boolean deepKey, int variant) {
        int n = (int) (SAMPLE_RATE * 0.078);
        double[] pcm = new double[n];
        int seed = (deepKey ? 0x517cc1b7 : 0x27d4eb2d) ^ (variant * 0x9e3779b9);
        double lp1 = 0.0, lp2 = 0.0;

        double detune = (variant == 1) ? 1.04 : (variant == 2) ? 0.96 : 1.00;
        double fBody = (deepKey ? 152.0 : 218.0) * detune;   // deep hollow housing thock
        double fWood = (deepKey ? 420.0 : 565.0) * detune;   // creamy FR4/desk resonance
        double fCap  = (deepKey ? 980.0 : 1280.0) * detune;  // PBT keycap cavity
        double fSnap = (deepKey ? 2850.0 : 3650.0) * detune; // crisp tactile click

        for (int i = 0; i < n; i++) {
            double t = i / (double) SAMPLE_RATE;
            seed = seed * 1664525 + 1013904223;
            double wn = ((seed >> 16) & 0x7FFF) / 16384.0 - 1.0;
            // Band-shaped switch contact noise
            lp1 += 0.38 * (wn - lp1);
            lp2 += 0.14 * (wn - lp2);
            double bpNoise = lp1 - lp2;

            // Layer 1: Crisp initial switch leaf tactile click (0..4 ms)
            double clickEnv = Math.exp(-t * 620.0);
            double click = (0.62 * bpNoise + 0.38 * Math.sin(2.0 * Math.PI * fSnap * t)) * clickEnv;

            // Layer 2: Creamy PBT keycap bottom-out "THOCK" (starts ~1.2 ms after snap)
            double tb = t - 0.0012;
            double thock = 0.0;
            if (tb > 0.0) {
                double bAtk = Math.min(1.0, tb / 0.0010);
                double bEnv = Math.exp(-tb * (deepKey ? 68.0 : 88.0));
                double cEnv = Math.exp(-tb * 135.0);
                thock = (0.85 * Math.sin(2.0 * Math.PI * fBody * tb) * bEnv
                        + 0.52 * Math.sin(2.0 * Math.PI * fWood * tb + 0.3) * bEnv
                        + 0.36 * Math.sin(2.0 * Math.PI * fCap * tb) * cEnv
                        + 0.28 * bpNoise * Math.exp(-tb * 240.0)) * bAtk;
            }

            // Layer 3: Realistic subtle keycap upstroke rebound clack (~34 ms later)
            double tu = t - 0.034;
            double upstroke = 0.0;
            if (tu > 0.0) {
                double uAtk = Math.min(1.0, tu / 0.0008);
                double uEnv = Math.exp(-tu * 195.0);
                upstroke = (0.42 * Math.sin(2.0 * Math.PI * (fCap * 1.32) * tu)
                        + 0.32 * Math.sin(2.0 * Math.PI * (fWood * 0.85) * tu)
                        + 0.26 * bpNoise) * uAtk * uEnv * 0.24;
            }

            double endFade = (i > n - 200) ? ((n - i) / 200.0) : 1.0;
            pcm[i] = (0.72 * click + 1.05 * thock + upstroke) * endFade;
        }
        return normalizePcm16(pcm, 0.92);
    }

    /** Convenience WAV encoders retained for host testing & external inspection. */
    public static byte[] synthesizeBubbleWav() { return encodeWav16(synthesizeBubblePcm(0)); }
    public static byte[] synthesizeMechanicalWav(boolean deepKey) { return encodeWav16(synthesizeMechanicalPcm(deepKey, 0)); }

    static short[] normalizePcm16(double[] pcm, double targetPeak) {
        int n = pcm.length;
        double sum = 0.0;
        for (int i = 0; i < n; i++) sum += pcm[i];
        double mean = n > 0 ? sum / n : 0.0;
        double maxAbs = 1e-9;
        for (int i = 0; i < n; i++) {
            double v = Math.abs(pcm[i] - mean);
            if (v > maxAbs) maxAbs = v;
        }
        double scale = (32767.0 * targetPeak) / maxAbs;
        short[] out = new short[n];
        for (int i = 0; i < n; i++) {
            int s = (int) Math.round((pcm[i] - mean) * scale);
            if (s > 32767) s = 32767;
            else if (s < -32768) s = -32768;
            out[i] = (short) s;
        }
        return out;
    }

    static byte[] encodeWav16(short[] samples) {
        int dataBytes = samples.length * 2;
        byte[] wav = new byte[44 + dataBytes];
        wav[0] = 'R'; wav[1] = 'I'; wav[2] = 'F'; wav[3] = 'F';
        putLe32(wav, 4, 36 + dataBytes);
        wav[8] = 'W'; wav[9] = 'A'; wav[10] = 'V'; wav[11] = 'E';
        wav[12] = 'f'; wav[13] = 'm'; wav[14] = 't'; wav[15] = ' ';
        putLe32(wav, 16, 16);
        putLe16(wav, 20, 1);
        putLe16(wav, 22, 1);
        putLe32(wav, 24, SAMPLE_RATE);
        putLe32(wav, 28, SAMPLE_RATE * 2);
        putLe16(wav, 32, 2);
        putLe16(wav, 34, 16);
        wav[36] = 'd'; wav[37] = 'a'; wav[38] = 't'; wav[39] = 'a';
        putLe32(wav, 40, dataBytes);
        for (int i = 0; i < samples.length; i++) {
            int off = 44 + i * 2;
            wav[off] = (byte) (samples[i] & 0xFF);
            wav[off + 1] = (byte) ((samples[i] >> 8) & 0xFF);
        }
        return wav;
    }

    private static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }
}
