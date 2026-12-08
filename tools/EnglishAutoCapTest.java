import com.minime.ime.CompletionLexicon;
import com.minime.ime.EnglishAutoCap;

import java.io.FileInputStream;
import java.util.List;
import java.util.Locale;

/**
 * Unit tests for EnglishAutoCap sentence/line/abbreviation rules and
 * standalone "i" / "i'm" / "i'll" / "i've" / "i'd" capitalization candidates.
 */
public final class EnglishAutoCapTest {

    private static int checks;
    private static int failures;

    private static void check(String name, boolean ok, String detail) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + " :: " + detail);
        }
    }

    private static void checkCap(String before, int mode, boolean want) {
        boolean got = EnglishAutoCap.shouldCapitalize(before, mode);
        check("cap[" + before.replace("\n", "\\n") + "]", got == want, "want=" + want + " got=" + got);
    }

    public static void main(String[] args) throws Exception {
        int S = EnglishAutoCap.MODE_SENTENCES;

        // 1. Core Awesome things flow
        checkCap("", S, true);
        checkCap("   ", S, true);
        checkCap("A", S, false);
        checkCap("Awesome", S, false);
        checkCap("Awesome ", S, false);            // "things" must stay lowercase!
        checkCap("Awesome things", S, false);
        checkCap("Awesome things.", S, false);     // no space after dot yet
        checkCap("Awesome things. ", S, true);     // next sentence starts capital!
        checkCap("Awesome things! ", S, true);
        checkCap("Awesome things? ", S, true);
        checkCap("Awesome things, ", S, false);    // comma is not sentence end
        checkCap("Awesome things; ", S, false);
        checkCap("Awesome things: ", S, false);

        // 2. Newlines, quotes, and Chinese sentence punctuation
        checkCap("Awesome things\n", S, true);
        checkCap("Awesome things\n  ", S, true);
        checkCap("She said \"Hi.\" ", S, true);
        checkCap("(Done!) ", S, true);
        checkCap("你好。", S, true);
        checkCap("太棒了！", S, true);
        checkCap("真的吗？ ", S, true);
        checkCap("这个 ", S, false);
        checkCap("中文", S, false);

        // 3. Domain, version, ellipsis, and abbreviation guards
        checkCap("google.", S, false);
        checkCap("user@qq.", S, false);
        checkCap("v1.", S, false);
        checkCap("Mr. ", S, false);
        checkCap("Mrs. ", S, false);
        checkCap("Dr. ", S, false);
        checkCap("Prof. ", S, false);
        checkCap("etc. ", S, false);
        checkCap("vs. ", S, false);
        checkCap("e.g. ", S, false);
        checkCap("i.e. ", S, false);
        checkCap("U.S. ", S, false);
        checkCap("wait... ", S, false);

        // 4. Other modes
        checkCap("", EnglishAutoCap.MODE_OFF, false);
        checkCap("Hello. ", EnglishAutoCap.MODE_OFF, false);
        checkCap("john ", EnglishAutoCap.MODE_WORDS, true);
        checkCap("john", EnglishAutoCap.MODE_WORDS, false);
        checkCap("abc", EnglishAutoCap.MODE_CHARACTERS, true);

        // 5. Standalone "i" / "i'm" / "i'll" / "i've" / "i'd" extraction & #1 promotion
        CompletionLexicon en = new CompletionLexicon();
        en.load(new FileInputStream(args[0]));

        check("extract i'm", "i'm".equals(CompletionLexicon.extractEnglishPrefix("hello i'm")),
                "got=" + CompletionLexicon.extractEnglishPrefix("hello i'm"));
        check("extract i'll", "i'll".equals(CompletionLexicon.extractEnglishPrefix("i'll")),
                "got=" + CompletionLexicon.extractEnglishPrefix("i'll"));
        check("extract i'", "i'".equals(CompletionLexicon.extractEnglishPrefix("ok i'")),
                "got=" + CompletionLexicon.extractEnglishPrefix("ok i'"));
        check("extract leading quote 'hello", "hello".equals(CompletionLexicon.extractEnglishPrefix("'hello")),
                "got=" + CompletionLexicon.extractEnglishPrefix("'hello"));

        List<String> cI = en.english("i", 12);
        check("i -> I #1", !cI.isEmpty() && "I".equals(cI.get(0)) && cI.contains("i"), "got=" + cI);
        List<String> cIm = en.english("i'm", 12);
        check("i'm -> I'm #1", !cIm.isEmpty() && "I'm".equals(cIm.get(0)), "got=" + cIm);
        List<String> cIll = en.english("i'll", 12);
        check("i'll -> I'll #1", !cIll.isEmpty() && "I'll".equals(cIll.get(0)), "got=" + cIll);
        List<String> cIve = en.english("i've", 12);
        check("i've -> I've #1", !cIve.isEmpty() && "I've".equals(cIve.get(0)), "got=" + cIve);
        List<String> cId = en.english("i'd", 12);
        check("i'd -> I'd #1", !cId.isEmpty() && "I'd".equals(cId.get(0)), "got=" + cId);
        List<String> cIApos = en.english("i'", 12);
        check("i' -> I'm/I'll/I've/I'd",
                cIApos.size() >= 4 && "I'm".equals(cIApos.get(0)) && "I'll".equals(cIApos.get(1)),
                "got=" + cIApos);
        List<String> cAw = en.english("Aw", 12);
        check("Aw -> Awesome preserved TitleCase", cAw.contains("Awesome"), "got=" + cAw);

        System.out.printf(Locale.ROOT, "EnglishAutoCapTest %s: %d checks (%d failures)%n",
                failures == 0 ? "PASS" : "FAIL", checks, failures);
        if (failures > 0) System.exit(1);
    }
}
