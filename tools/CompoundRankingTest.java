import com.minime.ime.BigramLm;
import com.minime.ime.Dict;
import com.minime.ime.NeuralReranker;
import com.minime.ime.PinyinEngine;
import com.minime.ime.UserLexicon;

import java.io.FileInputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;

/**
 * Regression suite for productive multi-syllable compounds (2+1 and 3+1 nominal
 * compounds such as 保安证, 测试部, 保安室, 退款单, 扫码器, 方案书, 无人机证),
 * rare-fuzzy hijacking protection, and everyday spoken 2+1 non-regression.
 */
public final class CompoundRankingTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok, String detail) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + " :: " + detail);
        }
    }

    private static void checkRank(PinyinEngine engine, String input, int mode, String expected, int maxRank) {
        List<String> cands = engine.candidates(input, 16, mode);
        int idx = cands.indexOf(expected);
        int rank = idx < 0 ? -1 : idx + 1;
        List<String> preview = cands.subList(0, Math.min(8, cands.size()));
        check(input + " -> " + expected + " (top " + maxRank + ")",
                rank > 0 && rank <= maxRank,
                "got rank=" + rank + " top=" + preview);
    }

    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        try (FileInputStream in = new FileInputStream(args[0])) {
            dict.load(in);
        }
        BigramLm bigram = new BigramLm();
        try (FileInputStream in = new FileInputStream(args[1])) {
            bigram.load(in);
        }
        NeuralReranker reranker = new NeuralReranker();
        try (FileInputStream in = new FileInputStream(args[2])) {
            reranker.load(in);
        }
        UserLexicon userLex = new UserLexicon(Files.createTempDirectory("minime-cmp-test").toFile());
        userLex.load();

        PinyinEngine engine = new PinyinEngine(dict);
        engine.setBigramLm(bigram);
        engine.setUserLexicon(userLex);

        // 1. Must work cleanly EVEN WITHOUT NeuralReranker (e.g. AI reranking disabled / budget timeout)
        engine.setNeuralReranker(null);
        checkRank(engine, "baoanzheng", Dict.MODE_FULL, "保安证", 1);
        checkRank(engine, "tingchezheng", Dict.MODE_FULL, "停车证", 1);
        checkRank(engine, "menjinzheng", Dict.MODE_FULL, "门禁证", 1);
        checkRank(engine, "danshenzheng", Dict.MODE_FULL, "单身证", 1);
        checkRank(engine, "ceshibu", Dict.MODE_FULL, "测试部", 1);
        checkRank(engine, "chanpinbu", Dict.MODE_FULL, "产品部", 1);
        checkRank(engine, "baoanshi", Dict.MODE_FULL, "保安室", 2);
        checkRank(engine, "tuikuandan", Dict.MODE_FULL, "退款单", 1);
        checkRank(engine, "saomaqi", Dict.MODE_FULL, "扫码器", 3);
        checkRank(engine, "fanganshu", Dict.MODE_FULL, "方案书", 1);
        checkRank(engine, "wurenjizheng", Dict.MODE_FULL, "无人机证", 1);
        checkRank(engine, "bingfangfei", Dict.MODE_FULL, "病房费", 1);

        // Rare fuzzy word (保安镇 freq=4) must never hijack literal baoanzheng
        List<String> baoanNoNn = engine.candidates("baoanzheng", 12, Dict.MODE_FULL);
        check("baoanzheng no-NN #1 not 保安镇",
                !baoanNoNn.isEmpty() && !"保安镇".equals(baoanNoNn.get(0)),
                "got=" + baoanNoNn);

        // 2. Full pipeline WITH NeuralReranker
        engine.setNeuralReranker(reranker);
        checkRank(engine, "baoanzheng", Dict.MODE_FULL, "保安证", 1);
        checkRank(engine, "yishizheng", Dict.MODE_FULL, "医师证", 1);
        checkRank(engine, "gonganzheng", Dict.MODE_FULL, "公安证", 1);
        checkRank(engine, "caipanzheng", Dict.MODE_FULL, "裁判证", 1);
        checkRank(engine, "kuaijizheng", Dict.MODE_FULL, "会计证", 1);
        checkRank(engine, "chachezheng", Dict.MODE_FULL, "叉车证", 1);
        checkRank(engine, "baoxianzheng", Dict.MODE_FULL, "保险证", 1);
        checkRank(engine, "congyezheng", Dict.MODE_FULL, "从业证", 1);
        checkRank(engine, "shangbiaozheng", Dict.MODE_FULL, "商标证", 1);
        checkRank(engine, "hangongzheng", Dict.MODE_FULL, "焊工证", 2);
        checkRank(engine, "menjinzheng", Dict.MODE_FULL, "门禁证", 3);
        checkRank(engine, "tingchezheng", Dict.MODE_FULL, "停车证", 3);
        checkRank(engine, "hushizheng", Dict.MODE_FULL, "护士证", 5);
        checkRank(engine, "chushizheng", Dict.MODE_FULL, "厨师证", 5);
        checkRank(engine, "danshenzheng", Dict.MODE_FULL, "单身证", 5);
        checkRank(engine, "wurenjizheng", Dict.MODE_FULL, "无人机证", 5);

        // Productive non-证 nominal suffixes
        checkRank(engine, "chanpinbu", Dict.MODE_FULL, "产品部", 1);
        checkRank(engine, "ceshibu", Dict.MODE_FULL, "测试部", 2);
        checkRank(engine, "baoanshi", Dict.MODE_FULL, "保安室", 1);
        checkRank(engine, "shoushushi", Dict.MODE_FULL, "手术室", 1);
        checkRank(engine, "tuikuandan", Dict.MODE_FULL, "退款单", 1);
        checkRank(engine, "shouhuodan", Dict.MODE_FULL, "收货单", 2);
        checkRank(engine, "saomaqi", Dict.MODE_FULL, "扫码器", 1);
        checkRank(engine, "fanganshu", Dict.MODE_FULL, "方案书", 1);
        checkRank(engine, "bingfangfei", Dict.MODE_FULL, "病房费", 1);
        checkRank(engine, "laoshiqun", Dict.MODE_FULL, "老师群", 1);
        checkRank(engine, "tijianbiao", Dict.MODE_FULL, "体检表", 1);
        checkRank(engine, "dakaji", Dict.MODE_FULL, "打卡机", 1);
        checkRank(engine, "gongsimen", Dict.MODE_FULL, "公司们", 3);
        checkRank(engine, "chanpinguan", Dict.MODE_FULL, "产品官", 5);

        // 3. T9 productive compounds
        checkRank(engine, "2262694364", Dict.MODE_T9, "保安证", 6);
        checkRank(engine, "58245494364", Dict.MODE_T9, "会计证", 3);
        checkRank(engine, "46642694364", Dict.MODE_T9, "公安证", 3);
        checkRank(engine, "242674628", Dict.MODE_T9, "产品部", 1);
        checkRank(engine, "2374428", Dict.MODE_T9, "测试部", 4);
        checkRank(engine, "22626744", Dict.MODE_T9, "保安室", 4);
        checkRank(engine, "8845826326", Dict.MODE_T9, "退款单", 3);

        // 4. Everyday spoken 2+1 non-regression & fuzzy/spam invariants
        checkRank(engine, "woyeshi", Dict.MODE_FULL, "我也是", 1);
        checkRank(engine, "jintianshi", Dict.MODE_FULL, "今天是", 1);
        checkRank(engine, "shenmeshi", Dict.MODE_FULL, "什么事", 2);
        checkRank(engine, "gongzuoshi", Dict.MODE_FULL, "工作时", 2);
        checkRank(engine, "zaiyiqi", Dict.MODE_FULL, "在一起", 1);
        checkRank(engine, "keyibu", Dict.MODE_FULL, "可以不", 1);
        checkRank(engine, "shibushi", Dict.MODE_FULL, "是不是", 1);
        checkRank(engine, "haobuhao", Dict.MODE_FULL, "好不好", 1);
        checkRank(engine, "zhendema", Dict.MODE_FULL, "真的吗", 1);
        checkRank(engine, "shijianchang", Dict.MODE_FULL, "时间长", 1);
        checkRank(engine, "zongguo", Dict.MODE_FULL, "中国", 1);
        checkRank(engine, "sanhai", Dict.MODE_FULL, "上海", 1);
        checkRank(engine, "lanjing", Dict.MODE_FULL, "南京", 2);

        List<String> mdx = engine.candidates("maidongxi", 12, Dict.MODE_FULL);
        check("maidongxi suppresses S: 1+2 spam",
                mdx.contains("买东西") && !mdx.contains("麦东西") && !mdx.contains("埋东西"),
                "got=" + mdx);

        System.out.printf(Locale.ROOT, "CompoundRankingTest %s: %d checks (%d failures)%n",
                failures == 0 ? "PASS" : "FAIL", checks, failures);
        if (failures > 0) System.exit(1);
    }
}
