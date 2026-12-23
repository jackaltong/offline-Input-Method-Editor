package com.minime.ime;

/**
 * Pure-Java Unicode fancy-font transformer for English input.
 *
 * Maps ASCII letters (A-Z, a-z) and digits (0-9 where defined by Unicode) to
 * Mathematical Alphanumeric Symbols (U+1D400..U+1D7FF) so styled English works
 * universally across WeChat, Xiaohongshu, Douyin, Notes, and SMS with zero
 * custom font files or permissions.
 *
 * Also supports lossless reverse decoding back to ASCII so English word
 * suggestions and candidate completions stay 100% functional while typing in
 * any fancy style!
 */
public final class EnglishFontStyle {

    public static final int STYLE_DEFAULT = 0;       // 默认字体: Abc
    public static final int STYLE_BOLD = 1;          // 粗体: 𝗔𝗯𝗰 (Sans-Serif Bold)
    public static final int STYLE_SCRIPT = 2;        // 花体: 𝓐𝓫𝓬 (Bold Script)
    public static final int STYLE_MAGAZINE = 3;      // 杂志斜体: 𝑨𝒃𝒄 (Serif Bold Italic)
    public static final int STYLE_ITALIC = 4;        // 斜体: 𝐴𝑏𝑐 (Serif Italic)

    public static final int STYLE_COUNT = 5;

    /** Reasons why a fancy Unicode font automatically falls back to plain ASCII for field compatibility. */
    public static final int BYPASS_NONE = 0;
    public static final int BYPASS_PASSWORD = 1;
    public static final int BYPASS_SEARCH = 2;
    public static final int BYPASS_URI = 3;
    public static final int BYPASS_EMAIL = 4;

    // Standard Android InputType / EditorInfo bit constants (kept dependency-free for pure-JVM unit tests).
    private static final int TYPE_MASK_CLASS = 0x0000000f;
    private static final int TYPE_MASK_VARIATION = 0x00000ff0;
    private static final int TYPE_CLASS_TEXT = 0x00000001;
    private static final int TYPE_CLASS_NUMBER = 0x00000002;
    private static final int TYPE_TEXT_FLAG_MULTI_LINE = 0x00020000;
    private static final int TYPE_TEXT_VARIATION_URI = 0x00000010;
    private static final int TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020;
    private static final int TYPE_TEXT_VARIATION_PASSWORD = 0x00000080;
    private static final int TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090;
    private static final int TYPE_TEXT_VARIATION_FILTER = 0x000000b0;
    private static final int TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000d0;
    private static final int TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000e0;
    private static final int TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010;
    private static final int IME_MASK_ACTION = 0x000000ff;
    private static final int IME_ACTION_GO = 0x00000002;
    private static final int IME_ACTION_SEARCH = 0x00000003;

    /** Short pill labels matching the reference floating font bar. */
    public static final String[] LABELS = {
            "默认字体",
            encode("Abc", STYLE_BOLD),
            encode("Abc", STYLE_SCRIPT),
            encode("Abc", STYLE_MAGAZINE),
            encode("Abc", STYLE_ITALIC)
    };

    public static final String[] NAMES = {
            "默认字体", "粗体", "花体", "杂志斜体", "斜体"
    };

    private EnglishFontStyle() {}

    public static int sanitize(int style) {
        return (style >= 0 && style < STYLE_COUNT) ? style : STYLE_DEFAULT;
    }

    public static boolean isFancy(int style) {
        int s = sanitize(style);
        return s != STYLE_DEFAULT;
    }

    /**
     * Classifies whether the current editor field requires plain ASCII compatibility instead of
     * Unicode Mathematical Alphanumeric Symbols (which many search engines, URL bars, and email
     * validators do not NFKC-normalize).
     *
     * Chat boxes, social posts, comments, and multiline notes return {@link #BYPASS_NONE}.
     */
    public static int classifyFieldBypass(int inputType, int imeOptions, CharSequence hintText, String fieldName) {
        int cls = inputType & TYPE_MASK_CLASS;
        int variation = inputType & TYPE_MASK_VARIATION;
        boolean multiLine = (inputType & TYPE_TEXT_FLAG_MULTI_LINE) != 0;

        // 1. Passwords (hard security bypass, never overridable)
        if (cls == TYPE_CLASS_TEXT && (variation == TYPE_TEXT_VARIATION_PASSWORD
                || variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            return BYPASS_PASSWORD;
        }
        if (cls == TYPE_CLASS_NUMBER && variation == TYPE_NUMBER_VARIATION_PASSWORD) {
            return BYPASS_PASSWORD;
        }

        // 2. Explicit URI / Email / Filter input variations
        if (cls == TYPE_CLASS_TEXT) {
            if (variation == TYPE_TEXT_VARIATION_URI) return BYPASS_URI;
            if (variation == TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    || variation == TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) {
                return BYPASS_EMAIL;
            }
            if (variation == TYPE_TEXT_VARIATION_FILTER) return BYPASS_SEARCH;
        }

        // 3. Explicit IME search / go action (standard SearchView, browser URL/search bars)
        int action = imeOptions & IME_MASK_ACTION;
        if (action == IME_ACTION_SEARCH) return BYPASS_SEARCH;
        if (action == IME_ACTION_GO && !multiLine) return BYPASS_URI;

        // 4. Single-line hintText / fieldName heuristics for custom Chinese/English search, URL,
        //    and email boxes that omit IME_ACTION_SEARCH (e.g. custom EditText / Mini-Program / RN / Flutter).
        //    Never triggers on multiline editors (notes, social posts, articles).
        if (!multiLine) {
            String hint = hintText == null ? "" : hintText.toString().trim();
            String hintLow = hint.toLowerCase(java.util.Locale.ROOT);
            String fname = fieldName == null ? "" : fieldName.trim().toLowerCase(java.util.Locale.ROOT);

            if (hint.contains("输入网址") || hint.contains("网址")
                    || hintLow.contains("enter url") || hintLow.contains("web address")
                    || hintLow.startsWith("http://") || hintLow.startsWith("https://")
                    || fname.contains("url") || fname.contains("website") || fname.contains("domain")) {
                return BYPASS_URI;
            }
            if (hint.contains("邮箱") || hint.contains("电子邮件")
                    || hintLow.contains("email") || hintLow.contains("e-mail")
                    || fname.contains("email") || fname.contains("e_mail")) {
                return BYPASS_EMAIL;
            }
            if (hint.contains("搜索") || hint.contains("搜一搜") || hint.contains("大家都在搜")
                    || hint.contains("搜商品") || hint.contains("搜好物") || hint.contains("搜视频")
                    || hint.contains("搜歌") || hint.contains("搜音乐") || hint.contains("搜地点")
                    || hint.contains("搜应用") || hint.contains("搜内容") || hint.contains("查找")
                    || hint.contains("检索") || hint.contains("关键词") || hint.contains("关键字")
                    || hintLow.startsWith("search") || hintLow.startsWith("find ")
                    || hintLow.startsWith("filter") || hintLow.startsWith("query")
                    || hintLow.contains("search ") || hintLow.contains("search...")
                    || hintLow.contains("search…") || hintLow.contains("keyword")
                    || fname.equals("q") || fname.contains("search")
                    || fname.contains("query") || fname.contains("keyword")
                    || fname.contains("filter")) {
                return BYPASS_SEARCH;
            }
        }
        return BYPASS_NONE;
    }

    /**
     * Resolves the effective font style for the active editor field given the user's saved style,
     * the field bypass classification, and whether the user explicitly tapped a fancy style inside
     * this specific field to override auto-bypass (passwords can never be overridden).
     */
    public static int resolveEffectiveStyle(int savedStyle, int bypassReason, boolean manualOverride) {
        int s = sanitize(savedStyle);
        if (s == STYLE_DEFAULT) return STYLE_DEFAULT;
        if (bypassReason == BYPASS_PASSWORD) return STYLE_DEFAULT;
        if (bypassReason != BYPASS_NONE && !manualOverride) return STYLE_DEFAULT;
        return s;
    }

    /** Short toolbar chip label when a saved fancy font is temporarily auto-bypassed. */
    public static String bypassBadgeLabel(int bypassReason) {
        switch (bypassReason) {
            case BYPASS_SEARCH: return "默认·搜";
            case BYPASS_URI:    return "默认·址";
            case BYPASS_EMAIL:  return "默认·邮";
            default:            return "𝒜字体";
        }
    }

    /** Encodes a single ASCII character into the target fancy font (or returns it unchanged). */
    public static String encodeChar(char c, int style) {
        int s = sanitize(style);
        if (s == STYLE_DEFAULT) return String.valueOf(c);
        int cp = mapChar(c, s);
        return cp == c ? String.valueOf(c) : new String(Character.toChars(cp));
    }

    /** Encodes an ASCII string into the target Unicode fancy font. */
    public static String encode(String text, int style) {
        if (text == null || text.isEmpty()) return "";
        int s = sanitize(style);
        if (s == STYLE_DEFAULT) return text;
        StringBuilder sb = new StringBuilder(text.length() * 2);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int cp = mapChar(c, s);
            if (cp == c) sb.append(c);
            else sb.append(Character.toChars(cp));
        }
        return sb.toString();
    }

    /**
     * Decodes any Unicode fancy-font letters back to plain ASCII (preserving case)
     * so English prefix extraction, auto-cap, and candidate replacement work
     * identically in fancy font modes.
     */
    public static String decodeToAscii(CharSequence text) {
        if (text == null || text.length() == 0) return "";
        StringBuilder sb = new StringBuilder(text.length());
        int len = text.length();
        for (int i = 0; i < len; ) {
            int cp = Character.codePointAt(text, i);
            i += Character.charCount(cp);
            char plain = unmapCodePoint(cp);
            if (plain != 0) sb.append(plain);
            else sb.appendCodePoint(cp);
        }
        return sb.toString();
    }

    private static int mapChar(char c, int style) {
        switch (style) {
            case STYLE_BOLD:
                if (c >= 'A' && c <= 'Z') return 0x1D5D4 + (c - 'A');
                if (c >= 'a' && c <= 'z') return 0x1D5EE + (c - 'a');
                if (c >= '0' && c <= '9') return 0x1D7EC + (c - '0');
                return c;
            case STYLE_SCRIPT:
                if (c >= 'A' && c <= 'Z') return 0x1D4D0 + (c - 'A');
                if (c >= 'a' && c <= 'z') return 0x1D4EA + (c - 'a');
                return c;
            case STYLE_MAGAZINE:
                if (c >= 'A' && c <= 'Z') return 0x1D468 + (c - 'A');
                if (c >= 'a' && c <= 'z') return 0x1D482 + (c - 'a');
                return c;
            case STYLE_ITALIC:
                if (c >= 'A' && c <= 'Z') return 0x1D434 + (c - 'A');
                if (c == 'h') return 0x210E; // Unicode Planck constant slot for italic 'h'
                if (c >= 'a' && c <= 'z') return 0x1D44E + (c - 'a');
                return c;
            default:
                return c;
        }
    }

    private static char unmapCodePoint(int cp) {
        // Sans-Serif Bold
        if (cp >= 0x1D5D4 && cp <= 0x1D5ED) return (char) ('A' + (cp - 0x1D5D4));
        if (cp >= 0x1D5EE && cp <= 0x1D607) return (char) ('a' + (cp - 0x1D5EE));
        if (cp >= 0x1D7EC && cp <= 0x1D7F5) return (char) ('0' + (cp - 0x1D7EC));
        // Bold Script (花体)
        if (cp >= 0x1D4D0 && cp <= 0x1D4E9) return (char) ('A' + (cp - 0x1D4D0));
        if (cp >= 0x1D4EA && cp <= 0x1D503) return (char) ('a' + (cp - 0x1D4EA));
        // Serif Bold Italic (杂志斜体)
        if (cp >= 0x1D468 && cp <= 0x1D481) return (char) ('A' + (cp - 0x1D468));
        if (cp >= 0x1D482 && cp <= 0x1D49B) return (char) ('a' + (cp - 0x1D482));
        // Serif Italic (斜体)
        if (cp >= 0x1D434 && cp <= 0x1D44D) return (char) ('A' + (cp - 0x1D434));
        if (cp == 0x210E) return 'h';
        if (cp >= 0x1D44E && cp <= 0x1D467) return (char) ('a' + (cp - 0x1D44E));
        return 0;
    }
}
