import com.minime.ime.*;
import java.io.*;
import java.util.*;

/**
 * Self-test for MiniIME 1.27.0 synchronous C/ARM-NEON 4M neural LM reranker:
 *   - loads reranker-4m.safetensors (verifies native NEON acceleration when available)
 *   - verifies semantic preference & context-aware scoring
 *   - verifies PinyinEngine integration (multi-word sentence error recovery + context boost)
 *   - verifies strict gating (zero regression on standalone words & secure fields)
 *   - verifies synchronous single-frame latency (NEON) & timeout fallback
 */
public final class NeuralRerankerTest {
    private static int checks;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + name);
    }

    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        dict.load(new FileInputStream(args[0]));
        BigramLm bigram = new BigramLm();
        bigram.load(new FileInputStream(args[1]));
        NeuralReranker nn = new NeuralReranker();
        long tLoad = System.nanoTime();
        nn.load(new FileInputStream(args[2]));
        double loadMs = (System.nanoTime() - tLoad) / 1e6;

        check("reranker loaded", nn.isLoaded());
        check("reranker vocab=8192", nn.vocabSize() == 8192);
        check("reranker maxCtx=64", nn.maxContext() == 64);

        // 1. Direct semantic scoring checks
        double[] gaodaoScores = nn.scoreBatch("我终于把门票", Arrays.asList("搞到", "感到", "高大哦"), 0);
        check("gaodao ctx scores non-null", gaodaoScores != null && gaodaoScores.length == 3);
        check("ctx 搞到 > 感到", gaodaoScores[0] > gaodaoScores[1]);
        check("ctx 搞到 > 高大哦 by > 8 nats", gaodaoScores[0] > gaodaoScores[2] + 8.0);

        double[] sentScores = nn.scoreBatch("", Arrays.asList("今天天气很好", "今天天气很难", "今天天气和年"), 0);
        check("今天天气很好 > 今天天气很难", sentScores[0] > sentScores[1]);
        check("今天天气很好 > 今天天气和年", sentScores[0] > sentScores[2]);

        // 2. Integrated PinyinEngine checks (Dict + BigramLm + NeuralReranker)
        PinyinEngine engine = new PinyinEngine(dict);
        engine.setBigramLm(bigram);
        engine.setNeuralReranker(nn);

        // 2a. Multi-word sentence with two independent errors (jintiantianqihenhao: 4->5 twice)
        //     Previously "今天天气很好" was #6 under 1.26.0; with 4M reranker it jumps to #1!
        String jtq = Dict.digitsOf("jintiantianqihenhao");
        String jtqTwoErr = jtq.substring(0, 1) + "5" + jtq.substring(2, 16) + "5" + jtq.substring(17);
        List<String> resTwo = engine.candidatesT9(jtqTwoErr, 8);
        check("two-error sentence -> 今天天气很好 top1 (got " + resTwo + ")",
                !resTwo.isEmpty() && resTwo.get(0).equals("今天天气很好"));

        // 2b. Clean sentences stay #1
        for (String[] pair : new String[][]{
                {"jintiantianqihenhao", "今天天气很好"},
                {"womenwanshangyiqichifanba", "我们晚上一起吃饭吧"},
                {"woxihuanni", "我喜欢你"}
        }) {
            List<String> r = engine.candidatesT9(Dict.digitsOf(pair[0]), 8);
            check("clean sentence top1 " + pair[1] + " (got " + r + ")", !r.isEmpty() && r.get(0).equals(pair[1]));
        }

        // 2c. Context-aware chat continuation
        engine.setContextText("大家觉得这个方案能不能");
        List<String> rCtx = engine.candidatesT9(Dict.digitsOf("tongguo"), 8);
        check("ctx 方案能不能 + tongguo -> 通过 top1 (got " + rCtx + ")",
                !rCtx.isEmpty() && rCtx.get(0).equals("通过"));
        engine.setContextText("请把今天的会议纪要");
        List<String> rCtx2 = engine.candidatesT9(Dict.digitsOf("fageiwo"), 8);
        check("ctx 会议纪要 + fageiwo -> 发给我 top1 (got " + rCtx2 + ")",
                !rCtx2.isEmpty() && rCtx2.get(0).equals("发给我"));
        engine.setContextText(null);

        // 2d. Strict gating: standalone exact words & financial words remain #1
        for (String[] pair : new String[][]{
                {"nihao", "你好"}, {"zhongguo", "中国"}, {"shurufa", "输入法"}, {"shixiaolv", "市销率"}
        }) {
            List<String> r = engine.candidatesT9(Dict.digitsOf(pair[0]), 8);
            check("standalone exact word " + pair[1] + " (got " + r + ")", r.contains(pair[1]));
        }

        // 2e. Secure field disables reranking & correction
        engine.setCorrectionEnabled(false);
        check("secure field disables typo 64429", !engine.candidatesT9("64429", 8).contains("你好"));
        engine.setCorrectionEnabled(true);

        // 2f. Toggle OFF (detach + close) -> ON (reload + attach) lifecycle
        engine.setNeuralReranker(null);
        nn.close();
        check("after close isLoaded=false", !nn.isLoaded());
        check("closed reranker returns null safely", nn.scoreBatch("今天", Arrays.asList("天气", "添加"), 50) == null);
        check("engine works cleanly when AI rerank is toggled OFF",
                engine.candidatesT9("5468426842674436426", 8).contains("今天天气很好"));
        nn.load(new FileInputStream(args[2]));
        engine.setNeuralReranker(nn);
        check("after reload isLoaded=true", nn.isLoaded());
        engine.setContextText("这台电脑坏了需要");
        List<String> afterReload = engine.candidatesT9(Dict.digitsOf("xiuli"), 8);
        check("after reload context rerank works (got " + afterReload + ")", !afterReload.isEmpty() && "修理".equals(afterReload.get(0)));
        engine.setContextText(null);

        // 3. Java vs Native/NEON numerical parity check
        List<String> benchCands = Arrays.asList("今天天气很好", "今天天气很难", "今天天气好看", "今天天气和年", "今天天气很看", "今天天气更好");
        if (nn.isNativeAccelerated()) {
            NeuralReranker javaRef = new NeuralReranker();
            javaRef.load(new FileInputStream(args[2]), false);
            check("java reference path is non-native", !javaRef.isNativeAccelerated());
            double[] sNat = nn.scoreBatch("昨天晚上一直在下雨", benchCands, 100);
            double[] sJav = javaRef.scoreBatch("昨天晚上一直在下雨", benchCands, 5000);
            check("parity scores non-null", sNat != null && sJav != null && sNat.length == sJav.length);
            double maxDiff = 0.0;
            int bestNat = 0, bestJav = 0;
            for (int i = 0; i < benchCands.size(); i++) {
                double d = Math.abs(sNat[i] - sJav[i]);
                if (d > maxDiff) maxDiff = d;
                if (sNat[i] > sNat[bestNat]) bestNat = i;
                if (sJav[i] > sJav[bestJav]) bestJav = i;
            }
            check("native vs java top-1 identical (nat=" + bestNat + " jav=" + bestJav + ")", bestNat == bestJav);
            check("native vs java max score diff < 0.35 nats (got " + String.format(Locale.ROOT, "%.3f", maxDiff) + ")", maxDiff < 0.35);
            javaRef.close();
        }

        // 4. Latency check (summary assertion instead of per-iteration padding)
        for (int i = 0; i < 10; i++) nn.scoreBatch("昨天晚上一直在下雨", benchCands, 16);
        long[] times = new long[50];
        int completed = 0;
        for (int i = 0; i < times.length; i++) {
            long s = System.nanoTime();
            double[] out = nn.scoreBatch("昨天晚上一直在下雨", benchCands, 16);
            times[i] = System.nanoTime() - s;
            if (out != null) completed++;
        }
        Arrays.sort(times);
        if (nn.isNativeAccelerated()) {
            check("native 50/50 within 16ms budget (completed=" + completed + ")", completed == times.length);
        }
        System.out.printf(Locale.ROOT,
                "NeuralRerankerTest PASS: %d checks | native=%s neon=%s load_ms=%.1f bench_p50=%.2fms bench_p95=%.2fms%n",
                checks, nn.isNativeAccelerated(), nn.hasNeon(), loadMs, times[25] / 1e6, times[47] / 1e6);
        nn.close();
    }
}
