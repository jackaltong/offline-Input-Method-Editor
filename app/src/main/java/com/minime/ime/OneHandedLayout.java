package com.minime.ime;

/**
 * Pure-JDK responsive geometry calculator for MiniIME one-handed mode.
 *
 * Ergonomic principles:
 *  - Preserves 100% keyboard height (row heights, candidate bar, footer never shrink).
 *  - Shrinks width adaptively by layout and screen dp width:
 *      9-key  : 80% of screen width (capped at 344 dp on tablets/landscape)
 *      26-key : 83% of screen width (capped at 364 dp on tablets/landscape)
 *  - Always reserves a comfortable 5 dp outer safety seam (curved screens / phone cases)
 *    and a >= 48 dp side control rail (capped at 72 dp and docked right beside the keyboard
 *    inner edge on wide screens/tablets so buttons stay within thumb reach).
 *  - Zero Android dependencies so unit tests can verify every screen width on host JVM.
 */
public final class OneHandedLayout {

    public static final int MODE_OFF = 0;
    public static final int MODE_RIGHT = 1;
    public static final int MODE_LEFT = 2;

    public static final float RATIO_NINE_KEY = 0.80f;
    public static final float RATIO_QWERTY = 0.83f;
    private static final float MAX_NINE_KEY_DP = 344f;
    private static final float MAX_QWERTY_DP = 364f;
    private static final float MIN_RAIL_DP = 48f;
    private static final float MAX_RAIL_DP = 72f;
    private static final float OUTER_SEAM_DP = 5f;
    private static final float INNER_GAP_DP = 4f;
    private static final float FULL_EDGE_PAD_DP = 3f;

    public static final class Metrics {
        public final int mode;
        public final boolean active;
        public final float kbLeft;
        public final float kbWidth;
        public final float railLeft;
        public final float railWidth;
        // Side rail controls (empty when !active)
        public final float switchLeft, switchTop, switchRight, switchBottom;
        public final float fullLeft, fullTop, fullRight, fullBottom;

        Metrics(int mode, boolean active, float kbLeft, float kbWidth, float railLeft, float railWidth,
                float switchLeft, float switchTop, float switchRight, float switchBottom,
                float fullLeft, float fullTop, float fullRight, float fullBottom) {
            this.mode = mode;
            this.active = active;
            this.kbLeft = kbLeft;
            this.kbWidth = kbWidth;
            this.railLeft = railLeft;
            this.railWidth = railWidth;
            this.switchLeft = switchLeft;
            this.switchTop = switchTop;
            this.switchRight = switchRight;
            this.switchBottom = switchBottom;
            this.fullLeft = fullLeft;
            this.fullTop = fullTop;
            this.fullRight = fullRight;
            this.fullBottom = fullBottom;
        }
    }

    private OneHandedLayout() {}

    public static int sanitizeMode(int mode) {
        return (mode == MODE_RIGHT || mode == MODE_LEFT) ? mode : MODE_OFF;
    }

    /** Toggles between right-hand and left-hand when active; defaults to right-hand when off. */
    public static int toggleHand(int mode) {
        if (mode == MODE_RIGHT) return MODE_LEFT;
        return MODE_RIGHT;
    }

    /** Vertical 2-char label shown in the blank side rail: 右手单手 -> "右单", 左手单手 -> "左单". */
    public static String railModeLabel(int mode) {
        return mode == MODE_LEFT ? "左单" : "右单";
    }

    public static Metrics compute(int totalWidthPx, float density, int rawMode,
                                  boolean nineKeyLayout, float keyTop, float footerTop) {
        int mode = sanitizeMode(rawMode);
        float d = density > 0f ? density : 1f;
        float totalW = Math.max(0f, totalWidthPx);
        float fullPad = FULL_EDGE_PAD_DP * d;
        if (mode == MODE_OFF || totalW <= 0f) {
            return new Metrics(MODE_OFF, false, fullPad, Math.max(0f, totalW - 2f * fullPad),
                    0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
        }

        float outerSeam = OUTER_SEAM_DP * d;
        float innerGap = INNER_GAP_DP * d;
        float minRail = MIN_RAIL_DP * d;
        float maxRail = MAX_RAIL_DP * d;

        float ratio = nineKeyLayout ? RATIO_NINE_KEY : RATIO_QWERTY;
        float maxKb = (nineKeyLayout ? MAX_NINE_KEY_DP : MAX_QWERTY_DP) * d;

        // Ensure at least minRail + outerSeam + innerGap remains for the side rail even on narrow phones.
        float maxAllowedForRail = Math.max(totalW * 0.65f, totalW - outerSeam - innerGap - minRail);
        float kbWidth = Math.min(totalW * ratio, maxKb);
        kbWidth = Math.min(kbWidth, maxAllowedForRail);
        kbWidth = Math.max(120f * d, Math.min(kbWidth, Math.max(0f, totalW - 2f * fullPad)));

        float availSide = Math.max(0f, totalW - outerSeam - kbWidth - innerGap);
        float railWidth = Math.min(maxRail, availSide);

        float kbLeft;
        float railLeft;
        if (mode == MODE_RIGHT) {
            kbLeft = totalW - outerSeam - kbWidth;
            // Dock rail directly beside the keyboard's left edge (natural full-column fill on phones,
            // thumb-reachable dock on tablets/landscape).
            railLeft = Math.max(0f, kbLeft - innerGap - railWidth);
        } else {
            kbLeft = outerSeam;
            railLeft = kbLeft + kbWidth + innerGap;
        }

        // Compute upper-middle biased rail buttons with generous palm clearance at bottom.
        float areaTop = keyTop + 8f * d;
        float areaBottom = Math.max(areaTop + 96f * d, footerTop - 16f * d);
        float availH = Math.max(0f, areaBottom - areaTop);

        float btnW = Math.max(Math.min(railWidth - 6f * d, 48f * d), Math.min(railWidth - 4f * d, 38f * d));
        float railCx = railLeft + railWidth * 0.5f;
        float btnL = railCx - btnW * 0.5f;
        float btnR = railCx + btnW * 0.5f;

        float switchH = Math.min(102f * d, availH * 0.56f);
        float gapH = Math.min(14f * d, availH * 0.08f);
        float fullH = Math.min(54f * d, availH * 0.30f);
        float stackH = switchH + gapH + fullH;
        // Bias slightly upward (38% top / 62% bottom slack) to stay clear of the thumb palm base.
        float stackTop = areaTop + Math.max(0f, (availH - stackH) * 0.38f);

        float swTop = stackTop;
        float swBot = swTop + switchH;
        float flTop = swBot + gapH;
        float flBot = flTop + fullH;

        return new Metrics(mode, true, kbLeft, kbWidth, railLeft, railWidth,
                btnL, swTop, btnR, swBot, btnL, flTop, btnR, flBot);
    }

    /** Smoothly interpolates keyboard horizontal bounds during mode transitions (0..1). */
    public static float lerp(float a, float b, float t) {
        float c = t < 0f ? 0f : (t > 1f ? 1f : t);
        return a + (b - a) * c;
    }

    /** Cubic ease-out curve for crisp, natural keyboard slide transitions. */
    public static float easeOutCubic(float t) {
        float c = t < 0f ? 0f : (t > 1f ? 1f : t);
        float inv = 1f - c;
        return 1f - inv * inv * inv;
    }
}
