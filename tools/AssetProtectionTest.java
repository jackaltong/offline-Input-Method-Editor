import com.minime.ime.AssetCodec;
import com.minime.ime.Dict;
import com.minime.ime.NeuralReranker;
import com.minime.ime.QuickReplyStore;
import com.minime.ime.VaultStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;

/**
 * End-to-end Tier-B protection test: verifies salted AppStrings decoding,
 * MNB1 (full-skin & 64 KB binary head) and MNB2 (zlib+mask TSV) round-trip
 * bit-for-bit equality through native libminime_lm, plus raw passthrough.
 */
public final class AssetProtectionTest {

    private static int checks;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("FAIL: " + name);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        File rawAssets = new File(args[0]);
        File lockedAssets = new File(args[1]);

        // 1. Verify salted AppStrings decode identically to expected runtime constants
        Class<?> strCls = Class.forName("com.minime.ime.AppStrings");
        String[][] expectedStrings = {
                {"NATIVE_LIB", "minime_lm"},
                {"ASSET_DICT", "dict.bin"},
                {"ASSET_BIGRAM", "bigram.bgq"},
                {"ASSET_RERANKER", "reranker-4m.safetensors"},
                {"ASSET_NEXT_PHRASES", "next_phrases.tsv"},
                {"ASSET_ENGLISH", "english.tsv"},
                {"ASSET_MIXED", "mixed.tsv"},
                {"ASSET_STOCKS", "stocks.tsv"},
                {"SKIN_GOLD", "skins/christmas_gold.jpg"},
                {"SKIN_CLASSIC", "skins/christmas_classic.jpg"},
                {"SKIN_PINK", "skins/christmas_pink.jpg"},
                {"KEYSTORE_PROVIDER", "AndroidKeyStore"},
                {"VAULT_KEY_ALIAS", "minime_vault_kek_v1"},
                {"CIPHER_AES_GCM", "AES/GCM/NoPadding"},
                {"VAULT_DATA_FILE", "vault.enc"},
                {"QUICK_REPLY_FILE", "quick_replies.tsv"},
                {"PREFS_NAME", "minime"}
        };
        for (String[] kv : expectedStrings) {
            Field f = strCls.getDeclaredField(kv[0]);
            f.setAccessible(true);
            check("AppStrings." + kv[0], kv[1].equals(f.get(null)));
        }
        check("VaultStore.DATA_FILE", "vault.enc".equals(VaultStore.DATA_FILE));

        // 2. Verify every locked private asset is unreadable raw, and bit-exact after AssetCodec.open
        String[] mnb1Files = {
                "dict.bin", "bigram.bgq", "reranker-4m.safetensors",
                "skins/christmas_gold.jpg", "skins/christmas_classic.jpg", "skins/christmas_pink.jpg"
        };
        String[] mnb2Files = {
                "english.tsv", "next_phrases.tsv", "mixed.tsv", "stocks.tsv"
        };

        long totalNs = 0L;
        for (String rel : mnb1Files) {
            byte[] orig = Files.readAllBytes(new File(rawAssets, rel).toPath());
            byte[] enc = Files.readAllBytes(new File(lockedAssets, rel).toPath());
            check(rel + " has MNB1 magic", enc.length > 8
                    && enc[0] == 'M' && enc[1] == 'N' && enc[2] == 'B' && enc[3] == '1');
            check(rel + " differs from plaintext", !Arrays.equals(
                    Arrays.copyOf(orig, Math.min(64, orig.length)),
                    Arrays.copyOfRange(enc, 8, Math.min(72, enc.length))));
            long t0 = System.nanoTime();
            byte[] decoded;
            try (InputStream in = AssetCodec.open(new FileInputStream(new File(lockedAssets, rel)), rel)) {
                decoded = readAll(in);
            }
            totalNs += (System.nanoTime() - t0);
            check(rel + " bit-exact MNB1 round-trip", Arrays.equals(orig, decoded));
        }

        for (String rel : mnb2Files) {
            byte[] orig = Files.readAllBytes(new File(rawAssets, rel).toPath());
            byte[] enc = Files.readAllBytes(new File(lockedAssets, rel).toPath());
            check(rel + " has MNB2 magic", enc.length > 8
                    && enc[0] == 'M' && enc[1] == 'N' && enc[2] == 'B' && enc[3] == '2');
            long t0 = System.nanoTime();
            byte[] decoded;
            try (InputStream in = AssetCodec.open(new FileInputStream(new File(lockedAssets, rel)), rel)) {
                decoded = readAll(in);
            }
            totalNs += (System.nanoTime() - t0);
            check(rel + " bit-exact MNB2 round-trip", Arrays.equals(orig, decoded));
        }

        // 3. Verify unlocked raw asset passthrough works identically
        byte[] origMixed = Files.readAllBytes(new File(rawAssets, "mixed.tsv").toPath());
        byte[] passMixed;
        try (InputStream in = AssetCodec.open(new FileInputStream(new File(rawAssets, "mixed.tsv")), "mixed.tsv")) {
            passMixed = readAll(in);
        }
        check("raw passthrough bit-exact", Arrays.equals(origMixed, passMixed));

        // 4. Verify Dict & NeuralReranker load seamlessly directly from locked assets
        Dict dict = new Dict();
        try (InputStream in = AssetCodec.open(new FileInputStream(new File(lockedAssets, "dict.bin")), "dict.bin")) {
            dict.load(in);
        }
        check("Dict loaded from locked MNB1 dict.bin", dict.size() == 505568);

        NeuralReranker nn = new NeuralReranker();
        try (InputStream in = AssetCodec.open(
                new FileInputStream(new File(lockedAssets, "reranker-4m.safetensors")), "reranker-4m.safetensors")) {
            nn.load(in);
        }
        check("NeuralReranker loaded from locked MNB1 safetensors", nn.isLoaded() && nn.isNativeAccelerated());
        nn.close();

        // QuickReplyStore keeps expected filename
        File tmpDir = Files.createTempDirectory("qr-check").toFile();
        QuickReplyStore qrs = new QuickReplyStore(tmpDir);
        qrs.add("测试");
        check("QuickReplyStore writes quick_replies.tsv", new File(tmpDir, "quick_replies.tsv").exists());

        System.out.printf(Locale.ROOT, "AssetProtectionTest PASS: %d checks | all_10_assets_decode=%.2fms%n",
                checks, totalNs / 1_000_000.0);
    }
}
