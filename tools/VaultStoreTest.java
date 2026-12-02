import com.minime.ime.VaultStore;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Unit tests for MiniIME 1.29.0 encrypted local vault (two-tier AES-256-GCM + 6 optional fields). */
public final class VaultStoreTest {
    private static int checks;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + name);
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("minime-vault-test");
        VaultStore store = new VaultStore(tmp.toFile());

        // 1. Optional-field validation (at least 1 of 6 required)
        VaultStore.Record empty = new VaultStore.Record("id0", "  ", "", "\t", "", " \n ", "", 1L);
        check("all-blank record rejected", !empty.hasAnyContent());
        check("channel-only valid", new VaultStore.Record("1", "银行", "", "", "", "", "", 1L).hasAnyContent());
        check("account-only valid", new VaultStore.Record("2", "", "user@ex.com", "", "", "", "", 1L).hasAnyContent());
        check("password-only valid", new VaultStore.Record("3", "", "", "P@ss!", "", "", "", 1L).hasAnyContent());
        check("hint-only valid", new VaultStore.Record("4", "", "", "", "生日后四位", "", "", 1L).hasAnyContent());
        check("memo-only valid", new VaultStore.Record("5", "", "", "", "", "备用卡", "", 1L).hasAnyContent());
        check("customText-only valid", new VaultStore.Record("6", "", "", "", "", "", "恢复码-ABCD", 1L).hasAnyContent());

        // 2. Two-tier KEK -> DEK envelope wrap & unwrap
        byte[] kekBytes = new byte[32];
        new SecureRandom().nextBytes(kekBytes);
        SecretKeySpec kek = new SecretKeySpec(kekBytes, "AES");
        byte[] dek = VaultStore.generateDek();
        check("DEK length 32", dek.length == 32);

        Cipher encKek = Cipher.getInstance("AES/GCM/NoPadding");
        encKek.init(Cipher.ENCRYPT_MODE, kek);
        store.saveWrappedKey(encKek, dek);
        check("wrapped key file exists", store.hasWrappedKey());

        byte[] iv = store.readWrappedKeyIv();
        Cipher decKek = Cipher.getInstance("AES/GCM/NoPadding");
        decKek.init(Cipher.DECRYPT_MODE, kek, new GCMParameterSpec(128, iv));
        byte[] unwrapped = store.unwrapKey(decKek);
        check("unwrapped DEK equals original DEK", Arrays.equals(dek, unwrapped));

        // 3. Record encryption, special chars, JSON escaping, and ciphertext opacity
        List<VaultStore.Record> list = new ArrayList<VaultStore.Record>();
        list.add(empty); // must be skipped automatically
        list.add(new VaultStore.Record("r1", "招商银行", "13800138000", "SuperSecretPass!\"\\2026",
                "第一只宠物", "分行：北京\n第二行", "{\"code\":\"A\\B\"}", 1700000001L));
        list.add(new VaultStore.Record("r2", "", "", "", "", "", "仅填自定义文本也合法", 1700000002L));
        store.saveRecords(unwrapped, list);

        byte[] rawEnc1 = Files.readAllBytes(store.dataFile().toPath());
        String rawStr = new String(rawEnc1, StandardCharsets.ISO_8859_1);
        check("plaintext password not in ciphertext", !rawStr.contains("SuperSecretPass"));
        check("plaintext account not in ciphertext", !rawStr.contains("13800138000"));

        // Saving again must generate a fresh random IV and different ciphertext
        store.saveRecords(unwrapped, list);
        byte[] rawEnc2 = Files.readAllBytes(store.dataFile().toPath());
        check("fresh random IV on every save", !Arrays.equals(rawEnc1, rawEnc2));

        // 4. Reload & verify exact round-trip + search semantics
        List<VaultStore.Record> loaded = store.loadRecords(unwrapped);
        check("empty record filtered, 2 valid records loaded", loaded.size() == 2);
        VaultStore.Record r1 = loaded.get(0);
        check("r1 channel", "招商银行".equals(r1.channel));
        check("r1 password escapes preserved", "SuperSecretPass!\"\\2026".equals(r1.password));
        check("r1 memo newline preserved", "分行：北京\n第二行".equals(r1.memo));
        check("r1 customText JSON preserved", "{\"code\":\"A\\B\"}".equals(r1.customText));
        check("r2 single-field record preserved", "仅填自定义文本也合法".equals(loaded.get(1).customText));
        check("search matches channel", r1.matches("招商"));
        check("search matches customText", loaded.get(1).matches("自定义"));
        check("search does not leak password", !r1.matches("SuperSecretPass"));

        // 5. Wrong DEK & tampered ciphertext must fail authentication tag
        byte[] wrongDek = VaultStore.generateDek();
        boolean wrongFailed = false;
        try { store.loadRecords(wrongDek); } catch (AEADBadTagException e) { wrongFailed = true; }
        check("wrong DEK rejected by GCM tag", wrongFailed);

        byte[] tampered = Arrays.copyOf(rawEnc2, rawEnc2.length);
        tampered[tampered.length - 1] ^= 0x01;
        Files.write(store.dataFile().toPath(), tampered);
        boolean tamperFailed = false;
        try { store.loadRecords(unwrapped); } catch (AEADBadTagException e) { tamperFailed = true; }
        check("tampered ciphertext rejected by GCM tag", tamperFailed);

        // 6. Memory wipe check
        VaultStore.wipe(unwrapped);
        boolean allZero = true;
        for (byte b : unwrapped) if (b != 0) allZero = false;
        check("DEK wiped to all zeros", allZero);

        for (File f : tmp.toFile().listFiles()) f.delete();
        Files.deleteIfExists(tmp);
        System.out.println("VaultStoreTest PASS: " + checks + " checks");
    }
}
