import com.minime.ime.BigramLm;
import com.minime.ime.CharTrigramLm;
import com.minime.ime.Dict;
import com.minime.ime.NeuralReranker;
import com.minime.ime.PinyinEngine;

import java.io.FileInputStream;
import java.io.InputStream;
import java.util.List;

/**
 * Verifies P1 compact CTL2 CharTrigramLm loading speed, BOS/EOS fluency discrimination,
 * unified fusion with native NeuralReranker, and zero regression on 3-char compounds.
 */
public final class CharTrigramLmTest {
    private static int checks = 0;
    private static int failures = 0;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) {
            failures++;
            System.err.println("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("Usage: CharTrigramLmTest <dict.bin> <bigram.bgq> <reranker.safetensors> <charlm.bin>");
            System.exit(2);
        }
        Dict dict = new Dict();
        try (InputStream in = new FileInputStream(args[0])) { dict.load(in); }
        BigramLm bigram = new BigramLm();
        try (InputStream in = new FileInputStream(args[1])) { bigram.load(in); }
        NeuralReranker reranker = new NeuralReranker();
        try (InputStream in = new FileInputStream(args[2])) { reranker.load(in, true); }

        CharTrigramLm clm = new CharTrigramLm();
        long t0 = System.nanoTime();
        try (InputStream in = new FileInputStream(args[3])) { clm.load(in); }
        long loadMs = (System.nanoTime() - t0) / 1_000_000L;

        check(clm.isLoaded(), "charlm loaded");
        check(clm.vocabSize() == 4000, "vocab == 4000: " + clm.vocabSize());
        check(clm.bigramCount() >= 100000, "bigrams >= 100k: " + clm.bigramCount());
        check(clm.trigramCount() >= 150000, "trigrams >= 150k: " + clm.trigramCount());
        check(loadMs < 150L, "fast CTL2 load < 150ms (actual " + loadMs + " ms)");

        // BOS/EOS fluency sanity: modern Chinese must outrank homophone salad and Tatoeba bias
        check(clm.scorePerChar("我们") > clm.scorePerChar("汤姆"),
                "modern Chinese 我们 > 汤姆 (no Tatoeba translationese bias)");
        check(clm.scoreTotal("给我打个电话", true) > clm.scoreTotal("给我大哥电话", true),
                "给我打个电话 > 给我大哥电话");
        check(clm.scoreTotal("今天有一点累", true) > clm.scoreTotal("今天有一点类", true),
                "今天有一点累 > 今天有一点类");
        check(clm.scoreTotal("昨天晚上睡得很晚", true) > clm.scoreTotal("昨天晚上谁的很晚", true),
                "昨天晚上睡得很晚 > 昨天晚上谁的很晚");
        check(clm.scoreTotal("这个价格有一点贵", true) > clm.scoreTotal("这个价格有一点鬼", true),
                "这个价格有一点贵 > 这个价格有一点鬼");

        // End-to-end engine check: BOTH AI-OFF and AI-ON (native NEON) improve long sentences
        // and leave 3-char compounds / atomic idioms bit-for-bit identical to baseline
        for (int mode = 0; mode < 2; mode++) {
            String tag = mode == 0 ? "[AI-OFF]" : "[AI-ON]";
            PinyinEngine baseEng = new PinyinEngine(dict);
            baseEng.setBigramLm(bigram);
            PinyinEngine lmEng = new PinyinEngine(dict);
            lmEng.setBigramLm(bigram);
            lmEng.setCharTrigramLm(clm);
            if (mode == 1) {
                baseEng.setNeuralReranker(reranker);
                lmEng.setNeuralReranker(reranker);
            }

            String[][] longMustTop1 = {
                {"geiwodagedianhua", "给我打个电话"},
                {"jintianyouyidianlei", "今天有一点累"},
                {"zuotianwanshangshuidehenwan", "昨天晚上睡得很晚"},
                {"zhegejiageyouyidiangui", "这个价格有一点贵"},
                {"wodetianna", "我的天呐"},
                {"gengxinyixiabanben", "更新一下版本"},
            };
            for (String[] tc : longMustTop1) {
                List<String> cands = lmEng.candidates(tc[0], 10, Dict.MODE_FULL);
                String top = cands.isEmpty() ? "<empty>" : cands.get(0);
                check(tc[1].equals(top), tag + " " + tc[0] + " -> expected " + tc[1] + ", got " + top);
            }

            String[] shortCompoundsUnchanged = {
                "baoanzheng", "tingchezheng", "menjinzheng", "shouhuodan",
                "jiereshui", "daoreshui", "chonghuafei", "qukuaidi", "zhenlipu"
            };
            for (String py : shortCompoundsUnchanged) {
                List<String> b = baseEng.candidates(py, 8, Dict.MODE_FULL);
                List<String> l = lmEng.candidates(py, 8, Dict.MODE_FULL);
                check(b.equals(l), tag + " 3-char compound unchanged by CharTrigramLm: " + py
                        + " base=" + b + " lm=" + l);
            }
            // Seam PMI & dual-consensus gibberish suppression checks
            check(clm.seamPmi("今天晚上", 2) > clm.seamPmi("锦田晚上", 2),
                    tag + " seamPmi ranks 今天晚上 > 锦田晚上");
            check(clm.seamPmi("吃饭了吗", 3) > clm.seamPmi("吃饭了马", 3),
                    tag + " seamPmi ranks 吃饭了吗 > 吃饭了马");
            if (mode == 1) {
                List<String> jt = lmEng.candidates("jintianwanshang", 10, Dict.MODE_FULL);
                check("今天晚上".equals(jt.get(0)) && !jt.contains("今天腕上") && !jt.contains("锦田晚上"),
                        tag + " dual-consensus drops gibberish behind 今天晚上: " + jt);
                List<String> wx = lmEng.candidates("woxihuanni", 10, Dict.MODE_FULL);
                check("我喜欢你".equals(wx.get(0)) && !wx.contains("我喜欢泥") && !wx.contains("我喜欢拟"),
                        tag + " dual-consensus drops gibberish behind 我喜欢你: " + wx);
                List<String> cf = lmEng.candidates("2443265362", 10, Dict.MODE_T9);
                check("吃饭了吗".equals(cf.get(0)) && !cf.contains("吃饭了马") && !cf.contains("迟到了那"),
                        tag + " Markov-1 trap drops 吃饭了马/迟到了那 behind 吃饭了吗: " + cf);
            }
        }

        if (failures > 0) {
            System.err.println("CharTrigramLmTest FAIL: " + checks + " checks (" + failures + " failures)");
            System.exit(1);
        }
        System.out.println("CharTrigramLmTest PASS: " + checks + " checks (loadMs=" + loadMs + ")");
    }
}
