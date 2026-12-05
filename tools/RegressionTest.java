import com.minime.ime.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Deterministic decoder regressions; fixtures deliberately omit colloquial overrides. */
public final class RegressionTest {
    private static int checks;
    private static void check(String name, boolean value) {
        checks++;
        if (!value) throw new AssertionError(name);
    }
    private static void first(PinyinEngine e, String py, String expected, boolean t9) {
        List<String> result = t9 ? e.candidatesT9(Dict.digitsOf(py), 12) : e.candidates(py, 12);
        check(py + " -> " + expected + " got " + result, !result.isEmpty() && result.get(0).equals(expected));
        check("metadata " + py, e.lastTopKey() != null && !e.lastTopSyllables().isEmpty());
    }
    private static Dict fixture(Object[]... rows) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeBytes("MIME1");
        out.writeInt(Integer.reverseBytes(rows.length));
        for (Object[] row : rows) {
            byte[] key = ((String) row[0]).getBytes("US-ASCII");
            byte[] word = ((String) row[1]).getBytes("UTF-8");
            out.writeByte(key.length); out.write(key);
            out.writeByte(word.length); out.write(word);
            out.writeInt(Integer.reverseBytes((Integer) row[2]));
        }
        Dict dict = new Dict();
        dict.load(new ByteArrayInputStream(bytes.toByteArray()));
        return dict;
    }
    public static void main(String[] args) throws Exception {
        Dict dict = new Dict();
        dict.load(new FileInputStream(args[0]));
        PinyinEngine engine = new PinyinEngine(dict);
        for (int mode : new int[]{Dict.MODE_FULL, Dict.MODE_T9}) {
            String raw = mode == Dict.MODE_T9 ? "9426" : "xian";
            List<Integer> boundaries = Collections.singletonList(2);
            List<String> split = engine.candidates(raw, 160, mode, Collections.emptyList(), boundaries);
            check("cursor split offers 西安 " + split, split.contains("西安"));
            check("cursor split excludes unsplit characters", !split.contains("先") && !split.contains("现"));
            for (PinyinEngine.Prefix p : engine.prefixCandidates(raw, mode, Collections.emptyList(), boundaries))
                check("prefix obeys split " + p.word, !p.word.equals("先") && !p.word.equals("现"));
            String finance = mode == Dict.MODE_T9 ? Dict.digitsOf("shixiaolv") : "shixiaolv";
            check("市销率 exact recall", engine.candidates(finance, 3, mode).contains("市销率"));
        }
        for (boolean t9 : new boolean[]{false, true}) {
            first(engine, "duiya", "对呀", t9);
            first(engine, "duia", "对啊", t9);
            first(engine, "haode", "好的", t9);
            first(engine, "shiya", "是呀", t9);
            first(engine, "nihao", "你好", t9);
            first(engine, "woxihuanni", "我喜欢你", t9);
            first(engine, "jintiantianqihenhao", "今天天气很好", t9);
        }
        check("typo nihao", engine.candidatesT9("64429", 8).get(0).equals("你好"));
        check("typo duiya", engine.candidatesT9("38493", 12).contains("对呀"));
        check("empty clears metadata", engine.candidatesT9("", 12).isEmpty() && engine.lastTopKey() == null);
        check("negative limit", engine.candidatesT9("64426", -1).isEmpty());
        check("null", engine.candidates(null, 12).isEmpty());
        check("zero prefix", dict.prefix("n", 0, Dict.MODE_FULL).isEmpty());
        check("negative prefix", dict.prefix("n", -1, Dict.MODE_FULL).isEmpty());
        check("sanitizing", engine.candidates("NI HAO!", 8).get(0).equals("你好"));
        check("umlaut", PinyinEngine.sanitize("NÜ").equals("nv"));
        check("non-greedy split", Syllables.split("hanguo").equals(Arrays.asList("han", "guo")));
        check("character count split", Syllables.split("xian", 2).equals(Arrays.asList("xi", "an")));
        check("split preserves incomplete input", String.join("", Syllables.split("nihaozh")).equals("nihaozh"));
        check("same-code alternatives", Syllables.readings("5485426", 0, "jiu").containsAll(Arrays.asList("jiu", "liu")));
        check("sidebar order matches reference", Syllables.leadingReadings("74243").equals(
                Arrays.asList("shai", "qia", "sha", "pi", "qi", "ri", "si", "sh", "p", "q", "r", "s", "7")));
        check("empty sidebar", Syllables.leadingReadings("").isEmpty());
        for (String raw : Arrays.asList("2", "7", "9468264", "5485426", "74243")) {
            List<String> opts = Syllables.leadingReadings(raw);
            check("last sidebar item literal", opts.get(opts.size() - 1).equals(raw.substring(0, 1)));
            check("sidebar no duplicates", new HashSet<>(opts).size() == opts.size());
            for (String opt : opts) {
                check("sidebar options consume actual raw prefix", raw.startsWith(
                        Character.isDigit(opt.charAt(0)) ? opt : Syllables.code(opt)));
            }
        }
        PinyinEngine leading = new PinyinEngine(fixture(
                new Object[]{"shai", "晒", 900}, new Object[]{"shai", "筛", 800},
                new Object[]{"shi", "是", 9000}, new Object[]{"shanchu", "删除", 8000}));
        List<PinyinEngine.Prefix> shai = leading.leadingCharacters("74243", "shai");
        check("complete sidebar syllable candidates", shai.size() == 2 && shai.get(0).word.equals("晒"));
        check("complete sidebar consumed length", shai.get(0).consumed == 4 && shai.get(0).typed.equals("7424"));
        List<PinyinEngine.Prefix> initials = leading.leadingCharacters("74243", "sh");
        check("initial characters only", initials.size() == 3);
        check("initial keeps full reading but consumes typed prefix", initials.get(0).word.equals("是")
                && initials.get(0).key.equals("shi") && initials.get(0).consumed == 2 && initials.get(0).typed.equals("74"));
        check("literal digit independent of dictionary", new PinyinEngine(new Dict())
                .leadingCharacters("74243", "7").get(0).consumed == 1);
        check("boundary alternatives", Syllables.readings("9426", 0, "xi").containsAll(Arrays.asList("xi", "xian")));
        check("independent parse keeps digits", String.join("", Syllables.splitDigits("54854267"))
                .chars().map(c -> c >= '2' && c <= '9' ? c : Syllables.digitOf((char)c))
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString().equals("54854267"));
        List<Object[]> many = new ArrayList<>();
        for (int i = 0; i < 35; i++) many.add(new Object[]{"liu", String.valueOf((char)(0x4e00 + i)), 100 - i});
        PinyinEngine characterPool = new PinyinEngine(fixture(many.toArray(new Object[0][])));
        characterPool.candidatesT9("548", 3);
        String topMetadata = characterPool.lastTopKey();
        List<PinyinEngine.Prefix> complete = characterPool.prefixAt("5485426", 3, Dict.MODE_T9, Arrays.asList("liu"));
        check("all 35 characters reachable beyond old 16 cutoff", complete.size() == 35);
        check("prefix preserves preview metadata", topMetadata.equals(characterPool.lastTopKey()));
        check("unfinished last syllable after words", engine.candidates("woxihuann", 12).contains("我喜欢你"));
        for (int mode : new int[]{Dict.MODE_FULL, Dict.MODE_T9}) {
            String phrase = mode == Dict.MODE_T9 ? Dict.digitsOf("nihao") : "nihao";
            engine.candidates(phrase, 160, mode);
            String metadata = engine.lastTopKey();
            List<PinyinEngine.Prefix> prefixes = engine.prefixCandidates(phrase, mode, Arrays.asList("ni", "hao"));
            boolean found = false;
            for (PinyinEngine.Prefix p : prefixes) {
                check("prefix retains raw suffix", p.consumed < phrase.length());
                check("prefix obeys lock", p.key.equals("ni"));
                if (p.word.equals("你")) found = p.consumed == 2;
            }
            check("prefix 你 available", found);
            check("prefix metadata unchanged", metadata.equals(engine.lastTopKey()));
            String yi = mode == Dict.MODE_T9 ? Dict.digitsOf("yiban") : "yiban";
            check("一版 recalled " + mode, engine.candidates(yi, 160, mode).contains("一版"));
            String xi = mode == Dict.MODE_T9 ? Dict.digitsOf("xian") : "xian";
            List<List<String>> options = engine.segmentationOptions(xi, mode);
            check("xian option", options.contains(Arrays.asList("xian")));
            check("xi an option", options.contains(Arrays.asList("xi", "an")));
            List<String> city = engine.candidates(xi, 160, mode, Arrays.asList("xi", "an"));
            check("city selected", city.contains("西安") && !city.contains("现") && !city.contains("闲"));
            List<String> single = engine.candidates(xi, 160, mode, Arrays.asList("xian"));
            check("single selected", single.contains("现") && single.contains("闲") && !single.contains("西安"));
            check("manual top metadata", engine.lastTopSyllables().get(0).equals("xian"));
        }
        PinyinEngine edition = new PinyinEngine(fixture(
                new Object[]{"yi", "一", 217830}, new Object[]{"ban", "办", 10314},
                new Object[]{"ban", "半", 8201}, new Object[]{"ban", "板", 5049},
                new Object[]{"ban", "班", 4674}, new Object[]{"ban", "版", 4626}));
        check("fifth choice composes without phrase override",
                edition.candidatesT9(Dict.digitsOf("yiban"), 160).contains("一版"));

        // Root-cause regression: no 对呀 entry and enough typo words to fill the old bar.
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{"dui", "对", 184674});
        rows.add(new Object[]{"ya", "呀", 9580});
        for (int i = 0; i < 20; i++) rows.add(new Object[]{"fuhua", "腐" + (char) (0x4e00 + i), 454 - i});
        PinyinEngine tiny = new PinyinEngine(fixture(rows.toArray(new Object[0][])));
        first(tiny, "duiya", "对呀", true);
        check("assembled reading", tiny.lastTopSyllables().equals(Arrays.asList("dui", "ya")));
        PinyinEngine collision = new PinyinEngine(fixture(
                new Object[]{"nihao", "你好", 725},
                new Object[]{"nihen", "泥痕", 1}));
        check("rare exact collision must not bury correction",
                collision.candidatesT9("64436", 8).get(0).equals("你好"));

        // No hard 14-letter dictionary-word cutoff.
        PinyinEngine longWord = new PinyinEngine(fixture(new Object[]{"zhonghuarenmingongheguo", "中华人民共和国", 9000}));
        check("long atomic sentence", "中华人民共和国".equals(longWord.bestSentence("zhonghuarenmingongheguo", Dict.MODE_FULL)));
        String digits = Dict.digitsOf("zhonghuarenmingongheguo");
        int pos = digits.length() - 1;
        String near = Syllables.neighbours(digits.charAt(pos)).replace("0", "").replace("1", "");
        check("typo beyond position twelve", longWord.candidatesT9(digits.substring(0, pos) + near.charAt(0), 8).contains("中华人民共和国"));

        // Prefix matches after the old arbitrary 4000-entry scan boundary.
        rows.clear();
        for (int i = 0; i < 4100; i++) rows.add(new Object[]{"aaaa", "词" + i, 1});
        rows.add(new Object[]{"az", "目标", 100000});
        Dict largePrefix = fixture(rows.toArray(new Object[0][]));
        check("entire prefix interval", largePrefix.prefix("a", 1, Dict.MODE_FULL).get(0).word.equals("目标"));
        PinyinEngine fuzzy = new PinyinEngine(fixture(
                new Object[]{"zhong", "中", 10000}, new Object[]{"guo", "国", 10000}));
        check("segmented fuzzy uses fuzzy index", fuzzy.candidates("zongguo", 8).contains("中国"));

        File dir = Files.createTempDirectory("minime-regression").toFile();
        UserLexicon lexicon = new UserLexicon(dir);
        List<String> neutral = engine.candidatesT9("3294", 12);
        check("corpus: dazi ahead of fazi " + neutral,
                neutral.indexOf("打字") >= 0 && neutral.indexOf("打字") < neutral.indexOf("法子"));
        check("default reading da", engine.lastTopSyllables().get(0).equals("da"));
        check("sidebar da before fa", Syllables.leadingReadings("3294").indexOf("da")
                < Syllables.leadingReadings("3294").indexOf("fa"));
        PinyinEngine memory = new PinyinEngine(fixture(
                new Object[]{"fazi", "法子", 1000000}, new Object[]{"dazi", "打字", 1},
                new Object[]{"dazi", "大字", 50000}));
        memory.setUserLexicon(lexicon);
        lexicon.learn("打字", "dazi");
        check("one choice outranks arbitrarily frequent collision before cutoff",
                memory.candidatesT9("3294", 1).equals(Arrays.asList("打字")));
        first(memory, "dazi", "打字", false);
        check("explicit fa lock excludes learned da",
                !memory.candidates("3294", 12, Dict.MODE_T9, Arrays.asList("fa")).contains("打字"));
        check("different full reading unaffected", memory.candidates("fazi", 1).get(0).equals("法子"));
        lexicon.learn("法子", "fazi");
        first(memory, "fazi", "法子", true);
        lexicon.learn("打字", "dazi");
        first(memory, "dazi", "打字", true);
        lexicon.learn("我喜欢你", "woxihuanni");
        lexicon.flush();
        UserLexicon reloaded = new UserLexicon(dir);
        reloaded.load();
        memory.setUserLexicon(reloaded);
        first(memory, "dazi", "打字", true);
        check("learned phrase persisted", reloaded.exact("9694482664", Dict.MODE_T9).size() == 1);
        tiny.setUserLexicon(reloaded);
        check("learned absent phrase recalled", tiny.candidatesT9("9694482664", 8).contains("我喜欢你"));
        reloaded.clear();
        first(memory, "fazi", "法子", true);
        check("clear memory", reloaded.exact("9694482664", Dict.MODE_T9).isEmpty());
        Files.write(new File(dir, "userdict.tsv").toPath(), Arrays.asList(
                "坏\t-9", "空\t\t", "对\t2147483647", "呀\t2", "打字\t1\tdazi"),
                java.nio.charset.StandardCharsets.UTF_8);
        reloaded.load();
        check("corrupt negative count", reloaded.count("坏") == 0);
        check("oversized count clamped", reloaded.count("对") == 9999);
        check("legacy count loaded", reloaded.count("呀") == 2);
        first(memory, "dazi", "打字", true);
        check("1.8 three-column reading survives upgrade", reloaded.exact("3294", Dict.MODE_T9).get(0).key.equals("dazi"));
        reloaded.learn("䶮", "yan");
        reloaded.learn("凉", "liang");
        reloaded.flush();
        reloaded.load();
        first(memory, "yan", "䶮", true);
        first(memory, "liang", "凉", false);

        // v1.38.2: Multi-boundary prefix candidates (e.g. gongchaia -> 公差 gongcha / gongchai)
        boolean sawGongcha = false, sawGongchai = false;
        for (PinyinEngine.Prefix p : engine.prefixCandidates("gongchaia", Dict.MODE_FULL, Collections.<String>emptyList())) {
            if ("公差".equals(p.word) && "gongcha".equals(p.key) && p.consumed == 7
                    && "gongchaia".substring(p.consumed).equals("ia")) sawGongcha = true;
            if ("公差".equals(p.word) && "gongchai".equals(p.key) && p.consumed == 8
                    && "gongchaia".substring(p.consumed).equals("a")) sawGongchai = true;
        }
        check("gongchaia exposes both gongcha(ia) and gongchai(a) boundaries", sawGongcha && sawGongchai);

        // v1.38.2: Manual leading prefix consumption lengths for 74243/shai and 242/c,ch,cha
        PinyinEngine.Prefix shaiPrefix = null;
        for (PinyinEngine.Prefix p : engine.leadingCharacters("74243", "shai")) {
            if ("晒".equals(p.word)) { shaiPrefix = p; break; }
        }
        check("74243 shai prefix consumes 4 leaving 3",
                shaiPrefix != null && shaiPrefix.consumed == 4 && "7424".equals(shaiPrefix.typed)
                && "74243".substring(shaiPrefix.consumed).equals("3"));
        check("remainder 3 yields 饿", engine.candidatesT9("3", 8).contains("饿"));

        PinyinEngine.Prefix chaFromC = null, chaFromCh = null, chaFromCha = null;
        for (PinyinEngine.Prefix p : engine.leadingCharacters("242", "c")) {
            if ("差".equals(p.word)) { chaFromC = p; break; }
        }
        for (PinyinEngine.Prefix p : engine.leadingCharacters("242", "ch")) {
            if ("差".equals(p.word)) { chaFromCh = p; break; }
        }
        for (PinyinEngine.Prefix p : engine.leadingCharacters("242", "cha")) {
            if ("差".equals(p.word)) { chaFromCha = p; break; }
        }
        check("242 c->差 consumes 1 leaving 42",
                chaFromC != null && chaFromC.consumed == 1 && "2".equals(chaFromC.typed)
                && "242".substring(chaFromC.consumed).equals("42"));
        check("242 ch->差 consumes 2 leaving 2",
                chaFromCh != null && chaFromCh.consumed == 2 && "24".equals(chaFromCh.typed)
                && "242".substring(chaFromCh.consumed).equals("2"));
        check("242 cha->差 consumes all 3",
                chaFromCha != null && chaFromCha.consumed == 3 && "242".equals(chaFromCha.typed));

        // v1.38.2: UserLexicon failed flush must retain dirty flag and persist after recovery
        File failDir = Files.createTempDirectory("minime-flush-recover").toFile();
        UserLexicon flaky = new UserLexicon(failDir);
        flaky.learn("晒饿", "shaie");
        flaky.learnBigram("晒", "饿");
        check("delete failDir to simulate transient IO outage", failDir.delete());
        flaky.flush(); // must fail silently without clearing dirty / profileDirty
        check("recreate failDir to simulate recovery", failDir.mkdirs());
        flaky.flush(); // must actually write both files now
        UserLexicon recovered = new UserLexicon(failDir);
        recovered.load();
        check("learned T9 word survives transient flush failure",
                recovered.count("晒饿") == 1 && !recovered.exact("74243", Dict.MODE_T9).isEmpty()
                && "晒饿".equals(recovered.exact("74243", Dict.MODE_T9).get(0).word));
        check("learned bigram survives transient flush failure",
                recovered.userBigramBonus("晒", "饿") > 0.0);

        // v1.38.2: dict & profile settle dirty flags independently when only one file fails
        File splitDir = Files.createTempDirectory("minime-flush-split").toFile();
        File profileBlocker = new File(splitDir, "userprofile.tsv");
        File blockerChild = new File(profileBlocker, "lock");
        check("create non-empty directory blocking profileFile", profileBlocker.mkdir() && blockerChild.createNewFile());
        UserLexicon split = new UserLexicon(splitDir);
        split.learn("智谱", "zhipu");
        split.learnBigram("明天", "加班");
        split.flush(); // userdict.tsv succeeds, userprofile.tsv fails
        UserLexicon afterDictOnly = new UserLexicon(splitDir);
        afterDictOnly.load();
        check("dict persisted while profile blocked", afterDictOnly.count("智谱") == 1);
        check("profile not yet persisted while blocked", afterDictOnly.userBigramBonus("明天", "加班") == 0.0);
        check("remove profile blocker", blockerChild.delete() && profileBlocker.delete());
        split.flush(); // profileDirty must still be true so retry writes userprofile.tsv
        UserLexicon afterBoth = new UserLexicon(splitDir);
        afterBoth.load();
        check("profile persisted on retry after blocker removed",
                afterBoth.count("智谱") == 1 && afterBoth.userBigramBonus("明天", "加班") > 0.0);

        Random random = new Random(20261115);
        for (int i = 0; i < 120; i++) {
            StringBuilder input = new StringBuilder();
            for (int k = 0, n = 1 + random.nextInt(24); k < n; k++) input.append((char) ('2' + random.nextInt(8)));
            List<String> result = engine.candidatesT9(input.toString(), 12);
            check("bounded unique candidates", result.size() <= 12 && new HashSet<>(result).size() == result.size());
            if (!result.isEmpty()) check("top reading exists", engine.lastTopKey() != null);
        }
        System.out.println("RegressionTest PASS: " + checks + " checks");
    }
}
