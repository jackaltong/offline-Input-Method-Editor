import com.minime.ime.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Guardrail verifying everyday spoken Chinese words, verb reduplications
 * (找找/查查/聊聊/算算/写写/读读), A-不-A questions (来不来/急不急/对不对/要不要),
 * and high-frequency chat phrases stay on the first screen in both Full and T9
 * (with both BigramLm and NeuralReranker attached).
 */
public final class ConversationRankingTest {
    private static int checks;

    private static void check(String msg, boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + msg);
    }

    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        dict.load(new FileInputStream(args[0]));
        BigramLm bigram = new BigramLm();
        bigram.load(new FileInputStream(args[1]));
        NeuralReranker nn = new NeuralReranker();
        nn.load(new FileInputStream(args[2]));

        PinyinEngine engine = new PinyinEngine(dict);
        engine.setBigramLm(bigram);
        engine.setNeuralReranker(nn);

        List<String> lines = Files.readAllLines(Paths.get(args[3]), StandardCharsets.UTF_8);
        int total = 0, fullTop1 = 0, fullTop3 = 0, t9Top1 = 0, t9Top6 = 0;
        List<String> misses = new ArrayList<String>();
        for (String line : lines) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\t");
            if (f.length < 4 || !"floor".equals(f[2])) continue;
            String word = f[0], py = f[1];
            boolean singlePolyphonic = word.codePointCount(0, word.length()) == 1
                    && f.length >= 5 && "editorial-polyphonic".equals(f[4]);
            total++;

            List<String> full = engine.candidates(py, 12, Dict.MODE_FULL);
            int rf = full.indexOf(word) + 1;
            if (rf == 1) fullTop1++;
            if (rf >= 1 && rf <= 3) fullTop3++;

            List<String> t9 = engine.candidatesT9(Dict.digitsOf(py), 12);
            int r9 = t9.indexOf(word) + 1;
            if (r9 == 1) t9Top1++;
            if (r9 >= 1 && r9 <= 6) t9Top6++;
            int maxFull = singlePolyphonic ? 6 : 3;
            int maxT9 = singlePolyphonic ? 10 : 6;
            if (rf < 1 || rf > maxFull || r9 < 1 || r9 > maxT9) {
                misses.add(word + "(" + py + ") full=" + rf + " t9=" + r9 + " t9_top6=" + t9.subList(0, Math.min(6, t9.size())));
            }
        }
        check("loaded >= 90 conversational guardrail entries (got " + total + ")", total >= 90);
        check("all conversational entries in Full Top-3 and T9 Top-6; misses=" + misses, misses.isEmpty());

        // Spot-check the specific previously buried words in T9 Top-6
        for (String[] pair : new String[][]{
                {"找找", "zhaozhao"}, {"查查", "chacha"}, {"聊聊", "liaoliao"}, {"算算", "suansuan"},
                {"写写", "xiexie"}, {"读读", "dudu"}, {"来不来", "laibulai"}, {"急不急", "jibuji"},
                {"行吗", "xingma"}, {"搞到", "gaodao"}, {"找找看", "zhaozhaokan"}, {"能不能", "nengbuneng"},
                {"谁的", "shuide"}, {"谁的", "sheide"}, {"代理行", "dailihang"}, {"承兑行", "chengduihang"},
                {"议付行", "yifuhang"}, {"开户行", "kaihuhang"}, {"清算行", "qingsuanhang"}, {"托管行", "tuoguanhang"}
        }) {
            List<String> t9 = engine.candidatesT9(Dict.digitsOf(pair[1]), 6);
            check("T9 top-6 contains " + pair[0] + " (got " + t9 + ")", t9.contains(pair[0]));
        }

        // Systemic polyphonic & sentence checks (1.30.0)
        List<String> sdlh = engine.candidatesT9(Dict.digitsOf("shuidedailihang"), 8);
        check("T9 shuidedailihang contains 谁的代理行 in top-3 (got " + sdlh + ")",
                sdlh.subList(0, Math.min(3, sdlh.size())).contains("谁的代理行"));
        List<String> sdlhFull = engine.candidates("shuidedailihang", 8, Dict.MODE_FULL);
        check("Full shuidedailihang #1 is 谁的代理行 (got " + sdlhFull + ")",
                !sdlhFull.isEmpty() && "谁的代理行".equals(sdlhFull.get(0)));

        // Single-char shui must show 水/谁/睡/税 in top-4, never archaic 说 or traditional 誰/涗
        List<String> shuiFull = engine.candidates("shui", 6, Dict.MODE_FULL);
        check("shui full contains 谁 in top-3 (got " + shuiFull + ")",
                shuiFull.subList(0, Math.min(3, shuiFull.size())).contains("谁"));
        check("shui full top-4 has no archaic 说 or traditional 誰 (got " + shuiFull + ")",
                !shuiFull.subList(0, Math.min(4, shuiFull.size())).contains("说")
                        && !shuiFull.subList(0, Math.min(4, shuiFull.size())).contains("誰"));
        List<String> shuiT9 = engine.candidatesT9(Dict.digitsOf("shui"), 8);
        check("shui T9 contains 谁 in top-6 (got " + shuiT9 + ")",
                shuiT9.subList(0, Math.min(6, shuiT9.size())).contains("谁"));

        // Archaic polyphonic readings must not hijack common single-char syllables
        for (String[] badTop : new String[][]{
                {"hu", "和"}, {"qiang", "将"}, {"dai", "大"}, {"nuo", "那"}, {"mo", "万"},
                {"yin", "听"}, {"ou", "区"}, {"xian", "见"}, {"heng", "行"}, {"pa", "派"},
                {"re", "若"}, {"zhuai", "转"}, {"qia", "卡"}
        }) {
            List<String> r = engine.candidates(badTop[0], 3, Dict.MODE_FULL);
            check("syllable " + badTop[0] + " #1 not archaic " + badTop[1] + " (got " + r + ")",
                    !r.isEmpty() && !badTop[1].equals(r.get(0)));
        }
        // Mojibake / uncalibrated non-GB2312 single chars must never pollute top-8
        for (String[] mojibake : new String[][]{
                {"ren", "紝"}, {"fei", "鐨"}, {"jian", "簡"}, {"lian", "鏈"}, {"qin", "笉"}, {"huo", "鈥"}
        }) {
            List<String> r = engine.candidates(mojibake[0], 8, Dict.MODE_FULL);
            check("syllable " + mojibake[0] + " top-8 free of " + mojibake[1] + " (got " + r + ")",
                    !r.contains(mojibake[1]));
        }

        // 1.31.0: Macro/monetary policy + context rerank after 2-char partial commit + gibberish pruning + jitter-free editingCells
        List<String> jzjxT9 = engine.candidatesT9(Dict.digitsOf("jiangzhunjiangxi"), 8);
        check("T9 jiangzhunjiangxi #1 is 降准降息 (got " + jzjxT9 + ")",
                !jzjxT9.isEmpty() && "降准降息".equals(jzjxT9.get(0)));
        List<String> jzjxFull = engine.candidates("jiangzhunjiangxi", 8, Dict.MODE_FULL);
        check("Full jiangzhunjiangxi #1 is 降准降息 (got " + jzjxFull + ")",
                !jzjxFull.isEmpty() && "降准降息".equals(jzjxFull.get(0)));

        engine.setContextWord("降准");
        engine.setContextText("降准");
        List<String> jxCtx = engine.candidatesT9(Dict.digitsOf("jiangxi"), 8);
        check("T9 jiangxi after 降准 -> 降息 #1 (got " + jxCtx + ")",
                !jxCtx.isEmpty() && "降息".equals(jxCtx.get(0)));
        List<String> jxLockedCtx = engine.candidates(Dict.digitsOf("jiangxi"), 8, Dict.MODE_T9,
                Arrays.asList("jiang", "xi"));
        check("T9 jiangxi (locked tail after prefix commit 降准) -> 降息 #1 (got " + jxLockedCtx + ")",
                !jxLockedCtx.isEmpty() && "降息".equals(jxLockedCtx.get(0)));
        engine.setContextWord(null);
        engine.setContextText(null);

        List<String> zbTypo = engine.candidatesT9(Dict.digitsOf("zhunbeichiece"), 20);
        check("zhunbeichiece #1 is 准备吃饭 (got " + zbTypo + ")",
                !zbTypo.isEmpty() && "准备吃饭".equals(zbTypo.get(0)));
        for (String junk : new String[]{"准备爱和测", "准备比和测", "准备爱和侧", "准备爱和册", "准备比和侧", "准备比和册", "准备爱格策", "准备吃大颚", "准备吃打呃"}) {
            check("zhunbeichiece pruned incoherent " + junk + " (got " + zbTypo + ")", !zbTypo.contains(junk));
        }
        List<String> zbClean = engine.candidatesT9(Dict.digitsOf("zhunbeichifan"), 20);
        check("zhunbeichifan #1 is 准备吃饭 and free of 准备埃格伯 (got " + zbClean + ")",
                !zbClean.isEmpty() && "准备吃饭".equals(zbClean.get(0)) && !zbClean.contains("准备埃格伯"));

        // 1.31.0: 9-key editingCells must never expand into "[jkl]"/"[wxyz]" brackets
        byte[] pylStates = new byte[7];
        List<String> pylCells = Syllables.editingCells(Dict.digitsOf("pinyinl"),
                Arrays.asList("pin", "yin", "5"), null, "pinyinle", false, pylStates);
        check("pinyinl editingCells has 7 single-char cells (got " + pylCells + ")",
                pylCells.size() == 7 && "l".equals(pylCells.get(6)) && pylStates[6] == Syllables.CELL_PARTIAL);
        for (String cell : pylCells) {
            check("pinyinl cell single-char no brackets: " + cell, cell.length() == 1 && !cell.startsWith("["));
        }
        byte[] typoStates = new byte[13];
        List<String> typoCells = Syllables.editingCells(Dict.digitsOf("zhunbeichiece"),
                Arrays.asList("zhun", "bei", "chi", "e", "ce"), null, "zhunbeichifan", true, typoStates);
        check("zhunbeichiece flags mistyped tail key with CELL_WARN",
                typoCells.size() == 13 && typoStates[12] == Syllables.CELL_WARN && typoStates[0] == Syllables.CELL_NORMAL);

        // 1.32.0: Everyday/food/workplace lexicon + PMI context rerank + composed-vs-atomic pruning fix
        List<String> hsgyT9 = engine.candidatesT9(Dict.digitsOf("hongshaoguiyu"), 8);
        check("T9 hongshaoguiyu contains 红烧桂鱼 and 红烧鳜鱼 in top-4 (got " + hsgyT9 + ")",
                hsgyT9.subList(0, Math.min(4, hsgyT9.size())).contains("红烧桂鱼")
                        && hsgyT9.subList(0, Math.min(4, hsgyT9.size())).contains("红烧鳜鱼"));
        List<String> hsgyFull = engine.candidates("hongshaoguiyu", 8, Dict.MODE_FULL);
        check("Full hongshaoguiyu top-2 are 红烧桂鱼 and 红烧鳜鱼 (got " + hsgyFull + ")",
                hsgyFull.size() >= 2 && hsgyFull.subList(0, 2).contains("红烧桂鱼")
                        && hsgyFull.subList(0, 2).contains("红烧鳜鱼"));

        engine.setContextWord("红烧");
        engine.setContextText("红烧");
        List<String> gyCtx = engine.candidatesT9(Dict.digitsOf("guiyu"), 8);
        check("T9 guiyu after 红烧 -> 桂鱼 #1 and 鳜鱼 in top-6 (got " + gyCtx + ")",
                !gyCtx.isEmpty() && "桂鱼".equals(gyCtx.get(0))
                        && gyCtx.subList(0, Math.min(6, gyCtx.size())).contains("鳜鱼"));
        List<String> gyLockedCtx = engine.candidates(Dict.digitsOf("guiyu"), 8, Dict.MODE_T9,
                Arrays.asList("gui", "yu"));
        check("T9 guiyu (locked after 红烧) -> 桂鱼 #1 and 鳜鱼 #2 (got " + gyLockedCtx + ")",
                gyLockedCtx.size() >= 2 && "桂鱼".equals(gyLockedCtx.get(0)) && "鳜鱼".equals(gyLockedCtx.get(1)));
        engine.setContextWord("爆炒");
        engine.setContextText("爆炒");
        List<String> jdCtx = engine.candidatesT9(Dict.digitsOf("jiding"), 6);
        check("T9 jiding after 爆炒 -> 鸡丁 #1 via PMI (got " + jdCtx + ")",
                !jdCtx.isEmpty() && "鸡丁".equals(jdCtx.get(0)));
        engine.setContextWord(null);
        engine.setContextText(null);

        // Unlisted compositional 2-word everyday phrases (verifies universal engine recall)
        for (String[] pair : new String[][]{
                {"hongshaoduobaoyu", "红烧多宝鱼"},
                {"qingzhengshibanyu", "清蒸石斑鱼"},
                {"suanrongdaxia", "蒜蓉大虾"},
                {"dingdingdaka", "钉钉打卡"},
                {"feishuwendang", "飞书文档"},
                {"tuanjianhuodong", "团建活动"}
        }) {
            List<String> r = engine.candidatesT9(Dict.digitsOf(pair[0]), 6);
            check("T9 compositional " + pair[0] + " contains " + pair[1] + " in top-6 (got " + r + ")",
                    r.contains(pair[1]));
        }

        // 1.34.0: Medical, geographic, civic lexicon + locked-syllable exact priority
        List<String> cjFull = engine.candidates("changjing", 6, Dict.MODE_FULL);
        check("Full changjing #1=场景 #2=肠镜 (got " + cjFull + ")",
                cjFull.size() >= 2 && "场景".equals(cjFull.get(0)) && "肠镜".equals(cjFull.get(1)));
        List<String> cjLocked = engine.candidates(Dict.digitsOf("changjing"), 8, Dict.MODE_T9,
                Arrays.asList("chang", "jing"));
        check("T9 locked [chang,jing] contains 场景 and 肠镜 in top-2 (got " + cjLocked + ")",
                cjLocked.size() >= 2 && "场景".equals(cjLocked.get(0)) && "肠镜".equals(cjLocked.get(1)));
        List<String> xfLocked1 = engine.candidates(Dict.digitsOf("xiangfan"), 8, Dict.MODE_T9,
                Arrays.asList("xiang"));
        check("T9 locked [xiang] xiangfan keeps 襄樊 in top-4 without typo displacement (got " + xfLocked1 + ")",
                xfLocked1.subList(0, Math.min(4, xfLocked1.size())).contains("襄樊"));
        List<String> xfLocked2 = engine.candidates(Dict.digitsOf("xiangfan"), 6, Dict.MODE_T9,
                Arrays.asList("xiang", "fan"));
        check("T9 locked [xiang,fan] #1=相反 #2=襄樊 (got " + xfLocked2 + ")",
                xfLocked2.size() >= 2 && "相反".equals(xfLocked2.get(0)) && "襄樊".equals(xfLocked2.get(1)));
        for (String[] pair : new String[][]{
                {"weijing", "胃镜"}, {"caichao", "彩超"}, {"buluofen", "布洛芬"},
                {"xuechanggui", "血常规"}, {"jialiu", "甲流"}, {"xiaohuake", "消化科"},
                {"sailimuhu", "赛里木湖"}, {"wuxianyijin", "五险一金"}
        }) {
            List<String> rf = engine.candidates(pair[0], 3, Dict.MODE_FULL);
            List<String> rt = engine.candidatesT9(Dict.digitsOf(pair[0]), 6);
            check("1.34.0 " + pair[1] + " full top-3 & T9 top-6 (full=" + rf + " t9=" + rt + ")",
                    rf.contains(pair[1]) && rt.contains(pair[1]));
        }

        System.out.printf(Locale.ROOT,
                "ConversationRankingTest PASS: %d checks | total=%d fullT1=%d fullT3=%d t9T1=%d t9T6=%d%n",
                checks, total, fullTop1, fullTop3, t9Top1, t9Top6);
        nn.close();
    }
}
