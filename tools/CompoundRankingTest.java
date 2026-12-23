import com.minime.ime.BigramLm;
import com.minime.ime.CharTrigramLm;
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
        java.io.File charLmFile = new java.io.File(new java.io.File(args[0]).getParentFile(), "charlm.bin");
        if (charLmFile.exists()) {
            CharTrigramLm clm = new CharTrigramLm();
            try (FileInputStream in = new FileInputStream(charLmFile)) {
                clm.load(in);
            }
            engine.setCharTrigramLm(clm);
        }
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

        // 5. Productive 1+2 verb+noun compounds (full, T9 locked, no-NN, and with chat context)
        checkRank(engine, "jiereshui", Dict.MODE_FULL, "接热水", 1);
        checkRank(engine, "daoreshui", Dict.MODE_FULL, "倒热水", 2);
        checkRank(engine, "hereshui", Dict.MODE_FULL, "喝热水", 1);
        checkRank(engine, "nakuaidi", Dict.MODE_FULL, "拿快递", 2);
        checkRank(engine, "jikuaidi", Dict.MODE_FULL, "寄快递", 2);
        checkRank(engine, "jianjidan", Dict.MODE_FULL, "煎鸡蛋", 1);
        checkRank(engine, "guankongtiao", Dict.MODE_FULL, "关空调", 1);
        checkRank(engine, "xiudiannao", Dict.MODE_FULL, "修电脑", 1);
        checkRank(engine, "maizaofan", Dict.MODE_FULL, "买早饭", 1);
        checkRank(engine, "paokafei", Dict.MODE_FULL, "泡咖啡", 1);

        // Context-mode fluency preservation (e.g. chat history "因为倒热水" must NOT demote 接热水!)
        engine.setContextText("因为倒热水");
        engine.setContextWord("热水");
        List<String> ctxFull = engine.candidates("jiereshui", 12, Dict.MODE_FULL);
        check("ctx=因为倒热水 jiereshui -> 接热水 #1",
                !ctxFull.isEmpty() && "接热水".equals(ctxFull.get(0)), "got=" + ctxFull);
        List<String> ctxT9Lock = engine.candidates(Dict.digitsOf("jiereshui"), 12, Dict.MODE_T9,
                java.util.Collections.singletonList("jie"));
        check("ctx=因为倒热水 T9 lock[jie] -> 接热水 #1",
                !ctxT9Lock.isEmpty() && "接热水".equals(ctxT9Lock.get(0)), "got=" + ctxT9Lock);
        engine.setContextText(null);
        engine.setContextWord(null);

        // Without NN: 1+2 verb+noun phrases must still rank cleanly (not pruned behind 届热水/到热水)
        engine.setNeuralReranker(null);
        checkRank(engine, "jiereshui", Dict.MODE_FULL, "接热水", 1);
        checkRank(engine, "daoreshui", Dict.MODE_FULL, "倒热水", 1);
        checkRank(engine, "hereshui", Dict.MODE_FULL, "喝热水", 1);
        checkRank(engine, "jianjidan", Dict.MODE_FULL, "煎鸡蛋", 1);
        checkRank(engine, "chonghuafei", Dict.MODE_FULL, "充话费", 1);
        engine.setNeuralReranker(reranker);

        // 6. Modern vocabulary coverage & homophone calibration (v1.48.0)
        checkRank(engine, "jiangwei", Dict.MODE_FULL, "降维", 1);
        checkRank(engine, "jiangweidaji", Dict.MODE_FULL, "降维打击", 1);
        checkRank(engine, Dict.digitsOf("jiangweidaji"), Dict.MODE_T9, "降维打击", 1);
        checkRank(engine, Dict.digitsOf("jiangwei"), Dict.MODE_T9, "降维", 3);
        checkRank(engine, "suanli", Dict.MODE_FULL, "算力", 1);
        checkRank(engine, "biyuan", Dict.MODE_FULL, "闭源", 1);
        checkRank(engine, "shuangxiu", Dict.MODE_FULL, "双休", 1);
        checkRank(engine, "danxiu", Dict.MODE_FULL, "单休", 1);
        checkRank(engine, "zhijiabi", Dict.MODE_FULL, "质价比", 1);
        checkRank(engine, "kelidu", Dict.MODE_FULL, "颗粒度", 1);
        checkRank(engine, "huadabing", Dict.MODE_FULL, "画大饼", 1);
        checkRank(engine, "fanchagan", Dict.MODE_FULL, "反差感", 1);
        checkRank(engine, "gaoqingshang", Dict.MODE_FULL, "高情商", 1);
        checkRank(engine, "daoshoushouru", Dict.MODE_FULL, "到手收入", 1);
        checkRank(engine, "mianmizhifu", Dict.MODE_FULL, "免密支付", 1);
        checkRank(engine, "dazi", Dict.MODE_FULL, "搭子", 3);

        // 7. Everyday colloquial expressions, exclamations, X死我了 hyperboles,
        //    trailing modal particles & degree-adverb + adjective patterns (v1.52.0)
        checkRank(engine, "wodetianna", Dict.MODE_FULL, "我的天呐", 1);
        checkRank(engine, "wodetianna", Dict.MODE_FULL, "我的天哪", 2);
        checkRank(engine, Dict.digitsOf("wodetianna"), Dict.MODE_T9, "我的天呐", 2);
        checkRank(engine, "tianna", Dict.MODE_FULL, "天呐", 1);
        checkRank(engine, "wodetianla", Dict.MODE_FULL, "我的天啦", 1);
        checkRank(engine, "wodetianye", Dict.MODE_FULL, "我的天耶", 1);
        checkRank(engine, "wodemaye", Dict.MODE_FULL, "我的妈耶", 1);
        checkRank(engine, "aiyowodetianna", Dict.MODE_FULL, "哎哟我的天呐", 1);
        checkRank(engine, "woleigequ", Dict.MODE_FULL, "我勒个去", 1);
        checkRank(engine, "wulegedayu", Dict.MODE_FULL, "无了个大语", 1);
        checkRank(engine, "wofule", Dict.MODE_FULL, "我服了", 1);
        checkRank(engine, "wozhendefule", Dict.MODE_FULL, "我真的服了", 1);
        checkRank(engine, "zhenshide", Dict.MODE_FULL, "真是的", 1);
        checkRank(engine, "leisiwole", Dict.MODE_FULL, "累死我了", 1);
        checkRank(engine, "xiangsiwole", Dict.MODE_FULL, "想死我了", 1);
        checkRank(engine, "jisiwole", Dict.MODE_FULL, "急死我了", 1);
        checkRank(engine, "tongsiwole", Dict.MODE_FULL, "痛死我了", 1);
        checkRank(engine, "lengsiwole", Dict.MODE_FULL, "冷死我了", 1);
        checkRank(engine, "chengsiwole", Dict.MODE_FULL, "撑死我了", 1);
        checkRank(engine, "qishiba", Dict.MODE_FULL, "其实吧", 1);
        checkRank(engine, "bunengba", Dict.MODE_FULL, "不能吧", 1);
        checkRank(engine, "yinggaiba", Dict.MODE_FULL, "应该吧", 1);
        checkRank(engine, "wananla", Dict.MODE_FULL, "晚安啦", 1);
        checkRank(engine, "meishiya", Dict.MODE_FULL, "没事呀", 1);
        checkRank(engine, "duideya", Dict.MODE_FULL, "对的呀", 1);
        checkRank(engine, "zhenlipu", Dict.MODE_FULL, "真离谱", 1);
        checkRank(engine, "haowuyu", Dict.MODE_FULL, "好无语", 1);
        checkRank(engine, "haofanren", Dict.MODE_FULL, "好烦人", 1);
        // Unseen compositional colloquial patterns (not atomic in dict.bin -> algorithm generalization)
        checkRank(engine, "zhenchouxiang", Dict.MODE_FULL, "真抽象", 1);
        checkRank(engine, "haochouxiang", Dict.MODE_FULL, "好抽象", 1);
        checkRank(engine, "zeihaochi", Dict.MODE_FULL, "贼好吃", 1);
        checkRank(engine, "chifanla", Dict.MODE_FULL, "吃饭啦", 1);
        checkRank(engine, "xiabanla", Dict.MODE_FULL, "下班啦", 1);
        checkRank(engine, "shuijiaola", Dict.MODE_FULL, "睡觉啦", 1);
        checkRank(engine, "dagaiba", Dict.MODE_FULL, "大概吧", 1);
        checkRank(engine, "wozhidaola", Dict.MODE_FULL, "我知道啦", 1);

        // 8. Two-char 1+1 compositional fluency, structural-particle anti-gibberish,
        //    rare-polyphonic-reading guard & modern 2-char lexicon (v1.59.2)
        checkRank(engine, "dishui", Dict.MODE_FULL, "抵税", 1);
        checkRank(engine, Dict.digitsOf("dishui"), Dict.MODE_T9, "抵税", 1);
        List<String> dishuiFull25 = engine.candidates("dishui", 25, Dict.MODE_FULL);
        List<String> dishuiT925 = engine.candidatesT9(Dict.digitsOf("dishui"), 25);
        for (String junk : new String[]{"地睡", "低谁", "第睡", "第税", "的谁", "低说", "提水"}) {
            check("26k dishui suppresses gibberish/rare-poly: " + junk,
                    !dishuiFull25.contains(junk), "got=" + dishuiFull25);
            check("T9 dishui suppresses gibberish: " + junk,
                    !dishuiT925.contains(junk), "got=" + dishuiT925);
        }
        // T9 dishui page 1 must also suppress structural particle 1+1 flood (地谁/第谁/地水/第水/底谁/敌谁)
        for (String t9Junk : new String[]{"地谁", "第谁", "地水", "第水", "底谁", "敌谁"}) {
            check("T9 dishui suppresses particle flood: " + t9Junk,
                    !dishuiT925.contains(t9Junk), "got=" + dishuiT925);
        }
        // Even with AI reranking disabled, dishui -> 抵税 #1 and particle gibberish stays suppressed
        engine.setNeuralReranker(null);
        checkRank(engine, "dishui", Dict.MODE_FULL, "抵税", 1);
        checkRank(engine, Dict.digitsOf("dishui"), Dict.MODE_T9, "抵税", 1);
        List<String> dishuiT9NoNn = engine.candidatesT9(Dict.digitsOf("dishui"), 25);
        check("T9 dishui AI-off suppresses 第谁/的谁",
                !dishuiT9NoNn.contains("第谁") && !dishuiT9NoNn.contains("的谁"), "got=" + dishuiT9NoNn);
        engine.setNeuralReranker(reranker);

        // Modern everyday 2-char words across finance / commerce / work / social / life (26k + T9)
        String[][] listed2Char = {
                {"shuidian", "税点", "2", "5"},
                {"dianzi", "垫资", "5", "8"},
                {"zhongqian", "中签", "1", "4"},
                {"dingtou", "定投", "1", "4"},
                {"fanxian", "返现", "4", "10"},
                {"duangong", "断供", "1", "5"},
                {"fapai", "法拍", "2", "5"},
                {"koufei", "扣费", "1", "4"},
                {"baodan", "爆单", "4", "10"},
                {"qiangdan", "抢单", "1", "5"},
                {"fugou", "复购", "1", "5"},
                {"daofu", "到付", "2", "8"},
                {"qujian", "取件", "3", "8"},
                {"jijian", "寄件", "2", "8"},
                {"bikeng", "避坑", "1", "5"},
                {"tice", "提测", "1", "5"},
                {"fengban", "封版", "2", "6"},
                {"tiankeng", "填坑", "2", "6"},
                {"beitiao", "背调", "1", "5"},
                {"zhangxin", "涨薪", "2", "6"},
                {"daoxiu", "倒休", "1", "5"},
                {"guoshen", "过审", "1", "5"},
                {"siyu", "私域", "4", "10"},
                {"lahei", "拉黑", "1", "4"},
                {"huguan", "互关", "1", "5"},
                {"cuigeng", "催更", "1", "5"},
                {"yanghao", "养号", "1", "6"},
                {"nuoche", "挪车", "1", "4"},
                {"guaceng", "剐蹭", "1", "4"},
                {"quanwu", "全屋", "2", "6"},
                {"kongtang", "控糖", "1", "5"},
                {"shuasuan", "刷酸", "1", "5"},
                {"pinzhuo", "拼桌", "1", "5"},
                {"jiala", "加辣", "1", "5"},
                {"weitang", "微糖", "1", "5"},
        };
        for (String[] row : listed2Char) {
            checkRank(engine, row[0], Dict.MODE_FULL, row[1], Integer.parseInt(row[2]));
            checkRank(engine, Dict.digitsOf(row[0]), Dict.MODE_T9, row[1], Integer.parseInt(row[3]));
        }

        // Held-out UNLISTED 2-char 1+1 compositional generalization cases (verified absent from dict.bin!)
        String[][] unlisted2Char = {
                {"xudai", "续贷", "2"},
                {"tuiliu", "推流", "2"},
                {"zhuigeng", "追更", "2"},
                {"puzhuan", "铺砖", "2"},
                {"diujian", "丢件", "2"},
                {"zhuigao", "追高", "3"},
                {"duangeng", "断更", "3"},
                {"kongka", "控卡", "4"},
                {"tuicha", "退差", "4"},
                {"tuidan", "退单", "5"},
                {"touliu", "投流", "5"},
                {"queka", "缺卡", "5"},
                {"fengchuang", "封窗", "5"},
                {"suodan", "锁单", "6"},
                {"jietang", "戒糖", "7"},
                {"gongtan", "公摊", "8"},
        };
        for (String[] row : unlisted2Char) {
            boolean inDict = false;
            for (Dict.Entry de : dict.exact(row[0], Dict.MODE_FULL)) {
                if (row[1].equals(de.word)) { inDict = true; break; }
            }
            check("Unlisted generalization guard (" + row[1] + " not atomic in dict.bin)", !inDict, "found in dict");
            checkRank(engine, row[0], Dict.MODE_FULL, row[1], Integer.parseInt(row[2]));
        }
        // Polyphonic rare-reading & UNK anti-hijacking guards
        List<String> xudaiTop = engine.candidates("xudai", 8, Dict.MODE_FULL);
        check("xudai polyphonic guard: 续贷 beats 许大/需大",
                !xudaiTop.isEmpty() && "续贷".equals(xudaiTop.get(0)), "got=" + xudaiTop);
        List<String> paodanTop5 = engine.candidates("paodan", 5, Dict.MODE_FULL);
        check("paodan polyphonic guard: no 跑石 in top-5",
                !paodanTop5.contains("跑石"), "got=" + paodanTop5);
        List<String> shuasuanTop5 = engine.candidates("shuasuan", 5, Dict.MODE_FULL);
        check("shuasuan UNK guard: no 誜算 in top-5",
                !shuasuanTop5.contains("誜算"), "got=" + shuasuanTop5);

        System.out.printf(Locale.ROOT, "CompoundRankingTest %s: %d checks (%d failures)%n",
                failures == 0 ? "PASS" : "FAIL", checks, failures);
        if (failures > 0) System.exit(1);
    }
}
