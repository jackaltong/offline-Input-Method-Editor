import com.minime.ime.CompletionLexicon;
import com.minime.ime.Dict;
import com.minime.ime.NeuralReranker;
import com.minime.ime.ProtectedAssetStore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * End-to-end verification of MENC-Seal v2 (Stage B Native-Only AES-256-GCM + 3-Checkpoint
 * High-Confidence Frida Probe + Randomized MK Shares + Optimized Release Anti-Repackaging):
 *   1) Native C crypto KATs (RFC 5869 HKDF-SHA256 + NIST SP 800-38D AES-256-GCM);
 *   2) Open-licensed assets (dict.bin, bigram.bgq, reranker-4m.safetensors, next_phrases.tsv,
 *      english.tsv, stocks.tsv) are strictly plaintext (zero DRM / CC BY-SA compliant);
 *   3) Proprietary original assets (mixed.tsv, skins/*.jpg) are MENC-Seal v2 encrypted and
 *      bit-exact after native-only streaming decryption (MK/KEK/DEK never enter Java);
 *   4) Zero false-positive probe test: maps containing gmain / LSPosed / Xposed / Magisk PASS;
 *   5) High-confidence Frida attack tests across all 3 checkpoints (frida-agent, frida-gadget,
 *      gum-js-loop, pool-frida, linjector, uppercase FRIDA-AGENT) ALL reject via GCM failure;
 *   6) Negative security gates: wrong cert, missing cert, swapped name, tampered header/chunk/tag,
 *      truncated stream, trailing garbage, downgraded v1 header ALL reject;
 *   7) Optimized release verifyAppIntegrity: matching cert -> true, wrong cert -> false,
 *      API-unavailable cert -> true (no false kill) while MENC still fails closed;
 *   8) Real parsers (Dict + CompletionLexicon) load cleanly.
 */
public final class AssetProtectionTest {
    private static int checks = 0;
    private static int failures = 0;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL: " + name);
        }
    }

    private static Object readField(Class<?> cls, String name) throws Exception {
        java.lang.reflect.Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private static boolean callVerifyAppIntegrity(Object ctx) throws Exception {
        Method m = NeuralReranker.class.getDeclaredMethod("verifyAppIntegrity", Object.class);
        m.setAccessible(true);
        return (Boolean) m.invoke(null, ctx);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static void expectNativeReject(String label, byte[] mencBytes, String assetName) {
        checks++;
        try (InputStream in = ProtectedAssetStore.openNativeMencStream(
                null, new ByteArrayInputStream(mencBytes), assetName)) {
            readAll(in);
            failures++;
            System.out.println("FAIL: expected native rejection for " + label);
        } catch (IOException expected) {
            // Expected GCM / seal rejection
        }
    }

    private static File writeTempMaps(File dir, String name, String content) throws IOException {
        File f = new File(dir, name);
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("usage: AssetProtectionTest <raw_assets> <packed_assets> <mk_hex> <cert_hex>");
            System.exit(2);
        }
        File rawAssets = new File(args[0]);
        File packedAssets = new File(args[1]);
        byte[] certSha256 = ProtectedAssetStore.fromHex(args[3]);
        File tmpDir = Files.createTempDirectory("menc_v2_test_").toFile();
        tmpDir.deleteOnExit();

        // 1. AppStrings deobfuscation sanity
        Class<?> appStrings = Class.forName("com.minime.ime.AppStrings");
        check("AppStrings dict", "dict.bin".equals(readField(appStrings, "ASSET_DICT")));
        check("AppStrings bigram", "bigram.bgq".equals(readField(appStrings, "ASSET_BIGRAM")));
        check("AppStrings charlm", "charlm.bin".equals(readField(appStrings, "ASSET_CHAR_LM")));
        check("AppStrings poslm", "poslm.bin".equals(readField(appStrings, "ASSET_POS_LM")));
        check("AppStrings reranker", "reranker-4m.safetensors".equals(readField(appStrings, "ASSET_RERANKER")));
        check("AppStrings english", "english.tsv".equals(readField(appStrings, "ASSET_ENGLISH")));
        check("AppStrings mixed", "mixed.tsv".equals(readField(appStrings, "ASSET_MIXED")));
        check("AppStrings next_phrases", "next_phrases.tsv".equals(readField(appStrings, "ASSET_NEXT_PHRASES")));
        check("AppStrings skin gold", "skins/christmas_gold.jpg".equals(readField(appStrings, "SKIN_GOLD")));

        // 2. Native C cryptographic KATs (RFC 5869 HKDF-SHA256 + NIST SP 800-38D AES-256-GCM)
        int selftestRc = NeuralReranker.hostSelftestCrypto();
        check("Native C crypto KATs (RFC5869 + AES-256-GCM) rc=0 (got " + selftestRc + ")", selftestRc == 0);

        // Java RFC 5869 sanity
        byte[] rfcIkm = ProtectedAssetStore.fromHex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b");
        byte[] rfcSalt = ProtectedAssetStore.fromHex("000102030405060708090a0b0c");
        byte[] rfcInfo = ProtectedAssetStore.fromHex("f0f1f2f3f4f5f6f7f8f9");
        byte[] prk = ProtectedAssetStore.hkdfExtract(rfcSalt, rfcIkm);
        byte[] okm = ProtectedAssetStore.hkdfExpand(prk, rfcInfo, 42);
        check("Java RFC5869 PRK exact",
                "077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5"
                        .equals(ProtectedAssetStore.toHex(prk)));
        check("Java RFC5869 OKM exact",
                "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"
                        .equals(ProtectedAssetStore.toHex(okm)));

        // 3. Clean device maps (including enthusiast benign libs: gmain, LSPosed, Xposed, magisk -> MUST NOT false-trigger!)
        File cleanMaps = writeTempMaps(tmpDir, "maps_clean.txt",
                "7f00000000-7f00010000 r-xp 00000000 fd:00 1 /system/lib64/libc.so\n"
                        + "7f00020000-7f00030000 r-xp 00000000 fd:00 2 /data/app/com.minime.ime/lib/arm64/libminime_lm.so\n"
                        + "7f00040000-7f00050000 r-xp 00000000 fd:00 3 /data/adb/lspd/liblsposed.so\n"
                        + "7f00060000-7f00070000 r-xp 00000000 fd:00 4 /system/framework/XposedBridge.jar\n"
                        + "7f00080000-7f00090000 r-xp 00000000 fd:00 5 /vendor/lib64/libgmain_helper.so\n"
                        + "7f000a0000-7f000b0000 r-xp 00000000 fd:00 6 /sbin/.magisk/mirror/system\n");
        NeuralReranker.hostSetMencTestEnv(certSha256, cleanMaps.getAbsolutePath());

        // 4. Open-licensed assets MUST be strictly plaintext (NO MENC/MNB shell, CC BY-SA compliant)
        String[] openAssets = {
                "dict.bin", "bigram.bgq", "charlm.bin", "poslm.bin", "reranker-4m.safetensors",
                "next_phrases.tsv", "english.tsv", "stocks.tsv"
        };
        String manifestJson = new String(
                Files.readAllBytes(new File(packedAssets, "asset_manifest.json").toPath()),
                StandardCharsets.UTF_8);
        check("manifest v2 schema present", manifestJson.contains("minime-asset-manifest-v2"));
        check("manifest cert_bound true", manifestJson.contains("\"cert_bound\": true"));
        check("manifest env_baseline matches E0",
                manifestJson.contains(ProtectedAssetStore.toHex(ProtectedAssetStore.cleanEnvFactor())));

        for (String rel : openAssets) {
            File rawFile = new File(rawAssets, rel);
            File packedPlain = new File(packedAssets, rel);
            File forbiddenMenc = new File(packedAssets, rel + ".menc");
            check("open asset exists plaintext: " + rel, packedPlain.exists());
            check("open asset has NO .menc DRM: " + rel, !forbiddenMenc.exists());
            byte[] rawBytes = Files.readAllBytes(rawFile.toPath());
            byte[] packedBytes = Files.readAllBytes(packedPlain.toPath());
            check("open asset byte-identical plaintext: " + rel, Arrays.equals(rawBytes, packedBytes));
            String sha = ProtectedAssetStore.sha256Hex(new ByteArrayInputStream(rawBytes));
            check("manifest records SHA-256 for " + rel, manifestJson.contains(sha));
        }

        // 5. Proprietary original assets MUST be MENC-Seal v2 encrypted & bit-exact after NATIVE streaming decrypt
        String[] proprietary = {
                "mixed.tsv",
                "skins/christmas_gold.jpg",
                "skins/christmas_pink.jpg"
        };
        long totalDecNs = 0;
        byte[] sampleMenc = null;
        for (String rel : proprietary) {
            byte[] rawBytes = Files.readAllBytes(new File(rawAssets, rel).toPath());
            File mencFile = new File(packedAssets, rel + ".menc");
            File plainLeak = new File(packedAssets, rel);
            check("proprietary .menc exists: " + rel, mencFile.exists());
            check("proprietary plaintext removed: " + rel, !plainLeak.exists());
            byte[] mencBytes = Files.readAllBytes(mencFile.toPath());
            if ("skins/christmas_gold.jpg".equals(rel)) sampleMenc = mencBytes;

            check("MENC v2 magic & ver=2: " + rel,
                    mencBytes.length > 109
                            && mencBytes[0] == 'M' && mencBytes[1] == 'E'
                            && mencBytes[2] == 'N' && mencBytes[3] == 'C'
                            && mencBytes[4] == 2);
            check("raw bytes hidden: " + rel, !Arrays.equals(rawBytes, mencBytes));

            long t0 = System.nanoTime();
            byte[] dec;
            try (InputStream in = ProtectedAssetStore.openNativeMencStream(
                    null, new FileInputStream(mencFile), rel)) {
                dec = readAll(in);
            }
            totalDecNs += System.nanoTime() - t0;
            check("Native Stage-B MENC v2 decrypt bit-exact (with benign LSPosed/gmain maps): " + rel,
                    Arrays.equals(rawBytes, dec));

            String sha = ProtectedAssetStore.sha256Hex(new ByteArrayInputStream(rawBytes));
            check("manifest records SHA-256 for " + rel, manifestJson.contains(sha));
        }

        // 6. High-confidence Frida probe attack tests across all 3 checkpoints
        check("sample multi-chunk MENC v2 captured", sampleMenc != null && sampleMenc.length > 131072);
        if (sampleMenc != null) {
            String[] fridaNeedles = {
                    "frida-agent-64.so",   // CP1
                    "libfrida-gadget.so",  // CP1
                    "gum-js-loop",         // CP2 (interleaved mid-MK)
                    "pool-frida",          // CP2
                    "linjector-1234",      // CP3
                    "FRIDA-AGENT.SO"       // case-insensitive
            };
            for (int i = 0; i < fridaNeedles.length; i++) {
                String needle = fridaNeedles[i];
                File fMaps = writeTempMaps(tmpDir, "maps_frida_" + i + ".txt",
                        "7f00000000-7f00010000 r-xp 00000000 fd:00 1 /system/lib64/libc.so\n"
                                + "7f11110000-7f11120000 r-xp 00000000 fd:00 9 /data/local/tmp/" + needle + "\n");
                NeuralReranker.hostSetMencTestEnv(certSha256, fMaps.getAbsolutePath());
                expectNativeReject("Frida probe hit: " + needle, sampleMenc, "skins/christmas_gold.jpg");
            }

            // Restore clean maps for tamper & cert tests
            NeuralReranker.hostSetMencTestEnv(certSha256, cleanMaps.getAbsolutePath());

            byte[] wrongCert = Arrays.copyOf(certSha256, 32);
            wrongCert[0] ^= 0x01;
            NeuralReranker.hostSetMencTestEnv(wrongCert, cleanMaps.getAbsolutePath());
            expectNativeReject("wrong cert factor", sampleMenc, "skins/christmas_gold.jpg");

            NeuralReranker.hostSetMencTestEnv(null, cleanMaps.getAbsolutePath());
            expectNativeReject("missing cert factor", sampleMenc, "skins/christmas_gold.jpg");

            // Restore matching cert
            NeuralReranker.hostSetMencTestEnv(certSha256, cleanMaps.getAbsolutePath());
            expectNativeReject("swapped asset name", sampleMenc, "skins/christmas_pink.jpg");

            byte[] badVer = Arrays.copyOf(sampleMenc, sampleMenc.length);
            badVer[4] = 1; // downgrade to v1
            expectNativeReject("downgraded v1 version", badVer, "skins/christmas_gold.jpg");

            byte[] badHeader = Arrays.copyOf(sampleMenc, sampleMenc.length);
            badHeader[5] ^= 0x02; // flip flags bit
            expectNativeReject("tampered header flags", badHeader, "skins/christmas_gold.jpg");

            byte[] badCipher = Arrays.copyOf(sampleMenc, sampleMenc.length);
            badCipher[badCipher.length / 2] ^= 0x04; // flip ciphertext byte in chunk 2
            expectNativeReject("tampered chunk ciphertext", badCipher, "skins/christmas_gold.jpg");

            byte[] badTag = Arrays.copyOf(sampleMenc, sampleMenc.length);
            badTag[badTag.length - 1] ^= 0x01; // flip final GCM tag byte
            expectNativeReject("tampered final GCM tag", badTag, "skins/christmas_gold.jpg");

            byte[] truncated = Arrays.copyOf(sampleMenc, sampleMenc.length - 32);
            expectNativeReject("truncated stream", truncated, "skins/christmas_gold.jpg");

            byte[] trailing = Arrays.copyOf(sampleMenc, sampleMenc.length + 1);
            trailing[trailing.length - 1] = 0x42;
            expectNativeReject("trailing garbage byte", trailing, "skins/christmas_gold.jpg");
        }

        // 7. Optimized release anti-repackaging guard behavior
        NeuralReranker.hostSetMencTestEnv(certSha256, cleanMaps.getAbsolutePath());
        check("verifyAppIntegrity passes on matching release cert", callVerifyAppIntegrity(null));

        byte[] wrongCert2 = Arrays.copyOf(certSha256, 32);
        wrongCert2[15] ^= 0x40;
        NeuralReranker.hostSetMencTestEnv(wrongCert2, cleanMaps.getAbsolutePath());
        check("verifyAppIntegrity blocks definite wrong release cert", !callVerifyAppIntegrity(null));

        // API error / unreadable cert -> does NOT false-kill IME, while MENC still fails closed!
        NeuralReranker.hostSetMencTestEnv(null, cleanMaps.getAbsolutePath());
        check("verifyAppIntegrity tolerates ROM API error (no false kill)", callVerifyAppIntegrity(null));

        // Restore valid env for end-to-end lexicon load
        NeuralReranker.hostSetMencTestEnv(certSha256, cleanMaps.getAbsolutePath());

        // 8. End-to-end Dict (plaintext) & CompletionLexicon (MENC-Seal v2 native decrypted) load
        Dict dict = new Dict();
        try (InputStream in = new FileInputStream(new File(packedAssets, "dict.bin"))) {
            dict.load(in);
        }
        check("Dict loaded from plaintext dict.bin", dict.size() >= 505950);

        CompletionLexicon mixed = new CompletionLexicon();
        try (InputStream in = ProtectedAssetStore.openNativeMencStream(
                null, new FileInputStream(new File(packedAssets, "mixed.tsv.menc")), "mixed.tsv")) {
            mixed.load(in);
        }
        check("Mixed lexicon loaded from native MENC-Seal v2", mixed.size() == 140);

        double decMs = totalDecNs / 1_000_000.0;
        System.out.printf("AssetProtectionTest %s: %d checks | 4_menc_v2_native_decode=%.2fms%n",
                failures == 0 ? "PASS" : "FAIL", checks, decMs);
        if (failures > 0) System.exit(1);
    }
}
