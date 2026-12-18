import com.minime.ime.OneHandedLayout;

/**
 * Verifies OneHandedLayout responsive proportions across compact phones (320dp),
 * standard phones (360/393/412/430dp), foldables (600dp), and landscape/tablets (840dp),
 * covering both 9-key (80%) and 26-key (83%), right/left hand docking, safety seams,
 * minimum tap targets, and zero overlap.
 */
public final class OneHandedLayoutTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        checks++;
        if (!ok) throw new AssertionError(msg);
    }

    public static void main(String[] args) {
        // 1. Default & mode sanitization
        check(OneHandedLayout.MODE_OFF == 0, "MODE_OFF must be 0");
        check(OneHandedLayout.sanitizeMode(0) == OneHandedLayout.MODE_OFF, "sanitize 0");
        check(OneHandedLayout.sanitizeMode(1) == OneHandedLayout.MODE_RIGHT, "sanitize 1");
        check(OneHandedLayout.sanitizeMode(2) == OneHandedLayout.MODE_LEFT, "sanitize 2");
        check(OneHandedLayout.sanitizeMode(99) == OneHandedLayout.MODE_OFF, "sanitize invalid");
        check(OneHandedLayout.toggleHand(OneHandedLayout.MODE_OFF) == OneHandedLayout.MODE_RIGHT,
                "toggle from OFF must prefer RIGHT hand");
        check(OneHandedLayout.toggleHand(OneHandedLayout.MODE_RIGHT) == OneHandedLayout.MODE_LEFT,
                "toggle RIGHT -> LEFT");
        check(OneHandedLayout.toggleHand(OneHandedLayout.MODE_LEFT) == OneHandedLayout.MODE_RIGHT,
                "toggle LEFT -> RIGHT");
        check("右单".equals(OneHandedLayout.railModeLabel(OneHandedLayout.MODE_RIGHT)), "RIGHT label");
        check("左单".equals(OneHandedLayout.railModeLabel(OneHandedLayout.MODE_LEFT)), "LEFT label");

        // 2. Multi-screen responsive verification across densities & widths
        float[] densities = {2.0f, 2.75f, 3.0f, 3.5f};
        int[] widthsDp = {320, 360, 393, 412, 430, 600, 840};
        for (float d : densities) {
            float keyTop = 80f * d;
            float footerTop = 300f * d;
            for (int wDp : widthsDp) {
                int totalPx = Math.round(wDp * d);

                // OFF mode fills full width minus 3dp edge pads
                OneHandedLayout.Metrics off = OneHandedLayout.compute(
                        totalPx, d, OneHandedLayout.MODE_OFF, false, keyTop, footerTop);
                check(!off.active, "OFF not active");
                check(Math.abs(off.kbLeft - 3f * d) < 1e-2f, "OFF left pad");
                check(Math.abs(off.kbWidth - (totalPx - 6f * d)) < 1e-2f, "OFF full width");

                for (boolean nine : new boolean[]{true, false}) {
                    for (int mode : new int[]{OneHandedLayout.MODE_RIGHT, OneHandedLayout.MODE_LEFT}) {
                        OneHandedLayout.Metrics m = OneHandedLayout.compute(
                                totalPx, d, mode, nine, keyTop, footerTop);
                        check(m.active, "active for mode=" + mode);
                        // In-bounds & zero overlap between rail and keyboard
                        check(m.kbLeft >= 0f && m.kbLeft + m.kbWidth <= totalPx + 0.5f,
                                "kb in bounds wDp=" + wDp);
                        check(m.railLeft >= 0f && m.railLeft + m.railWidth <= totalPx + 0.5f,
                                "rail in bounds wDp=" + wDp);
                        if (mode == OneHandedLayout.MODE_RIGHT) {
                            check(m.railLeft + m.railWidth <= m.kbLeft,
                                    "RIGHT: rail must sit strictly left of keyboard");
                            float rightSeam = (totalPx - (m.kbLeft + m.kbWidth)) / d;
                            check(Math.abs(rightSeam - 5f) < 0.2f,
                                    "RIGHT outer safety seam must be ~5dp, got " + rightSeam);
                        } else {
                            check(m.railLeft >= m.kbLeft + m.kbWidth,
                                    "LEFT: rail must sit strictly right of keyboard");
                            float leftSeam = m.kbLeft / d;
                            check(Math.abs(leftSeam - 5f) < 0.2f,
                                    "LEFT outer safety seam must be ~5dp, got " + leftSeam);
                        }

                        // Ergonomic width ratios on standard phones (360..430dp)
                        float ratio = m.kbWidth / totalPx;
                        if (wDp >= 360 && wDp <= 430) {
                            float expected = nine ? 0.80f : 0.83f;
                            check(Math.abs(ratio - expected) < 0.01f,
                                    "Standard phone ratio wDp=" + wDp + " nine=" + nine + " got " + ratio);
                        }
                        // Wide screens (tablets/landscape) cap one-handed width for thumb reach
                        if (wDp >= 600) {
                            float kbDp = m.kbWidth / d;
                            check(kbDp <= (nine ? 345f : 365f),
                                    "Wide screen kb width capped, got " + kbDp + "dp");
                            // Rail docked close to keyboard inner edge (gap ~4dp, never stranded across screen)
                            float innerGapDp = (mode == OneHandedLayout.MODE_RIGHT)
                                    ? (m.kbLeft - (m.railLeft + m.railWidth)) / d
                                    : (m.railLeft - (m.kbLeft + m.kbWidth)) / d;
                            check(Math.abs(innerGapDp - 4f) < 0.5f,
                                    "Wide screen rail docked near keyboard, gap=" + innerGapDp);
                        }

                        // Side rail minimum width & non-overlapping vertical controls
                        float railDp = m.railWidth / d;
                        check(railDp >= 47.5f && railDp <= 72.5f,
                                "rail width in [48,72]dp, got " + railDp + " at wDp=" + wDp);
                        check(m.switchTop >= keyTop && m.switchBottom > m.switchTop + 60f * d,
                                "switch button tall enough for 2 vertical chars");
                        check(m.fullTop >= m.switchBottom + 6f * d,
                                "clean vertical gap between switch and full buttons");
                        check(m.fullBottom <= footerTop - 10f * d,
                                "palm clearance above footer");
                        check((m.switchRight - m.switchLeft) / d >= 38f,
                                "switch button tap width >= 38dp");
                        check((m.fullBottom - m.fullTop) / d >= 44f,
                                "full button tap height >= 44dp");
                    }
                }
            }
        }

        // 3. Easing sanity
        check(OneHandedLayout.easeOutCubic(0f) == 0f, "ease(0)==0");
        check(OneHandedLayout.easeOutCubic(1f) == 1f, "ease(1)==1");
        check(OneHandedLayout.easeOutCubic(0.5f) > 0.8f, "easeOutCubic fast start");

        System.out.println("OneHandedLayoutTest PASS: " + checks + " checks");
    }
}
