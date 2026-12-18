package com.minime.ime;

/**
 * Pure-JDK responsive vertical geometry calculator for MiniIME.
 *
 * Design principles:
 *  - Standard portrait screens (>= 560 dp tall) keep 100% original spacious dimensions
 *    (strip=26dp, bar=44dp, row=52dp, T9 block=168dp, symbolRow=44dp, footer=44dp).
 *  - Landscape phones (games, video comments, horizontal chat) and short split-screen
 *    windows adaptively cap total keyboard body height (~62% of screen height, clamped
 *    to [196dp, 276dp]) and also honor any tighter Android MeasureSpec AT_MOST/EXACTLY
 *    window ceiling so the bottom action row and footer (info "(i)" + clock) are ALWAYS
 *    100% visible and never clipped off-screen.
 *  - Zero Android dependencies so host JVM tests can verify every phone/tablet/foldable
 *    screen size and orientation deterministically.
 */
public final class KeyboardLayoutMetrics {

    public static final int LAYOUT_T9 = 0;
    public static final int LAYOUT_QWERTY = 1;
    public static final int LAYOUT_NUMBERS = 2;
    public static final int LAYOUT_SYMBOLS = 3;

    // Portrait baseline dimensions (dp)
    public static final float PORTRAIT_STRIP_DP = 26f;
    public static final float PORTRAIT_BAR_DP = 44f;
    public static final float PORTRAIT_ROW_DP = 52f;
    public static final float PORTRAIT_T9_BLOCK_DP = 168f;
    public static final float PORTRAIT_SYMBOL_ROW_DP = 44f;
    public static final float PORTRAIT_FOOTER_DP = 44f;

    public static final class Metrics {
        public final float stripHeight;
        public final float barHeight;
        public final float rowHeight;
        public final float t9BlockHeight;
        public final float symbolRowHeight;
        public final float footerHeight;
        public final float keyAreaHeight;
        public final float totalHeight;
        public final float bodyHeight;
        public final float textScale;
        public final int expandedRows;
        public final boolean compact;

        Metrics(float stripHeight, float barHeight, float rowHeight,
                float t9BlockHeight, float symbolRowHeight, float footerHeight,
                float keyAreaHeight, float textScale, int expandedRows, boolean compact) {
            this.stripHeight = stripHeight;
            this.barHeight = barHeight;
            this.rowHeight = rowHeight;
            this.t9BlockHeight = t9BlockHeight;
            this.symbolRowHeight = symbolRowHeight;
            this.footerHeight = footerHeight;
            this.keyAreaHeight = keyAreaHeight;
            this.bodyHeight = barHeight + keyAreaHeight + footerHeight;
            this.totalHeight = stripHeight + this.bodyHeight;
            this.textScale = textScale;
            this.expandedRows = expandedRows;
            this.compact = compact;
        }
    }

    private KeyboardLayoutMetrics() {}

    /**
     * Computes responsive pixel metrics for the active keyboard layout and viewport.
     *
     * @param screenWidthPx      Display width in pixels
     * @param screenHeightPx     Display height in pixels
     * @param density            Display density factor (px / dp)
     * @param isLandscape        True when in landscape orientation (or width > height)
     * @param maxWindowHeightPx  Optional MeasureSpec cap in pixels (<= 0 if unbounded)
     * @param layoutKind         One of LAYOUT_T9, LAYOUT_QWERTY, LAYOUT_NUMBERS, LAYOUT_SYMBOLS
     * @param rowCount           Number of rows for QWERTY / NUMBERS (typically 5)
     */
    public static Metrics compute(int screenWidthPx, int screenHeightPx, float density,
                                  boolean isLandscape, int maxWindowHeightPx,
                                  int layoutKind, int rowCount) {
        float d = density > 0f ? density : 1f;
        int rows = Math.max(1, rowCount);
        boolean landscape = isLandscape || (screenWidthPx > 0 && screenHeightPx > 0 && screenWidthPx > screenHeightPx);
        float screenHDp = screenHeightPx > 0 ? (screenHeightPx / d) : (landscape ? 390f : 800f);

        float naturalKeysDp;
        if (layoutKind == LAYOUT_T9) {
            naturalKeysDp = PORTRAIT_T9_BLOCK_DP + PORTRAIT_ROW_DP; // 220 dp
        } else if (layoutKind == LAYOUT_SYMBOLS) {
            naturalKeysDp = 5f * PORTRAIT_SYMBOL_ROW_DP + PORTRAIT_ROW_DP; // 272 dp
        } else {
            naturalKeysDp = rows * PORTRAIT_ROW_DP; // 260 dp for 5 rows
        }
        float naturalBodyDp = PORTRAIT_BAR_DP + naturalKeysDp + PORTRAIT_FOOTER_DP;

        // Compute target maximum body height (dp) for landscape or short/split-screen viewports.
        float targetMaxBodyDp = naturalBodyDp;
        if (landscape) {
            // Reserve ~38% of landscape screen height above the IME for status bar + app input bar
            // (e.g. game chat, Douyin/Bilibili/WeChat comment bar) while keeping all keys + footer visible.
            targetMaxBodyDp = clamp(screenHDp * 0.62f, 196f, 276f);
        } else if (screenHDp < 560f) {
            // Short portrait or split-screen multi-window
            targetMaxBodyDp = clamp(screenHDp * 0.56f, 200f, naturalBodyDp);
        }

        float stripDp = (landscape || targetMaxBodyDp < naturalBodyDp - 1f) ? 22f : PORTRAIT_STRIP_DP;
        if (maxWindowHeightPx > 0) {
            float maxWinDp = maxWindowHeightPx / d;
            float allowedBodyDp = Math.max(168f, maxWinDp - stripDp);
            if (allowedBodyDp < targetMaxBodyDp) {
                targetMaxBodyDp = allowedBodyDp;
            }
        }

        // Standard portrait with ample height: keep bit-for-bit original dimensions.
        if (!landscape && targetMaxBodyDp >= naturalBodyDp - 0.5f) {
            return new Metrics(
                    PORTRAIT_STRIP_DP * d,
                    PORTRAIT_BAR_DP * d,
                    PORTRAIT_ROW_DP * d,
                    PORTRAIT_T9_BLOCK_DP * d,
                    PORTRAIT_SYMBOL_ROW_DP * d,
                    PORTRAIT_FOOTER_DP * d,
                    naturalKeysDp * d,
                    1.0f,
                    5,
                    false);
        }

        float bodyDp = Math.min(naturalBodyDp, targetMaxBodyDp);
        float barDp = clamp(bodyDp * 0.152f, 32f, PORTRAIT_BAR_DP);
        // Always reserve >= 28dp for footer so "(i)" and the clock are cleanly legible above gesture bar.
        float footerDp = clamp(bodyDp * 0.138f, 28f, PORTRAIT_FOOTER_DP);
        float availKeysDp = Math.max(108f, bodyDp - barDp - footerDp);

        float rowDp;
        float t9BlockDp;
        float symbolRowDp;
        if (layoutKind == LAYOUT_T9) {
            rowDp = availKeysDp * (PORTRAIT_ROW_DP / (PORTRAIT_T9_BLOCK_DP + PORTRAIT_ROW_DP));
            t9BlockDp = availKeysDp - rowDp;
            symbolRowDp = PORTRAIT_SYMBOL_ROW_DP * (availKeysDp / 272f);
        } else if (layoutKind == LAYOUT_SYMBOLS) {
            rowDp = availKeysDp * (PORTRAIT_ROW_DP / (5f * PORTRAIT_SYMBOL_ROW_DP + PORTRAIT_ROW_DP));
            symbolRowDp = (availKeysDp - rowDp) / 5f;
            t9BlockDp = availKeysDp - rowDp;
        } else {
            rowDp = availKeysDp / rows;
            t9BlockDp = availKeysDp - rowDp;
            symbolRowDp = (availKeysDp - rowDp) / 5f;
        }

        float refUnitDp = (layoutKind == LAYOUT_T9) ? (t9BlockDp / 3f) : rowDp;
        float textScale = clamp(refUnitDp / PORTRAIT_ROW_DP, 0.78f, 1.0f);
        int expandedRows = availKeysDp < 152f ? 4 : 5;

        return new Metrics(
                stripDp * d,
                barDp * d,
                rowDp * d,
                t9BlockDp * d,
                symbolRowDp * d,
                footerDp * d,
                availKeysDp * d,
                textScale,
                expandedRows,
                true);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
