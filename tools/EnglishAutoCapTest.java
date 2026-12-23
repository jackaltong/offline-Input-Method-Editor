import com.minime.ime.CompletionLexicon;
import com.minime.ime.EnglishAutoCap;
import com.minime.ime.EnglishFontStyle;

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

        // 6. Smart EnglishFontStyle field-type auto-bypass & round-trip tests (v1.59.1)
        final int CLS_TEXT = 0x00000001;
        final int CLS_NUM = 0x00000002;
        final int FLAG_MULTI = 0x00020000;
        final int VAR_URI = 0x00000010;
        final int VAR_EMAIL = 0x00000020;
        final int VAR_PWD = 0x00000080;
        final int VAR_VIS_PWD = 0x00000090;
        final int VAR_WEB_EDIT = 0x000000a0;
        final int VAR_FILTER = 0x000000b0;
        final int VAR_WEB_EMAIL = 0x000000d0;
        final int VAR_WEB_PWD = 0x000000e0;
        final int NUM_PWD = 0x00000010;
        final int ACT_NONE = 0x00000001;
        final int ACT_GO = 0x00000002;
        final int ACT_SEARCH = 0x00000003;
        final int ACT_SEND = 0x00000004;
        final int ACT_DONE = 0x00000006;

        // 6a. Explicit Android EditorInfo bypass cases
        check("bypass IME_ACTION_SEARCH",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT, ACT_SEARCH, null, null) == EnglishFontStyle.BYPASS_SEARCH,
                "expected BYPASS_SEARCH");
        check("bypass TYPE_TEXT_VARIATION_FILTER",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_FILTER, ACT_DONE, null, null) == EnglishFontStyle.BYPASS_SEARCH,
                "expected BYPASS_SEARCH");
        check("bypass TYPE_TEXT_VARIATION_URI",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_URI, ACT_DONE, null, null) == EnglishFontStyle.BYPASS_URI,
                "expected BYPASS_URI");
        check("bypass single-line IME_ACTION_GO (browser bar)",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT, ACT_GO, null, null) == EnglishFontStyle.BYPASS_URI,
                "expected BYPASS_URI");
        check("bypass EMAIL_ADDRESS",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_EMAIL, ACT_DONE, null, null) == EnglishFontStyle.BYPASS_EMAIL,
                "expected BYPASS_EMAIL");
        check("bypass WEB_EMAIL_ADDRESS",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_WEB_EMAIL, ACT_DONE, null, null) == EnglishFontStyle.BYPASS_EMAIL,
                "expected BYPASS_EMAIL");
        check("bypass TEXT_PASSWORD",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_PWD, ACT_DONE, null, null) == EnglishFontStyle.BYPASS_PASSWORD,
                "expected BYPASS_PASSWORD");
        check("bypass VISIBLE_PASSWORD",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_VIS_PWD, ACT_DONE, null, null) == EnglishFontStyle.BYPASS_PASSWORD,
                "expected BYPASS_PASSWORD");
        check("bypass WEB_PASSWORD",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_WEB_PWD, ACT_DONE, null, null) == EnglishFontStyle.BYPASS_PASSWORD,
                "expected BYPASS_PASSWORD");
        check("bypass NUMBER_PASSWORD",
                EnglishFontStyle.classifyFieldBypass(CLS_NUM | NUM_PWD, ACT_DONE, null, null) == EnglishFontStyle.BYPASS_PASSWORD,
                "expected BYPASS_PASSWORD");

        // 6b. Custom single-line Chinese & English search/URL/email boxes omitting IME_ACTION_SEARCH
        String[] searchHints = {
            "搜索", "搜索商品", "搜一搜", "大家都在搜", "搜好物", "搜视频", "搜歌曲",
            "查找联系人", "输入关键词", "检索内容", "Search...", "Search products",
            "Find messages", "Filter items", "Query logs"
        };
        for (String h : searchHints) {
            int r = EnglishFontStyle.classifyFieldBypass(CLS_TEXT, ACT_DONE, h, null);
            check("hint search[" + h + "]", r == EnglishFontStyle.BYPASS_SEARCH, "got=" + r);
        }
        String[] searchFields = {"q", "search", "search_box", "query_input", "keyword", "filter_text"};
        for (String fn : searchFields) {
            int r = EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_WEB_EDIT, ACT_NONE, null, fn);
            check("fieldName search[" + fn + "]", r == EnglishFontStyle.BYPASS_SEARCH, "got=" + r);
        }
        for (String h : new String[]{"搜索或输入网址", "请输入网址", "Enter URL", "https://example.com"}) {
            int r = EnglishFontStyle.classifyFieldBypass(CLS_TEXT, ACT_DONE, h, null);
            check("hint uri[" + h + "]", r == EnglishFontStyle.BYPASS_URI, "got=" + r);
        }
        for (String h : new String[]{"请输入邮箱", "电子邮件地址", "Email address", "Your e-mail"}) {
            int r = EnglishFontStyle.classifyFieldBypass(CLS_TEXT, ACT_DONE, h, null);
            check("hint email[" + h + "]", r == EnglishFontStyle.BYPASS_EMAIL, "got=" + r);
        }

        // 6c. Zero false positives on chat, comments, social posts, and multiline notes
        String[] chatHints = {
            null, "", "发消息", "说点什么...", "写评论", "善语结善缘，恶言伤人心",
            "添加标题", "回复好友", "Message", "Write a comment", "Type a message"
        };
        for (String h : chatHints) {
            int r = EnglishFontStyle.classifyFieldBypass(CLS_TEXT, ACT_SEND, h, null);
            check("chat no-bypass[" + h + "]", r == EnglishFontStyle.BYPASS_NONE, "got=" + r);
        }
        check("WebView comment no-bypass",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | VAR_WEB_EDIT, ACT_NONE, "写回复", "comment_body")
                        == EnglishFontStyle.BYPASS_NONE,
                "expected BYPASS_NONE");
        check("multiline post ignores hint heuristic",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | FLAG_MULTI, ACT_NONE, "记录一下今天搜索到的美食", null)
                        == EnglishFontStyle.BYPASS_NONE,
                "expected BYPASS_NONE");
        check("multiline editor ignores IME_ACTION_GO",
                EnglishFontStyle.classifyFieldBypass(CLS_TEXT | FLAG_MULTI, ACT_GO, null, null)
                        == EnglishFontStyle.BYPASS_NONE,
                "expected BYPASS_NONE");

        // 6d. Effective style resolution, manual override, password lock, and round-trip parity
        for (int st = EnglishFontStyle.STYLE_BOLD; st < EnglishFontStyle.STYLE_COUNT; st++) {
            int effSearch = EnglishFontStyle.resolveEffectiveStyle(st, EnglishFontStyle.BYPASS_SEARCH, false);
            check("auto-bypass style=" + st + " -> DEFAULT", effSearch == EnglishFontStyle.STYLE_DEFAULT, "got=" + effSearch);
            check("auto-bypass emits pure ASCII", "Apple123".equals(EnglishFontStyle.encode("Apple123", effSearch)), "not ascii");

            int effOverride = EnglishFontStyle.resolveEffectiveStyle(st, EnglishFontStyle.BYPASS_SEARCH, true);
            check("manual override in search restores style=" + st, effOverride == st, "got=" + effOverride);

            int effPwd = EnglishFontStyle.resolveEffectiveStyle(st, EnglishFontStyle.BYPASS_PASSWORD, true);
            check("password NEVER overridden style=" + st, effPwd == EnglishFontStyle.STYLE_DEFAULT, "got=" + effPwd);

            int effChat = EnglishFontStyle.resolveEffectiveStyle(st, EnglishFontStyle.BYPASS_NONE, false);
            check("chat restores saved style=" + st, effChat == st, "got=" + effChat);

            String enc = EnglishFontStyle.encode("HelloWorld", st);
            check("fancy round-trip style=" + st,
                    !enc.equals("HelloWorld") && "HelloWorld".equals(EnglishFontStyle.decodeToAscii(enc)),
                    "enc=" + enc);
        }
        check("badge search", "默认·搜".equals(EnglishFontStyle.bypassBadgeLabel(EnglishFontStyle.BYPASS_SEARCH)), "bad label");
        check("badge uri", "默认·址".equals(EnglishFontStyle.bypassBadgeLabel(EnglishFontStyle.BYPASS_URI)), "bad label");
        check("badge email", "默认·邮".equals(EnglishFontStyle.bypassBadgeLabel(EnglishFontStyle.BYPASS_EMAIL)), "bad label");

        System.out.printf(Locale.ROOT, "EnglishAutoCapTest %s: %d checks (%d failures)%n",
                failures == 0 ? "PASS" : "FAIL", checks, failures);
        if (failures > 0) System.exit(1);
    }
}
