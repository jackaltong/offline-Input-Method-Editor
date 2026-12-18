import com.minime.ime.KeyboardLayoutMetrics;

/**
 * Exhaustive host-JVM verification of responsive keyboard vertical geometry across
 * landscape phones (games/video), small phones, tablets, split-screen, and portrait baselines.
 */
public final class KeyboardLayoutMetricsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        float d = 3.0f; // typical 1080p/1220p phone (3x density)

        // 1. Portrait standard phone (412 x 915 dp): bit-for-bit original dimensions preserved
        int[] layouts = {
                KeyboardLayoutMetrics.LAYOUT_T9,
                KeyboardLayoutMetrics.LAYOUT_QWERTY,
                KeyboardLayoutMetrics.LAYOUT_NUMBERS,
                KeyboardLayoutMetrics.LAYOUT_SYMBOLS
        };
        for (int lk : layouts) {
            KeyboardLayoutMetrics.Metrics m = KeyboardLayoutMetrics.compute(
                    Math.round(412 * d), Math.round(915 * d), d, false, 0, lk, 5);
            check(!m.compact, "portrait not compact layout=" + lk);
            check(Math.abs(m.stripHeight - 26f * d) < 0.01f, "portrait strip=26dp");
            check(Math.abs(m.barHeight - 44f * d) < 0.01f, "portrait bar=44dp");
            check(Math.abs(m.rowHeight - 52f * d) < 0.01f, "portrait row=52dp");
            check(Math.abs(m.footerHeight - 44f * d) < 0.01f, "portrait footer=44dp");
            check(Math.abs(m.textScale - 1.0f) < 0.001f, "portrait textScale=1.0");
            check(m.expandedRows == 5, "portrait expandedRows=5");
        }

        // 2. Landscape phones (320dp..440dp tall, gaming / Douyin / Bilibili / WeChat video)
        int[] landHeightsDp = {320, 360, 392, 412, 430};
        for (int hDp : landHeightsDp) {
            int wPx = Math.round(hDp * 2.15f * d);
            int hPx = Math.round(hDp * d);
            for (int lk : layouts) {
                KeyboardLayoutMetrics.Metrics m = KeyboardLayoutMetrics.compute(
                        wPx, hPx, d, true, 0, lk, 5);
                float bodyDp = m.bodyHeight / d;
                float totalDp = m.totalHeight / d;
                float footerDp = m.footerHeight / d;
                float barDp = m.barHeight / d;
                float rowDp = m.rowHeight / d;

                check(m.compact, "landscape compact hDp=" + hDp + " lk=" + lk);
                // Must leave generous room (>= 100dp) above IME for status bar + app input bar!
                check(bodyDp <= hDp - 96f,
                        "landscape body fits cleanly below status+input bar: body=" + bodyDp + " hDp=" + hDp + " lk=" + lk);
                check(totalDp < hDp, "landscape totalHeight < screenHeight: total=" + totalDp + " hDp=" + hDp);
                // Footer (info icon + clock) must always be >= 28dp and visible!
                check(footerDp >= 27.9f && footerDp <= 44.1f,
                        "landscape footer visible >=28dp: footer=" + footerDp + " hDp=" + hDp);
                check(barDp >= 31.9f && barDp <= 44.1f, "landscape bar readable: " + barDp);
                check(rowDp >= 26f, "landscape row tappable >=26dp: row=" + rowDp + " hDp=" + hDp + " lk=" + lk);
                check(m.textScale >= 0.779f && m.textScale <= 1.001f, "textScale bounded: " + m.textScale);
                if (lk == KeyboardLayoutMetrics.LAYOUT_T9) {
                    check(Math.abs((m.t9BlockHeight + m.rowHeight) - m.keyAreaHeight) < 0.5f,
                            "T9 block + bottom row == keyAreaHeight");
                } else if (lk == KeyboardLayoutMetrics.LAYOUT_SYMBOLS) {
                    check(Math.abs((5f * m.symbolRowHeight + m.rowHeight) - m.keyAreaHeight) < 0.5f,
                            "Symbols 5 rows + bottom row == keyAreaHeight");
                } else {
                    check(Math.abs((5f * m.rowHeight) - m.keyAreaHeight) < 0.5f,
                            "5-row layout height consistent");
                }
            }
        }

        // 3. Landscape tablet (1280 x 800 dp): comfortably capped <= 276dp body
        for (int lk : layouts) {
            KeyboardLayoutMetrics.Metrics m = KeyboardLayoutMetrics.compute(
                    Math.round(1280 * 2f), Math.round(800 * 2f), 2f, true, 0, lk, 5);
            check(m.bodyHeight / 2f <= 276.5f, "tablet landscape body capped <= 276dp: " + (m.bodyHeight / 2f));
            check(m.footerHeight / 2f >= 34f, "tablet landscape generous footer: " + (m.footerHeight / 2f));
        }

        // 4. Tight MeasureSpec AT_MOST constraint (e.g. split-screen / game overlay capping IME to 235dp)
        for (int lk : layouts) {
            int capPx = Math.round(235 * d);
            KeyboardLayoutMetrics.Metrics m = KeyboardLayoutMetrics.compute(
                    Math.round(840 * d), Math.round(392 * d), d, true, capPx, lk, 5);
            check(m.totalHeight <= capPx + 1.5f,
                    "honors MeasureSpec cap: total=" + (m.totalHeight / d) + " cap=235 lk=" + lk);
            check(m.footerHeight >= 27.9f * d, "footer remains >=28dp even under tight MeasureSpec cap");
        }

        System.out.println("KeyboardLayoutMetricsTest PASS: " + checks + " checks");
    }
}
