import com.minime.ime.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public final class CompletionLexiconTest {
    private static void check(boolean b, String message) {
        if (!b) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        CompletionLexicon en = new CompletionLexicon(), mixed = new CompletionLexicon();
        en.load(new FileInputStream(args[0]));
        mixed.load(new FileInputStream(args[1]));
        check(en.english("frien", 40).contains("friendship"), "prefix");
        check(en.english("Frien", 40).contains("Friendship"), "title");
        check(en.english("FRIEN", 40).contains("FRIENDSHIP"), "caps");
        check(en.english("fRiEn", 40).contains("fRiEndship"), "mixed case");
        check(en.english("zzqxy", 40).equals(Arrays.asList("zzqxy")), "raw fallback");
        check(en.english("hello", 40).get(0).equals("hello"), "raw first");
        check(en.english("", 40).isEmpty(), "empty prefix");

        // v1.41.2: English prefix extraction must suppress email/domain/URL/identifier tokens
        check(CompletionLexicon.extractEnglishPrefix("@qq").isEmpty(), "suppress @qq");
        check(CompletionLexicon.extractEnglishPrefix("user@qq").isEmpty(), "suppress user@qq");
        check(CompletionLexicon.extractEnglishPrefix("user@qq.com").isEmpty(), "suppress .com");
        check(CompletionLexicon.extractEnglishPrefix(".com").isEmpty(), "suppress leading .com");
        check(CompletionLexicon.extractEnglishPrefix("www.google").isEmpty(), "suppress domain");
        check(CompletionLexicon.extractEnglishPrefix("https://api").isEmpty(), "suppress URL path");
        check(CompletionLexicon.extractEnglishPrefix("user_name").isEmpty(), "suppress snake_case");
        check(CompletionLexicon.extractEnglishPrefix("my-branch").isEmpty(), "suppress kebab-case");
        check(CompletionLexicon.extractEnglishPrefix("v2beta").isEmpty(), "suppress digit-prefixed");
        check(CompletionLexicon.extractEnglishPrefix("tag#dev").isEmpty(), "suppress hashtag");
        check("hel".equals(CompletionLexicon.extractEnglishPrefix("hel")), "plain prefix");
        check("wor".equals(CompletionLexicon.extractEnglishPrefix("hello wor")), "after space");
        check("Hello".equals(CompletionLexicon.extractEnglishPrefix("(Hello")), "after open paren");
        check("test".equals(CompletionLexicon.extractEnglishPrefix("中文test")), "after Han char");
        check(CompletionLexicon.extractEnglishPrefix("hello ").isEmpty(), "after trailing space");
        check(CompletionLexicon.extractEnglishPrefix("").isEmpty(), "empty text");
        int checked = 0;
        for (String line : Files.readAllLines(Paths.get(args[1]))) {
            if (line.startsWith("#")) continue;
            String[] r = line.split("\t");
            for (boolean nine : new boolean[]{false, true}) {
                String key = nine ? Dict.digitsOf(r[1]) : r[1];
                boolean found = false;
                for (CompletionLexicon.Entry e : mixed.matches(key, nine, 24))
                    if (e.word.equals(r[0])) found = true;
                check(found, "mixed entry not in candidate limit: " + line + " nine=" + nine);
            }
            checked++;
        }
        // A failed reload must not publish a partially loaded dictionary.
        int before = en.size();
        try {
            en.load(new ByteArrayInputStream("bad\t123\t1\n".getBytes("UTF-8")));
            throw new AssertionError("invalid asset accepted");
        } catch (IOException expected) { }
        check(before == en.size(), "atomic loading");
        // EnglishFontStyle round-trip across all 5 styles (default, bold, script/花体, magazine/杂志斜体, italic)
        String sample = "HelloWorld Abc xyz hH 2026!";
        for (int st = 0; st < EnglishFontStyle.STYLE_COUNT; st++) {
            String enc = EnglishFontStyle.encode(sample, st);
            if (st == EnglishFontStyle.STYLE_DEFAULT) {
                check(sample.equals(enc), "default font unchanged");
            } else {
                check(!sample.equals(enc), "fancy font style " + st + " transforms ASCII");
            }
            check(sample.equals(EnglishFontStyle.decodeToAscii(enc)),
                    "fancy font style " + st + " lossless decode: " + enc);
            String styledHel = EnglishFontStyle.encode("hel", st);
            String decPrefix = CompletionLexicon.extractEnglishPrefix(
                    EnglishFontStyle.decodeToAscii("Say " + styledHel));
            check("hel".equals(decPrefix), "fancy font prefix extraction style=" + st + " got=" + decPrefix);
        }
        System.out.println("CompletionLexiconTest PASS: " + en.size() + " English words; "
                + checked + " mixed words selectable in full/T9; case/raw/invalid-asset/fancy-font checks");
    }
}
