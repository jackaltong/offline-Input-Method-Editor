import com.minime.ime.*;
import java.io.*;
import java.util.*;

/**
 * Verifies Plan A clean-room invariants:
 * - Unlicensed third-party dictionaries stripped (~487k clean entries vs ~890k legacy)
 * - Everyday spoken 2-char combos, medical/geo/macro/cuisine guardrails preserved
 * - Editorial polyphonic minority-reading caps prevent particle hijack
 * - Empty stocks.tsv stub loads cleanly with 0 entries
 * - Clean SCOWL english.tsv and curated mixed.tsv load and match cleanly
 */
public final class CleanComplianceTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        dict.load(new FileInputStream(args[0]));
        int size = dict.size();
        check(size >= 480000 && size <= 530000, "unexpected clean dict size: " + size);

        PinyinEngine engine = new PinyinEngine(dict);

        // 1. Everyday spoken combos & previous iteration guardrails
        String[][] mustRecall = {
                {"这是", "zheshi"}, {"这一", "zheyi"}, {"有个", "youge"},
                {"我要", "woyao"}, {"我能", "woneng"}, {"很难", "hennan"},
                {"还会", "haihui"}, {"只会", "zhihui"}, {"两人", "liangren"},
                {"多人", "duoren"}, {"号线", "haoxian"}, {"吃饭吧", "chifanba"},
                {"降准降息", "jiangzhunjiangxi"}, {"降息", "jiangxi"},
                {"红烧鳜鱼", "hongshaoguiyu"}, {"鳜鱼", "guiyu"},
                {"肠镜", "changjing"}, {"襄樊", "xiangfan"},
                {"代理行", "dailihang"}, {"水电费", "shuidianfei"},
                {"你又不知道", "niyoubuzhidao"}, {"我又不知道", "woyoubuzhidao"},
                {"你再看看吧", "nizaikankanba"}, {"这又不是我的错", "zheyoubushiwodecuo"},
                {"你就放心吧", "nijiufangxinba"}, {"那可怎么办", "nakezenmeban"},
                {"便宜", "pianyi"}, {"便宜点", "pianyidian"}, {"便宜一点", "pianyiyidian"},
                {"瞅瞅", "chouchou"}, {"瞅一眼", "chouyiyan"}, {"瞧瞧", "qiaoqiao"},
                {"逛逛", "guangguang"}, {"尝尝", "changchang"}, {"唠唠", "laolao"},
                {"捏捏", "nienie"}, {"搜搜", "sousou"}, {"溜达溜达", "liudaliuda"},
                {"商量商量", "shangliangshangliang"}, {"靠谱点", "kaopudian"}, {"小心点", "xiaoxindian"},
                {"重点", "zhongdian"}, {"那些", "naxie"}, {"不了", "buliao"},
                {"复制链接", "fuzhilianjie"}, {"大夫", "daifu"}, {"穿着", "chuanzhe"},
                {"事儿", "shier"}, {"点儿", "dianer"}, {"一点儿", "yidianer"}, {"玩意儿", "wanyier"},
                {"嫁给", "jiagei"}, {"给出", "geichu"}, {"写给", "xiegei"}, {"让给", "ranggei"},
                {"太棒了", "taibangle"}, {"就行了", "jiuxingle"}, {"受够了", "shougoule"},
                {"副局长", "fujuzhang"}, {"副省长", "fushengzhang"}, {"所长", "suozhang"},
                {"一切都是", "yiqiedoushi"}, {"静静地", "jingjingde"}, {"默默地", "momode"},
                {"落空", "luokong"}, {"不粘锅", "bunianguo"}, {"都柏林", "dubolin"}
        };
        for (String[] pair : mustRecall) {
            String word = pair[0], py = pair[1];
            List<String> full = engine.candidates(py, 16, Dict.MODE_FULL);
            check(full.contains(word), "Full missing " + word + " (" + py + "): " + full);
            List<String> t9 = engine.candidatesT9(Dict.digitsOf(py), 24);
            check(t9.contains(word), "T9 missing " + word + " (" + py + "): " + t9);
        }
        // Locked syllable prefix check for screenshot case: pian'yi'dian -> 便宜点 #1
        List<String> lockedPianyi = engine.candidates(
                Dict.digitsOf("pianyidian"), 12, Dict.MODE_T9, Arrays.asList("pian", "yi"));
        check(!lockedPianyi.isEmpty() && lockedPianyi.get(0).equals("便宜点"),
                "Locked [pian,yi] pianyidian must put 便宜点 #1: " + lockedPianyi);
        List<String> fullPianyi = engine.candidates("pianyi", 8, Dict.MODE_FULL);
        check(!fullPianyi.isEmpty() && fullPianyi.get(0).equals("便宜"),
                "Full pianyi must put 便宜 #1: " + fullPianyi);
        List<String> fullChouchou = engine.candidates("chouchou", 8, Dict.MODE_FULL);
        check(!fullChouchou.isEmpty() && fullChouchou.get(0).equals("瞅瞅"),
                "Full chouchou must put 瞅瞅 #1: " + fullChouchou);

        // 2. Polyphonic minority-reading cap checks (zero cn-corpus dependency)
        List<String> di = engine.candidates("di", 10, Dict.MODE_FULL);
        check(!di.isEmpty() && !di.get(0).equals("的"), "的/di must not beat 地/第: " + di);
        List<String> liao = engine.candidates("liao", 10, Dict.MODE_FULL);
        check(!liao.isEmpty() && !liao.get(0).equals("了"), "了/liao must not beat 聊/料: " + liao);
        List<String> du = engine.candidates("du", 10, Dict.MODE_FULL);
        check(!du.isEmpty() && !du.get(0).equals("都"), "都/du must not beat 读/度: " + du);
        List<String> t9_54 = engine.candidatesT9("54", 10);
        check(!t9_54.isEmpty() && t9_54.get(0).equals("里"), "54 must put 里 first (not 给/ji): " + t9_54);

        // 3. Empty clean-room stocks.tsv stub
        CompletionLexicon stocks = new CompletionLexicon();
        stocks.load(new FileInputStream(args[1]));
        check(stocks.size() == 0, "stocks.tsv must contain 0 entries, got " + stocks.size());
        check(stocks.exact("pingan", false).isEmpty(), "empty stocks exact lookup");

        // 4. Clean SCOWL english.tsv & curated mixed.tsv
        CompletionLexicon en = new CompletionLexicon();
        en.load(new FileInputStream(args[2]));
        check(en.size() >= 35000, "SCOWL english size too small: " + en.size());
        check(en.english("than", 12).contains("thanks"), "english thanks");
        check(en.english("meet", 12).contains("meeting"), "english meeting");

        CompletionLexicon mixed = new CompletionLexicon();
        mixed.load(new FileInputStream(args[3]));
        check(mixed.size() >= 100, "curated mixed size too small: " + mixed.size());
        boolean hasAi = false, hasBchao = false;
        for (CompletionLexicon.Entry e : mixed.matches("aizhushou", false, 12)) {
            if ("AI助手".equals(e.word)) hasAi = true;
        }
        for (CompletionLexicon.Entry e : mixed.matches("bchao", false, 12)) {
            if ("B超".equals(e.word)) hasBchao = true;
        }
        check(hasAi && hasBchao, "curated mixed entries missing");

        // 5. Candidate cleanliness & anti-nonsense composed pruning checks (v1.38.1)
        List<String> t9Sqk = engine.candidatesT9(Dict.digitsOf("shaqingkuang"), 24);
        check(!t9Sqk.isEmpty() && t9Sqk.get(0).equals("啥情况") && t9Sqk.size() <= 4,
                "T9 shaqingkuang must be clean with 啥情况 #1: " + t9Sqk);
        for (String junk : new String[]{"傻情况", "沙情况", "鲨情况", "砂情况", "死啊情况", "日啊情况", "杀轻狂"}) {
            check(!t9Sqk.contains(junk), "T9 shaqingkuang must not contain junk " + junk + ": " + t9Sqk);
        }
        List<String> t9SqkTypo = engine.candidatesT9("74276458264", 24);
        check(t9SqkTypo.subList(0, Math.min(2, t9SqkTypo.size())).contains("啥情况"),
                "T9 typo 74276458264 must recover 啥情况 top2: " + t9SqkTypo);
        for (String junk : new String[]{"沙儿倪匡", "傻儿迷狂", "沙儿迷狂", "是啊情况", "死病况"}) {
            check(!t9SqkTypo.contains(junk), "T9 typo 74276458264 must not contain junk " + junk + ": " + t9SqkTypo);
        }
        List<String> t9Wqk = engine.candidatesT9(Dict.digitsOf("wenqingkuang"), 24);
        check(!t9Wqk.isEmpty() && t9Wqk.get(0).equals("问情况") && t9Wqk.size() <= 4,
                "Unseen 3-char composed wenqingkuang must not flood page: " + t9Wqk);
        List<String> fullMdx = engine.candidates("maidongxi", 24, Dict.MODE_FULL);
        check(fullMdx.size() <= 4 && fullMdx.contains("买东西") && fullMdx.contains("卖东西")
                && !fullMdx.contains("麦东西") && !fullMdx.contains("埋东西"),
                "FULL maidongxi must not flood with 麦东西/埋东西: " + fullMdx);
        List<String> t9Chg = engine.candidatesT9(Dict.digitsOf("chihuoguo"), 24);
        check(!t9Chg.isEmpty() && t9Chg.get(0).equals("吃火锅") && t9Chg.size() <= 4
                && !t9Chg.contains("吃滚滚") && !t9Chg.contains("持货或"),
                "T9 chihuoguo must not flood with 吃滚滚/持货或: " + t9Chg);
        List<String> t9Hsgy = engine.candidatesT9(Dict.digitsOf("hongshaoguiyu"), 24);
        check(t9Hsgy.contains("红烧桂鱼") && t9Hsgy.contains("红烧鳜鱼")
                && !t9Hsgy.contains("哄骗贵族") && !t9Hsgy.contains("红杉贵族"),
                "T9 hongshaoguiyu must keep domain dishes and prune 哄骗贵族: " + t9Hsgy);

        // 6. Anti-pollution & sensitive-word cap invariants (v1.54.0)
        // 6a. Black-gray SEO spam and malformed 'xx' entries must be physically purged.
        String[][] purgedEntries = {
                {"baoyangwang", "包养网"}, {"baoyangjiage", "包养价格"},
                {"daroubang", "大肉棒"}, {"xx", "小姐"}, {"xx", "学校"}, {"xx", "信息"}
        };
        for (String[] pair : purgedEntries) {
            for (Dict.Entry e : dict.exact(pair[0], Dict.MODE_FULL)) {
                check(!pair[1].equals(e.word),
                        "Purged spam/corrupt entry still in dict.bin: " + pair[0] + " -> " + pair[1]);
            }
        }
        // 6b. Sensitive adult/gambling words remain typeable in exact 26-key, but capped <= 18
        //     so they stay demoted to back pages and never hijack ambiguous T9/prefix top slots.
        String[][] cappedSensitive = {
                {"jinv", "妓女"}, {"baoyang", "包养"}, {"zuoai", "做爱"}, {"duchang", "赌场"},
                {"maiyin", "卖淫"}, {"piaochang", "嫖娼"}, {"qiangjian", "强奸"}
        };
        for (String[] pair : cappedSensitive) {
            int maxFreq = -1;
            for (Dict.Entry e : dict.exact(pair[0], Dict.MODE_FULL)) {
                if (pair[1].equals(e.word)) maxFreq = Math.max(maxFreq, e.freq);
            }
            check(maxFreq >= 0 && maxFreq <= 18,
                    "Sensitive word " + pair[1] + " (" + pair[0] + ") must be capped in [1,18], got " + maxFreq);
        }
        // 6c. Unattested web-novel / new-word pollution must never hijack everyday words.
        List<String> t9_5468 = engine.candidatesT9("5468", 25);
        check(!t9_5468.isEmpty() && t9_5468.get(0).equals("今天"),
                "T9 5468 (jint) must rank 今天 #1: " + t9_5468.subList(0, Math.min(10, t9_5468.size())));
        List<String> t9_5468_top10 = t9_5468.subList(0, Math.min(10, t9_5468.size()));
        check(!t9_5468_top10.contains("李慕") && !t9_5468_top10.contains("妓女"),
                "T9 5468 top10 must stay free of 李慕/妓女: " + t9_5468_top10);
        String[][] antiHijackFull = {
                {"baoyang", "保养"}, {"zuobi", "作弊"}, {"nansheng", "男生"},
                {"mianbao", "面包"}, {"heyue", "合约"}, {"mozu", "模组"}
        };
        for (String[] pair : antiHijackFull) {
            List<String> cands = engine.candidates(pair[0], 8, Dict.MODE_FULL);
            check(!cands.isEmpty() && pair[1].equals(cands.get(0)),
                    "Full " + pair[0] + " must put " + pair[1] + " #1: " + cands);
        }
        List<String> fullLinyu = engine.candidates("linyu", 8, Dict.MODE_FULL);
        check(fullLinyu.subList(0, Math.min(2, fullLinyu.size())).contains("淋浴")
                && !"林宇".equals(fullLinyu.get(0)),
                "Full linyu must put 淋浴 in top2 without web-novel 林宇 hijack: " + fullLinyu);
        // 6d. Non-final '儿' corruption & single-letter bogus compounds must never appear.
        List<String> t9Bus = engine.candidatesT9(Dict.digitsOf("bus"), 10);
        check(!t9Bus.contains("不儿"), "T9 bus must not contain bogus 不儿: " + t9Bus);
        List<String> t9Wom = engine.candidatesT9(Dict.digitsOf("wom"), 10);
        check(!t9Wom.contains("我姆") && !t9Wom.contains("我呣"), "T9 wom must not contain bogus 我姆: " + t9Wom);

        System.out.println("CleanComplianceTest PASS: " + checks + " checks | dict=" + size
                + " stocks=0 en=" + en.size() + " mixed=" + mixed.size());
    }
}
