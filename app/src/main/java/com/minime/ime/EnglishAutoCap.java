package com.minime.ime;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java English auto-capitalization analyzer.
 *
 * Combines sentence/line boundary detection with abbreviation & URL/domain guards
 * so ordinary English typing capitalizes sentence starts ("Awesome things. Next")
 * without false triggers on ".com", "v1.4", "Mr. Smith", "e.g. ", or "wait... what".
 */
public final class EnglishAutoCap {
    public static final int MODE_OFF = 0;
    public static final int MODE_SENTENCES = 1;
    public static final int MODE_WORDS = 2;
    public static final int MODE_CHARACTERS = 3;

    private static final Set<String> ABBREVIATIONS = new HashSet<>();
    static {
        String[] list = {
                "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "rev", "gen", "col", "lt", "sgt",
                "vs", "etc", "eg", "ie", "no", "fig", "vol", "approx", "dept", "inc", "ltd", "co",
                "corp", "est", "jan", "feb", "mar", "apr", "aug", "sep", "sept", "oct", "nov", "dec"
        };
        for (String a : list) ABBREVIATIONS.add(a);
    }

    private EnglishAutoCap() {}

    /**
     * Returns true when the next typed English letter at the end of {@code textBeforeCursor}
     * should be capitalized under {@code mode}.
     */
    public static boolean shouldCapitalize(CharSequence textBeforeCursor, int mode) {
        if (mode == MODE_OFF) return false;
        if (mode == MODE_CHARACTERS) return true;
        if (textBeforeCursor == null || textBeforeCursor.length() == 0) return true;

        int n = textBeforeCursor.length();
        if (mode == MODE_WORDS) {
            char last = textBeforeCursor.charAt(n - 1);
            return Character.isWhitespace(last)
                    || last == '(' || last == '[' || last == '{'
                    || last == '"' || last == '\'' || last == '-' || last == '/';
        }

        // MODE_SENTENCES:
        // 1. Scan backwards over horizontal whitespace (' ', '\t').
        int i = n - 1;
        boolean hadSpace = false;
        while (i >= 0) {
            char c = textBeforeCursor.charAt(i);
            if (c == ' ' || c == '\t' || c == '\u00A0') {
                hadSpace = true;
                i--;
            } else {
                break;
            }
        }
        // Start of field or start of a new line/paragraph (even with leading spaces).
        if (i < 0) return true;
        char ch = textBeforeCursor.charAt(i);
        if (ch == '\n' || ch == '\r') return true;

        // 2. Skip closing quotes/brackets that may follow sentence-ending punctuation
        //    (e.g. She said "Hi." Next, or (Done!) Next).
        int p = i;
        while (p >= 0 && isClosingQuoteOrBracket(textBeforeCursor.charAt(p))) {
            p--;
        }
        if (p < 0) return true;

        char punct = textBeforeCursor.charAt(p);
        // Chinese sentence-ending punctuation triggers auto-cap with or without a space.
        if (punct == '。' || punct == '！' || punct == '？') {
            return true;
        }
        // English sentence-ending punctuation requires at least one separating space
        // so ".com", "v1.4", "a.b", and unfinished "Mr." never falsely capitalize.
        if ((punct == '.' || punct == '!' || punct == '?') && hadSpace) {
            if (punct == '.') {
                if (isEllipsisOrAbbreviation(textBeforeCursor, p)) return false;
            }
            return true;
        }
        return false;
    }

    private static boolean isClosingQuoteOrBracket(char c) {
        return c == '"' || c == '\'' || c == '”' || c == '’'
                || c == ')' || c == ']' || c == '}'
                || c == '」' || c == '』' || c == '】' || c == '》';
    }

    private static boolean isEllipsisOrAbbreviation(CharSequence text, int dotIdx) {
        // Ellipsis (".. " or "... ")
        if (dotIdx > 0 && text.charAt(dotIdx - 1) == '.') return true;
        // Extract ASCII letter word immediately preceding the dot
        int start = dotIdx;
        while (start > 0 && isAsciiLetter(text.charAt(start - 1))) {
            start--;
        }
        if (start == dotIdx) return false;
        // Dotted abbreviation like "e.g.", "i.e.", "u.s.", "a.m.", "p.m.", "ph.d."
        if (start > 0 && text.charAt(start - 1) == '.') return true;
        String word = text.subSequence(start, dotIdx).toString().toLowerCase(Locale.ROOT);
        return ABBREVIATIONS.contains(word);
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }
}
