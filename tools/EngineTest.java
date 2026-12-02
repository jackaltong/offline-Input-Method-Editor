import com.minime.ime.Dict;
import com.minime.ime.PinyinEngine;
import com.minime.ime.Syllables;
import com.minime.ime.UserLexicon;

import java.io.File;
import java.io.FileInputStream;
import java.util.List;

/** Desktop smoke test for the pure-Java engine (no Android involved). */
public final class EngineTest {

    private static int pass;
    private static int fail;

    public static void main(String[] args) throws Exception {
        String dictPath = args.length > 0 ? args[0] : "app/src/main/assets/dict.bin";
        long t0 = System.currentTimeMillis();
        Dict dict = new Dict();
        try (FileInputStream in = new FileInputStream(dictPath)) {
            dict.load(in);
        }
        long loadMs = System.currentTimeMillis() - t0;
        System.out.printf("dict loaded: %d records in %d ms, heap %d MB%n",
                dict.size(), loadMs,
                (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024));

        UserLexicon lexicon = new UserLexicon(java.nio.file.Files.createTempDirectory("minime-smoke").toFile());
        lexicon.load();
        PinyinEngine engine = new PinyinEngine(dict);
        engine.setUserLexicon(lexicon);

        System.out.println("== full pinyin ==");
        String[] inputs = {
                "ni", "nihao", "woxihuanni", "jintiantianqihenhao", "shurufa",
                "beijing", "yinhang", "zhongguo", "women", "xiexie",
                "mingtian", "gongzuo", "xiangmu", "ceshi", "jianpan", "yinsi",
                "wangzhe", "shouji", "diannao", "pengyou", "shengri", "kuaile",
                "shanghai", "xian", "changcheng", "zhongwen", "shurukuang",
                "nihaoshijie", "woaibeijing", "zhege", "zenme", "shenme"
        };
        for (String in : inputs) {
            List<String> c = engine.candidates(in, 8);
            System.out.printf("%-20s -> %s%n", in, c);
        }

        System.out.println("== 9-key digits ==");
        String[] digitPinyin = {
                "ni", "nihao", "woxihuanni", "jintiantianqihenhao", "shurufa",
                "beijing", "zhongguo", "xiexie", "shouji", "pengyou", "wangzhe"
        };
        String[] digitInputs = new String[digitPinyin.length];
        for (int i = 0; i < digitPinyin.length; i++) {
            digitInputs[i] = Dict.digitsOf(digitPinyin[i]);
        }
        for (int i = 0; i < digitInputs.length; i++) {
            List<String> c = engine.candidatesT9(digitInputs[i], 8);
            System.out.printf("%-10s (%-20s) -> %s%n", digitInputs[i], digitPinyin[i], c);
        }
        check("9-key nihao contains 你好", engine.candidatesT9(Dict.digitsOf("nihao"), 10).contains("你好"));
        check("9-key woxihuanni contains 我喜欢你", engine.candidatesT9(Dict.digitsOf("woxihuanni"), 10).contains("我喜欢你"));
        boolean starts = false;
        for (String s : engine.candidatesT9(Dict.digitsOf("jintiantianqihenhao"), 10)) {
            if (s.startsWith("今天")) {
                starts = true;
            }
        }
        check("9-key jintiantianqihenhao starts with 今天", starts);

        // typo tolerance: one key off must still reach the obvious word
        List<String> typo1 = engine.candidatesT9("64429", 6);
        check("typo 64429 -> 你好 first", !typo1.isEmpty() && "你好".equals(typo1.get(0)));
        List<String> typo2 = engine.candidatesT9("64436", 8);
        check("typo 64436 contains 你好", typo2.contains("你好"));
        List<String> clean = engine.candidatesT9("64426", 8);
        check("clean 64426 -> 你好 first", !clean.isEmpty() && "你好".equals(clean.get(0)));

        // syllable strip helpers
        check("split nihao", Syllables.split("nihao").toString().equals("[ni, hao]"));
        check("code nihao", "64426".equals(Syllables.code("nihao")));
        check("strip pinyin nihao", "nihao".equals(engine.pinyinForDigits("64426")));

        System.out.println("== fuzzy ==");
        String[][] fuzzy = {
                {"zongguo", "中国"}, {"sanhai", "上海"},
                {"linhao", "您好"}, {"lanjing", "南京"}
        };
        for (String[] f : fuzzy) {
            List<String> c = engine.candidates(f[0], 8);
            System.out.printf("%-10s -> %s (want %s)%n", f[0], c, f[1]);
            check("模糊音 " + f[0] + " -> " + f[1], !c.isEmpty() && c.contains(f[1]));
        }

        // learning loop: teach a word twice, expect it to move up
        System.out.println("-- user learning --");
        lexicon.learn("你好");
        lexicon.learn("你好");
        System.out.println("nihao -> " + engine.candidates("nihao", 5));

        long t1 = System.currentTimeMillis();
        int n = 0;
        for (int i = 0; i < 200; i++) {
            n += engine.candidates("jintiantianqihenhao", 12).size();
        }
        System.out.printf("200 full-pinyin lookups in %d ms (%d candidates)%n",
                System.currentTimeMillis() - t1, n);

        long t2 = System.currentTimeMillis();
        int m = 0;
        for (int i = 0; i < 200; i++) {
            m += engine.candidatesT9("5468268266443", 12).size();
        }
        System.out.printf("200 9-key lookups in %d ms (%d candidates)%n",
                System.currentTimeMillis() - t2, m);

        System.out.printf("%nRESULT pass=%d fail=%d%n", pass, fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS " + name);
        } else {
            fail++;
            System.out.println("  FAIL " + name);
        }
    }
}
