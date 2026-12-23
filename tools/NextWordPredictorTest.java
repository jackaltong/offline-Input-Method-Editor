import com.minime.ime.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/**
 * Self-test suite for MiniIME 1.39.1 offline NextWordPredictor:
 *   - merged 791-trigger table (CC0 1.0 v1 + project anchors)
 *   - conversational oral phrase continuations ("我真的" -> 好想你/饿了/不知道/服了/没有/错了/不是故意的)
 *   - 4M causal LM context-sensitive PMI reranking on longer preceding sentences
 *   - 5–8 char clause triggers ("你什么时候", "回家的时候", "从数据来看", "不好意思打扰一下")
 *   - comma-aware matching (no duplicate commas "，，", no bare particle after comma, period returns empty)
 *   - negation & suffix-collision guard ("别说我不知道", "不要说没关系", "这份报告是真的")
 *   - Zero-SA 500k BigramLm broad-vocabulary outgoing predictions
 *   - Personal UserLexicon bigram top-priority personalization
 *   - Chained prediction, fallback without neural LM, and latency budget
 */
public final class NextWordPredictorTest {
    private static int checks;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + name);
    }

    public static void main(String[] args) throws Exception {
        BigramLm bg = new BigramLm();
        bg.load(new FileInputStream(args[0]));
        NeuralReranker nn = new NeuralReranker();
        nn.load(new FileInputStream(args[1]));
        NextWordPredictor pred = new NextWordPredictor();
        pred.load(new FileInputStream(args[2]));
        pred.setBigramLm(bg);
        pred.setNeuralReranker(nn);

        File tmpDir = Files.createTempDirectory("minime-nextpred").toFile();
        UserLexicon ul = new UserLexicon(tmpDir);
        pred.setUserLexicon(ul);

        check("merged phrase patterns loaded >= 750 (got " + pred.patternCount() + ")",
                pred.patternCount() >= 750);

        // Warm up JIT / native caches before latency-budgeted context rerank checks
        pred.predict("对不起我真的", "真的", 10, true);

        // 1. User-specified showcase: "我真的" -> rich oral continuations
        List<String> wzd = pred.predict("我真的", "真的", 16, true);
        System.out.println("我真的 -> " + wzd);
        for (String want : new String[]{"好想你", "饿了", "不知道", "服了", "没有", "错了", "不是故意的"}) {
            check("我真的 contains " + want + " (got " + wzd + ")", wzd.contains(want));
        }

        // 2. Context-sensitive 4M neural PMI reranking shifts top predictions naturally
        List<String> hungry = pred.predict("一天没吃饭了我真的", "真的", 10, true);
        List<String> sorry = pred.predict("对不起我真的", "真的", 10, true);
        System.out.println("一天没吃饭了我真的 -> " + hungry);
        System.out.println("对不起我真的 -> " + sorry);
        int baseHungryRank = wzd.indexOf("饿了");
        int ctxHungryRank = hungry.indexOf("饿了");
        check("hungry context promotes 饿了 over bare 我真的 (" + ctxHungryRank + " < " + baseHungryRank + "): " + hungry,
                ctxHungryRank >= 0 && ctxHungryRank < baseHungryRank && ctxHungryRank < 6);
        check("apology context ranks 不是故意的 or 错了 in top-2: " + sorry,
                sorry.subList(0, Math.min(2, sorry.size())).contains("不是故意的")
                        || sorry.subList(0, Math.min(2, sorry.size())).contains("错了"));
        check("apology context keeps 饿了 out of top-4: " + sorry,
                !sorry.subList(0, Math.min(4, sorry.size())).contains("饿了"));

        // 3. Long 5-8 char triggers from CC0 v1 (chat, life, workplace, formal writing)
        List<String> whenFree = pred.predict("你什么时候", "时候", 8, true);
        List<String> goHome = pred.predict("回家的时候", "时候", 8, true);
        List<String> fromData = pred.predict("从数据来看", "来看", 8, true);
        List<String> excuseLong = pred.predict("不好意思打扰一下", "一下", 8, true);
        System.out.println("你什么时候 -> " + whenFree);
        System.out.println("回家的时候 -> " + goHome);
        System.out.println("从数据来看 -> " + fromData);
        System.out.println("不好意思打扰一下 -> " + excuseLong);
        check("5-char trigger 你什么时候 contains 有空", whenFree.contains("有空"));
        check("5-char trigger 回家的时候 contains 顺便买点菜", goHome.contains("顺便买点菜"));
        check("5-char trigger 从数据来看 contains ，差异并不明显", fromData.contains("，差异并不明显"));
        check("8-char trigger 不好意思打扰一下 contains ，请问是您家的车吗",
                excuseLong.contains("，请问是您家的车吗"));

        // 4. Leading-comma vs already-typed-comma handling (zero duplicate commas!)
        List<String> morningNoComma = pred.predict("早上好", "早上好", 8, true);
        List<String> morningComma = pred.predict("早上好，", "", 8, true);
        List<String> sorryComma = pred.predict("不好意思，", "", 8, true);
        System.out.println("早上好 -> " + morningNoComma);
        System.out.println("早上好， -> " + morningComma);
        System.out.println("不好意思， -> " + sorryComma);
        check("早上好 (no comma) contains ，吃早饭了吗", morningNoComma.contains("，吃早饭了吗"));
        check("早上好， (after comma) strips leading comma -> 吃早饭了吗", morningComma.contains("吃早饭了吗"));
        for (String c : morningComma) {
            check("早上好， never emits leading comma: " + c, !c.startsWith("，") && !c.startsWith(","));
        }
        check("早上好， skips bare modal particle 呀", !morningComma.contains("呀"));
        check("不好意思， strips leading comma -> 刚看到", sorryComma.contains("刚看到"));

        // 5. Negation & suffix-collision suppression
        List<String> neg1 = pred.predict("别说我不知道", "知道", 8, true);
        List<String> neg2 = pred.predict("不要说没关系", "没关系", 8, true);
        List<String> suffixCol = pred.predict("这份报告是真的", "真的", 8, true);
        System.out.println("别说我不知道 -> " + neg1);
        System.out.println("不要说没关系 -> " + neg2);
        System.out.println("这份报告是真的 -> " + suffixCol);
        check("negation 别说我不知道 returns empty (suppressed): " + neg1, neg1.isEmpty());
        check("negation 不要说没关系 returns empty (suppressed): " + neg2, neg2.isEmpty());
        check("suffix collision 这份报告是真的 returns empty (suppressed): " + suffixCol, suffixCol.isEmpty());
        check("5-char trigger 你什么时候 keeps curated continuations top-4: " + whenFree,
                whenFree.subList(0, Math.min(4, whenFree.size())).contains("有空")
                        && whenFree.subList(0, Math.min(4, whenFree.size())).contains("回来"));
        check("8-char trigger 不好意思打扰一下 keeps curated continuations #1: " + excuseLong,
                !excuseLong.isEmpty() && excuseLong.get(0).startsWith("，"));

        // 6. Chained prediction: "我真的" + "不知道" -> "该怎么说" / "为什么" / "怎么办"
        List<String> chain = pred.predict("我真的不知道", "不知道", 12, true);
        System.out.println("我真的不知道 -> " + chain);
        check("chained 我真的不知道 contains 怎么办 or 为什么",
                chain.contains("怎么办") || chain.contains("为什么"));

        // 7. Short everyday anchors still active (not lost by merging v1)
        List<String> tmr = pred.predict("明天", "明天", 8, true);
        check("short anchor 明天 still works: " + tmr, tmr.contains("见") || tmr.contains("有空吗"));

        // 8. Broad 63k BigramLm outgoing transitions (words NOT in next_phrases.tsv)
        List<String> ai = pred.predict("人工智能", "人工智能", 12, true);
        List<String> eco = pred.predict("经济", "经济", 12, true);
        System.out.println("人工智能 -> " + ai);
        System.out.println("经济 -> " + eco);
        check("BigramLm predicts successors for 人工智能: " + ai, ai.size() >= 5);
        check("BigramLm predicts successors for 经济: " + eco, eco.size() >= 5);

        // 9. Personal UserLexicon bigram takes #1 priority
        ul.learnBigram("周末", "去爬山");
        ul.learnBigram("周末", "去爬山");
        List<String> personal = pred.predict("周末", "周末", 10, true);
        System.out.println("周末 (learned 去爬山) -> " + personal);
        check("personal user bigram surfaces top-2: " + personal,
                personal.subList(0, Math.min(2, personal.size())).contains("去爬山"));

        // 10. Non-Han, terminal-punctuation-ended, or empty context must return empty
        check("empty context -> empty", pred.predict("", "", 12, true).isEmpty());
        check("english context -> empty", pred.predict("hello world", "world", 12, true).isEmpty());
        check("period context -> empty", pred.predict("你好。", "", 12, true).isEmpty());
        check("question mark context -> empty", pred.predict("真的吗？", "", 12, true).isEmpty());

        // 11. Works smoothly with neural reranker disabled (0ms fallback)
        List<String> noNn = pred.predict("我真的", "真的", 12, false);
        check("no-neural fallback preserves 好想你 #1 and 饿了 #2",
                noNn.size() >= 2 && "好想你".equals(noNn.get(0)) && "饿了".equals(noNn.get(1)));

        // 12. Latency check across 20 mixed queries
        String[] benchQueries = {"我真的", "早上好", "早上好，", "回家的时候", "从数据来看", "人工智能"};
        long t0 = System.nanoTime();
        for (int i = 0; i < 24; i++) {
            String q = benchQueries[i % benchQueries.length];
            pred.predict(q, "", 16, true);
        }
        double avgMs = (System.nanoTime() - t0) / 24_000_000.0;
        check("prediction avg latency < 15ms (got " + avgMs + "ms)", avgMs < 15.0);

        nn.close();
        System.out.printf(Locale.ROOT, "NextWordPredictorTest PASS: %d checks | patterns=%d avg_ms=%.2f%n",
                checks, pred.patternCount(), avgMs);
    }
}
