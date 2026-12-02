import com.minime.ime.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Repeatable growing-history benchmark. Timings are observations, not CI gates. */
public final class InputPerformanceTest {
    private static String fixtureKey(int i) {
        StringBuilder s = new StringBuilder("ceshi");
        for (int n = 0; n < 3; n++) { s.append((char)('a' + i % 26)); i /= 26; }
        return s.toString();
    }
    public static void main(String[] args) throws Exception {
        Dict dict = new Dict(); dict.load(new FileInputStream(args[0]));
        String[] queries = {"zhipu", "diedai", "wodezuhe", "kuailai",
                "shanchujian", "nihao", "zaijian", "pinganyinhang"};
        for (int size : new int[]{0, 5000}) {
            UserLexicon memory = new UserLexicon(Files.createTempDirectory("minime-perf").toFile());
            for (int i = 0; i < size; i++)
                memory.learn("测试" + (char)(0x4e00 + i), fixtureKey(i));
            PinyinEngine engine = new PinyinEngine(dict); engine.setUserLexicon(memory);
            String query = Dict.digitsOf("pinganyinhang");
            for (int i = 0; i < 200; i++) memory.exact(query, Dict.MODE_T9);
            long start = System.nanoTime();
            for (int i = 0; i < 2000; i++) memory.exact(query, Dict.MODE_T9);
            double lookup = (System.nanoTime() - start) / 2000.0 / 1000;
            for (String q : queries) {
                String digits = Dict.digitsOf(q);
                engine.candidates(digits, 160, Dict.MODE_T9);
                engine.prefixCandidates(digits, Dict.MODE_T9, Collections.emptyList());
            }
            long[] times = new long[80]; int signature = 1;
            for (int i = 0; i < times.length; i++) {
                String digits = Dict.digitsOf(queries[i % queries.length]);
                start = System.nanoTime();
                List<String> full = engine.candidates(digits, 160, Dict.MODE_T9);
                List<PinyinEngine.Prefix> partial = engine.prefixCandidates(
                        digits, Dict.MODE_T9, Collections.emptyList());
                times[i] = System.nanoTime() - start;
                signature = 31 * signature + full.hashCode();
                for (PinyinEngine.Prefix p : partial) signature = 31 * signature + p.word.hashCode();
            }
            Arrays.sort(times);
            System.out.printf(Locale.ROOT,
                    "history=%d exact_us=%.3f candidates+prefix_p50_ms=%.3f p95_ms=%.3f signature=%d%n",
                    size, lookup, times[40]/1e6, times[76]/1e6, signature);
        }
    }
}
