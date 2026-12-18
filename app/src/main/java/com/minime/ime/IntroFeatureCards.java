package com.minime.ime;

/**
 * Pure-Java specification and state machine for the SetupActivity feature showcase cards.
 * Keeps copy lengths, tab ordering, honest demo labeling, live skin demo IDs, and
 * action state transitions deterministic and directly unit-testable on the JVM.
 */
public final class IntroFeatureCards {

    public static final int INDEX_INPUT = 0;
    public static final int INDEX_CLOCK = 1;
    public static final int INDEX_SKIN = 2;
    public static final int INDEX_VAULT = 3;
    public static final int CARD_COUNT = 4;

    public static final int MAX_TITLE_CHARS = 10;
    public static final int MAX_DESC_CHARS = 28;
    public static final long TRANSITION_DURATION_MS = 240L;
    public static final int MIN_TOUCH_TARGET_DP = 44;

    public static final class CardSpec {
        public final int index;
        public final String tabLabel;
        public final String title;
        public final String description;
        public final boolean isDemo;
        public final String badgeText;

        CardSpec(int index, String tabLabel, String title, String description,
                 boolean isDemo, String badgeText) {
            this.index = index;
            this.tabLabel = tabLabel;
            this.title = title;
            this.description = description;
            this.isDemo = isDemo;
            this.badgeText = badgeText;
        }
    }

    public static final class CardVisual {
        public final String statusChip;
        public final String primaryLine;
        public final String secondaryLine;
        public final String footnote;
        public final String actionLabel;
        public final boolean highlightAccent;
        public final String skinId;
        public final int previewStartColor;
        public final int previewEndColor;
        public final int previewKeyAlpha;
        public final int previewTransparencyPct;

        CardVisual(String statusChip, String primaryLine, String secondaryLine,
                   String footnote, String actionLabel, boolean highlightAccent,
                   String skinId, int previewStartColor, int previewEndColor,
                   int previewKeyAlpha, int previewTransparencyPct) {
            this.statusChip = statusChip;
            this.primaryLine = primaryLine;
            this.secondaryLine = secondaryLine;
            this.footnote = footnote;
            this.actionLabel = actionLabel;
            this.highlightAccent = highlightAccent;
            this.skinId = skinId == null ? "" : skinId;
            this.previewStartColor = previewStartColor;
            this.previewEndColor = previewEndColor;
            this.previewKeyAlpha = previewKeyAlpha;
            this.previewTransparencyPct = previewTransparencyPct;
        }
    }

    public static final class ActionResult {
        public final String announcement;
        public final boolean clockPrefChanged;
        public final boolean newClockEnabled;

        ActionResult(String announcement, boolean clockPrefChanged, boolean newClockEnabled) {
            this.announcement = announcement;
            this.clockPrefChanged = clockPrefChanged;
            this.newClockEnabled = newClockEnabled;
        }
    }

    public static final CardSpec[] SPECS = {
            new CardSpec(
                    INDEX_INPUT,
                    "高效输入",
                    "全拼九键与离线智能",
                    "支持简拼纠错、长句与下一词联想、英文大写及快捷回复。",
                    true,
                    "演示"
            ),
            new CardSpec(
                    INDEX_CLOCK,
                    "看时间",
                    "全屏也能随时看时间",
                    "底栏常驻时钟，影音、游戏或阅读全屏时抬手可见。",
                    false,
                    "实时生效"
            ),
            new CardSpec(
                    INDEX_SKIN,
                    "个性皮肤",
                    "动态皮肤与自由调透",
                    "内置 7 款免费动态特效，支持相册底图与透明度调节。",
                    true,
                    "演示"
            ),
            new CardSpec(
                    INDEX_VAULT,
                    "保险箱",
                    "本地指纹加密保险箱",
                    "连点底栏中部 5 次唤起，硬件指纹加密且禁止截屏。",
                    true,
                    "演示"
            )
    };

    public static int clampIndex(int index) {
        if (index < 0) return 0;
        if (index >= CARD_COUNT) return CARD_COUNT - 1;
        return index;
    }

    /** Wraps arrow-key navigation across tabs (WAI-ARIA tablist convention). */
    public static int arrowTarget(int current, int delta) {
        int next = (current + delta) % CARD_COUNT;
        return next < 0 ? next + CARD_COUNT : next;
    }

    /** Clamps swipe navigation at the ends (no infinite carousel or auto-play). */
    public static int swipeTarget(int current, int delta) {
        return clampIndex(current + delta);
    }

    public static final class State {
        public int activeTab = INDEX_INPUT;
        public int inputScene = 0;
        public boolean clockEnabled;
        public int skinPreset = 0;
        public boolean vaultDemoUnlocked = false;

        public State(boolean initialClockEnabled) {
            this.clockEnabled = initialClockEnabled;
        }

        public boolean selectTab(int target) {
            int clamped = clampIndex(target);
            if (clamped == activeTab) return false;
            activeTab = clamped;
            return true;
        }

        public ActionResult performPrimaryAction(int cardIndex) {
            switch (cardIndex) {
                case INDEX_INPUT:
                    inputScene = (inputScene + 1) % 3;
                    if (inputScene == 0) {
                        return new ActionResult("已切换演示场景 1，共 3 项：长句、纠错与分词", false, clockEnabled);
                    } else if (inputScene == 1) {
                        return new ActionResult("已切换演示场景 2，共 3 项：联想与英文自动大写", false, clockEnabled);
                    } else {
                        return new ActionResult("已切换演示场景 3，共 3 项：快捷贴与自用高频词辅助提醒", false, clockEnabled);
                    }
                case INDEX_CLOCK:
                    clockEnabled = !clockEnabled;
                    return new ActionResult(
                            clockEnabled ? "键盘底栏时钟已开启，下次唤起键盘生效"
                                    : "键盘底栏时钟已关闭，下次唤起键盘生效",
                            true, clockEnabled);
                case INDEX_SKIN:
                    skinPreset = (skinPreset + 1) % 3;
                    if (skinPreset == 0) {
                        return new ActionResult("已切换动态皮肤演示 1，共 3 项：流星夜空，透明度 65%", false, clockEnabled);
                    } else if (skinPreset == 1) {
                        return new ActionResult("已切换动态皮肤演示 2，共 3 项：樱花飘落，透明度 50%", false, clockEnabled);
                    } else {
                        return new ActionResult("已切换皮肤演示 3，共 3 项：本地相册底图，透明度 40%", false, clockEnabled);
                    }
                case INDEX_VAULT:
                    vaultDemoUnlocked = !vaultDemoUnlocked;
                    return new ActionResult(
                            vaultDemoUnlocked ? "已切换为保险箱解锁态示意，当前仅展示演示数据"
                                    : "已恢复保险箱上锁脱敏示意",
                            false, clockEnabled);
                default:
                    return new ActionResult("", false, clockEnabled);
            }
        }

        public CardVisual visualFor(int cardIndex, String liveTimeText) {
            String clockNow = (liveTimeText == null || liveTimeText.trim().isEmpty())
                    ? "12:00" : liveTimeText.trim();
            switch (cardIndex) {
                case INDEX_INPUT:
                    if (inputScene == 0) {
                        return new CardVisual(
                                "演示 1/3 · 长句、纠错与撤回重选",
                                "womne → 我们 · jintiantianqi → 今天天气",
                                "全拼 / 九键回车上当前拼音，空格选首个候选词\n点击拼音字母间定位光标，点「分词」插入隔音符",
                                "空格错纠 2 秒内按退格可撤回重选，其余正常删字\n选错词也可在顶栏编辑页点「撤回重选」拉回拼音",
                                "切换场景（演示）",
                                true, "", 0, 0, 0, 0
                        );
                    } else if (inputScene == 1) {
                        return new CardVisual(
                                "演示 2/3 · 联想与英文自动大写",
                                "上屏「明天」→ 联想「见 / 去 / 再说」",
                                "英文句首自动大写，i / i'm 候选首位直出 I / I'm\n联想词条支持横向滑动，继续打拼音即刻让位",
                                "离线下一词联想不依赖网络，密码框自动静默",
                                "切换场景（演示）",
                                true, "", 0, 0, 0, 0
                        );
                    } else {
                        return new CardVisual(
                                "演示 3/3 · 贴、计算器与高频提醒",
                                "右侧「贴」直达剪贴板与快捷回复",
                                "自用高频词辅助提醒：常用字靠前，翻页轻闪提示\n数字键盘左侧下滑点「算」，可开简单/科学计算器",
                                "计算器长按左上「返回」可直达九键、26键或英文",
                                "切换场景（演示）",
                                true, "", 0, 0, 0, 0
                        );
                    }
                case INDEX_CLOCK:
                    if (clockEnabled) {
                        return new CardVisual(
                                "底栏时钟：已开启",
                                clockNow,
                                "影音、游戏或阅读全屏时，抬手即见时间",
                                "键盘右下角连点 3 次也可快捷显隐",
                                "关闭底栏时钟",
                                true, "", 0, 0, 0, 0
                        );
                    } else {
                        return new CardVisual(
                                "底栏时钟：已关闭",
                                "已隐藏",
                                "键盘右下角已隐藏时间，点下方按钮可恢复",
                                "修改已实时保存，下次唤起键盘立即生效",
                                "开启底栏时钟",
                                false, "", 0, 0, 0, 0
                        );
                    }
                case INDEX_SKIN:
                    if (skinPreset == 0) {
                        return new CardVisual(
                                "演示 1/3 · ✦ 流星夜空 · 透明度 65%",
                                "免费内置 7 款动态皮肤（流星 / 樱花 / 圣诞树 / 烟花）",
                                "动效在键盘与设置面板全局联动，柔和不刺眼",
                                "仅卡内演示；在键盘「设置 → 外观」中真实启用",
                                "切换方案（演示）",
                                true, "meteor", 0xFF0A142B, 0xFF203A68, 0xA8, 65
                        );
                    } else if (skinPreset == 1) {
                        return new CardVisual(
                                "演示 2/3 · 🌸 樱花飘落 · 透明度 50%",
                                "拖动滑块可自由微调按键透明度与动效柔和度",
                                "兼顾飘落动效与夜间清晰可读，全程零流量消耗",
                                "仅卡内演示；在键盘「设置 → 外观」中真实启用",
                                "切换方案（演示）",
                                true, "sakura", 0xFF2E1426, 0xFF692D4E, 0x82, 50
                        );
                    } else {
                        return new CardVisual(
                                "演示 3/3 · 🖼 相册底图 · 透明度 40%",
                                "支持选用手机本地相册照片，图片仅存本机",
                                "可自由搭配浅色 / 夜间模式与个性化主题配色",
                                "仅卡内演示；在键盘「设置 → 背景」选择照片",
                                "切换方案（演示）",
                                true, "", 0xFF291D1C, 0xFF7D4327, 0x62, 40
                        );
                    }
                case INDEX_VAULT:
                    if (!vaultDemoUnlocked) {
                        return new CardVisual(
                                "演示 · 🔒 已上锁（脱敏）",
                                "卡号示例：•••• •••• •••• 8842",
                                "未验证指纹前不展示明文，系统级禁止截屏",
                                "隐蔽入口：键盘底栏中部空白区连点 5 次唤起",
                                "查看解锁示意（演示）",
                                false, "", 0, 0, 0, 0
                        );
                    } else {
                        return new CardVisual(
                                "演示 · 🔓 解锁态示意",
                                "卡号示例：6225 8801 0042 8842（演示）",
                                "真实使用需通过系统强指纹，退出即自动上锁",
                                "词条经硬件密钥加密，仅存本机应用私有目录",
                                "恢复上锁示意（演示）",
                                true, "", 0, 0, 0, 0
                        );
                    }
                default:
                    throw new IllegalArgumentException("Unknown card index: " + cardIndex);
            }
        }
    }

    private IntroFeatureCards() {}
}
