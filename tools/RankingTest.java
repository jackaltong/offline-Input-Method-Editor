import com.minime.ime.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Ranking acceptance including polyphonic words, ambiguity and personal choice. */
public final class RankingTest {
    private static int checks;
    private static void check(boolean result, String message) {
        checks++;
        if (!result) throw new AssertionError(message);
    }
    private static PinyinEngine load(String path) throws Exception {
        Dict dict = new Dict(); dict.load(new FileInputStream(path));
        return new PinyinEngine(dict);
    }
    public static void main(String[] args) throws Exception {
        PinyinEngine engine = load(args[0]);
        String[][] first = {{"快来","kuailai"}, {"快走","kuaizou"}, {"快看","kuaikan"},
                {"来吧","laiba"}, {"走吧","zouba"}, {"等下","dengxia"},
                {"会计","kuaiji"}, {"银行","yinhang"}, {"重庆","chongqing"},
                {"你好","nihao"}, {"北大","beida"}, {"迭代","diedai"}};
        for (int mode : new int[]{Dict.MODE_FULL, Dict.MODE_T9}) for (String[] pair : first) {
            String raw = mode == Dict.MODE_T9 ? Dict.digitsOf(pair[1]) : pair[1];
            List<String> words = engine.candidates(raw, 20, mode);
            check(!words.isEmpty() && words.get(0).equals(pair[0]), pair[1] + ": " + words);
            check(pair[1].equals(engine.keyForCandidate(pair[0])), "Reading changed: " + pair[0]);
        }
        List<String> ambiguous = engine.candidatesT9("5824524", 40);
        check(ambiguous.contains("快开"), "Keep legitimate same-code alternatives");
        engine.candidates("582454", 40, Dict.MODE_T9, Arrays.asList("kuai"));
        check("kuaiji".equals(engine.keyForCandidate("会计")), "Manual polyphonic reading still works");
        Path folder = Files.createTempDirectory("minime-ranking-learning");
        try {
            UserLexicon memory = new UserLexicon(folder.toFile());
            memory.learn("快开", "kuaikai"); engine.setUserLexicon(memory);
            check(engine.candidatesT9("5824524", 12).get(0).equals("快开"), "Explicit choice overrides corpus");
        } finally {
            for (File file : folder.toFile().listFiles()) file.delete();
            Files.deleteIfExists(folder);
            engine.setUserLexicon(null);
        }
        System.out.println("RankingTest PASS: " + checks + " checks");
        // Optional observational comparison. This set includes the unchanged
        // acceptance list and editorial phrases; it is not an independent corpus.
        if (args.length < 5) return;
        PinyinEngine before = load(args[1]);
        LinkedHashMap<String, String> cases = new LinkedHashMap<>();
        for (String path : new String[]{args[2], args[3]})
            for (String line : Files.readAllLines(Paths.get(path), StandardCharsets.UTF_8)) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] row = line.split("\t");
                if (row[2].equals("floor") || row[2].equals("cap")) cases.put(row[0], row[1]);
                else cases.put(row[1], row[2]);
            }
        try (PrintWriter out = new PrintWriter(args[4], "UTF-8")) {
            out.println("词语\t拼音\t模式\t旧版排名\t新版排名\t旧版前五\t新版前五");
            for (Map.Entry<String, String> pair : cases.entrySet()) {
                for (int mode : new int[]{Dict.MODE_FULL, Dict.MODE_T9}) {
                    String raw = mode == Dict.MODE_T9 ? Dict.digitsOf(pair.getValue()) : pair.getValue();
                    List<String> old = before.candidates(raw, 20, mode);
                    List<String> next = engine.candidates(raw, 20, mode);
                    out.println(pair.getKey() + "\t" + pair.getValue() + "\t" + (mode == 0 ? "全拼" : "九键")
                            + "\t" + (old.indexOf(pair.getKey()) + 1) + "\t" + (next.indexOf(pair.getKey()) + 1)
                            + "\t" + old.subList(0, Math.min(5, old.size())) + "\t" + next.subList(0, Math.min(5, next.size())));
                }
            }
        }
    }
}
