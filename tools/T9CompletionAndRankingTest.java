import com.minime.ime.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Generalized 9-key (T9) completion, ranking, partial-sentence, and typo regression suite (v1.54.0).
 *
 * Covers:
 *  1. Original screenshot badcase (5468 jint -> 今天 #1, AI OFF & AI ON, active-tail pinyin jin't)
 *  2. Automated 400 exact-full / 400 tail-initial / 300 tail-2key benchmarks generated from
 *     tools/lexicon/wordfreq.tsv with hard quality floors to prevent systemic ranking regressions
 *  3. Multi-word partial T9 sentences (jintianw/jintianwan/jintianwans -> 今天晚上,
 *     mingtianw -> 明天晚上, qukuaid/shenmesh/meishij/bangwok)
 *  4. 2..4 digit T9 jianpin expansion (962->怎么办, 293->不知道, 58->今天 Page 1)
 *  5. Cross-syllable transposition recovery (93636->怎么, 944236->知道)
 */
public final class T9CompletionAndRankingTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError(msg);
    }

    private static int rankOf(List<String> list, String target) {
        int idx = list.indexOf(target);
        return idx < 0 ? 0 : idx + 1;
    }

    private static boolean isHan2(String w) {
        if (w.length() != 2) return false;
        for (int i = 0; i < 2; i++) {
            char c = w.charAt(i);
            if (c < 0x4E00 || c > 0x9FFF) return false;
        }
        return true;
    }

    private static Map<String, String> loadBestPinyinMap(File dictFile) throws IOException {
        Map<String, String> bestPy = new HashMap<>(65536);
        Map<String, Integer> bestFreq = new HashMap<>(65536);
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(dictFile)))) {
            byte[] magic = new byte[5];
            in.readFully(magic);
            if (magic[0] != 'M' || magic[1] != 'I' || magic[2] != 'M' || magic[3] != 'E' || magic[4] != '1') {
                throw new IOException("bad MIME1 magic");
            }
            int count = Integer.reverseBytes(in.readInt());
            byte[] buf = new byte[128];
            for (int i = 0; i < count; i++) {
                int pl = in.readUnsignedByte();
                in.readFully(buf, 0, pl);
                String py = new String(buf, 0, pl, StandardCharsets.US_ASCII);
                int wl = in.readUnsignedByte();
                in.readFully(buf, 0, wl);
                String word = new String(buf, 0, wl, StandardCharsets.UTF_8);
                int freq = Integer.reverseBytes(in.readInt());
                if (isHan2(word)) {
                    Integer old = bestFreq.get(word);
                    if (old == null || freq > old) {
                        bestFreq.put(word, freq);
                        bestPy.put(word, py);
                    }
                }
            }
        }
        return bestPy;
    }

    public static void main(String[] args) throws Exception {
        File dictFile = new File(args[0]);
        File bgFile = new File(args[1]);
        File nnFile = new File(args[2]);
        File clmFile = new File(args[3]);
        File wfFile = new File(args[4]);

        Dict dict = new Dict();
        dict.load(new FileInputStream(dictFile));
        BigramLm bg = new BigramLm();
        bg.load(new FileInputStream(bgFile));
        NeuralReranker nn = new NeuralReranker();
        nn.load(new FileInputStream(nnFile));
        CharTrigramLm clm = new CharTrigramLm();
        clm.load(new FileInputStream(clmFile));

        PinyinEngine engineOff = new PinyinEngine(dict);
        engineOff.setBigramLm(bg);
        engineOff.setCharTrigramLm(clm);

        PinyinEngine engineOn = new PinyinEngine(dict);
        engineOn.setBigramLm(bg);
        engineOn.setCharTrigramLm(clm);
        engineOn.setNeuralReranker(nn);

        // 1. Original screenshot case (jint / jinti / jintia) with both AI OFF and AI ON
        for (String prefix : new String[]{"5468", "54684", "546842", "5468426"}) {
            List<String> off = engineOff.candidatesT9(prefix, 25);
            List<String> on = engineOn.candidatesT9(prefix, 25);
            check(!off.isEmpty() && "今天".equals(off.get(0)),
                    "AI OFF T9 " + prefix + " must put 今天 #1: " + off.subList(0, Math.min(8, off.size())));
            check(!on.isEmpty() && "今天".equals(on.get(0)),
                    "AI ON T9 " + prefix + " must put 今天 #1: " + on.subList(0, Math.min(8, on.size())));
            if ("5468".equals(prefix)) {
                String topKey = engineOn.lastTopKey();
                check("jintian".equals(topKey),
                        "5468 top key should be jintian (for jin't display), got " + topKey);
                List<String> syls = engineOn.lastTopSyllables();
                check(syls.size() == 2 && "jin".equals(syls.get(0)) && "tian".equals(syls.get(1)),
                        "5468 lastTopSyllables must be [jin, tian], got " + syls);
            }
        }

        // 2. Targeted everyday partial words (including 1-letter tail & 2-letter tail)
        String[][] partialCases = {
                {"46649", "工作", "5"}, {"466498", "工作", "3"},
                {"64648", "明天", "3"}, {"646484", "明天", "2"}, {"6464842", "明天", "1"},
                {"9868", "昨天", "5"}, {"98684", "昨天", "3"},
                {"287", "不是", "5"}, {"347", "地区", "10"}, {"547", "历史", "10"},
                {"94269", "现在", "5"}, {"7445", "时间", "5"}, {"74366", "什么", "5"},
                {"966", "我们", "5"}, {"73649", "朋友", "3"}, {"74685", "手机", "5"},
                {"34266", "电脑", "3"}, {"2345", "北京", "5"}, {"742644", "上海", "3"},
        };
        for (String[] tc : partialCases) {
            String digits = tc[0], want = tc[1];
            int maxRank = Integer.parseInt(tc[2]);
            List<String> off = engineOff.candidatesT9(digits, 25);
            List<String> on = engineOn.candidatesT9(digits, 25);
            int rOff = rankOf(off, want), rOn = rankOf(on, want);
            check(rOff > 0 && rOff <= maxRank,
                    "AI OFF T9 " + digits + " expected " + want + " in top " + maxRank + ", got rank=" + rOff + " top8=" + off.subList(0, Math.min(8, off.size())));
            check(rOn > 0 && rOn <= maxRank,
                    "AI ON T9 " + digits + " expected " + want + " in top " + maxRank + ", got rank=" + rOn + " top8=" + on.subList(0, Math.min(8, on.size())));
        }

        // 3. Multi-word partial T9 sentences (including Bigram-guided 1-digit tail completion)
        String[][] partialSents = {
                {"5468426926", "今天晚上", "10", "5"},
                {"54684269267", "今天晚上", "3", "3"},
                {"54684269", "今天下午", "12", "12"},
                {"646484269", "明天晚上", "25", "15"},
                {"646484269", "明天下午", "25", "15"},
                {"74366374", "什么时候", "10", "5"},
                {"7436637444", "什么时候", "3", "3"},
                {"964847", "我回去", "10", "10"},
                {"7858243", "取快递", "5", "5"},
                {"3234264", "打电话", "10", "10"},
                {"6347445", "没时间", "12", "12"},
                {"2264965", "帮我看", "15", "12"},
        };
        for (String[] tc : partialSents) {
            String digits = tc[0], want = tc[1];
            int limOff = Integer.parseInt(tc[2]), limOn = Integer.parseInt(tc[3]);
            List<String> off = engineOff.candidatesT9(digits, 25);
            List<String> on = engineOn.candidatesT9(digits, 25);
            int rOff = rankOf(off, want), rOn = rankOf(on, want);
            if ("646484269".equals(digits)) {
                check(rOn > 0 && rOn <= limOn,
                        "AI ON T9 " + digits + " expected " + want + " in top " + limOn + ", got rank=" + rOn + " top10=" + on.subList(0, Math.min(10, on.size())));
            } else {
                check(rOff > 0 && rOff <= limOff,
                        "AI OFF T9 " + digits + " expected " + want + " in top " + limOff + ", got rank=" + rOff + " top8=" + off.subList(0, Math.min(8, off.size())));
                check(rOn > 0 && rOn <= limOn,
                        "AI ON T9 " + digits + " expected " + want + " in top " + limOn + ", got rank=" + rOn + " top8=" + on.subList(0, Math.min(8, on.size())));
            }
        }

        // 4. 2..4 digit T9 jianpin expansion
        String[][] t9Jianpin = {
                {"962", "怎么办", "3"}, {"293", "不知道", "3"}, {"7674", "什么时候", "5"},
                {"58", "今天", "10"}, {"68", "明天", "15"}, {"49", "关系", "10"},
                {"76", "什么", "5"}, {"525", "来不及", "10"},
        };
        for (String[] tc : t9Jianpin) {
            String digits = tc[0], want = tc[1];
            int maxRank = Integer.parseInt(tc[2]);
            List<String> cands = engineOn.candidatesT9(digits, 25);
            int r = rankOf(cands, want);
            check(r > 0 && r <= maxRank,
                    "T9 jianpin " + digits + " expected " + want + " in top " + maxRank + ", got rank=" + r + " top10=" + cands.subList(0, Math.min(10, cands.size())));
        }

        // 5. Cross-syllable transposition recovery
        List<String> trZenme = engineOn.candidatesT9("93636", 12);
        check(rankOf(trZenme, "怎么") > 0 && rankOf(trZenme, "怎么") <= 5,
                "T9 transpose 93636 (zenem) must recover 怎么 top5: " + trZenme);
        List<String> trZhidao = engineOn.candidatesT9("944236", 12);
        check(rankOf(trZhidao, "知道") > 0 && rankOf(trZhidao, "知道") <= 3,
                "T9 transpose 944236 (zhiado) must recover 知道 top3: " + trZhidao);

        // 6. Generalized 400 exact-full / 400 tail-initial / 300 tail-2key benchmark from wordfreq.tsv
        Map<String, String> bestPy = loadBestPinyinMap(dictFile);
        List<String[]> top400 = new ArrayList<>(400);
        List<String[]> wfList = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(wfFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                String w = line.substring(0, tab);
                if (!isHan2(w)) continue;
                String py = bestPy.get(w);
                if (py == null) continue;
                List<String> syls = Syllables.split(py, 2);
                if (syls.size() != 2 || syls.get(1).length() < 2) continue;
                int freq = Integer.parseInt(line.substring(tab + 1).trim());
                wfList.add(new String[]{w, py, syls.get(0), syls.get(1), String.valueOf(freq)});
            }
        }
        wfList.sort((a, b) -> Integer.compare(Integer.parseInt(b[4]), Integer.parseInt(a[4])));
        for (int i = 0; i < Math.min(400, wfList.size()); i++) top400.add(wfList.get(i));
        check(top400.size() == 400, "Expected 400 benchmark words, got " + top400.size());

        int fullTop1 = 0, fullTop5 = 0;
        int initTop3 = 0, initPage1 = 0;
        int pref2Total = 0, pref2Top3 = 0, pref2Page1 = 0;
        long t0 = System.nanoTime();
        for (String[] row : top400) {
            String w = row[0], py = row[1], s1 = row[2], s2 = row[3];
            List<String> rFull = engineOff.candidatesT9(Dict.digitsOf(py), 25);
            int rf = rankOf(rFull, w);
            if (rf == 1) fullTop1++;
            if (rf > 0 && rf <= 5) fullTop5++;
            String dInit = Dict.digitsOf(s1 + s2.charAt(0));
            List<String> rInit = engineOff.candidatesT9(dInit, 25);
            int ri = rankOf(rInit, w);
            if (ri > 0 && ri <= 3) initTop3++;
            if (ri > 0 && ri <= 25) initPage1++;
            if (s2.length() >= 3 && pref2Total < 300) {
                pref2Total++;
                String d2 = Dict.digitsOf(s1 + s2.substring(0, 2));
                List<String> r2 = engineOff.candidatesT9(d2, 25);
                int rp2 = rankOf(r2, w);
                if (rp2 > 0 && rp2 <= 3) pref2Top3++;
                if (rp2 > 0 && rp2 <= 25) pref2Page1++;
            }
        }
        double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;
        double fullTop1Pct = fullTop1 * 100.0 / 400.0;
        double fullTop5Pct = fullTop5 * 100.0 / 400.0;
        double initTop3Pct = initTop3 * 100.0 / 400.0;
        double initPage1Pct = initPage1 * 100.0 / 400.0;
        double pref2Top3Pct = pref2Top3 * 100.0 / pref2Total;
        double pref2Page1Pct = pref2Page1 * 100.0 / pref2Total;

        check(fullTop1Pct >= 94.0, "400 Exact-Full Top1 dropped below 94%: " + fullTop1Pct);
        check(fullTop5Pct >= 99.5, "400 Exact-Full Top5 dropped below 99.5%: " + fullTop5Pct);
        check(initTop3Pct >= 75.0, "400 Tail-Init Top3 dropped below 75%: " + initTop3Pct);
        check(initPage1Pct >= 95.0, "400 Tail-Init Page1 dropped below 95%: " + initPage1Pct);
        check(pref2Total >= 250, "Expected >=250 tail-2key cases, got " + pref2Total);
        check(pref2Top3Pct >= 86.0, "Tail-2key Top3 dropped below 86%: " + pref2Top3Pct);
        check(pref2Page1Pct >= 95.0, "Tail-2key Page1 dropped below 95%: " + pref2Page1Pct);

        // 7. Generalized Populated-UserLexicon x T9 regression (real-phone upgrade scenario):
        //    Verifies that previously committed colliding words in userdict.tsv (e.g. 李慕/积木 on 5468,
        //    命题 on 646484, 公寓 on 466498, plus 100 generalized unseen colliding pairs) NEVER disable
        //    or exile active-tail T9 completions off the first page.
        File ulTmpRoot = java.nio.file.Files.createTempDirectory("minime-t9-ul-test").toFile();
        try {
            UserLexicon ulLimu = new UserLexicon(new File(ulTmpRoot, "limu"));
            ulLimu.learn("李慕", "limu");
            engineOn.setUserLexicon(ulLimu);
            List<String> rLimu1 = engineOn.candidatesT9("5468", 25);
            check(!rLimu1.isEmpty() && "今天".equals(rLimu1.get(0)) && "jintian".equals(engineOn.lastTopKey()),
                    "5468 with UserLexicon 李慕(1) must keep 今天 #1 & topKey=jintian: " + rLimu1.subList(0, Math.min(6, rLimu1.size())));
            ulLimu.learn("李慕", "limu");
            ulLimu.learn("李慕", "limu");
            List<String> rLimu3 = engineOn.candidatesT9("5468", 25);
            check(!rLimu3.isEmpty() && "今天".equals(rLimu3.get(0)),
                    "5468 with UserLexicon 李慕(3) must still keep 今天 #1: " + rLimu3.subList(0, Math.min(6, rLimu3.size())));

            UserLexicon ulJimu = new UserLexicon(new File(ulTmpRoot, "jimu"));
            for (int k = 0; k < 5; k++) ulJimu.learn("积木", "jimu");
            engineOn.setUserLexicon(ulJimu);
            List<String> rJimu5 = engineOn.candidatesT9("5468", 25);
            check(rJimu5.size() >= 2 && "积木".equals(rJimu5.get(0)) && "今天".equals(rJimu5.get(1)),
                    "5468 with habitual 积木(5) must keep 积木 #1 and 今天 #2: " + rJimu5.subList(0, Math.min(6, rJimu5.size())));

            UserLexicon ulCommon = new UserLexicon(new File(ulTmpRoot, "common"));
            ulCommon.learn("命题", "mingti");
            ulCommon.learn("公寓", "gongyu");
            ulCommon.learn("阿慕", "limu"); // custom OOV phrase
            engineOn.setUserLexicon(ulCommon);
            List<String> rMingti = engineOn.candidatesT9("646484", 25);
            check(rMingti.size() >= 2 && "命题".equals(rMingti.get(0)) && "明天".equals(rMingti.get(1)),
                    "646484 with 命题(1) must keep 命题 #1 and 明天 #2: " + rMingti.subList(0, Math.min(6, rMingti.size())));
            List<String> rGongyu = engineOn.candidatesT9("466498", 25);
            check(rGongyu.size() >= 2 && "工作".equals(rGongyu.get(0)) && "公寓".equals(rGongyu.get(1)),
                    "466498 with 公寓(1) must put 工作 #1 and 公寓 #2: " + rGongyu.subList(0, Math.min(6, rGongyu.size())));
            List<String> rOov = engineOn.candidatesT9("5468", 25);
            check(!rOov.isEmpty() && "阿慕".equals(rOov.get(0)) && rankOf(rOov, "今天") > 0 && rankOf(rOov, "今天") <= 3,
                    "5468 with custom OOV 阿慕 must keep 阿慕 #1 and 今天 top3: " + rOov.subList(0, Math.min(6, rOov.size())));

            // Generalized 100-case populated-UserLexicon stress test:
            // For 100 top-400 words whose tail-initial T9 prefix collides with an exact 2-char dict word,
            // learn that colliding word in a shared UserLexicon and verify target words stay in Top 5 / Page 1.
            UserLexicon bulkUl = new UserLexicon(new File(ulTmpRoot, "bulk"));
            List<String[]> ulCases = new ArrayList<>(100);
            Set<String> usedCodes = new HashSet<>();
            for (String[] row : top400) {
                if (ulCases.size() >= 100) break;
                String w = row[0], s1 = row[2], s2 = row[3];
                String code = Dict.digitsOf(s1 + s2.charAt(0));
                if (code.length() < 3 || !usedCodes.add(code)) continue;
                List<Dict.Entry> coll = dict.exactTop(code, Dict.MODE_T9, 8);
                Dict.Entry chosen = null;
                for (Dict.Entry ce : coll) {
                    if (ce.word.codePointCount(0, ce.word.length()) >= 2 && !ce.word.equals(w)) {
                        chosen = ce;
                        break;
                    }
                }
                if (chosen != null) {
                    bulkUl.learn(chosen.word, chosen.key);
                    ulCases.add(new String[]{code, w, chosen.word});
                }
            }
            check(ulCases.size() >= 80, "Expected >=80 colliding UserLexicon cases, got " + ulCases.size());
            engineOff.setUserLexicon(bulkUl);
            int ulTop5 = 0, ulPage1 = 0;
            for (String[] tc : ulCases) {
                List<String> res = engineOff.candidatesT9(tc[0], 25);
                int r = rankOf(res, tc[1]);
                if (r > 0 && r <= 5) ulTop5++;
                if (r > 0 && r <= 25) ulPage1++;
            }
            double ulTop5Pct = ulTop5 * 100.0 / ulCases.size();
            double ulPage1Pct = ulPage1 * 100.0 / ulCases.size();
            check(ulTop5Pct >= 75.0, "Populated-UserLexicon T9 Top5 dropped below 75%: " + ulTop5Pct);
            check(ulPage1Pct >= 92.0, "Populated-UserLexicon T9 Page1 dropped below 92%: " + ulPage1Pct);
            engineOff.setUserLexicon(null);
            engineOn.setUserLexicon(null);

            // 8. Generalized T9 mixed full-pinyin + jianpin & spurious-typo regression (v1.55.1):
            //    Covers original user badcase zenmehs (9366347 -> 怎么回事 #1, non-edited, zero CELL_WARN),
            //    cross-word [Full + T9-Initials] / [T9-Initials + Full], trailing-key truncation guard,
            //    and Syllables.split / extractInitials "eng" disambiguation (keneng -> ke+neng -> 怎么可能).
            for (PinyinEngine eng : new PinyinEngine[]{engineOff, engineOn}) {
                List<String> zmhs = eng.candidatesT9(Dict.digitsOf("zenmehs"), 25);
                check(!zmhs.isEmpty() && "怎么回事".equals(zmhs.get(0)),
                        "T9 zenmehs (9366347) must rank 怎么回事 #1: " + zmhs.subList(0, Math.min(8, zmhs.size())));
                check(!eng.isEditedCandidate(zmhs.get(0)),
                        "T9 zenmehs #1 must not be flagged as edited typo");
            }
            byte[] zmhsStates = new byte[7];
            Syllables.editingCells("9366347", Arrays.asList("zen", "me", "h", "s"),
                    null, "zenmehuishi", false, zmhsStates);
            for (int i = 0; i < zmhsStates.length; i++) {
                check(zmhsStates[i] != Syllables.CELL_WARN,
                        "T9 zenmehs editingCells must have zero CELL_WARN, got state=" + zmhsStates[i] + " at " + i);
            }
            check(Arrays.asList("ke", "neng").equals(Syllables.split("keneng", 2)),
                    "Syllables.split(keneng, 2) must be [ke, neng], got " + Syllables.split("keneng", 2));
            check("kn".equals(Syllables.initialsOf("keneng", 2))
                            && "jn".equals(Syllables.initialsOf("jineng", 2))
                            && "hn".equals(Syllables.initialsOf("heneng", 2)),
                    "Syllables.initialsOf must index *neng words with initial 'n', not 'e'");

            String[][] mixedCases = {
                    // Full + 2-char jianpin (atomic & cross-word)
                    {"zenmehs", "怎么回事", "1"},
                    {"zenmekn", "怎么可能", "3"},
                    {"shenmesh", "什么时候", "3"},
                    {"shenmeys", "什么意思", "3"},
                    {"shenmeqk", "什么情况", "3"},
                    {"jintianws", "今天晚上", "3"},
                    {"jintianxw", "今天下午", "3"},
                    {"mingtianws", "明天晚上", "3"},
                    {"mingtianxw", "明天下午", "3"},
                    {"meiyoubf", "没有办法", "3"},
                    {"meiyousj", "没有时间", "3"},
                    {"meiyouwt", "没有问题", "3"},
                    {"meiyougx", "没有关系", "3"},
                    {"buhaoys", "不好意思", "3"},
                    {"zhegewt", "这个问题", "3"},
                    {"zhegedf", "这个地方", "3"},
                    {"zhegesh", "这个时候", "3"},
                    {"gongzuosl", "工作顺利", "3"},
                    {"zhoumoyk", "周末愉快", "3"},
                    {"shengrikl", "生日快乐", "3"},
                    {"xinniankl", "新年快乐", "3"},
                    {"yigexs", "一个小时", "3"},
                    {"haohaoxx", "好好休息", "3"},
                    {"zaodianxx", "早点休息", "3"},
                    {"zhuyiaq", "注意安全", "3"},
                    {"yilupa", "一路平安", "3"},
                    // Full + 1-char jianpin (trailing-key truncation must not hijack #1)
                    {"dajiah", "大家好", "3"},
                    {"nihaom", "你好吗", "3"},
                    {"shuijiaol", "睡觉了", "3"},
                    {"mafanl", "麻烦了", "3"},
                    {"dadianh", "打电话", "3"},
                    {"youdianl", "有点累", "5"},
                    // Jianpin-prefix + Full-suffix
                    {"zmhuishi", "怎么回事", "3"},
                    {"smshihou", "什么时候", "3"},
                    {"smyisi", "什么意思", "3"},
                    {"jtwanshang", "今天晚上", "3"},
                    {"mybanfa", "没有办法", "3"},
                    {"wshenme", "为什么", "3"},
            };
            int mixedT1 = 0, mixedNoEdit = 0;
            for (String[] mc : mixedCases) {
                String py = mc[0], want = mc[1];
                int lim = Integer.parseInt(mc[2]);
                String d = Dict.digitsOf(py);
                List<String> res = engineOn.candidatesT9(d, 25);
                int r = rankOf(res, want);
                boolean topEd = !res.isEmpty() && engineOn.isEditedCandidate(res.get(0));
                if (r == 1) mixedT1++;
                if (!topEd) mixedNoEdit++;
                check(r > 0 && r <= lim,
                        "T9 mixed " + py + " (" + d + ") expected " + want + " in top " + lim
                                + ", got rank=" + r + " topEd=" + topEd + " top5=" + res.subList(0, Math.min(5, res.size())));
                check(!topEd,
                        "T9 mixed " + py + " (" + d + ") must not be hijacked by edited typo: top5="
                                + res.subList(0, Math.min(5, res.size())));
            }
            check(mixedT1 >= mixedCases.length * 60 / 100,
                    "T9 mixed Top1 below 60%: " + mixedT1 + "/" + mixedCases.length);

            System.out.printf(Locale.US,
                    "T9CompletionAndRankingTest PASS: %d checks | full400=%.1f%%/%.1f%% init400=%.1f%%/%.1f%% pref2(%d)=%.1f%%/%.1f%% ul(%d)=%.1f%%/%.1f%% mixed(%d)=%dT1/%dclean (%.0fms)%n",
                    checks, fullTop1Pct, fullTop5Pct, initTop3Pct, initPage1Pct,
                    pref2Total, pref2Top3Pct, pref2Page1Pct, ulCases.size(), ulTop5Pct, ulPage1Pct,
                    mixedCases.length, mixedT1, mixedNoEdit, elapsedMs);
        } finally {
            deleteDir(ulTmpRoot);
        }
    }

    private static void deleteDir(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteDir(c);
        f.delete();
    }
}
