import com.minime.ime.PosLm;

import java.io.File;
import java.io.FileInputStream;
import java.util.Arrays;
import java.util.List;

/**
 * Unit and linguistic sanity test for PosLm (compact Chinese POS 3-gram grammar model).
 */
public final class PosLmTest {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean cond, String detail) {
        if (cond) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL [" + name + "]: " + detail);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: PosLmTest <poslm.bin>");
            System.exit(2);
        }
        File f = new File(args[0]);
        long t0 = System.nanoTime();
        PosLm lm = new PosLm();
        try (FileInputStream in = new FileInputStream(f)) {
            lm.load(in);
        }
        long loadMs = (System.nanoTime() - t0) / 1_000_000L;

        check("is_loaded", lm.isLoaded(), "PosLm.isLoaded() == false");
        check("load_fast", loadMs < 150, "loadMs=" + loadMs);
        check("num_tags", lm.numTags() == 18, "numTags=" + lm.numTags());
        check("lex_size", lm.lexiconSize() >= 10000, "lexiconSize=" + lm.lexiconSize());

        // Tag lookup sanity (coarse POS IDs from build_poslm.py: T=5, V=6, R=11)
        int tTonight = lm.tagOf("今晚");
        int tEat = lm.tagOf("吃饭");
        int tMe = lm.tagOf("我");
        check("tag_time", tTonight == 5, "今晚 tag=" + tTonight);
        check("tag_verb", tEat == 6, "吃饭 tag=" + tEat);
        check("tag_pronoun", tMe == 11, "我 tag=" + tMe);

        // Grammatical naturalness preferences (higher avg logP = more natural Chinese POS sequence)
        double sGood1 = lm.scoreWordSequence(Arrays.asList("今晚", "请", "你", "吃饭"));
        double sBad1 = lm.scoreWordSequence(Arrays.asList("就", "完全", "能", "充分"));
        double sBad1b = lm.scoreWordSequence(Arrays.asList("今晚", "去年", "吃饭"));
        check("gram_jwqncf_vs_nonsense", sGood1 > sBad1,
                String.format("good=%.3f bad=%.3f", sGood1, sBad1));
        check("gram_jwqncf_vs_time_clash", sGood1 > sBad1b,
                String.format("good=%.3f bad=%.3f", sGood1, sBad1b));

        double sGood2 = lm.scoreWordSequence(Arrays.asList("我", "喜欢", "你"));
        double sBad2 = lm.scoreWordSequence(Arrays.asList("微", "循环", "你"));
        check("gram_wxhn", sGood2 > sBad2,
                String.format("good=%.3f bad=%.3f", sGood2, sBad2));

        double sGood3 = lm.scoreWordSequence(Arrays.asList("你", "在", "干嘛", "呢"));
        double sBad3 = lm.scoreWordSequence(Arrays.asList("的", "了", "呢", "吗"));
        check("gram_nzgm", sGood3 > sBad3,
                String.format("good=%.3f bad=%.3f", sGood3, sBad3));

        double sGood4 = lm.scoreWordSequence(Arrays.asList("我", "吃饭", "了"));
        double sBad4 = lm.scoreWordSequence(Arrays.asList("的", "了", "了"));
        check("gram_wcfl", sGood4 > sBad4,
                String.format("good=%.3f bad=%.3f", sGood4, sBad4));

        // Latency sanity: 1000 evaluations should take < 25ms
        List<String> sample = Arrays.asList("今晚", "请", "你", "吃饭");
        long s0 = System.nanoTime();
        double acc = 0.0;
        for (int i = 0; i < 1000; i++) acc += lm.scoreWordSequence(sample);
        long evalUs = (System.nanoTime() - s0) / 1000L;
        check("eval_speed", evalUs < 25_000 && !Double.isNaN(acc), "1000 evals took " + evalUs + " us");

        System.out.printf("PosLmTest: pass=%d fail=%d (load=%dms, lex=%d, 1000x=%dus)%n",
                pass, fail, loadMs, lm.lexiconSize(), evalUs);
        if (fail > 0) System.exit(1);
    }
}
