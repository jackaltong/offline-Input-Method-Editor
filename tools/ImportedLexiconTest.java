import com.minime.ime.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Every imported reading must be retrievable by both real dictionary indexes. */
public final class ImportedLexiconTest {
    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        dict.load(new FileInputStream(args[0]));
        Map<String, List<String[]>> adjustments = new HashMap<>();
        for (int source = 3; source < args.length; source++)
          for (String line : Files.readAllLines(Paths.get(args[source]), java.nio.charset.StandardCharsets.UTF_8)) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] row = line.split("\t");
            adjustments.computeIfAbsent(row[0] + "\t" + row[1], k -> new ArrayList<>()).add(row);
        }
        int count = 0;
        for (int source = 1; source < Math.min(3, args.length); source++) {
            try (BufferedReader reader = Files.newBufferedReader(Paths.get(args[source]), java.nio.charset.StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    String[] row = line.split("\t");
                    int expected = Integer.parseInt(row[2]);
                    for (String[] adjustment : adjustments.getOrDefault(row[0] + "\t" + row[1], Collections.emptyList()))
                        expected = adjustment[2].equals("floor")
                            ? Math.max(expected, Integer.parseInt(adjustment[3]))
                            : Math.min(expected, Integer.parseInt(adjustment[3]));
                    for (int mode : new int[]{Dict.MODE_FULL, Dict.MODE_T9, Dict.MODE_FUZZY}) {
                        boolean found = false;
                        String query = mode == Dict.MODE_T9 ? Dict.digitsOf(row[1])
                                : mode == Dict.MODE_FUZZY ? Dict.fuzzyKey(row[1]) : row[1];
                        for (Dict.Entry e : dict.exact(query, mode))
                            if (e.word.equals(row[0]) && e.key.equals(row[1]) && e.freq == expected)
                                found = true;
                        if (!found) throw new AssertionError("Missing imported entry: " + line + " mode=" + mode);
                    }
                    count++;
                }
            }
        }
        PinyinEngine engine = new PinyinEngine(dict);
        String[][] examples = {
                {"很长", "henchang"}, {"嗯好", "enhao"}, {"更长", "gengchang"},
                {"给你", "geini"}, {"有时间", "youshijian"}, {"一开始", "yikaishi"},
                {"一切皆有可能", "yiqiejieyoukeneng"}, {"长焦", "changjiao"},
                {"收到谢谢", "shoudaoxiexie"}, {"辛苦啦", "xinkula"},
                {"明天再说", "mingtianzaishuo"}, {"有空再聊", "youkongzailiao"},
                {"虐杀原形", "nveshayuanxing"}, {"忒好了", "teihaole"},
                {"尅架", "keijia"}, {"是覅", "shifiao"}
        };
        for (String[] example : examples) {
            if (!engine.candidates(example[1], 160).contains(example[0])
                    || !engine.candidatesT9(Dict.digitsOf(example[1]), 160).contains(example[0]))
                throw new AssertionError("Imported example is not selectable: " + Arrays.toString(example));
        }
        System.out.println("ImportedLexiconTest PASS: " + count + " imported entries in all three indexes; "
                + examples.length + " examples in full/T9 candidate lists");
    }
}
