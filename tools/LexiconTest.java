import com.minime.ime.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Curated scenario acceptance plus measurements; --report-only audits baseline. */
public final class LexiconTest {
    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        Dict dict = new Dict();
        dict.load(new FileInputStream(args[0]));
        long loadMs = (System.nanoTime() - start) / 1000000;
        PinyinEngine engine = new PinyinEngine(dict);
        List<Long> latencies = new ArrayList<>();
        int tested = 0, passed = 0, fullRecall = 0, t9Recall = 0, t9First12 = 0, exact = 0;
        List<String> reports = new ArrayList<>();
        reports.add("category\tword\tpinyin\tatomic\tfull_rank\tt9_rank\tpass");
        for (String line : Files.readAllLines(Paths.get(args[1]), StandardCharsets.UTF_8)) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] row = line.split("\t");
            if (!row[2].matches("[a-z]+")) throw new AssertionError("Invalid test reading " + line);
            String word = row[1], py = row[2];
            boolean atomic = false;
            for (Dict.Entry e : dict.exact(py, Dict.MODE_FULL)) if (e.word.equals(word)) atomic = true;
            if (atomic) exact++;
            long t = System.nanoTime();
            List<String> full = engine.candidates(py, 160);
            List<String> nine = engine.candidatesT9(Dict.digitsOf(py), 160);
            latencies.add((System.nanoTime() - t) / 1000);
            int f = full.indexOf(word) + 1, n = nine.indexOf(word) + 1;
            if (f > 0) fullRecall++;
            if (n > 0) t9Recall++;
            if (n > 0 && n <= 12) t9First12++;
            int limit = Integer.parseInt(row[3]);
            int fullLimit = Arrays.asList(args).contains("--strict-full-limit") ? limit : 160;
            boolean ok = atomic && f > 0 && f <= fullLimit && n > 0 && n <= limit;
            if (ok) passed++;
            tested++;
            reports.add(row[0] + "\t" + word + "\t" + py + "\t" + atomic + "\t" + f + "\t" + n + "\t" + ok);
            if (!ok) System.out.println("MISS " + word + " atomic=" + atomic + " full=" + f + " t9=" + n);
        }
        Collections.sort(latencies);
        System.gc();
        long retained = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576;
        System.out.printf(Locale.ROOT,
                "LexiconTest entries=%d cases=%d pass=%d atomic=%d full160=%d t9_160=%d t9_12=%d load_ms=%d retained_MiB=%d pair_p50_us=%d pair_p95_us=%d%n",
                dict.size(), tested, passed, exact, fullRecall, t9Recall, t9First12, loadMs, retained,
                latencies.get(latencies.size()/2), latencies.get((latencies.size()-1)*95/100));
        if (args.length > 2) Files.write(Paths.get(args[2]), reports, StandardCharsets.UTF_8);
        boolean reportOnly = Arrays.asList(args).contains("--report-only");
        if (!reportOnly && passed != tested) throw new AssertionError((tested-passed) + " lexicon cases failed");
    }
}
