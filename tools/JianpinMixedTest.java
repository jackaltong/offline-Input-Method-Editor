import com.minime.ime.BigramLm;
import com.minime.ime.CharTrigramLm;
import com.minime.ime.CompletionLexicon;
import com.minime.ime.Dict;
import com.minime.ime.NeuralReranker;
import com.minime.ime.PinyinEngine;
import com.minime.ime.PosLm;
import com.minime.ime.UserLexicon;

import java.io.FileInputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 26-key jianpin (initial-letter) and mixed full+jianpin phrase decoding test suite.
 */
public final class JianpinMixedTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok, String detail) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + " :: " + detail);
        }
    }

    private static void checkRank(PinyinEngine engine, String input, String expected, int maxRank) {
        List<String> cands = engine.candidates(input, 24, Dict.MODE_FULL);
        int idx = cands.indexOf(expected);
        int rank = idx < 0 ? -1 : idx + 1;
        List<String> preview = cands.subList(0, Math.min(8, cands.size()));
        System.out.printf(Locale.ROOT, "  %-14s -> rank=%-3d want=%-6s top8=%s%n",
                input, rank, expected, preview);
        check(input + " -> " + expected + " (top " + maxRank + ")",
                rank > 0 && rank <= maxRank,
                "got rank=" + rank + " top=" + preview);
    }

    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        long t0 = System.nanoTime();
        try (FileInputStream in = new FileInputStream(args[0])) {
            dict.load(in);
        }
        long loadMs = (System.nanoTime() - t0) / 1_000_000L;

        BigramLm bigram = new BigramLm();
        try (FileInputStream in = new FileInputStream(args[1])) {
            bigram.load(in);
        }
        NeuralReranker reranker = new NeuralReranker();
        try (FileInputStream in = new FileInputStream(args[2])) {
            reranker.load(in);
        }

        UserLexicon userLex = new UserLexicon(Files.createTempDirectory("minime-jp-test").toFile());
        userLex.load();

        PinyinEngine engine = new PinyinEngine(dict);
        engine.setBigramLm(bigram);
        engine.setNeuralReranker(reranker);
        engine.setUserLexicon(userLex);
        boolean hasCharLm = false;
        if (args.length >= 5) {
            CharTrigramLm charLm = new CharTrigramLm();
            try (FileInputStream in = new FileInputStream(args[4])) {
                charLm.load(in);
            }
            engine.setCharTrigramLm(charLm);
            hasCharLm = true;
        }
        if (args.length >= 6) {
            PosLm posLm = new PosLm();
            try (FileInputStream in = new FileInputStream(args[5])) {
                posLm.load(in);
            }
            engine.setPosLm(posLm);
        }

        System.out.println("== 1. Pure Jianpin ==");
        checkRank(engine, "sm", "什么", 1);
        checkRank(engine, "zm", "怎么", 1);
        checkRank(engine, "wsm", "为什么", 1);
        checkRank(engine, "nh", "你好", 3);
        checkRank(engine, "zg", "中国", 3);
        checkRank(engine, "bj", "北京", 3);
        checkRank(engine, "bjdx", "北京大学", 1);
        checkRank(engine, "wm", "我们", 1);
        checkRank(engine, "xz", "现在", 3);
        checkRank(engine, "js", "就是", 3);
        checkRank(engine, "gs", "公司", 3);
        checkRank(engine, "wx", "微信", 6);
        checkRank(engine, "sj", "时间", 3);
        checkRank(engine, "zmb", "怎么办", 1);
        checkRank(engine, "zmsf", "怎么收费", 5);
        checkRank(engine, "zgyh", "中国银行", 1);
        checkRank(engine, "sfbz", "收费标准", 2);
        checkRank(engine, "kfdh", "客服电话", 20);
        checkRank(engine, "wmxz", "我们现在", 3);
        checkRank(engine, "xa", "西安", 3);

        System.out.println("== 2. Digraph Initials (zh/ch/sh) ==");
        checkRank(engine, "shf", "收费", 10);
        checkRank(engine, "shf", "是否", 3);
        checkRank(engine, "shf", "生活费", 16);
        checkRank(engine, "zhg", "中国", 3);
        checkRank(engine, "shm", "什么", 1);
        checkRank(engine, "chf", "出发", 5);
        checkRank(engine, "shj", "时间", 3);

        System.out.println("== 3. Mixed Full + Jianpin ==");
        checkRank(engine, "zmshoufei", "怎么收费", 1);
        check("zmshoufei full reading", "zenmeshoufei".equals(engine.keyForCandidate("怎么收费")),
                "key=" + engine.keyForCandidate("怎么收费"));
        checkRank(engine, "zmban", "怎么办", 1);
        checkRank(engine, "zmyang", "怎么样", 1);
        checkRank(engine, "zmxie", "怎么写", 1);
        checkRank(engine, "zmshuo", "怎么说", 1);
        checkRank(engine, "smshihou", "什么时候", 1);
        checkRank(engine, "smyisi", "什么意思", 1);
        checkRank(engine, "wmxianzai", "我们现在", 1);
        checkRank(engine, "zgyinhang", "中国银行", 1);
        checkRank(engine, "shoufeibz", "收费标准", 1);
        checkRank(engine, "kefudh", "客服电话", 3);
        checkRank(engine, "wsmbu", "为什么不", 3);
        checkRank(engine, "jtian", "今天", 1);
        checkRank(engine, "jint", "今天", 1);
        checkRank(engine, "nih", "你好", 1);
        checkRank(engine, "nhao", "你好", 1);
        checkRank(engine, "buqchu", "不清楚", 1);
        checkRank(engine, "mwent", "没问题", 1);
        checkRank(engine, "djhao", "大家好", 1);
        checkRank(engine, "nihaom", "你好吗", 3);
        checkRank(engine, "zaim", "在吗", 2);
        checkRank(engine, "wom", "我们", 1);
        checkRank(engine, "niyoukongm", "你有空吗", 2);
        checkRank(engine, "haod", "好的", 1);
        checkRank(engine, "meiy", "没有", 1);
        checkRank(engine, "zhid", "知道", 2);
        checkRank(engine, "woshizgr", "我是中国人", 3);

        System.out.println("== 4. Incremental Keystrokes of zmshoufei ==");
        String[] steps = {"z", "zm", "zms", "zmsh", "zmsho", "zmshou", "zmshouf", "zmshoufe", "zmshoufei"};
        for (String step : steps) {
            List<String> c = engine.candidates(step, 12, Dict.MODE_FULL);
            System.out.printf(Locale.ROOT, "  step %-10s -> %s%n", step, c.subList(0, Math.min(6, c.size())));
            check("non-empty step " + step, !c.isEmpty(), "empty");
        }
        checkRank(engine, "zmshouf", "怎么收费", 3);
        checkRank(engine, "zmshoufe", "怎么收费", 3);

        System.out.println("== 5. Partial Prefix Selection & Manual Breaks ==");
        List<PinyinEngine.Prefix> prefixes = engine.prefixCandidates(
                "zmshoufei", Dict.MODE_FULL, Collections.<String>emptyList(), Collections.<Integer>emptyList());
        boolean hasZenmePrefix = false;
        for (PinyinEngine.Prefix p : prefixes) {
            if ("怎么".equals(p.word) && p.consumed == 2 && "zm".equals(p.typed) && "zenme".equals(p.key)) {
                hasZenmePrefix = true;
                break;
            }
        }
        check("zmshoufei partial prefix 怎么 (consumed=2, typed=zm)", hasZenmePrefix, "prefixes=" + prefixes.size());

        List<String> breakCands = engine.candidates("zmshoufei", 12, Dict.MODE_FULL,
                Collections.<String>emptyList(), Collections.singletonList(2));
        check("zm'shoufei with break@2 -> 怎么收费 #1", !breakCands.isEmpty() && "怎么收费".equals(breakCands.get(0)),
                "got=" + breakCands);

        System.out.println("== 6. UserLexicon Jianpin & Mixed Recall ==");
        userLex.learn("迷你输入法", "minishurufa");
        checkRank(engine, "mnsrf", "迷你输入法", 1);
        checkRank(engine, "mnshurufa", "迷你输入法", 1);

        System.out.println("== 7. Full-Pinyin & Syllable-Prefix Non-Regression ==");
        checkRank(engine, "beij", "北京", 1);
        checkRank(engine, "sh", "是", 5);
        checkRank(engine, "sh", "上海", 12);
        checkRank(engine, "zh", "这", 5);
        checkRank(engine, "zh", "最后", 12);
        List<String> soCands = engine.candidates("so", 8, Dict.MODE_FULL);
        check("so keeps syllable prefix (送/搜/所有/搜索)",
                soCands.contains("送") || soCands.contains("搜") || soCands.contains("所有") || soCands.contains("搜索"),
                "so=" + soCands);
        List<String> fanCands = engine.candidates("fan", 8, Dict.MODE_FULL);
        check("fan keeps full-pinyin single chars first", !fanCands.isEmpty() && fanCands.get(0).length() == 1,
                "fan=" + fanCands);
        List<String> banCands = engine.candidates("ban", 8, Dict.MODE_FULL);
        check("ban keeps full-pinyin single chars first", !banCands.isEmpty() && banCands.get(0).length() == 1,
                "ban=" + banCands);
        checkRank(engine, "nihao", "你好", 1);
        checkRank(engine, "women", "我们", 1);
        checkRank(engine, "shanghai", "上海", 1);

        System.out.println("== 8. 26-Key QWERTY Typo & Transposition Correction ==");
        checkRank(engine, "nihoa", "你好", 1);
        checkRank(engine, "beijign", "北京", 1);
        checkRank(engine, "womne", "我们", 1);
        checkRank(engine, "zenem", "怎么", 1);
        checkRank(engine, "shemne", "什么", 1);
        checkRank(engine, "xinazai", "现在", 1);
        checkRank(engine, "zhognguo", "中国", 1);
        checkRank(engine, "nihaao", "你好", 1);
        checkRank(engine, "womenn", "我们", 1);
        checkRank(engine, "beijjing", "北京", 1);
        checkRank(engine, "zhegw", "这个", 1);
        checkRank(engine, "nihap", "你好", 1);
        checkRank(engine, "beijinh", "北京", 1);
        checkRank(engine, "beijig", "北京", 1);
        checkRank(engine, "zhonggo", "中国", 1);
        checkRank(engine, "shurfa", "输入法", 2);
        checkRank(engine, "nihai", "你还", 1);

        System.out.println("== 9. lue / nue Alias Compatibility ==");
        checkRank(engine, "lue", "略", 1);
        checkRank(engine, "nue", "虐", 1);
        checkRank(engine, "hulue", "忽略", 1);
        checkRank(engine, "zhanlue", "战略", 1);
        checkRank(engine, "celue", "策略", 1);
        checkRank(engine, "gonglue", "攻略", 1);
        checkRank(engine, "nuedai", "虐待", 1);
        List<String> splitLue = engine.candidates("lue", 12, Dict.MODE_FULL,
                Collections.<String>emptyList(), Collections.singletonList(2));
        check("lu'e break@2 excludes 略", !splitLue.contains("略"), "got=" + splitLue);

        if (args.length >= 4) {
            System.out.println("== 10. Inline English in 26-Key Chinese Mode ==");
            CompletionLexicon enLex = new CompletionLexicon();
            try (FileInputStream in = new FileInputStream(args[3])) {
                enLex.load(in);
            }
            String[][] promoteCases = {
                    {"ok", "OK"}, {"wifi", "WiFi"}, {"app", "app"}, {"excel", "Excel"},
                    {"hello", "hello"}, {"ppt", "PPT"}, {"pdf", "PDF"},
                    {"iphone", "iPhone"}, {"github", "GitHub"}, {"sorry", "sorry"}
            };
            for (String[] tc : promoteCases) {
                List<String> zh = engine.candidates(tc[0], 12, Dict.MODE_FULL);
                CompletionLexicon.InlineEnglish ie = enLex.inlineEnglishForChinese(
                        tc[0], engine.lastCleanFullMatch(), engine.lastTopSingleWord(), zh.isEmpty());
                check("inline EN " + tc[0] + " -> " + tc[1],
                        ie.promoteFirst && !ie.words.isEmpty() && tc[1].equals(ie.words.get(0)),
                        "promote=" + ie.promoteFirst + " words=" + ie.words + " zh=" + zh);
            }
            String[] keepChinese = {"sm", "zm", "zmshoufei", "me", "he", "ai", "sh", "pm", "so", "no", "we"};
            for (String q : keepChinese) {
                List<String> zh = engine.candidates(q, 12, Dict.MODE_FULL);
                CompletionLexicon.InlineEnglish ie = enLex.inlineEnglishForChinese(
                        q, engine.lastCleanFullMatch(), engine.lastTopSingleWord(), zh.isEmpty());
                check("inline EN never hijacks " + q, !ie.promoteFirst,
                        "promote=" + ie.promoteFirst + " words=" + ie.words);
            }
        }

        if (hasCharLm) {
            System.out.println("== 11. Long Pure-Jianpin Spoken Sentences ==");
            checkRank(engine, "jwqncf", "今晚请你吃饭", 1);
            checkRank(engine, "jwqncf", "今晚去哪吃饭", 6);
            List<String> jwTop8 = engine.candidates("jwqncf", 8, Dict.MODE_FULL);
            check("jwqncf excludes rare 3+3 salads",
                    !jwTop8.contains("焦文期能充分") && !jwTop8.contains("界外球能充分")
                            && !jwTop8.contains("截尾犬能充分") && !jwTop8.contains("健慰器能充分"),
                    "top8=" + jwTop8);
            checkRank(engine, "jtqncf", "今天请你吃饭", 1);
            checkRank(engine, "jtqncf", "今天去哪吃饭", 5);
            checkRank(engine, "mtqncf", "明天请你吃饭", 1);
            checkRank(engine, "mtqncf", "明天去哪吃饭", 5);
            checkRank(engine, "wmqncf", "我们请你吃饭", 1);
            checkRank(engine, "wmqncf", "我们去哪吃饭", 5);
            checkRank(engine, "nwsqnl", "你晚上去哪里", 1);
            checkRank(engine, "nxblm", "你下班了吗", 10);
            checkRank(engine, "wqncf", "我请你吃饭", 1);
            checkRank(engine, "wxcf", "我想吃饭", 3);
            checkRank(engine, "wxqcf", "我想去吃饭", 3);
            checkRank(engine, "wxhj", "我想回家", 3);
            checkRank(engine, "wycf", "我要吃饭", 3);
            checkRank(engine, "wmqcf", "我们去吃饭", 3);
            checkRank(engine, "bwkyx", "帮我看一下", 1);
            checkRank(engine, "mfnl", "麻烦你了", 1);
            checkRank(engine, "xknl", "辛苦你了", 3);
            checkRank(engine, "gwddh", "给我打电话", 1);
            checkRank(engine, "jttqzh", "今天天气真好", 3);
            checkRank(engine, "jttqhh", "今天天气很好", 3);
            checkRank(engine, "fcgx", "非常感谢", 3);
            checkRank(engine, "bykq", "不用客气", 5);
            checkRank(engine, "lsxx", "路上小心", 5);
        }

        // Latency benchmark
        String[] benchQueries = {"sm", "zm", "zmshoufei", "zmsf", "smshihou", "wmxianzai", "shf", "zmban", "buqchu", "bjdx", "jwqncf"};
        for (String q : benchQueries) engine.candidates(q, 160, Dict.MODE_FULL);
        long[] times = new long[50];
        for (int i = 0; i < times.length; i++) {
            String q = benchQueries[i % benchQueries.length];
            long s = System.nanoTime();
            engine.candidates(q, 160, Dict.MODE_FULL);
            times[i] = System.nanoTime() - s;
        }
        Arrays.sort(times);
        double p50 = times[25] / 1e6;
        double p95 = times[47] / 1e6;
        check("mixed jianpin p95 < 25ms", p95 < 25.0, String.format(Locale.ROOT, "p95=%.2fms", p95));

        System.out.printf(Locale.ROOT,
                "JianpinMixedTest %s: %d checks (%d failures) | dict_load=%dms p50=%.2fms p95=%.2fms%n",
                failures == 0 ? "PASS" : "FAIL", checks, failures, loadMs, p50, p95);
        if (failures > 0) System.exit(1);
    }
}
