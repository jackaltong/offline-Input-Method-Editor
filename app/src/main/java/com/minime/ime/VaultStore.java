package com.minime.ime;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Encrypted local vault storage using two-tier envelope AES-256-GCM:
 *   - KEK (Key Encryption Key) lives in Android Keystore hardware, gated by BiometricPrompt CryptoObject.
 *   - DEK (32-byte Data Encryption Key) is wrapped by KEK into {@code vault.key}.
 *   - Records are serialized as UTF-8 JSON and encrypted with DEK + fresh 12-byte random IV into {@code vault.enc}.
 *
 * Pure-Java crypto & serialization layer (zero third-party dependencies, fully JVM unit-testable).
 */
public final class VaultStore {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final byte[] DATA_MAGIC = {'M', 'V', 'T', '1'};
    private static final byte[] KEY_MAGIC = {'M', 'V', 'K', '1'};
    private static final byte[] DATA_AAD = "MiniIME-Vault-Data-v1".getBytes(UTF8);
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;
    public static final int DEK_LEN = 32;

    public static final String DATA_FILE = AppStrings.VAULT_DATA_FILE;
    public static final String KEY_FILE = "vault.key";

    private static final SecureRandom RNG = new SecureRandom();

    public static final class Record {
        public String id;
        public String channel;
        public String account;
        public String password;
        public String hint;
        public String memo;
        public String customText;
        public long updatedAt;

        public Record() {
            this.id = UUID.randomUUID().toString();
            this.channel = "";
            this.account = "";
            this.password = "";
            this.hint = "";
            this.memo = "";
            this.customText = "";
            this.updatedAt = System.currentTimeMillis();
        }

        public Record(String id, String channel, String account, String password,
                      String hint, String memo, String customText, long updatedAt) {
            this.id = (id == null || id.isEmpty()) ? UUID.randomUUID().toString() : id;
            this.channel = nn(channel);
            this.account = nn(account);
            this.password = nn(password);
            this.hint = nn(hint);
            this.memo = nn(memo);
            this.customText = nn(customText);
            this.updatedAt = updatedAt;
        }

        /** At least one of the 6 fields must contain non-whitespace text. */
        public boolean hasAnyContent() {
            return !channel.trim().isEmpty()
                    || !account.trim().isEmpty()
                    || !password.trim().isEmpty()
                    || !hint.trim().isEmpty()
                    || !memo.trim().isEmpty()
                    || !customText.trim().isEmpty();
        }

        /** Primary display title for list cards. */
        public String displayTitle() {
            if (!channel.trim().isEmpty()) return channel.trim();
            if (!account.trim().isEmpty()) return account.trim();
            if (!hint.trim().isEmpty()) return hint.trim();
            if (!memo.trim().isEmpty()) return memo.trim();
            if (!customText.trim().isEmpty()) return customText.trim();
            return "未命名密码项";
        }

        /** Case-insensitive search across non-password fields. */
        public boolean matches(String query) {
            if (query == null || query.trim().isEmpty()) return true;
            String q = query.trim().toLowerCase(Locale.ROOT);
            return channel.toLowerCase(Locale.ROOT).contains(q)
                    || account.toLowerCase(Locale.ROOT).contains(q)
                    || hint.toLowerCase(Locale.ROOT).contains(q)
                    || memo.toLowerCase(Locale.ROOT).contains(q)
                    || customText.toLowerCase(Locale.ROOT).contains(q);
        }

        public void clear() {
            channel = "";
            account = "";
            password = "";
            hint = "";
            memo = "";
            customText = "";
        }

        private static String nn(String s) {
            return s == null ? "" : s;
        }
    }

    private final File dir;

    public VaultStore(File dir) {
        this.dir = dir;
    }

    public File keyFile() { return new File(dir, KEY_FILE); }
    public File dataFile() { return new File(dir, DATA_FILE); }
    public boolean hasWrappedKey() { return keyFile().isFile() && keyFile().length() > 8; }

    public static byte[] generateDek() {
        byte[] dek = new byte[DEK_LEN];
        RNG.nextBytes(dek);
        return dek;
    }

    public static void wipe(byte[] buf) {
        if (buf != null) Arrays.fill(buf, (byte) 0);
    }

    /** Wraps raw 32-byte DEK using an already-authenticated AES/GCM/NoPadding encrypt Cipher. */
    public void saveWrappedKey(Cipher kekEncryptCipher, byte[] dek) throws IOException, GeneralSecurityException {
        if (dek == null || dek.length != DEK_LEN) throw new IllegalArgumentException("bad DEK length");
        byte[] iv = kekEncryptCipher.getIV();
        if (iv == null || iv.length == 0 || iv.length > 64) throw new GeneralSecurityException("missing KEK IV");
        byte[] wrapped = kekEncryptCipher.doFinal(dek);
        ByteArrayOutputStream out = new ByteArrayOutputStream(5 + iv.length + wrapped.length);
        out.write(KEY_MAGIC);
        out.write(iv.length);
        out.write(iv);
        out.write(wrapped);
        writeAtomic(keyFile(), out.toByteArray());
    }

    /** Reads the IV stored alongside the wrapped DEK so callers can init the Keystore decrypt Cipher. */
    public byte[] readWrappedKeyIv() throws IOException {
        byte[] raw = readAll(keyFile());
        if (raw.length < 6 || !hasMagic(raw, KEY_MAGIC)) throw new IOException("corrupt vault key");
        int ivLen = raw[4] & 0xFF;
        if (ivLen == 0 || 5 + ivLen >= raw.length) throw new IOException("bad vault key IV");
        return Arrays.copyOfRange(raw, 5, 5 + ivLen);
    }

    /** Unwraps the 32-byte DEK using an already-authenticated AES/GCM/NoPadding decrypt Cipher. */
    public byte[] unwrapKey(Cipher kekDecryptCipher) throws IOException, GeneralSecurityException {
        byte[] raw = readAll(keyFile());
        if (raw.length < 6 || !hasMagic(raw, KEY_MAGIC)) throw new IOException("corrupt vault key");
        int ivLen = raw[4] & 0xFF;
        if (ivLen == 0 || 5 + ivLen >= raw.length) throw new IOException("bad vault key IV");
        byte[] dek = kekDecryptCipher.doFinal(raw, 5 + ivLen, raw.length - 5 - ivLen);
        if (dek.length != DEK_LEN) {
            wipe(dek);
            throw new GeneralSecurityException("unexpected DEK length");
        }
        return dek;
    }

    /** Encrypts and atomically writes all valid records using DEK + fresh random 12-byte GCM IV. */
    public void saveRecords(byte[] dek, List<Record> records) throws IOException, GeneralSecurityException {
        if (dek == null || dek.length != DEK_LEN) throw new IllegalArgumentException("bad DEK");
        List<Record> valid = new ArrayList<Record>();
        if (records != null) {
            for (Record r : records) {
                if (r != null && r.hasAnyContent()) valid.add(r);
            }
        }
        byte[] plain = serialize(valid).getBytes(UTF8);
        try {
            byte[] iv = new byte[GCM_IV_LEN];
            RNG.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(AppStrings.CIPHER_AES_GCM);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(dek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
            cipher.updateAAD(DATA_AAD);
            byte[] ct = cipher.doFinal(plain);
            ByteArrayOutputStream out = new ByteArrayOutputStream(DATA_MAGIC.length + iv.length + ct.length);
            out.write(DATA_MAGIC);
            out.write(iv);
            out.write(ct);
            writeAtomic(dataFile(), out.toByteArray());
        } finally {
            wipe(plain);
        }
    }

    /** Decrypts and parses all stored records; returns empty list if no data file exists yet. */
    public List<Record> loadRecords(byte[] dek) throws IOException, GeneralSecurityException {
        if (dek == null || dek.length != DEK_LEN) throw new IllegalArgumentException("bad DEK");
        File f = dataFile();
        if (!f.isFile()) return new ArrayList<Record>();
        byte[] raw = readAll(f);
        if (raw.length <= DATA_MAGIC.length + GCM_IV_LEN + 16 || !hasMagic(raw, DATA_MAGIC)) {
            throw new IOException("corrupt vault data");
        }
        byte[] iv = Arrays.copyOfRange(raw, DATA_MAGIC.length, DATA_MAGIC.length + GCM_IV_LEN);
        Cipher cipher = Cipher.getInstance(AppStrings.CIPHER_AES_GCM);
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(dek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        cipher.updateAAD(DATA_AAD);
        byte[] plain = cipher.doFinal(raw, DATA_MAGIC.length + GCM_IV_LEN,
                raw.length - DATA_MAGIC.length - GCM_IV_LEN);
        try {
            return parse(new String(plain, UTF8));
        } finally {
            wipe(plain);
        }
    }

    // --------------------------------------------------- minimal strict JSON

    static String serialize(List<Record> records) {
        StringBuilder sb = new StringBuilder(256);
        sb.append('[');
        for (int i = 0; i < records.size(); i++) {
            Record r = records.get(i);
            if (i > 0) sb.append(',');
            sb.append('{');
            appendField(sb, "id", r.id, false);
            appendField(sb, "c", r.channel, true);
            appendField(sb, "a", r.account, true);
            appendField(sb, "p", r.password, true);
            appendField(sb, "h", r.hint, true);
            appendField(sb, "m", r.memo, true);
            appendField(sb, "x", r.customText, true);
            sb.append(",\"t\":").append(r.updatedAt);
            sb.append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    private static void appendField(StringBuilder sb, String key, String val, boolean comma) {
        if (comma) sb.append(',');
        sb.append('"').append(key).append("\":");
        appendJsonString(sb, val == null ? "" : val);
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    static List<Record> parse(String json) throws IOException {
        JsonParser p = new JsonParser(json);
        return p.parseList();
    }

    private static final class JsonParser {
        private final String s;
        private int i;
        JsonParser(String s) { this.s = s == null ? "" : s; }

        private void ws() {
            while (i < s.length() && s.charAt(i) <= ' ') i++;
        }

        private void expect(char ch) throws IOException {
            ws();
            if (i >= s.length() || s.charAt(i) != ch) throw new IOException("expected " + ch);
            i++;
        }

        List<Record> parseList() throws IOException {
            List<Record> out = new ArrayList<Record>();
            expect('[');
            ws();
            if (i < s.length() && s.charAt(i) == ']') { i++; return out; }
            while (true) {
                out.add(parseRecord());
                ws();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                expect(']');
                break;
            }
            return out;
        }

        private Record parseRecord() throws IOException {
            expect('{');
            String id = "", c = "", a = "", p = "", h = "", m = "", x = "";
            long t = 0;
            ws();
            if (i < s.length() && s.charAt(i) == '}') { i++; return new Record(id, c, a, p, h, m, x, t); }
            while (true) {
                String k = parseString();
                expect(':');
                ws();
                if ("t".equals(k)) {
                    t = parseLong();
                } else {
                    String v = parseString();
                    if ("id".equals(k)) id = v;
                    else if ("c".equals(k)) c = v;
                    else if ("a".equals(k)) a = v;
                    else if ("p".equals(k)) p = v;
                    else if ("h".equals(k)) h = v;
                    else if ("m".equals(k)) m = v;
                    else if ("x".equals(k)) x = v;
                }
                ws();
                if (i < s.length() && s.charAt(i) == ',') { i++; continue; }
                expect('}');
                break;
            }
            return new Record(id, c, a, p, h, m, x, t);
        }

        private String parseString() throws IOException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char ch = s.charAt(i++);
                if (ch == '"') return sb.toString();
                if (ch == '\\') {
                    if (i >= s.length()) throw new IOException("unterminated escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (i + 4 > s.length()) throw new IOException("short unicode escape");
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                            break;
                        default: sb.append(e); break;
                    }
                } else {
                    sb.append(ch);
                }
            }
            throw new IOException("unterminated string");
        }

        private long parseLong() throws IOException {
            ws();
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            if (i == start) throw new IOException("bad number");
            return Long.parseLong(s.substring(start, i));
        }
    }

    // -------------------------------------------------------- atomic file IO

    private static boolean hasMagic(byte[] data, byte[] magic) {
        if (data.length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) if (data[i] != magic[i]) return false;
        return true;
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(64, f.length()));
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static void writeAtomic(File target, byte[] data) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.flush();
            out.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            if (target.exists() && target.delete() && tmp.renameTo(target)) return;
            tmp.delete();
            throw new IOException("atomic rename failed: " + target);
        }
    }
}
