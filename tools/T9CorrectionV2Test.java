import com.minime.ime.*;
import java.io.*;
import java.util.*;

/**
 * Self-test suite for MiniIME 1.25.0 T9 lattice correction & touch/timing reweighting:
 *   - multi-word sentence correction (sub, dup-ins, adj-ins, del, transpose, fuzzy)
 *   - T9 fuzzy pinyin (zh/z, ch/c, sh/s, ang/an, eng/en, ing/in, n/l, f/h)
 *   - consecutive multi-key errors (burst2, burst3, two independent errors, fuzzy+sub)
 *   - touch-coordinate & inter-key timing reweighting
 *   - non-interference on clean words, clean sentences, and mid-typing prefixes
 */
public final class T9CorrectionV2Test {
    private static int checks;

    private static void check(String name, boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + name);
    }

    private static List<T9Corrector.Tap> neutralTaps(String digits, long stepMs) {
        List<T9Corrector.Tap> taps = new ArrayList<>();
        long t = 1000L;
        for (int i = 0; i < digits.length(); i++) {
            taps.add(new T9Corrector.Tap(digits.charAt(i), 0f, 0f, t));
            t += stepMs;
        }
        return taps;
    }

    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        dict.load(new FileInputStream(args[0]));
        PinyinEngine engine = new PinyinEngine(dict);
        BigramLm bigram = null;
        if (args.length > 1) {
            bigram = new BigramLm();
            long t0 = System.currentTimeMillis();
            bigram.load(new FileInputStream(args[1]));
            long loadMs = System.currentTimeMillis() - t0;
            check("bigram vocab in [60000,65535]", bigram.vocabSize() >= 60000 && bigram.vocabSize() <= 65535);
            check("bigram edges=500000", bigram.edgeCount() == 500000);
            check("bigram explicit 搞->到", bigram.hasExplicit("搞", "到"));
            check("bigram not explicit 高大->哦", !bigram.hasExplicit("高大", "哦"));
            check("bigram transition 搞->到 > 高大->哦",
                    bigram.transitionBonus("搞", "到") > bigram.transitionBonus("高大", "哦") + 2.0);
            engine.setBigramLm(bigram);
            System.out.println("bigram loaded: V=" + bigram.vocabSize() + " N=" + bigram.edgeCount() + " in " + loadMs + " ms");
        }

        // 1. T9 fuzzy pinyin (word & sentence)
        check("fuzzy zongguo -> 中国 top1",
                engine.candidatesT9(Dict.digitsOf("zongguo"), 3).get(0).equals("中国"));
        check("fuzzy sanhai -> 上海 top1",
                engine.candidatesT9(Dict.digitsOf("sanhai"), 3).get(0).equals("上海"));
        check("fuzzy lanjing -> 南京 top3",
                engine.candidatesT9(Dict.digitsOf("lanjing"), 3).contains("南京"));
        check("fuzzy yinhan -> 银行 top10",
                engine.candidatesT9(Dict.digitsOf("yinhan"), 10).contains("银行"));

        // 2. Multi-word sentence single-error correction (was 0% for non-atomic sentences in 1.24.0)
        String sent = Dict.digitsOf("womenwanshangyiqichifanba"); // 我们晚上一起吃饭吧
        check("clean sentence top1",
                engine.candidatesT9(sent, 12).get(0).equals("我们晚上一起吃饭吧"));
        // 2a. Orthogonal neighbour sub inside sentence (key 5 -> 6)
        String sentSub = sent.substring(0, 6) + "2" + sent.substring(7); // w->a? let's shift '6'->'5'
        // Exact digits of "womenwanshangyiqichifanba": w(9)o(6)m(6)e(3)n(6)w(9)a(2)n(6)s(7)h(4)a(2)n(6)g(4)...
        sentSub = sent.substring(0, 1) + "5" + sent.substring(2); // o(6)->5
        check("sentence sub_orth -> top3",
                engine.candidatesT9(sentSub, 3).contains("我们晚上一起吃饭吧"));
        // 2b. Duplicate insertion inside sentence
        String sentDup = sent.substring(0, 4) + sent.charAt(3) + sent.substring(4);
        check("sentence ins_dup -> top3",
                engine.candidatesT9(sentDup, 3).contains("我们晚上一起吃饭吧"));
        // 2c. Deletion/fuzzy inside sentence (drop '4' = 'h' in chifan -> cifan)
        String sentDel = sent.substring(0, 18) + sent.substring(19);
        check("sentence delete/fuzzy -> top3",
                engine.candidatesT9(sentDel, 3).contains("我们晚上一起吃饭吧"));
        // 2d. Transposition inside sentence
        String sentTr = sent.substring(0, 2) + sent.charAt(3) + sent.charAt(2) + sent.substring(4);
        check("sentence transpose -> top6",
                engine.candidatesT9(sentTr, 6).contains("我们晚上一起吃饭吧"));

        // 3. Consecutive multi-key errors (连续多个键按错)
        // 3a. burst2: zhongguo (94664486) with '66' shifted left to '55' -> 94554486
        check("burst2 zhongguo (66->55) -> top3",
                engine.candidatesT9("94554486", 3).contains("中国"));
        // 3b. burst3: zhongguo (94664486) with 3 consecutive keys '664' shifted down (+1 row) -> '997'
        check("burst3 zhongguo (664->997) -> top6",
                engine.candidatesT9("94997486", 6).contains("中国"));
        String jtq = Dict.digitsOf("jintiantianqihenhao");
        // 3c. Two independent errors in a sentence: shift pos 1 (4->5) and pos 16 (4->5)
        String jtqTwo = jtq.substring(0, 1) + "5" + jtq.substring(2, 16) + "5" + jtq.substring(17);
        check("two_indep sentence -> top6",
                engine.candidatesT9(jtqTwo, 6).contains("今天天气很好"));
        // 3d. Fuzzy + neighbour substitution: zongguo (9664486) + last key 6->5 => 9664485
        check("fuzzy+sub zongguo(6->5) -> top6",
                engine.candidatesT9("9664485", 6).contains("中国"));

        // 4. Touch-coordinate reweighting (P1)
        // Input "64429" (nihao with last key '6' mis-tapped as '9', which is directly below '6'):
        //   - When thumb lands near TOP edge of '9' (ny = -0.45f, pointing UP toward '6'), '你好' is strongly #1.
        //   - When thumb lands dead-center on '64426' (clean), '你好' stays #1.
        List<T9Corrector.Tap> leanUp = neutralTaps("64429", 180L);
        leanUp.set(4, new T9Corrector.Tap('9', 0f, -0.45f, 1720L));
        List<String> withTouch = engine.candidates("64429", 8, Dict.MODE_T9,
                Collections.<String>emptyList(), Collections.<Integer>emptyList(), leanUp);
        check("touch lean toward target -> 你好 top1", !withTouch.isEmpty() && withTouch.get(0).equals("你好"));

        // Directional touch discrimination on "54426" (exact match 利好/记号):
        //   - leaning RIGHT (+0.45f, toward '6') brings 你好 (64426) into top 3;
        //   - leaning LEFT (-0.45f, away from '6') keeps 你好 out of top 3.
        List<T9Corrector.Tap> leanRight = neutralTaps("54426", 180L);
        leanRight.set(0, new T9Corrector.Tap('5', 0.45f, 0f, 1000L));
        List<String> resRight = engine.candidates("54426", 8, Dict.MODE_T9,
                Collections.<String>emptyList(), Collections.<Integer>emptyList(), leanRight);
        List<T9Corrector.Tap> leanLeft = neutralTaps("54426", 180L);
        leanLeft.set(0, new T9Corrector.Tap('5', -0.45f, 0f, 1000L));
        List<String> resLeft = engine.candidates("54426", 8, Dict.MODE_T9,
                Collections.<String>emptyList(), Collections.<Integer>emptyList(), leanLeft);
        check("touch lean right 5->6 boosts 你好 into top3", resRight.subList(0, Math.min(3, resRight.size())).contains("你好"));
        int idxRight = resRight.indexOf("你好");
        int idxLeft = resLeft.indexOf("你好");
        check("touch lean right ranks 你好 higher than lean left", idxRight >= 0 && (idxLeft < 0 || idxRight < idxLeft));

        // 5. Timing reweighting (P1): fast duplicate bounce (40ms) recovers 你好 at #1
        List<T9Corrector.Tap> bounce = neutralTaps("644426", 200L);
        bounce.set(2, new T9Corrector.Tap('4', 0f, 0f, bounce.get(1).timeMs + 40L));
        List<String> resBounce = engine.candidates("644426", 8, Dict.MODE_T9,
                Collections.<String>emptyList(), Collections.<Integer>emptyList(), bounce);
        check("fast bounce 644426 -> 你好 top1", !resBounce.isEmpty() && resBounce.get(0).equals("你好"));

        // 6. Non-interference: clean words & sentences stay #1
        String[][] cleanCases = {
                {"nihao", "你好"}, {"zhongguo", "中国"}, {"shurufa", "输入法"},
                {"woxihuanni", "我喜欢你"}, {"jintiantianqihenhao", "今天天气很好"},
                {"duiya", "对呀"}, {"haode", "好的"}
        };
        for (String[] pair : cleanCases) {
            List<String> r = engine.candidatesT9(Dict.digitsOf(pair[0]), 8);
            check("clean top1 " + pair[0], !r.isEmpty() && r.get(0).equals(pair[1]));
        }

        // 7. User-reported gaodae (426323) regression: 搞到 must recover & beat 高大哦
        String gaodae = Dict.digitsOf("gaodae");
        List<String> gaodaeLocked = engine.candidates(gaodae, 12, Dict.MODE_T9, Collections.singletonList("gao"));
        check("gaodae lock gao -> 搞到 top3 (got " + gaodaeLocked + ")",
                gaodaeLocked.subList(0, Math.min(3, gaodaeLocked.size())).contains("搞到"));
        check("gaodae lock gao -> 高大哦 not #1 (got " + gaodaeLocked + ")",
                !gaodaeLocked.isEmpty() && !gaodaeLocked.get(0).equals("高大哦"));
        List<String> gaodaeUnlocked = engine.candidatesT9(gaodae, 40);
        check("gaodae unlocked -> 高大哦 not top6 (got " + gaodaeUnlocked.subList(0, Math.min(6, gaodaeUnlocked.size())) + ")",
                !gaodaeUnlocked.subList(0, Math.min(6, gaodaeUnlocked.size())).contains("高大哦"));
        check("gaodae unlocked -> 搞到 recalled top30 (rank=" + gaodaeUnlocked.indexOf("搞到") + ")",
                gaodaeUnlocked.indexOf("搞到") >= 0 && gaodaeUnlocked.indexOf("搞到") < 30);

        // 8. Secure field disables T9 correction
        engine.setCorrectionEnabled(false);
        check("secure field disables T9 typo 64429", !engine.candidatesT9("64429", 8).contains("你好"));
        engine.setCorrectionEnabled(true);

        // 9. P2 Personalization (user bigram, touch offset, error confusion, rejection, persistence & clear)
        java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("minime-p2-profile");
        UserLexicon ul = new UserLexicon(tmpDir.toFile());
        ul.learnBigram("明天", "加班");
        ul.learnBigram("明天", "加班");
        for (int i = 0; i < 15; i++) ul.learnTouchOffset(false, '5', 0.25f, -0.10f);
        for (int i = 0; i < 6; i++) ul.learnErrorPair('3', '6');
        ul.rejectCorrection("64429", "你好");
        ul.rejectCorrection("64429", "你好");
        ul.flush();

        UserLexicon reloaded = new UserLexicon(tmpDir.toFile());
        reloaded.load();
        check("persisted user bigram bonus > 0", reloaded.userBigramBonus("明天", "加班") > 0.5);
        check("persisted touch offset X > 0.15", reloaded.touchOffsetX(false, '5') > 0.15f);
        check("persisted touch offset Y < -0.05", reloaded.touchOffsetY(false, '5') < -0.05f);
        check("landscape bucket untouched", reloaded.touchOffsetX(true, '5') == 0f);
        check("persisted error pair discount > 0", reloaded.personalSubDiscount('3', '6') > 0.2);
        check("persisted rejection penalty >= 5.0", reloaded.rejectionPenalty("64429", "你好") >= 5.0);

        engine.setUserLexicon(reloaded);
        List<String> afterReject = engine.candidatesT9("64429", 8);
        check("rejected correction no longer #1 (got " + afterReject + ")",
                afterReject.isEmpty() || !afterReject.get(0).equals("你好"));
        reloaded.clear();
        check("clear wipes user bigram", reloaded.userBigramBonus("明天", "加班") == 0.0);
        check("clear wipes touch offset", reloaded.touchOffsetX(false, '5') == 0f);
        check("clear wipes rejection", reloaded.rejectionPenalty("64429", "你好") == 0.0);
        engine.setUserLexicon(null);

        // 10. Lock-prefix-aware full lattice correction (deletion + multi-word + strict lock immutability)
        List<String> lockDel = engine.candidates("6446", 12, Dict.MODE_T9, Arrays.asList("ni"));
        check("6446 locked 'ni' recovers 你好 via suffix deletion (got " + lockDel + ")", lockDel.contains("你好"));
        List<String> lockBad = engine.candidates("6446", 12, Dict.MODE_T9, Arrays.asList("mi"));
        check("6446 locked 'mi' never mutates locked prefix to 你好", !lockBad.contains("你好"));
        List<String> lockSrf = engine.candidates("748782", 12, Dict.MODE_T9, Arrays.asList("shu"));
        check("748782 locked 'shu' recovers 输入法 via suffix deletion (got " + lockSrf + ")", lockSrf.contains("输入法"));
        List<String> lockMulti = engine.candidates("5468426842674436429", 12, Dict.MODE_T9, Arrays.asList("jin", "tian"));
        check("locked multi-word suffix recovers 今天天气很好 (got " + lockMulti + ")", lockMulti.contains("今天天气很好"));

        // 11. Transactional learnCommit + rollback & implicit-commit anti-pollution
        java.nio.file.Path rbDir = java.nio.file.Files.createTempDirectory("minime-rollback");
        UserLexicon rb = new UserLexicon(rbDir.toFile());
        List<T9Corrector.Tap> exactTaps = Arrays.asList(
                new T9Corrector.Tap('6', 0.25f, 0.10f, 100L),
                new T9Corrector.Tap('4', 0.25f, 0.10f, 200L));
        // Implicit commit (explicitPick=false, e.g. commitPending) must not pollute bigram/touch/error models
        rb.learnCommit("你好", "nihao", "明天", "mingtian", "北京", false, true, false,
                "64429", Arrays.asList(
                        new T9Corrector.Tap('6', 0.1f, 0.1f, 10L),
                        new T9Corrector.Tap('4', 0.1f, 0.1f, 20L),
                        new T9Corrector.Tap('4', 0.1f, 0.1f, 30L),
                        new T9Corrector.Tap('2', 0.1f, 0.1f, 40L),
                        new T9Corrector.Tap('9', 0.1f, 0.1f, 50L)));
        check("implicit commit does not learn bigram", rb.userBigramBonus("北京", "你好") == 0.0);
        check("implicit commit does not learn compound", rb.count("明天你好") == 0);
        // Explicit commit followed by rollback restores every personalization counter cleanly
        for (int i = 0; i < 6; i++) rb.learnTouchOffset(false, '6', 0.0f, 0.0f);
        float beforeTx = rb.touchOffsetX(false, '6');
        UserLexicon.LearnReceipt rec = rb.learnCommit("你们", "nimen", "明天", "mingtian", "北京",
                true, true, false, "64", exactTaps);
        check("explicit commit learned word", rb.count("你们") == 1);
        check("explicit commit learned compound", rb.count("明天你们") == 1);
        check("explicit commit learned bigram", rb.userBigramBonus("北京", "你们") > 0.0);
        rb.rollback(rec);
        check("rollback removed word", rb.count("你们") == 0);
        check("rollback removed compound", rb.count("明天你们") == 0);
        check("rollback removed bigram", rb.userBigramBonus("北京", "你们") == 0.0);
        check("rollback restored touch offset", Math.abs(rb.touchOffsetX(false, '6') - beforeTx) < 1e-6f);

        System.out.println("T9CorrectionV2Test PASS: " + checks + " checks");
    }
}
