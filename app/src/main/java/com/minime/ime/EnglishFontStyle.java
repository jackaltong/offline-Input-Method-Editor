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
