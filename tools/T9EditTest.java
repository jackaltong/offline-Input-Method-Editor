import com.minime.ime.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Indel/transposition coverage, fallback gating and unchanged reading metadata. */
public final class T9EditTest {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private static Dict fixture(Object[]... rows) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeBytes("MIME1");
        out.writeInt(Integer.reverseBytes(rows.length));
        for (Object[] row : rows) {
            byte[] key = ((String)row[0]).getBytes("US-ASCII");
            byte[] word = ((String)row[1]).getBytes("UTF-8");
            out.writeByte(key.length); out.write(key);
            out.writeByte(word.length); out.write(word);
            out.writeInt(Integer.reverseBytes((Integer)row[2]));
        }
        Dict dict = new Dict(); dict.load(new ByteArrayInputStream(bytes.toByteArray())); return dict;
    }
    private static void recalled(PinyinEngine e, String raw) {
        List<String> result = e.candidatesT9(raw, 12);
        check(result.contains("你好"), "Not recovered: " + raw + " -> " + result);
        check("nihao".equals(e.keyForCandidate("你好")), "Wrong corrected reading: " + raw);
        check(result.size() == new HashSet<>(result).size(), "Duplicate variants: " + raw);
    }
    public static void main(String[] args) throws Exception {
        PinyinEngine e = new PinyinEngine(fixture(new Object[]{"nihao", "你好", 100000}));
        String raw = "64426";
        for (int i = 0; i < raw.length(); i++)
            recalled(e, raw.substring(0, i) + raw.substring(i + 1));
        for (int i = 0; i <= raw.length(); i++)
            for (char c = '2'; c <= '9'; c++)
                recalled(e, raw.substring(0, i) + c + raw.substring(i));
        for (int i = 0; i + 1 < raw.length(); i++)
            recalled(e, raw.substring(0, i) + raw.charAt(i + 1) + raw.charAt(i) + raw.substring(i + 2));
        check(!e.candidatesT9("626", 12).contains("你好"), "Do not edit very short input");
        check(!e.candidatesT9("622226", 12).contains("你好"), "Do not combine edits");
        check(e.candidates("nihoa", 12).contains("你好"),
                "Full-pinyin mode recovers adjacent QWERTY transposition (nihoa -> 你好)");
        check(!e.candidates("nxzqo", 12).contains("你好"),
                "Full-pinyin mode rejects unrelated multi-edit garbage");
        check(e.candidates("nhao", 12).contains("你好"),
                "Full-pinyin mode supports mixed jianpin+full-pinyin (n+hao -> 你好)");
        check(e.candidates("6426", 12, Dict.MODE_T9, Arrays.asList("ni")).contains("你好"),
                "Locked prefix preserves locked reading and still recovers unlocked suffix deletion");
        check(!e.candidates("6426", 12, Dict.MODE_T9, Arrays.asList("mi")).contains("你好"),
                "Locked prefix itself must never be edited");
        e = new PinyinEngine(fixture(new Object[]{"nhao", "稀词", 8},
                                    new Object[]{"nihao", "你好", 100000}));
        check(e.candidatesT9("6426", 12).get(0).equals("你好"), "Weak literal permits fallback");
        Path directory = Files.createTempDirectory("minime-edit-learned");
        UserLexicon learned = new UserLexicon(directory.toFile());
        learned.learn("稀词", "nhao"); e.setUserLexicon(learned);
        check(!e.candidatesT9("6426", 12).contains("你好"), "An explicit exact choice disables fallback");
        e = new PinyinEngine(fixture(new Object[]{"nhao", "原词", 100000},
                                    new Object[]{"nihao", "你好", 1000000}));
        check(!e.candidatesT9("6426", 12).contains("你好"), "Strong literal disables fallback");
        e = new PinyinEngine(fixture(new Object[]{"nhal", "替换", 1000000},
                                    new Object[]{"nihao", "你好", 100000}));
        check(e.candidatesT9("6426", 12).contains("你好"),
                "Other guesses do not gate out indels; all edits share the score pool");
        String longKey = "nihaonihaonihaonihaonihaonihaonihaonihaonihao";
        e = new PinyinEngine(fixture(new Object[]{longKey, "长词", 100000}));
        String tooLong = Dict.digitsOf(longKey);
        check(!e.candidatesT9(tooLong.substring(0, 20) + "7" + tooLong.substring(20), 12).contains("长词"),
                "Do not edit input exceeding 40 keys");
        if (args.length > 0) {
            Dict real = new Dict(); real.load(new FileInputStream(args[0]));
            e = new PinyinEngine(real);
            recalled(e, "6446"); recalled(e, "644426");
            for (String typed : new String[]{"487832", "74877832", "7487382"}) {
                check(e.candidatesT9(typed, 12).contains("输入法"), "Real dictionary edit: " + typed);
                check("shurufa".equals(e.keyForCandidate("输入法")), "Real reading: " + typed);
            }
            check(e.candidatesT9("64426", 12).get(0).equals("你好"), "Normal exact input retains first choice");
        }
        System.out.println("T9EditTest PASS: " + checks + " checks");
    }
}
