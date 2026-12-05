import com.minime.ime.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Existing histories must not bypass corpus ranking for single characters. */
public final class CharacterRankingTest {
    private static int checks;
    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }
    private static void first(List<String> words, String target, String label) {
        check(!words.isEmpty() && words.get(0).equals(target), label + ": " + words);
    }
    private static List<Dict.Entry> characters(Dict dict, String key) {
        List<Dict.Entry> out = new ArrayList<>();
        for (Dict.Entry e : dict.exact(key, Dict.MODE_FULL))
            if (e.word.codePointCount(0, e.word.length()) == 1) out.add(e);
        out.sort((a, b) -> Integer.compare(b.freq, a.freq));
        return out;
    }
    private static List<String> texts(List<PinyinEngine.Prefix> prefixes) {
        List<String> out = new ArrayList<>();
        for (PinyinEngine.Prefix p : prefixes) out.add(p.word);
        return out;
    }
    private static void verifyLi(PinyinEngine engine, String label) {
        for (int mode : new int[]{Dict.MODE_FULL, Dict.MODE_T9}) {
            String raw = mode == Dict.MODE_FULL ? "li" : "54";
            for (int limit : new int[]{1, 3, 40, 160}) {
                first(engine.candidates(raw, limit, mode), "里", label + "/" + mode + "/" + limit);
                check("li".equals(engine.keyForCandidate("里")), "candidate retains reading");
            }
            first(engine.candidates(raw, 160, mode, Arrays.asList("li")), "里", "locked li");
            first(texts(engine.prefixAt(raw, raw.length(), mode, Arrays.asList("li"))),
                    "里", "selected boundary");
        }
        first(texts(engine.leadingCharacters("54", "li")), "里", "sidebar li");
        first(texts(engine.leadingCharacters("5424", "li")), "里", "sidebar li with remainder");
    }
    public static void main(String[] args) throws Exception {
        Dict dict = new Dict(); dict.load(new FileInputStream(args[0]));
        PinyinEngine engine = new PinyinEngine(dict);
        verifyLi(engine, "fresh");
        Path dir = Files.createTempDirectory("minime-character-ranking");
        try {
            // Reproduce the complaint: forty other li characters, then 理 last.
            UserLexicon memory = new UserLexicon(dir.toFile());
            int n = 0;
            for (Dict.Entry e : characters(dict, "li")) {
                if (e.word.equals("里") || e.word.equals("理")) continue;
                memory.learn(e.word, e.key);
                if (++n == 40) break;
            }
            check(n == 40, "stress history contains forty alternatives");
            memory.learn("理", "li"); memory.flush();
            UserLexicon reloaded = new UserLexicon(dir.toFile()); reloaded.load();
            engine.setUserLexicon(reloaded);
            verifyLi(engine, "41 persisted selections");
            check(reloaded.count("理") == 1, "do not erase history");

            // Upgrade coverage: old two/three columns, current four columns,
            // and a count at the storage ceiling. No data migration required.
            for (int columns : new int[]{2, 3, 4}) {
                String row = "理\t9999" + (columns >= 3 ? "\tli" : "")
                        + (columns == 4 ? "\t999999" : "");
                Files.write(dir.resolve("userdict.tsv"), Arrays.asList(row), StandardCharsets.UTF_8);
                reloaded.load(); verifyLi(engine, columns + "-column history");
                check(reloaded.count("理") == 9999, "old count remains intact");
            }

            // Corpus-driven batch: all much rarer homophones get maximum
            // learning. The highest-frequency exact character must still win.
            // Derive both target and competitors from data, not named overrides.
            String[] syllables = {"li", "de", "shi", "wo", "ni", "ta", "zai", "le",
                    "you", "bu", "ren", "yi", "dao", "shang", "xia", "lai", "qu",
                    "hao", "he", "kan", "yao", "hui", "jia", "tian", "xiang",
                    "shuo", "ge", "dui", "na", "mei"};
            for (String key : syllables) {
                List<Dict.Entry> entries = characters(dict, key);
                check(!entries.isEmpty(), "corpus characters for " + key);
                Dict.Entry top = entries.get(0);
                List<String> rows = new ArrayList<>();
                int order = 0;
                for (Dict.Entry e : entries)
                    if (e.freq >= 64 && (long)e.freq * 3 < top.freq)
                        rows.add(e.word + "\t9999\t" + key + "\t" + (++order));
                check(!rows.isEmpty(), "rarer competitors for " + key);
                Files.write(dir.resolve("userdict.tsv"), rows, StandardCharsets.UTF_8);
                reloaded.load();
                for (int mode : new int[]{Dict.MODE_FULL, Dict.MODE_T9}) {
                    String raw = mode == Dict.MODE_T9 ? Dict.digitsOf(key) : key;
                    List<String> result = texts(engine.prefixAt(raw, raw.length(), mode, Arrays.asList(key)));
                    first(result, top.word, key + " maximum learning of " + rows.size() + " rare characters");
                }
                first(texts(engine.leadingCharacters(Dict.digitsOf(key), key)), top.word, "sidebar " + key);
            }
            // Learning still improves rank without overriding the common top.
            reloaded.clear();
            engine.setUserLexicon(null);
            List<String> before = texts(engine.leadingCharacters("54", "li"));
            reloaded.learn("理", "li"); engine.setUserLexicon(reloaded);
            List<String> after = texts(engine.leadingCharacters("54", "li"));
            check(after.indexOf("理") < before.indexOf("理"), "bounded learning still improves rank");

            // v1.40.0: personal single-char & word-constituent-char boosting ("yu" -> "昱")
            reloaded.clear();
            engine.setUserLexicon(null);
            List<String> yuFresh = engine.candidates("yu", 160, Dict.MODE_FULL);
            int yuBaseRank = yuFresh.indexOf("昱");
            check(yuBaseRank >= 40, "昱 starts deep in fresh yu list (rank=" + yuBaseRank + ")");
            check("与".equals(yuFresh.get(0)), "fresh yu #1 is 与");

            // (a) Using multi-char words containing "昱" lifts "昱" noticeably forward
            reloaded.learn("昱辰", "yuchen");
            reloaded.learn("明昱", "mingyu");
            reloaded.flush();
            reloaded.load();
            engine.setUserLexicon(reloaded);
            List<String> yuFromWords = engine.candidates("yu", 160, Dict.MODE_FULL);
            int yuWordRank = yuFromWords.indexOf("昱");
            check(reloaded.charFromWordCount("昱") == 2, "charFromWordCount persists across reload");
            check(reloaded.isPersonalFrequent("昱"), "word-reinforced char qualifies for frequent hint");
            check(yuWordRank >= 0 && yuWordRank < 30 && yuWordRank < yuBaseRank,
                    "word-constituent char 昱 moves forward (" + yuBaseRank + " -> " + yuWordRank + ")");
            check("与".equals(yuFromWords.get(0)), "yu #1 remains 与 after word learning");

            // (b) Selecting "昱" directly multiple times lifts it into Page 1 (top-12)
            for (int i = 0; i < 3; i++) reloaded.learn("昱", "yu");
            List<String> yuDirect = engine.candidates("yu", 160, Dict.MODE_FULL);
            int yuDirectRank = yuDirect.indexOf("昱");
            check(yuDirectRank >= 0 && yuDirectRank < 12 && yuDirectRank < yuWordRank,
                    "repeated direct selection lifts 昱 into top-12 (" + yuWordRank + " -> " + yuDirectRank + ")");
            check("与".equals(yuDirect.get(0)), "yu #1 still remains 与 even after repeated 昱 selections");

            // (c) Single direct selection of a char immediately qualifies for frequent hint,
            // while multi-char words require >= 2 selections to avoid noisy flashing.
            UserLexicon singleCheck = new UserLexicon(Files.createTempDirectory("minime-hint-thresh").toFile());
            singleCheck.learn("昱", "yu");
            check(singleCheck.isPersonalFrequent("昱"), "1x direct single-char selection qualifies for hint");
            singleCheck.learn("测试词", "ceshici");
            check(!singleCheck.isPersonalFrequent("测试词"), "1x multi-char word does not spam hint");
            singleCheck.learn("测试词", "ceshici");
            check(singleCheck.isPersonalFrequent("测试词"), "2x multi-char word qualifies for hint");

            // (d) Undo rollback restores charFromWordCount cleanly
            UserLexicon.LearnReceipt rec = reloaded.learnCommit(
                    "昱辉", "yuhui", "", "", "", true, false, false, null, null);
            check(reloaded.charFromWordCount("昱") == 3, "learnCommit increments charFromWordCount");
            reloaded.rollback(rec);
            check(reloaded.charFromWordCount("昱") == 2, "rollback restores charFromWordCount");
        } finally {
            for (File f : dir.toFile().listFiles()) f.delete();
            Files.deleteIfExists(dir);
        }
        System.out.println("CharacterRankingTest PASS: " + checks + " checks");
    }
}
