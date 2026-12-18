import com.minime.ime.IntroFeatureCards;

/**
 * Verifies all UX, copy-length, interaction, honesty, and accessibility invariants
 * of the redesigned SetupActivity 4-tab feature showcase cards.
 */
public final class IntroCardsTest {
    private static int checks = 0;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        // 1. Structural & timing invariants
        check(IntroFeatureCards.CARD_COUNT == 4, "must have 4 tabs");
        check(IntroFeatureCards.SPECS.length == 4, "SPECS length == 4");
        check(IntroFeatureCards.TRANSITION_DURATION_MS >= 220 && IntroFeatureCards.TRANSITION_DURATION_MS <= 260,
                "transition duration within 220-260ms: " + IntroFeatureCards.TRANSITION_DURATION_MS);
        check(IntroFeatureCards.MIN_TOUCH_TARGET_DP >= 44, "min touch target >= 44dp");

        // 2. First tab must be 高效输入 per user requirement
        check("高效输入".equals(IntroFeatureCards.SPECS[0].tabLabel), "tab 0 must be 高效输入");
        check("看时间".equals(IntroFeatureCards.SPECS[1].tabLabel), "tab 1 must be 看时间");
        check("个性皮肤".equals(IntroFeatureCards.SPECS[2].tabLabel), "tab 2 must be 个性皮肤");
        check("保险箱".equals(IntroFeatureCards.SPECS[3].tabLabel), "tab 3 must be 保险箱");

        // 3. Copy length & honest demo labeling constraints
        for (int i = 0; i < IntroFeatureCards.CARD_COUNT; i++) {
            IntroFeatureCards.CardSpec s = IntroFeatureCards.SPECS[i];
            check(s.index == i, "spec index matches position " + i);
            check(s.title.length() <= IntroFeatureCards.MAX_TITLE_CHARS,
                    "title <= 10 chars for " + s.tabLabel + " (got " + s.title.length() + ")");
            check(s.description.length() <= IntroFeatureCards.MAX_DESC_CHARS,
                    "description <= 28 chars for " + s.tabLabel + " (got " + s.description.length() + ")");
            check(!s.description.contains("按键预览气泡") && !s.description.contains("lue"),
                    "no low-value micro-detail clutter in " + s.tabLabel);
            if (s.isDemo) {
                check("演示".equals(s.badgeText), "demo card must show 演示 badge: " + s.tabLabel);
            } else {
                check("实时生效".equals(s.badgeText), "real setting card must show 实时生效 badge: " + s.tabLabel);
            }
        }

        // 4. Arrow-key wrap and swipe clamp behavior
        check(IntroFeatureCards.arrowTarget(0, -1) == 3, "arrow left wraps 0 -> 3");
        check(IntroFeatureCards.arrowTarget(3, 1) == 0, "arrow right wraps 3 -> 0");
        check(IntroFeatureCards.swipeTarget(0, -1) == 0, "swipe left clamps at 0");
        check(IntroFeatureCards.swipeTarget(3, 1) == 3, "swipe right clamps at 3");
        check(IntroFeatureCards.swipeTarget(1, 1) == 2, "swipe right advances 1 -> 2");

        // 5. Every card's single primary action MUST visibly mutate state and produce TalkBack announcement
        IntroFeatureCards.State st = new IntroFeatureCards.State(true);
        check(st.activeTab == 0, "initial active tab is 0 (高效输入)");

        // Card 0: 高效输入 (3 cycling demo scenes; 分词 explanation gets its own dedicated line)
        IntroFeatureCards.CardVisual in0 = st.visualFor(IntroFeatureCards.INDEX_INPUT, "12:30");
        check(in0.actionLabel.contains("演示"), "input action labeled 演示");
        check(in0.statusChip.contains("演示"), "input status chip labeled 演示");
        check(in0.secondaryLine.contains("\n点击拼音字母间定位光标，点「分词」插入隔音符"),
                "segmentation hint has its own dedicated clear line");
        check(in0.footnote.contains("2 秒内") && in0.footnote.contains("撤回重选")
                && !in0.footnote.contains("恢复误选拼音"),
                "scene 0 explains Plan B 2s undo and plain-Chinese 撤回重选");
        IntroFeatureCards.ActionResult rIn1 = st.performPrimaryAction(IntroFeatureCards.INDEX_INPUT);
        IntroFeatureCards.CardVisual in1 = st.visualFor(IntroFeatureCards.INDEX_INPUT, "12:30");
        check(!in1.primaryLine.equals(in0.primaryLine), "input primary action changes visible primaryLine");
        check(!rIn1.clockPrefChanged && !rIn1.announcement.isEmpty(), "input announcement present");
        st.performPrimaryAction(IntroFeatureCards.INDEX_INPUT);
        IntroFeatureCards.CardVisual in2 = st.visualFor(IntroFeatureCards.INDEX_INPUT, "12:30");
        check(in2.secondaryLine.contains("自用高频词辅助提醒"), "scene 3 covers frequent hint");
        check(in2.secondaryLine.contains("计算器") && in2.footnote.contains("返回"),
                "scene 3 introduces built-in calculator and return switcher");
        st.performPrimaryAction(IntroFeatureCards.INDEX_INPUT);
        check(st.inputScene == 0, "input scene wraps back to 0");

        // Card 1: 看时间 (real clock toggle; no 看剧 orphan wrap)
        IntroFeatureCards.CardVisual ck0 = st.visualFor(IntroFeatureCards.INDEX_CLOCK, "21:45");
        check("21:45".equals(ck0.primaryLine), "clock shows live time when ON");
        check(!ck0.secondaryLine.contains("看剧"), "clock copy tightened without 看剧 orphan wrap");
        check("关闭底栏时钟".equals(ck0.actionLabel), "clock action offers 关闭 when ON");
        IntroFeatureCards.ActionResult rCk1 = st.performPrimaryAction(IntroFeatureCards.INDEX_CLOCK);
        check(rCk1.clockPrefChanged && !rCk1.newClockEnabled, "clock action genuinely persists OFF");
        IntroFeatureCards.CardVisual ck1 = st.visualFor(IntroFeatureCards.INDEX_CLOCK, "21:45");
        check("已隐藏".equals(ck1.primaryLine), "clock visual changes to 已隐藏 when OFF");
        check("开启底栏时钟".equals(ck1.actionLabel), "clock action flips to 开启");
        check(rCk1.announcement.contains("已关闭"), "clock TalkBack announcement confirms OFF");

        // Card 2: 个性皮肤 (live DynamicSkinRenderer skinIds for meteor & sakura + custom photo preset)
        IntroFeatureCards.CardVisual sk0 = st.visualFor(IntroFeatureCards.INDEX_SKIN, "21:45");
        check(sk0.actionLabel.contains("演示") && sk0.statusChip.contains("演示"), "skin labeled 演示");
        check("meteor".equals(sk0.skinId), "skin preset 0 uses live meteor renderer");
        IntroFeatureCards.ActionResult rSk1 = st.performPrimaryAction(IntroFeatureCards.INDEX_SKIN);
        IntroFeatureCards.CardVisual sk1 = st.visualFor(IntroFeatureCards.INDEX_SKIN, "21:45");
        check("sakura".equals(sk1.skinId), "skin preset 1 uses live sakura renderer");
        check(sk1.previewStartColor != sk0.previewStartColor
                && sk1.previewTransparencyPct != sk0.previewTransparencyPct,
                "skin action visibly updates swatch gradient and transparency");
        check(!rSk1.announcement.isEmpty(), "skin announcement present");
        st.performPrimaryAction(IntroFeatureCards.INDEX_SKIN);
        IntroFeatureCards.CardVisual sk2 = st.visualFor(IntroFeatureCards.INDEX_SKIN, "21:45");
        check(sk2.skinId.isEmpty() && sk2.statusChip.contains("相册底图"), "skin preset 2 shows custom album photo");

        // Card 3: 保险箱 (locked/unlocked demo toggle, never fabricates real biometric auth)
        IntroFeatureCards.CardVisual v0 = st.visualFor(IntroFeatureCards.INDEX_VAULT, "21:45");
        check(v0.statusChip.contains("演示") && v0.primaryLine.contains("••••"), "vault starts masked demo");
        IntroFeatureCards.ActionResult rV1 = st.performPrimaryAction(IntroFeatureCards.INDEX_VAULT);
        IntroFeatureCards.CardVisual v1 = st.visualFor(IntroFeatureCards.INDEX_VAULT, "21:45");
        check(!v1.primaryLine.equals(v0.primaryLine) && v1.primaryLine.contains("演示"),
                "vault action changes visible sample and keeps 演示 label");
        check(!rV1.announcement.isEmpty() && rV1.announcement.contains("演示"),
                "vault TalkBack announcement explicitly clarifies demo");

        System.out.println("IntroCardsTest PASS: " + checks + " checks (0 failures)");
    }
}
