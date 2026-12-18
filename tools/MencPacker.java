import com.minime.ime.ProtectedAssetStore;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Build-time MENC-Seal v2 asset packager (zero external dependencies, pure JDK):
 *
 *   1) Open-licensed assets (dict.bin, bigram.bgq, reranker-4m.safetensors, next_phrases.tsv,
 *      english.tsv, stocks.tsv): copied verbatim in plaintext (NO encryption/TPM) to strictly
 *      honor CC BY-SA 4.0 / CC BY 4.0 / ODC-By 1.0 anti-DRM clauses; SHA-256 recorded in
 *      {@code asset_manifest.json}.
 *   2) Original proprietary assets (skins/*.jpg, mixed.tsv): encrypted into MENC-Seal v2
 *      containers ({@code <name>.menc}) using AES-256-GCM + HKDF-SHA256 bound to
 *      MK || signing-cert-SHA256 || clean-env-baseline E0.
 *   3) Splits the 32-byte MK across a per-build random permutation into 3 heterogeneous masked
 *      shares (randomized LCG, Xorshift32+bit-rotate, Weyl+SplitMix32) + final salt + decoy
 *      padding arrays in randomized declaration order inside {@code menc_key_fragments.h},
 *      compiled exclusively into hidden-symbol {@code libminime_lm.so}.
 *
 * Usage:
 *   java MencPacker <src_assets_dir> <dst_assets_dir> <out_c_header> <mk_hex_64_or_random> <cert_sha256_hex_64_or_none>
 */
public final class MencPacker {

    /** Strictly project-original proprietary assets eligible for MENC-Seal v2 encryption. */
    private static final Set<String> PROPRIETARY_ASSETS = new HashSet<>(Arrays.asList(
            "mixed.tsv",
            "skins/christmas_gold.jpg",
            "skins/christmas_pink.jpg"
    ));

    public static void main(String[] args) throws Exception {
        if (args.length < 5) {
            System.err.println("usage: MencPacker <src_assets> <dst_assets> <out_c_header> <mk_hex|random> <cert_sha256_hex|none>");
            System.exit(2);
        }
        Path srcDir = new File(args[0]).toPath();
        Path dstDir = new File(args[1]).toPath();
        Path outHeader = new File(args[2]).toPath();
        String mkArg = args[3];
        String certArg = args[4];

        SecureRandom rng = new SecureRandom();
        byte[] mk;
        if ("random".equalsIgnoreCase(mkArg)) {
            mk = new byte[ProtectedAssetStore.KEY_LEN];
            rng.nextBytes(mk);
        } else {
            mk = ProtectedAssetStore.fromHex(mkArg);
            if (mk.length != ProtectedAssetStore.KEY_LEN) {
                throw new IllegalArgumentException("MK must be 64 hex chars (32 bytes)");
            }
        }
        byte[] certSha256 = null;
        if (certArg != null && !certArg.isEmpty() && !"none".equalsIgnoreCase(certArg)) {
            certSha256 = ProtectedAssetStore.fromHex(certArg);
            if (certSha256.length != ProtectedAssetStore.KEY_LEN) {
                throw new IllegalArgumentException("cert SHA-256 must be 64 hex chars (32 bytes)");
            }
        }
        byte[] envBaseline = ProtectedAssetStore.cleanEnvFactor();

        List<Path> files = new ArrayList<>();
        collectFiles(srcDir, files);
        Collections.sort(files);

        StringBuilder manifest = new StringBuilder();
        manifest.append("{\n");
        manifest.append("  \"schema\": \"minime-asset-manifest-v2\",\n");
        manifest.append("  \"cert_bound\": ").append(certSha256 != null).append(",\n");
        manifest.append("  \"env_baseline\": \"").append(ProtectedAssetStore.toHex(envBaseline)).append("\",\n");
        manifest.append("  \"assets\": [\n");

        int encCount = 0;
        int plainCount = 0;
        for (int i = 0; i < files.size(); i++) {
            Path src = files.get(i);
            String rel = srcDir.relativize(src).toString().replace(File.separatorChar, '/');
            byte[] plain = Files.readAllBytes(src);
            String plainSha = ProtectedAssetStore.sha256Hex(new ByteArrayInputStream(plain));
            boolean encrypt = PROPRIETARY_ASSETS.contains(rel);

            String packedRel = encrypt ? (rel + ".menc") : rel;
            Path dst = dstDir.resolve(packedRel);
            Files.createDirectories(dst.getParent());

            if (encrypt) {
                try (FileOutputStream fos = new FileOutputStream(dst.toFile())) {
                    ProtectedAssetStore.encryptV2(plain, fos, rel, mk, certSha256, envBaseline,
                            ProtectedAssetStore.DEFAULT_CHUNK_SIZE, rng);
                }
                encCount++;
            } else {
                Files.write(dst, plain);
                plainCount++;
            }
            long packedSize = Files.size(dst);

            manifest.append("    {");
            manifest.append("\"name\": \"").append(rel).append("\", ");
            manifest.append("\"packed\": \"").append(packedRel).append("\", ");
            manifest.append("\"mode\": \"").append(encrypt ? "menc-v2" : "plaintext").append("\", ");
            manifest.append("\"plain_size\": ").append(plain.length).append(", ");
            manifest.append("\"packed_size\": ").append(packedSize).append(", ");
            manifest.append("\"sha256\": \"").append(plainSha).append("\"");
            manifest.append(i + 1 < files.size() ? "},\n" : "}\n");
        }
        manifest.append("  ]\n}\n");

        Path manifestPath = dstDir.resolve("asset_manifest.json");
        Files.createDirectories(manifestPath.getParent());
        Files.write(manifestPath, manifest.toString().getBytes(StandardCharsets.UTF_8));

        emitCHeaderV2(outHeader, mk, rng);
        System.out.println("  MENC-Seal v2 packed: " + encCount + " proprietary (.menc), "
                + plainCount + " open-licensed (plaintext + SHA-256 manifest), cert_bound="
                + (certSha256 != null));
    }

    private static void collectFiles(Path dir, List<Path> out) throws IOException {
        File[] list = dir.toFile().listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.getName().equals(".DS_Store")) continue;
            if (f.isDirectory()) collectFiles(f.toPath(), out);
            else if (f.isFile()) out.add(f.toPath());
        }
    }

    private static int rotl8(int v, int r) {
        r &= 7;
        v &= 0xFF;
        return (r == 0) ? v : (((v << r) | (v >>> (8 - r))) & 0xFF);
    }

    /**
     * Generates per-build randomized, permuted 3-share MK header for native C:
     *   - Random permutation perm[0..31] mapping loop slot i -> mk[perm[i]]
     *   - Share A: random-multiplier LCG (mul = 4k+1, odd inc, odd seed)
     *   - Share B: xorshift32 (non-zero seed) + random bit rotation (1..7)
     *   - Share C: Weyl sequence (odd step) + SplitMix32 avalanche
     *   - Final salt XOR + randomized declaration order interleaved with decoy arrays
     */
    private static void emitCHeaderV2(Path outHeader, byte[] mk, SecureRandom rng) throws IOException {
        List<Integer> permList = new ArrayList<>(32);
        for (int i = 0; i < 32; i++) permList.add(i);
        Collections.shuffle(permList, rng);
        byte[] perm = new byte[32];
        for (int i = 0; i < 32; i++) perm[i] = (byte) (int) permList.get(i);

        byte[] sa = new byte[32];
        byte[] sb = new byte[32];
        byte[] sc = new byte[32];
        byte[] finalSalt = new byte[32];
        rng.nextBytes(sa);
        rng.nextBytes(sb);
        rng.nextBytes(finalSalt);
        for (int i = 0; i < 32; i++) {
            int pos = perm[i] & 0xFF;
            sc[i] = (byte) (mk[pos] ^ sa[i] ^ sb[i] ^ finalSalt[i]);
        }

        // Share A: full-period LCG (mul % 4 == 1, inc odd)
        int aMul = (rng.nextInt() & ~3) | 1;
        if (aMul == 1) aMul = 1664525;
        int aInc = rng.nextInt() | 1;
        int aSeed = rng.nextInt() | 1;
        byte[] encA = new byte[32];
        int stA = aSeed;
        for (int i = 0; i < 32; i++) {
            stA = stA * aMul + aInc;
            encA[i] = (byte) (sa[i] ^ ((stA >>> 24) & 0xFF));
        }

        // Share B: xorshift32 (non-zero seed) + bit rotate
        int bSeed = rng.nextInt();
        if (bSeed == 0) bSeed = 0x24635342;
        int bRot = 1 + rng.nextInt(7);
        byte[] encB = new byte[32];
        int stB = bSeed;
        for (int i = 0; i < 32; i++) {
            stB ^= (stB << 13);
            stB ^= (stB >>> 17);
            stB ^= (stB << 5);
            int xored = (sb[i] ^ ((stB >>> 16) & 0xFF)) & 0xFF;
            // C unpacker applies rotr8(MENC_SHARE_B[i], MENC_B_ROT) ^ mask
            // So store rotl8(sb[i] ^ mask, bRot) -> rotr8 restores sb[i] ^ mask
            encB[i] = (byte) rotl8(xored, bRot);
        }

        // Share C: Weyl sequence + SplitMix32 avalanche
        int cSeed = rng.nextInt() | 1;
        int cStep = (rng.nextInt() | 1) ^ 0x9e3779b9;
        if ((cStep & 1) == 0) cStep |= 1;
        byte[] encC = new byte[32];
        int stC = cSeed;
        for (int i = 0; i < 32; i++) {
            stC += cStep;
            int z = stC;
            z = (z ^ (z >>> 16)) * 0x85ebca6b;
            z = (z ^ (z >>> 13)) * 0xc2b2ae35;
            z ^= (z >>> 16);
            encC[i] = (byte) (sc[i] ^ (z & 0xFF));
        }

        // Decoy buffers & randomized declaration order in .rodata
        byte[] decoy0 = new byte[32 + rng.nextInt(33)];
        byte[] decoy1 = new byte[32 + rng.nextInt(33)];
        rng.nextBytes(decoy0);
        rng.nextBytes(decoy1);

        List<String> blocks = new ArrayList<>();
        blocks.add(formatByteArray("MENC_SHARE_A", encA, false));
        blocks.add(formatByteArray("MENC_SHARE_B", encB, false));
        blocks.add(formatByteArray("MENC_SHARE_C", encC, false));
        blocks.add(formatByteArray("MENC_PERM", perm, false));
        blocks.add(formatByteArray("MENC_FINAL_SALT", finalSalt, false));
        blocks.add(formatByteArray("MENC_DECOY_0", decoy0, true));
        blocks.add(formatByteArray("MENC_DECOY_1", decoy1, true));
        Collections.shuffle(blocks, rng);

        StringBuilder h = new StringBuilder();
        h.append("/* Auto-generated per-build MENC-Seal v2 randomized fragments — DO NOT COMMIT. */\n");
        h.append("#ifndef MINIIME_MENC_FRAGMENTS_H\n");
        h.append("#define MINIIME_MENC_FRAGMENTS_H\n");
        h.append("#include <stdint.h>\n");
        h.append(String.format("#define MENC_A_MUL  0x%08xu\n", aMul));
        h.append(String.format("#define MENC_A_INC  0x%08xu\n", aInc));
        h.append(String.format("#define MENC_A_SEED 0x%08xu\n", aSeed));
        h.append(String.format("#define MENC_B_SEED 0x%08xu\n", bSeed));
        h.append(String.format("#define MENC_B_ROT  %du\n", bRot));
        h.append(String.format("#define MENC_C_SEED 0x%08xu\n", cSeed));
        h.append(String.format("#define MENC_C_STEP 0x%08xu\n", cStep));
        for (String blk : blocks) h.append(blk);
        h.append("#endif\n");

        if (outHeader.getParent() != null) Files.createDirectories(outHeader.getParent());
        Files.write(outHeader, h.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String formatByteArray(String name, byte[] bytes, boolean keepUsed) {
        StringBuilder sb = new StringBuilder();
        sb.append("static const uint8_t ");
        if (keepUsed) sb.append("__attribute__((used)) ");
        sb.append(name).append("[").append(bytes.length).append("] = {");
        for (int i = 0; i < bytes.length; i++) {
            if (i % 8 == 0) sb.append("\n    ");
            sb.append(String.format("0x%02xu", bytes[i] & 0xFF));
            if (i + 1 < bytes.length) sb.append(", ");
        }
        sb.append("\n};\n");
        return sb.toString();
    }
}
