import com.minime.ime.BigramLm;
import com.minime.ime.CharTrigramLm;
import com.minime.ime.Dict;
import com.minime.ime.NeuralReranker;
import com.minime.ime.PinyinEngine;

import java.io.FileInputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * End-to-end 26-key jianpin & mixed-pinyin Chinese linguistic coherence regression suite.
 * Verifies that beam-level CharTrigramLm + BigramLm + successor rescue eliminates
 * fewer-segment rare-word hijacking (e.g. jwqncf -> 焦文期能充分, wcfl -> 唯成分论,
 * wgns -> 外感内伤, wxhn -> 微循环你, mtqsb -> 没听清设备) while preserving latency
 * and QWERTY typo / mixed-pinyin accuracy.
 */
public final class JianpinCoherenceTest {
    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok, String detail) {
        checks++;
        if (!ok) {
            failures++;
            System.err.println("FAIL " + name + " :: " + detail);
        }
    }

    private static void checkRank(PinyinEngine engine, String input, String expected, int maxRank) {
        List<String> cands = engine.candidates(input, 24, Dict.MODE_FULL);
        int idx = cands.indexOf(expected);
        int rank = idx < 0 ? -1 : idx + 1;
        List<String> top8 = cands.subList(0, Math.min(8, cands.size()));
        System.out.printf(Locale.ROOT, "  %-10s -> rank=%-3d want=%-8s top8=%s%n",
                input, rank, expected, top8);
        check(input + " -> " + expected + " (top " + maxRank + ")",
                rank > 0 && rank <= maxRank,
                "got rank=" + rank + " top=" + top8);
    }

    private static void checkAbsentTop(PinyinEngine engine, String input, String forbidden, int topN) {
        List<String> cands = engine.candidates(input, 24, Dict.MODE_FULL);
        int idx = cands.indexOf(forbidden);
        boolean ok = idx < 0 || idx >= topN;
        check(input + " excludes " + forbidden + " from top " + topN, ok,
                "found at rank=" + (idx + 1) + " top=" + cands.subList(0, Math.min(8, cands.size())));
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("Usage: JianpinCoherenceTest <dict.bin> <bigram.bgq> <charlm.bin> <reranker.safetensors>");
            System.exit(2);
        }
        Dict dict = new Dict();
        try (FileInputStream in = new FileInputStream(args[0])) { dict.load(in); }
        BigramLm bigram = new BigramLm();
        try (FileInputStream in = new FileInputStream(args[1])) { bigram.load(in); }
        CharTrigramLm charLm = new CharTrigramLm();
        try (FileInputStream in = new FileInputStream(args[2])) { charLm.load(in); }
        NeuralReranker nn = new NeuralReranker();
        try (FileInputStream in = new FileInputStream(args[3])) { nn.load(in); }

        PinyinEngine engine = new PinyinEngine(dict);
        engine.setBigramLm(bigram);
        engine.setCharTrigramLm(charLm);
        engine.setNeuralReranker(nn);

        System.out.println("== 1. Multi-segment everyday 26-key jianpin sentences ==");
        checkRank(engine, "jwqncf", "今晚请你吃饭", 1);
        checkRank(engine, "jwqncf", "今晚去哪吃饭", 16);
        checkAbsentTop(engine, "jwqncf", "焦文期能充分", 8);
        checkAbsentTop(engine, "jwqncf", "界外球能充分", 8);
        checkAbsentTop(engine, "jwqncf", "截尾犬能充分", 8);

        checkRank(engine, "mtqncf", "明天请你吃饭", 2);
        checkRank(engine, "mtqncf", "明天去哪吃饭", 8);
        checkAbsentTop(engine, "mtqncf", "没听清能充分", 8);

        checkRank(engine, "jtqncf", "今天请你吃饭", 1);
        checkRank(engine, "jtwsyk", "今天晚上有空", 1);
        checkRank(engine, "jtwscf", "今天晚上吃饭", 1);
        checkRank(engine, "dnqcf", "带你去吃饭", 1);
        checkRank(engine, "gwdgdh", "给我打个电话", 3);

        System.out.println("== 2. Spoken sentences vs fewer-segment rare word / idiom collisions ==");
        checkRank(engine, "wszgr", "我是中国人", 1);
        checkAbsentTop(engine, "wszgr", "卫生纸个人", 5);
        checkRank(engine, "wxhn", "我喜欢你", 1);
        checkAbsentTop(engine, "wxhn", "微循环你", 5);
        checkRank(engine, "wcfl", "我吃饭了", 1);
        checkAbsentTop(engine, "wcfl", "唯成分论", 5);
        checkRank(engine, "wgns", "我跟你说", 1);
        checkAbsentTop(engine, "wgns", "外感内伤", 5);
        checkRank(engine, "nqnl", "你去哪里", 1);
        checkRank(engine, "nqlm", "你去了吗", 5);
        checkRank(engine, "nclm", "你吃了吗", 3);
        checkRank(engine, "mtqsb", "明天去上班", 1);
        checkRank(engine, "wqsbl", "我去上班了", 3);
        checkRank(engine, "nzsm", "你做什么", 1);
        checkRank(engine, "nzmle", "你怎么了", 1);
        checkRank(engine, "wbyq", "我不要去", 1);
        checkRank(engine, "bzdsms", "不知道什么事", 1);
        checkRank(engine, "jtws", "今天晚上", 1);
        checkAbsentTop(engine, "jtws", "据图刎首", 5);
        checkRank(engine, "mtzs", "明天早上", 3);
        checkAbsentTop(engine, "mtzs", "庙堂之上", 5);

        System.out.println("== 3. Deduplicated single-initial & consonant+vowel jianpin reachability ==");
        checkRank(engine, "jtwa", "今天晚安", 5);
        checkRank(engine, "wzn", "我找你", 5);
        checkRank(engine, "wwl", "我忘了", 3);
        checkRank(engine, "wzl", "我走了", 6);
        checkRank(engine, "bnm", "帮你忙", 8);

        System.out.println("== 4. Existing mixed & typo non-regression with CharLM active ==");
        checkRank(engine, "zmsf", "怎么收费", 1);
        checkRank(engine, "zmshoufei", "怎么收费", 1);
        checkRank(engine, "zmban", "怎么办", 1);
        checkRank(engine, "wmxz", "我们现在", 1);
        checkRank(engine, "bjdx", "北京大学", 1);
        checkRank(engine, "zgyh", "中国银行", 1);
        checkRank(engine, "sfbz", "收费标准", 2);
        checkRank(engine, "nhaom", "你好吗", 1);
        checkRank(engine, "nihoa", "你好", 1);
        checkRank(engine, "womne", "我们", 1);
        checkRank(engine, "beijign", "北京", 1);

        // Latency guard (pure engine + Bigram + CharLM)
        PinyinEngine fast = new PinyinEngine(dict);
        fast.setBigramLm(bigram);
        fast.setCharTrigramLm(charLm);
        String[] bench = {"jwqncf", "mtqncf", "jtwsyk", "wszgr", "wxhn", "wcfl", "wgns", "gwdgdh", "zmsf", "zmshoufei"};
        for (String q : bench) fast.candidates(q, 160, Dict.MODE_FULL);
        long[] times = new long[50];
        for (int i = 0; i < times.length; i++) {
            long s = System.nanoTime();
            fast.candidates(bench[i % bench.length], 160, Dict.MODE_FULL);
            times[i] = System.nanoTime() - s;
        }
        Arrays.sort(times);
        double p50 = times[25] / 1e6;
        double p95 = times[47] / 1e6;
        check("jianpin coherence p95 < 25ms", p95 < 25.0, String.format(Locale.ROOT, "p95=%.2fms", p95));

        System.out.printf(Locale.ROOT,
                "JianpinCoherenceTest %s: %d checks (%d failures) | p50=%.2fms p95=%.2fms%n",
                failures == 0 ? "PASS" : "FAIL", checks, failures, p50, p95);
        if (failures > 0) System.exit(1);
    }
}
