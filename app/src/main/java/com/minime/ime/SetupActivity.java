package com.minime.ime;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Date;

/**
 * Setup & feature overview screen:
 * 1) Compact 3-step usage guide at top;
 * 2) 4-tab swipeable + keyboard/TalkBack-accessible feature scenario cards
 *    with Hermès-orange line-art styling, live DynamicSkinRenderer preview for
 *    meteor/sakura skins, transform/opacity 240ms transition, prefers-reduced-motion,
 *    and inert inactive cards;
 * 3) Magnetic 1-line offline privacy promise hugging each active card's bottom edge
 *    followed by clean text links for Privacy & Open-Source Attribution dialogs;
 * 4) Pinned bottom actions to enable and pick MiniIME.
 */
public final class SetupActivity extends Activity {

    private static final String PREFS_NAME = "minime";
    private static final String KEY_SHOW_CLOCK = "show_clock";

    // Hermès-orange editorial accent palette (light / dark & dynamic tuned)
    private static final int HERMES_ORANGE_LIGHT = 0xFFE8641B;
    private static final int HERMES_ORANGE_DARK = 0xFFFF7A2F;

    private KeyboardTheme currentTheme;
    private boolean dynamicSkinActive;
    private boolean darkVisualMode;
    private int colorPageBg;
    private int colorSurface;
    private int colorInset;
    private int colorBorder;
    private int colorAccentBorder;
    private int colorText;
    private int colorMuted;
    private int colorAccent;
    private int colorAccentText;
    private int colorFocusRing;

    private IntroFeatureCards.State cardState;
    private final TextView[] tabButtons = new TextView[IntroFeatureCards.CARD_COUNT];
    private final View[] cardViews = new View[IntroFeatureCards.CARD_COUNT];
    private final CardHolders[] cardHolders = new CardHolders[IntroFeatureCards.CARD_COUNT];
    private TextView pageIndicator;
    private FeatureCardStage cardStage;
    private SkinDemoPreviewView skinDemoView;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static final class CardHolders {
        TextView statusChip;
        TextView primaryLine;
        TextView secondaryLine;
        TextView footnote;
        TextView actionBtn;
        TextView clockTimeView;
        LinearLayout inputDotsRow;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        super.onCreate(savedInstanceState);

        KeyboardTheme theme = KeyboardTheme.load(this);
        currentTheme = theme;
        dynamicSkinActive = ImePanels.isDynamicSkin(this);
        darkVisualMode = dynamicSkinActive || theme.night || (theme.text() != 0xFF17232E);
        initPalette();

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, 0);
        cardState = new IntroFeatureCards.State(prefs.getBoolean(KEY_SHOW_CLOCK, true));

        int padH = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padH, dp(16), padH, dp(12));
        root.setBackgroundColor(dynamicSkinActive ? Color.TRANSPARENT : colorPageBg);

        // Compact Header (single title, system ActionBar removed)
        TextView title = new TextView(this);
        title.setText(BuildFlags.IS_PRO ? "MiniIME Pro" : "MiniIME Lite");
        title.setTextColor(colorText);
        title.setTextSize(24);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("离线拼音输入法 · 无广告 · 无网络权限");
        sub.setTextColor(colorMuted);
        sub.setTextSize(12.5f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2);
        sub.setLayoutParams(subLp);
        root.addView(sub);

        // Scrollable middle content so small screens & large fonts never clip
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.topMargin = dp(12);
        scroll.setLayoutParams(scrollLp);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);

        // 1. Compact Usage Guide
        content.addView(buildUsageCard());

        // 2. Multi-Tab Feature Scenario Cards + Magnetic Offline Trust Bar right underneath
        content.addView(buildFeatureSection());

        // 3. Clean Text Links (Privacy + Open-Source Attribution)
        content.addView(buildCleanLinksRow());

        root.addView(scroll);

        // 4. Pinned Bottom Primary Actions
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionRowLp.topMargin = dp(10);
        actionRow.setLayoutParams(actionRowLp);

        Button enable = makeBottomActionButton("启用 MiniIME", true);
        LinearLayout.LayoutParams enableLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        enableLp.rightMargin = dp(6);
        enable.setLayoutParams(enableLp);
        enable.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
            }
        });
        actionRow.addView(enable);

        Button pick = makeBottomActionButton("选择输入法", false);
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pickLp.leftMargin = dp(6);
        pick.setLayoutParams(pickLp);
        pick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showInputMethodPicker();
                }
            }
        });
        actionRow.addView(pick);
        root.addView(actionRow);

        // Version Footer
        TextView foot = new TextView(this);
        String version = "";
        try {
            version = "v" + getPackageManager().getPackageInfo(getPackageName(), 0).versionName + " · ";
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
        foot.setText(version + (BuildFlags.IS_PRO ? "Pro · " : "Lite · ") + "离线输入 · 无网络权限");
        foot.setTextColor(colorMuted);
        foot.setTextSize(11.5f);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.topMargin = dp(8);
        foot.setLayoutParams(footLp);
        root.addView(foot);

        if (dynamicSkinActive) {
            FrameLayout frame = new FrameLayout(this);
            DynamicSkinBackdropView skinView = new DynamicSkinBackdropView(this);
            skinView.setVeilColor(0x5E0B0D14);
            frame.addView(skinView, new FrameLayout.LayoutParams(-1, -1));
            frame.addView(root, new FrameLayout.LayoutParams(-1, -1));
            setContentView(frame);
            getWindow().setStatusBarColor(0xFF0B0D14);
            getWindow().setNavigationBarColor(0xFF0B0D14);
            if (Build.VERSION.SDK_INT >= 23) {
                getWindow().getDecorView().setSystemUiVisibility(0);
            }
        } else {
            setContentView(root);
            getWindow().setStatusBarColor(colorPageBg);
            getWindow().setNavigationBarColor(colorPageBg);
            if (Build.VERSION.SDK_INT >= 23) {
                getWindow().getDecorView().setSystemUiVisibility(darkVisualMode
                        ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            }
        }

        // Initialize tab bar and active/inert states without startup animation
        syncTabsUi();
        for (int i = 0; i < IntroFeatureCards.CARD_COUNT; i++) {
            bindCardVisual(i);
            applyCardInertState(i, i == cardState.activeTab);
        }
        syncSkinDemoPlayback();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (cardState != null) {
            boolean latestClock = getSharedPreferences(PREFS_NAME, 0).getBoolean(KEY_SHOW_CLOCK, true);
            cardState.clockEnabled = latestClock;
            bindCardVisual(IntroFeatureCards.INDEX_CLOCK);
        }
        syncSkinDemoPlayback();
    }

    @Override
    protected void onPause() {
        if (skinDemoView != null) {
            skinDemoView.setPreviewActive(false);
        }
        super.onPause();
    }

    private void initPalette() {
        if (dynamicSkinActive) {
            colorPageBg = 0xFF0B0D14;
            colorSurface = 0xBF14161D;
            colorInset = 0xA60C0E14;
            colorBorder = 0x33FFFFFF;
            colorText = 0xFFF5F2ED;
            colorMuted = 0xFFB8B0A6;
            colorAccent = HERMES_ORANGE_DARK;
            colorAccentBorder = 0x99FF7A2F;
            colorAccentText = 0xFFFFFFFF;
            colorFocusRing = 0xFFFFFFFF;
        } else if (darkVisualMode) {
            colorPageBg = 0xFF111216;
            colorSurface = 0xFF181A20;
            colorInset = 0xFF121419;
            colorBorder = 0xFF2D2B29;
            colorText = 0xFFF4F1EC;
            colorMuted = 0xFFA29B92;
            colorAccent = HERMES_ORANGE_DARK;
            colorAccentBorder = KeyboardTheme.blend(colorBorder, colorAccent, 0.52f);
            colorAccentText = 0xFFFFFFFF;
            colorFocusRing = HERMES_ORANGE_DARK;
        } else {
            colorPageBg = 0xFFFAF7F2;
            colorSurface = 0xFFFFFFFF;
            colorInset = 0xFFF4EFE8;
            colorBorder = 0xFFE4DCD1;
            colorText = 0xFF1A1918;
            colorMuted = 0xFF6B655E;
            colorAccent = HERMES_ORANGE_LIGHT;
            colorAccentBorder = KeyboardTheme.blend(colorBorder, colorAccent, 0.55f);
            colorAccentText = 0xFFFFFFFF;
            colorFocusRing = HERMES_ORANGE_LIGHT;
        }
    }

    private LinearLayout buildUsageCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(11), dp(14), dp(11));
        card.setBackground(makeCardBackground(colorSurface, colorBorder, 14, 1f));

        TextView heading = new TextView(this);
        heading.setText("快速上手");
        heading.setTextColor(colorAccent);
        heading.setTextSize(13f);
        heading.setTypeface(null, Typeface.BOLD);
        card.addView(heading);

        TextView steps = new TextView(this);
        steps.setText("1. 点「启用 MiniIME」，在系统列表开启\n"
                + "2. 点「选择输入法」，切换到 MiniIME\n"
                + "3. 任意输入框打拼音，候选点选或空格上屏");
        steps.setTextColor(colorText);
        steps.setTextSize(13f);
        steps.setLineSpacing(0, 1.24f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(4);
        steps.setLayoutParams(slp);
        card.addView(steps);
        return card;
    }

    private LinearLayout buildFeatureSection() {
        LinearLayout section = new LinearLayout(this);
        section.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        secLp.topMargin = dp(12);
        section.setLayoutParams(secLp);

        // Section header row
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView secTitle = new TextView(this);
        secTitle.setText("功能与特色");
        secTitle.setTextColor(colorText);
        secTitle.setTextSize(14f);
        secTitle.setTypeface(null, Typeface.BOLD);
        secTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        headerRow.addView(secTitle);

        pageIndicator = new TextView(this);
        pageIndicator.setTextColor(colorMuted);
        pageIndicator.setTextSize(11.5f);
        headerRow.addView(pageIndicator);
        section.addView(headerRow);

        // Tab strip (4 equal-width tabs, >=44dp touch height, keyboard arrow support, crisp line-art active state)
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(dp(3), dp(3), dp(3), dp(3));
        tabBar.setBackground(makeCardBackground(colorInset, colorBorder, 12, 1f));
        LinearLayout.LayoutParams tabBarLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tabBarLp.topMargin = dp(8);
        tabBar.setLayoutParams(tabBarLp);
        tabBar.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(
                        1, IntroFeatureCards.CARD_COUNT, false));
            }
        });

        for (int i = 0; i < IntroFeatureCards.CARD_COUNT; i++) {
            final int index = i;
            final IntroFeatureCards.CardSpec spec = IntroFeatureCards.SPECS[i];
            TextView tab = new TextView(this);
            tab.setText(spec.tabLabel);
            tab.setTextSize(12.5f);
            tab.setMaxLines(1);
            tab.setEllipsize(TextUtils.TruncateAt.END);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(dp(2), dp(6), dp(2), dp(6));
            tab.setMinHeight(dp(IntroFeatureCards.MIN_TOUCH_TARGET_DP));
            tab.setMinimumHeight(dp(IntroFeatureCards.MIN_TOUCH_TARGET_DP));
            tab.setClickable(true);
            tab.setFocusable(true);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) tlp.leftMargin = dp(3);
            tab.setLayoutParams(tlp);

            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    switchToTab(index, true, false);
                }
            });
            tab.setOnKeyListener(new View.OnKeyListener() {
                @Override
                public boolean onKey(View v, int keyCode, KeyEvent event) {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        int target = IntroFeatureCards.arrowTarget(index, -1);
                        switchToTab(target, true, true);
                        return true;
                    } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        int target = IntroFeatureCards.arrowTarget(index, 1);
                        switchToTab(target, true, true);
                        return true;
                    } else if (keyCode == KeyEvent.KEYCODE_MOVE_HOME) {
                        switchToTab(0, true, true);
                        return true;
                    } else if (keyCode == KeyEvent.KEYCODE_MOVE_END) {
                        switchToTab(IntroFeatureCards.CARD_COUNT - 1, true, true);
                        return true;
                    } else if (keyCode == KeyEvent.KEYCODE_ENTER
                            || keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                            || keyCode == KeyEvent.KEYCODE_SPACE) {
                        switchToTab(index, true, false);
                        return true;
                    }
                    return false;
                }
            });
            tab.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    boolean selected = (cardState != null && cardState.activeTab == index);
                    info.setSelected(selected);
                    info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(
                            0, 1, index, 1, false, selected));
                }
            });

            tabButtons[i] = tab;
            tabBar.addView(tab);
        }
        section.addView(tabBar);

        // Card stage hugs the active card's exact height so the trust strip snaps right below it
        cardStage = new FeatureCardStage(this);
        cardStage.setClipChildren(true);
        cardStage.setClipToPadding(true);
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stageLp.topMargin = dp(8);
        cardStage.setLayoutParams(stageLp);

        for (int i = 0; i < IntroFeatureCards.CARD_COUNT; i++) {
            View card = buildSingleCard(i);
            cardViews[i] = card;
            cardStage.addView(card, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        section.addView(cardStage);

        // Magnetic 1-line offline promise directly hugging the active card's bottom edge
        LinearLayout magneticTrustBar = new LinearLayout(this);
        magneticTrustBar.setOrientation(LinearLayout.HORIZONTAL);
        magneticTrustBar.setGravity(Gravity.CENTER);
        magneticTrustBar.setPadding(dp(12), dp(8), dp(12), dp(8));
        int trustFill = KeyboardTheme.blend(colorSurface, colorAccent, darkVisualMode ? 0.10f : 0.05f);
        int trustBorder = KeyboardTheme.blend(colorBorder, colorAccent, 0.34f);
        magneticTrustBar.setBackground(makeCardBackground(trustFill, trustBorder, 10, 1f));
        LinearLayout.LayoutParams trustLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trustLp.topMargin = dp(8);
        magneticTrustBar.setLayoutParams(trustLp);

        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(colorAccent);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dotLp.rightMargin = dp(7);
        dot.setLayoutParams(dotLp);
        magneticTrustBar.addView(dot);

        TextView trustText = new TextView(this);
        trustText.setText("纯离线 · 未申请网络权限 · 词库与记录仅存本机");
        trustText.setTextColor(colorMuted);
        trustText.setTextSize(11.8f);
        magneticTrustBar.addView(trustText);

        section.addView(magneticTrustBar);
        return section;
    }

    private View buildSingleCard(final int index) {
        final IntroFeatureCards.CardSpec spec = IntroFeatureCards.SPECS[index];
        final CardHolders h = new CardHolders();
        cardHolders[index] = h;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(13), dp(14), dp(13));
        card.setBackground(makeCardBackground(colorSurface, colorAccentBorder, 16, 1.2f));

        // Top row: Title (<=10 chars) + Honest hairline badge ("演示" or "实时生效")
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView titleTv = new TextView(this);
        titleTv.setText(spec.title);
        titleTv.setTextColor(colorText);
        titleTv.setTextSize(16f);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(titleTv);

        TextView badge = new TextView(this);
        badge.setText(spec.badgeText);
        badge.setTextSize(10.5f);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(dp(8), dp(2.5f), dp(8), dp(2.5f));
        int badgeColor = spec.isDemo ? colorMuted : colorAccent;
        badge.setTextColor(badgeColor);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(KeyboardTheme.blend(colorSurface, badgeColor, darkVisualMode ? 0.14f : 0.08f));
        badgeBg.setStroke(dp(1), KeyboardTheme.blend(colorBorder, badgeColor, 0.45f));
        badgeBg.setCornerRadius(dp(99));
        badge.setBackground(badgeBg);
        topRow.addView(badge);
        card.addView(topRow);

        // Concise description (<=28 chars)
        TextView descTv = new TextView(this);
        descTv.setText(spec.description);
        descTv.setTextColor(colorMuted);
        descTv.setTextSize(13f);
        descTv.setLineSpacing(0, 1.28f);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(5);
        descTv.setLayoutParams(descLp);
        card.addView(descTv);

        // Interactive visible-state showcase box
        LinearLayout stateBox = new LinearLayout(this);
        stateBox.setOrientation(LinearLayout.VERTICAL);
        stateBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        stateBox.setBackground(makeCardBackground(colorInset, colorBorder, 12, 1f));
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = dp(10);
        stateBox.setLayoutParams(boxLp);

        h.statusChip = new TextView(this);
        h.statusChip.setTextSize(11.5f);
        h.statusChip.setTypeface(null, Typeface.BOLD);
        stateBox.addView(h.statusChip);

        if (index == IntroFeatureCards.INDEX_CLOCK) {
            LinearLayout footerBar = new LinearLayout(this);
            footerBar.setOrientation(LinearLayout.HORIZONTAL);
            footerBar.setGravity(Gravity.CENTER_VERTICAL);
            footerBar.setPadding(dp(12), dp(8), dp(12), dp(8));
            footerBar.setBackground(makeCardBackground(colorSurface, colorBorder, 8, 1f));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.topMargin = dp(7);
            footerBar.setLayoutParams(flp);

            TextView infoIcon = new TextView(this);
            infoIcon.setText("ⓘ");
            infoIcon.setTextColor(colorMuted);
            infoIcon.setTextSize(13f);
            footerBar.addView(infoIcon);

            TextView midLabel = new TextView(this);
            midLabel.setText("键盘底栏示意");
            midLabel.setTextColor(colorMuted);
            midLabel.setTextSize(11.5f);
            midLabel.setGravity(Gravity.CENTER);
            midLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            footerBar.addView(midLabel);

            h.clockTimeView = new TextView(this);
            h.clockTimeView.setTextSize(13.5f);
            h.clockTimeView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            footerBar.addView(h.clockTimeView);

            stateBox.addView(footerBar);
        } else if (index == IntroFeatureCards.INDEX_SKIN) {
            // Real live animated preview (meteor shower / drifting sakura / custom photo dusk)
            skinDemoView = new SkinDemoPreviewView(this);
            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(84));
            swLp.topMargin = dp(7);
            skinDemoView.setLayoutParams(swLp);
            stateBox.addView(skinDemoView);
        }

        h.primaryLine = new TextView(this);
        h.primaryLine.setTextColor(colorText);
        h.primaryLine.setTextSize(13.5f);
        h.primaryLine.setTypeface(index == IntroFeatureCards.INDEX_VAULT ? Typeface.MONOSPACE : Typeface.DEFAULT, Typeface.BOLD);
        h.primaryLine.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(6);
        h.primaryLine.setLayoutParams(plp);
        if (index != IntroFeatureCards.INDEX_CLOCK) {
            stateBox.addView(h.primaryLine);
        }

        h.secondaryLine = new TextView(this);
        h.secondaryLine.setTextColor(colorMuted);
        h.secondaryLine.setTextSize(12.5f);
        h.secondaryLine.setLineSpacing(0, 1.32f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(5);
        h.secondaryLine.setLayoutParams(slp);
        stateBox.addView(h.secondaryLine);

        h.footnote = new TextView(this);
        h.footnote.setTextColor(colorMuted);
        h.footnote.setTextSize(11.5f);
        h.footnote.setLineSpacing(0, 1.24f);
        LinearLayout.LayoutParams fnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fnLp.topMargin = dp(5);
        h.footnote.setLayoutParams(fnLp);
        stateBox.addView(h.footnote);

        if (index == IntroFeatureCards.INDEX_INPUT) {
            LinearLayout dots = new LinearLayout(this);
            dots.setOrientation(LinearLayout.HORIZONTAL);
            dots.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(7);
            dots.setLayoutParams(dlp);
            for (int d = 0; d < 3; d++) {
                View dot = new View(this);
                LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(18), dp(3));
                if (d > 0) dotLp.leftMargin = dp(5);
                dot.setLayoutParams(dotLp);
                dots.addView(dot);
            }
            h.inputDotsRow = dots;
            stateBox.addView(dots);
        }

        card.addView(stateBox);

        // Strictly ONE primary action button per card (>=46dp height, editorial Hermès line-art outline)
        TextView actionBtn = new TextView(this);
        actionBtn.setTextSize(13.5f);
        actionBtn.setTypeface(null, Typeface.BOLD);
        actionBtn.setGravity(Gravity.CENTER);
        actionBtn.setMinHeight(dp(46));
        actionBtn.setMinimumHeight(dp(46));
        actionBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        actionBtn.setClickable(true);
        actionBtn.setFocusable(true);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.topMargin = dp(10);
        actionBtn.setLayoutParams(abLp);
        actionBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (cardState.activeTab != index) return;
                onCardPrimaryAction(index);
            }
        });
        h.actionBtn = actionBtn;
        card.addView(actionBtn);

        return card;
    }

    /** Clean, understated text links (no bulky boxes) with >=44dp touch targets and focus rings. */
    private LinearLayout buildCleanLinksRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(6);
        rlp.bottomMargin = dp(4);
        row.setLayoutParams(rlp);

        TextView privacyLink = makeCleanTextLink("隐私说明 ›");
        privacyLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPrivacyDialog();
            }
        });
        row.addView(privacyLink);

        TextView sep = new TextView(this);
        sep.setText("·");
        sep.setTextColor(colorMuted);
        sep.setTextSize(14f);
        sep.setPadding(dp(8), 0, dp(8), 0);
        sep.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(sep);

        TextView licenseLink = makeCleanTextLink("开源许可与数据署名 ›");
        licenseLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLicenseDialog();
            }
        });
        row.addView(licenseLink);

        return row;
    }

    private TextView makeCleanTextLink(String label) {
        TextView link = new TextView(this);
        link.setText(label);
        link.setTextColor(colorAccent);
        link.setTextSize(13.5f);
        link.setTypeface(null, Typeface.BOLD);
        link.setGravity(Gravity.CENTER);
        link.setMinHeight(dp(IntroFeatureCards.MIN_TOUCH_TARGET_DP));
        link.setMinimumHeight(dp(IntroFeatureCards.MIN_TOUCH_TARGET_DP));
        link.setPadding(dp(10), dp(8), dp(10), dp(8));
        link.setClickable(true);
        link.setFocusable(true);
        link.setBackground(makeFocusableButtonBg(Color.TRANSPARENT, Color.TRANSPARENT, 8, 0f));
        return link;
    }

    private Button makeBottomActionButton(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinHeight(dp(46));
        b.setMinimumHeight(dp(46));
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setStateListAnimator(null);
        if (primary) {
            b.setTextColor(colorAccentText);
            b.setBackground(makeFocusableButtonBg(colorAccent, colorAccent, 12, 1f));
        } else {
            b.setTextColor(colorText);
            b.setBackground(makeFocusableButtonBg(colorSurface, colorBorder, 12, 1.1f));
        }
        return b;
    }

    private void onCardPrimaryAction(int index) {
        IntroFeatureCards.ActionResult result = cardState.performPrimaryAction(index);
        if (result.clockPrefChanged) {
            getSharedPreferences(PREFS_NAME, 0).edit()
                    .putBoolean(KEY_SHOW_CLOCK, result.newClockEnabled)
                    .apply();
        }
        bindCardVisual(index);
        if (cardStage != null) {
            cardStage.requestLayout();
        }
        if (result.announcement != null && !result.announcement.isEmpty() && cardHolders[index] != null) {
            cardHolders[index].actionBtn.announceForAccessibility(result.announcement);
        }
    }

    private void bindCardVisual(int index) {
        CardHolders h = cardHolders[index];
        if (h == null) return;
        String liveTime = DateFormat.getTimeFormat(this).format(new Date());
        IntroFeatureCards.CardVisual v = cardState.visualFor(index, liveTime);

        h.statusChip.setText(v.statusChip);
        h.statusChip.setTextColor(v.highlightAccent ? colorAccent : colorMuted);
        h.primaryLine.setText(v.primaryLine);
        h.secondaryLine.setText(v.secondaryLine);
        h.footnote.setText(v.footnote);
        h.actionBtn.setText(v.actionLabel);

        // Crisp Hermès-orange line-art action button
        int btnFill = KeyboardTheme.blend(colorSurface, colorAccent,
                v.highlightAccent ? (darkVisualMode ? 0.14f : 0.08f) : 0.04f);
        int btnBorder = v.highlightAccent ? colorAccent : colorBorder;
        h.actionBtn.setTextColor(v.highlightAccent ? colorAccent : colorText);
        h.actionBtn.setBackground(makeFocusableButtonBg(btnFill, btnBorder, 11, v.highlightAccent ? 1.25f : 1f));

        if (index == IntroFeatureCards.INDEX_CLOCK && h.clockTimeView != null) {
            h.clockTimeView.setText(v.primaryLine);
            h.clockTimeView.setTextColor(cardState.clockEnabled ? colorAccent : colorMuted);
        } else if (index == IntroFeatureCards.INDEX_SKIN && skinDemoView != null) {
            skinDemoView.setDemoVisual(v);
            syncSkinDemoPlayback();
        } else if (index == IntroFeatureCards.INDEX_INPUT && h.inputDotsRow != null) {
            for (int d = 0; d < h.inputDotsRow.getChildCount(); d++) {
                View dot = h.inputDotsRow.getChildAt(d);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(d == cardState.inputScene ? colorAccent : colorBorder);
                bg.setCornerRadius(dp(3));
                dot.setBackground(bg);
            }
        }
    }

    private void syncSkinDemoPlayback() {
        if (skinDemoView != null && cardState != null) {
            boolean active = (cardState.activeTab == IntroFeatureCards.INDEX_SKIN);
            skinDemoView.setPreviewActive(active);
        }
    }

    private void syncTabsUi() {
        int active = cardState.activeTab;
        if (pageIndicator != null) {
            pageIndicator.setText((active + 1) + " / " + IntroFeatureCards.CARD_COUNT + " · 左右滑动");
        }
        for (int i = 0; i < IntroFeatureCards.CARD_COUNT; i++) {
            TextView tab = tabButtons[i];
            if (tab == null) continue;
            boolean sel = (i == active);
            IntroFeatureCards.CardSpec spec = IntroFeatureCards.SPECS[i];
            tab.setSelected(sel);
            tab.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            if (sel) {
                int selFill = KeyboardTheme.blend(colorSurface, colorAccent, darkVisualMode ? 0.18f : 0.10f);
                tab.setTextColor(colorAccent);
                tab.setBackground(makeFocusableButtonBg(selFill, colorAccent, 9, 1.35f));
            } else {
                tab.setTextColor(colorMuted);
                tab.setBackground(makeFocusableButtonBg(Color.TRANSPARENT, Color.TRANSPARENT, 9, 0f));
            }
            tab.setContentDescription(spec.tabLabel + (sel ? "，已选中，" : "，")
                    + "第 " + (i + 1) + " 项，共 " + IntroFeatureCards.CARD_COUNT + " 项");
        }
    }

    /** Android equivalent of HTML inert for inactive cards: blocks touch, focus, and TalkBack traversal. */
    private void applyCardInertState(int index, boolean active) {
        View card = cardViews[index];
        CardHolders h = cardHolders[index];
        if (card == null) return;
        card.animate().cancel();
        card.setTranslationX(0f);
        card.setAlpha(active ? 1f : 0f);
        card.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
        card.setClickable(false);
        card.setFocusable(false);
        if (card instanceof ViewGroup) {
            ((ViewGroup) card).setDescendantFocusability(
                    active ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
        card.setImportantForAccessibility(active
                ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (h != null && h.actionBtn != null) {
            h.actionBtn.setEnabled(active);
            h.actionBtn.setClickable(active);
            h.actionBtn.setFocusable(active);
        }
    }

    private boolean isReducedMotion() {
        if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) {
            return true;
        }
        try {
            float animScale = Settings.Global.getFloat(
                    getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            float transScale = Settings.Global.getFloat(
                    getContentResolver(), Settings.Global.TRANSITION_ANIMATION_SCALE, 1f);
            return animScale == 0f || transScale == 0f;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void switchToTab(int targetIndex, boolean announce, boolean moveFocusToTab) {
        final int oldIndex = cardState.activeTab;
        if (!cardState.selectTab(targetIndex)) {
            if (moveFocusToTab && tabButtons[oldIndex] != null) {
                tabButtons[oldIndex].requestFocus();
            }
            return;
        }
        final int newIndex = cardState.activeTab;
        bindCardVisual(newIndex);
        syncTabsUi();
        syncSkinDemoPlayback();
        if (cardStage != null) {
            // Magnetically resize container to hug the newly active card's exact height
            cardStage.requestLayout();
        }
        if (moveFocusToTab && tabButtons[newIndex] != null) {
            tabButtons[newIndex].requestFocus();
        }

        // Immediately make all other cards inert before animating old -> new
        for (int i = 0; i < IntroFeatureCards.CARD_COUNT; i++) {
            if (i != oldIndex && i != newIndex) {
                applyCardInertState(i, false);
            }
        }

        final View outCard = cardViews[oldIndex];
        final View inCard = cardViews[newIndex];
        boolean reduce = isReducedMotion() || cardStage == null || cardStage.getWidth() <= 0;

        if (reduce) {
            applyCardInertState(oldIndex, false);
            applyCardInertState(newIndex, true);
        } else {
            // Transform + opacity only, 240ms (within 220-260ms)
            float dir = (newIndex > oldIndex) ? 1f : -1f;
            float shift = Math.min(cardStage.getWidth() * 0.22f, dp(72));

            if (outCard instanceof ViewGroup) {
                ((ViewGroup) outCard).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            }
            outCard.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if (cardHolders[oldIndex] != null && cardHolders[oldIndex].actionBtn != null) {
                cardHolders[oldIndex].actionBtn.setEnabled(false);
                cardHolders[oldIndex].actionBtn.setClickable(false);
                cardHolders[oldIndex].actionBtn.setFocusable(false);
            }

            applyCardInertState(newIndex, true);
            inCard.setTranslationX(dir * shift);
            inCard.setAlpha(0f);

            DecelerateInterpolator interp = new DecelerateInterpolator(1.6f);
            outCard.animate().cancel();
            outCard.animate()
                    .translationX(-dir * shift)
                    .alpha(0f)
                    .setDuration(IntroFeatureCards.TRANSITION_DURATION_MS)
                    .setInterpolator(interp)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            if (cardState.activeTab != oldIndex) {
                                applyCardInertState(oldIndex, false);
                            }
                        }
                    })
                    .start();

            inCard.animate().cancel();
            inCard.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setDuration(IntroFeatureCards.TRANSITION_DURATION_MS)
                    .setInterpolator(interp)
                    .start();
        }

        if (announce && cardStage != null) {
            IntroFeatureCards.CardSpec spec = IntroFeatureCards.SPECS[newIndex];
            cardStage.announceForAccessibility("已切换到" + spec.tabLabel + "：" + spec.title);
        }
    }

    /**
     * Swipe-capable container for the 4 feature cards.
     * Measures strictly to the active card's height so the offline trust bar below
     * snaps magnetically right under every card without awkward empty voids.
     */
    private final class FeatureCardStage extends FrameLayout {
        private final int touchSlop;
        private final int minFlingVel;
        private float downX, downY;
        private boolean dragging;
        private VelocityTracker velocityTracker;

        FeatureCardStage(Context context) {
            super(context);
            ViewConfiguration vc = ViewConfiguration.get(context);
            touchSlop = vc.getScaledTouchSlop();
            minFlingVel = vc.getScaledMinimumFlingVelocity() * 4;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int widthSize = MeasureSpec.getSize(widthMeasureSpec);
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            int childWidthSpec = MeasureSpec.makeMeasureSpec(
                    Math.max(0, widthSize - getPaddingLeft() - getPaddingRight()),
                    widthMode == MeasureSpec.UNSPECIFIED ? MeasureSpec.UNSPECIFIED : MeasureSpec.EXACTLY);
            int childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);

            int maxW = 0;
            int activeH = 0;
            int activeIdx = (cardState != null) ? cardState.activeTab : 0;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                child.measure(childWidthSpec, childHeightSpec);
                maxW = Math.max(maxW, child.getMeasuredWidth());
                if (i == activeIdx) {
                    activeH = child.getMeasuredHeight();
                }
            }
            if (activeH == 0 && getChildCount() > 0) {
                activeH = getChildAt(0).getMeasuredHeight();
            }
            int finalW = resolveSize(maxW + getPaddingLeft() + getPaddingRight(), widthMeasureSpec);
            int finalH = resolveSize(activeH + getPaddingTop() + getPaddingBottom(), heightMeasureSpec);
            setMeasuredDimension(finalW, finalH);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
                dragging = false;
                recycleTracker();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                    dragging = true;
                    ViewParent parent = getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                recycleTracker();
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (velocityTracker == null) {
                velocityTracker = VelocityTracker.obtain();
            }
            velocityTracker.addMovement(ev);
            View activeCard = cardViews[cardState.activeTab];
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_MOVE) {
                float dx = ev.getX() - downX;
                if (!dragging && Math.abs(dx) > touchSlop) {
                    dragging = true;
                    ViewParent parent = getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                }
                if (dragging && activeCard != null && !isReducedMotion()) {
                    boolean atStartEdge = (cardState.activeTab == 0 && dx > 0);
                    boolean atEndEdge = (cardState.activeTab == IntroFeatureCards.CARD_COUNT - 1 && dx < 0);
                    float visualDx = (atStartEdge || atEndEdge) ? dx * 0.25f : dx * 0.55f;
                    activeCard.setTranslationX(visualDx);
                    float w = Math.max(1f, getWidth());
                    activeCard.setAlpha(Math.max(0.65f, 1f - Math.abs(visualDx) / w));
                }
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                float dx = ev.getX() - downX;
                float vx = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000);
                    vx = velocityTracker.getXVelocity();
                }
                recycleTracker();
                dragging = false;
                float threshold = Math.max(dp(44), getWidth() * 0.18f);
                int delta = 0;
                if (action == MotionEvent.ACTION_UP) {
                    if (dx < -threshold || vx < -minFlingVel) delta = 1;
                    else if (dx > threshold || vx > minFlingVel) delta = -1;
                }
                int target = IntroFeatureCards.swipeTarget(cardState.activeTab, delta);
                if (target != cardState.activeTab) {
                    switchToTab(target, true, false);
                } else if (activeCard != null) {
                    if (isReducedMotion()) {
                        activeCard.setTranslationX(0f);
                        activeCard.setAlpha(1f);
                    } else {
                        activeCard.animate().cancel();
                        activeCard.animate()
                                .translationX(0f)
                                .alpha(1f)
                                .setDuration(IntroFeatureCards.TRANSITION_DURATION_MS)
                                .setInterpolator(new DecelerateInterpolator(1.6f))
                                .start();
                    }
                }
                return true;
            }
            return true;
        }

        private void recycleTracker() {
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }
    }

    /**
     * Real live preview canvas for the "个性皮肤" demo card:
     * renders genuine meteor shower & sakura petals via {@link DynamicSkinRenderer},
     * or a warm dusk custom-photo landscape mockup, overlaid with translucent keycaps
     * reflecting the demo transparency percentage. Honors reduced-motion & off-tab pause.
     */
    private final class SkinDemoPreviewView extends View {
        private static final long FRAME_MS = 33L;
        private final DynamicSkinRenderer demoRenderer;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Path clipPath = new Path();
        private final Path mountainPath = new Path();
        private final RectF bounds = new RectF();
        private final RectF keyRect = new RectF();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private String skinId = DynamicSkinRenderer.SKIN_METEOR;
        private int startColor = 0xFF0A142B;
        private int endColor = 0xFF203A68;
        private int keyAlpha = 0xA8;
        private int transparencyPct = 65;
        private boolean previewActive = false;
        private boolean staticFrameSeeded = false;
        private final String[] sampleKeys = {"A", "S", "D", "F", "G"};

        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!shouldAnimate()) return;
                invalidate();
                handler.postDelayed(this, FRAME_MS);
            }
        };

        SkinDemoPreviewView(Context context) {
            super(context);
            float density = context.getResources().getDisplayMetrics().density;
            demoRenderer = new DynamicSkinRenderer(context.getApplicationContext(), density);
            demoRenderer.setSkin(skinId);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setDemoVisual(IntroFeatureCards.CardVisual v) {
            String nextSkin = (v.skinId != null && !v.skinId.isEmpty())
                    ? v.skinId : DynamicSkinRenderer.SKIN_NONE;
            boolean skinChanged = !nextSkin.equals(skinId);
            skinId = nextSkin;
            startColor = v.previewStartColor;
            endColor = v.previewEndColor;
            keyAlpha = v.previewKeyAlpha;
            transparencyPct = v.previewTransparencyPct;
            if (skinChanged) {
                demoRenderer.setSkin(skinId);
                staticFrameSeeded = false;
            }
            syncLoop();
            invalidate();
        }

        void setPreviewActive(boolean active) {
            previewActive = active;
            syncLoop();
            if (active) invalidate();
        }

        private boolean shouldAnimate() {
            return previewActive && demoRenderer.isActive() && !isReducedMotion()
                    && isAttachedToWindow() && getWindowVisibility() == VISIBLE;
        }

        private void syncLoop() {
            handler.removeCallbacks(tick);
            if (shouldAnimate()) {
                demoRenderer.resetClock();
                handler.postDelayed(tick, FRAME_MS);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 4 || h <= 4) return;

            float radius = dp(10);
            bounds.set(0f, 0f, w, h);
            clipPath.reset();
            clipPath.addRoundRect(bounds, radius, radius, Path.Direction.CW);

            canvas.save();
            canvas.clipPath(clipPath);

            if (demoRenderer.isActive()) {
                if (isReducedMotion()) {
                    // Seed a couple deterministic steps so reduced-motion still shows rich stars/petals statically
                    if (!staticFrameSeeded) {
                        for (int k = 0; k < 18; k++) {
                            demoRenderer.draw(canvas, bounds, Math.max(12, 100 - transparencyPct), 1000L + k * 45L);
                        }
                        staticFrameSeeded = true;
                    } else {
                        demoRenderer.draw(canvas, bounds, Math.max(12, 100 - transparencyPct), 1810L);
                    }
                } else {
                    // Softness inverse of transparency so live stars/petals stay vivid behind translucent keycaps
                    int softness = Math.max(10, Math.min(55, 80 - transparencyPct));
                    demoRenderer.draw(canvas, bounds, softness, SystemClock.uptimeMillis());
                }
            } else {
                drawCustomPhotoMockup(canvas, w, h);
            }

            // Overlay realistic translucent mini keycaps + transparency readout
            drawTranslucentKeyRow(canvas, w, h);

            canvas.restore();

            // Crisp architectural hairline frame
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(0x40FFFFFF);
            canvas.drawRoundRect(bounds, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void drawCustomPhotoMockup(Canvas canvas, int w, int h) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0f, 0f, w, h, startColor, endColor, Shader.TileMode.CLAMP));
            canvas.drawRect(bounds, paint);
            paint.setShader(null);

            // Soft warm sunset glow
            paint.setColor(0x55FF9E57);
            canvas.drawCircle(w * 0.74f, h * 0.30f, h * 0.24f, paint);
            paint.setColor(0xAAFFC48C);
            canvas.drawCircle(w * 0.74f, h * 0.30f, h * 0.11f, paint);

            // Far mountain ridge
            mountainPath.reset();
            mountainPath.moveTo(0f, h);
            mountainPath.lineTo(0f, h * 0.64f);
            mountainPath.lineTo(w * 0.26f, h * 0.36f);
            mountainPath.lineTo(w * 0.50f, h * 0.60f);
            mountainPath.lineTo(w * 0.76f, h * 0.42f);
            mountainPath.lineTo(w, h * 0.62f);
            mountainPath.lineTo(w, h);
            mountainPath.close();
            paint.setColor(0x88241816);
            canvas.drawPath(mountainPath, paint);

            // Near ridge
            mountainPath.reset();
            mountainPath.moveTo(0f, h);
            mountainPath.lineTo(0f, h * 0.78f);
            mountainPath.lineTo(w * 0.38f, h * 0.56f);
            mountainPath.lineTo(w * 0.68f, h * 0.74f);
            mountainPath.lineTo(w, h * 0.64f);
            mountainPath.lineTo(w, h);
            mountainPath.close();
            paint.setColor(0xB8181212);
            canvas.drawPath(mountainPath, paint);
        }

        private void drawTranslucentKeyRow(Canvas canvas, int w, int h) {
            float padX = dp(10);
            float gap = dp(6);
            float keyH = dp(30);
            float top = h - keyH - dp(10);
            float badgeW = dp(82);
            float keysAvail = Math.max(dp(120), w - padX * 2f - badgeW - gap);
            float keyW = (keysAvail - gap * (sampleKeys.length - 1)) / sampleKeys.length;
            float r = dp(7);

            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTextSize(dp(12));
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);

            int fillColor = ((keyAlpha & 0xFF) << 24) | 0x00131620;
            for (int i = 0; i < sampleKeys.length; i++) {
                float left = padX + i * (keyW + gap);
                keyRect.set(left, top, left + keyW, top + keyH);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(fillColor);
                canvas.drawRoundRect(keyRect, r, r, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(0.9f));
                paint.setColor(0x45FFFFFF);
                canvas.drawRoundRect(keyRect, r, r, paint);

                textPaint.setColor(0xFFF6F4F0);
                float cy = keyRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f;
                canvas.drawText(sampleKeys[i], keyRect.centerX(), cy, textPaint);
            }

            // Right transparency readout pill
            float pillLeft = w - padX - badgeW;
            keyRect.set(pillLeft, top, pillLeft + badgeW, top + keyH);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xB814161D);
            canvas.drawRoundRect(keyRect, r, r, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(HERMES_ORANGE_DARK);
            canvas.drawRoundRect(keyRect, r, r, paint);

            textPaint.setTextSize(dp(11));
            textPaint.setColor(0xFFFFB285);
            float cy = keyRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f;
            canvas.drawText("透明度 " + transparencyPct + "%", keyRect.centerX(), cy, textPaint);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            syncLoop();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            syncLoop();
        }

        @Override
        protected void onDetachedFromWindow() {
            handler.removeCallbacks(tick);
            demoRenderer.release();
            super.onDetachedFromWindow();
        }
    }

    private GradientDrawable makeCardBackground(int fillColor, int borderColor, float radiusDp, float strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0f && borderColor != Color.TRANSPARENT) {
            d.setStroke(Math.max(1, dp(strokeDp)), borderColor);
        }
        return d;
    }

    /** Builds a focus-visible button drawable so keyboard/D-pad focus is always clearly highlighted. */
    private Drawable makeFocusableButtonBg(int fillColor, int borderColor, float radiusDp, float strokeDp) {
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(fillColor == Color.TRANSPARENT
                ? KeyboardTheme.blend(colorSurface, colorAccent, 0.12f) : fillColor);
        focused.setCornerRadius(dp(radiusDp));
        focused.setStroke(Math.max(2, dp(2.2f)), colorFocusRing);

        GradientDrawable pressed = new GradientDrawable();
        int pressedFill = (fillColor == Color.TRANSPARENT)
                ? KeyboardTheme.blend(colorSurface, colorAccent, 0.14f)
                : KeyboardTheme.blend(fillColor, colorText, 0.10f);
        pressed.setColor(pressedFill);
        pressed.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0f && borderColor != Color.TRANSPARENT) {
            pressed.setStroke(Math.max(1, dp(strokeDp)), borderColor);
        }

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(fillColor);
        normal.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0f && borderColor != Color.TRANSPARENT) {
            normal.setStroke(Math.max(1, dp(strokeDp)), borderColor);
        }

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    private void showPrivacyDialog() {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        int bg = darkVisualMode ? 0xFF15171D : 0xFFFAF7F2;
        int surface = darkVisualMode ? 0xFF1E2028 : 0xFFFFFFFF;
        int fg = darkVisualMode ? 0xFFF4F1EC : 0xFF1A1918;
        int muted = darkVisualMode ? 0xFFA29B92 : 0xFF6B655E;
        int accent = colorAccent;
        int borderColor = darkVisualMode ? 0xFF312F2C : 0xFFE4DCD1;

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(dp(18), dp(18), dp(18), dp(16));
        shell.setBackground(makeCardBackground(bg, KeyboardTheme.blend(borderColor, accent, 0.40f), 18, 1.2f));

        TextView titleView = new TextView(this);
        titleView.setText("隐私说明");
        titleView.setTextColor(fg);
        titleView.setTextSize(18);
        titleView.setTypeface(null, Typeface.BOLD);
        shell.addView(titleView);

        TextView pill = new TextView(this);
        pill.setText("未申请 INTERNET 权限 · 物理级纯离线");
        pill.setTextColor(accent);
        pill.setTextSize(11.5f);
        pill.setTypeface(null, Typeface.BOLD);
        pill.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(KeyboardTheme.blend(bg, accent, darkVisualMode ? 0.16f : 0.10f));
        pillBg.setStroke(dp(1), KeyboardTheme.blend(borderColor, accent, 0.45f));
        pillBg.setCornerRadius(dp(99));
        pill.setBackground(pillBg);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.topMargin = dp(8);
        pillLp.bottomMargin = dp(12);
        pill.setLayoutParams(pillLp);
        shell.addView(pill);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);

        LinearLayout c1 = makeLicenseCard(content, surface, borderColor, accent, "一、无网络权限承诺");
        addCardParagraph(c1, fg, "应用清单未声明 INTERNET 或网络状态权限，系统底层直接阻断任何外联，所有拼音解码、词库重排与下一词联想 100% 在手机本地完成。");

        LinearLayout c2 = makeLicenseCard(content, surface, borderColor, accent, "二、本机存储与可随时清空");
        addBulletRow(c2, fg, muted, "剪贴板历史", "仅保存在本机，最多保留最近 20 条，可单条删除或一键清空");
        addBulletRow(c2, fg, muted, "自学习词库", "仅存于应用私有目录，可在「设置 → 体验」中随时清空");
        addBulletRow(c2, fg, muted, "相册底图", "自选键盘背景图片仅留存本机应用空间，绝不上传");

        LinearLayout c3 = makeLicenseCard(content, surface, borderColor, accent, "三、零采集与敏感场景保护");
        addBulletRow(c3, fg, muted, "不读屏、不采标识", "不读取其他应用屏幕，不采集 IMEI / OAID / 设备指纹");
        addBulletRow(c3, fg, muted, "密码框保护", "识别到密码输入框时自动关闭词库学习、记忆与英文大写");
        addBulletRow(c3, fg, muted, "本地指纹保险箱", "仅申请 USE_BIOMETRIC 权限用于系统硬件指纹解密，页面禁止截屏");

        shell.addView(scroll);

        TextView closeBtn = new TextView(this);
        closeBtn.setText("知道了");
        closeBtn.setTextColor(colorAccentText);
        closeBtn.setTextSize(14.5f);
        closeBtn.setTypeface(null, Typeface.BOLD);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setMinHeight(dp(44));
        closeBtn.setFocusable(true);
        closeBtn.setClickable(true);
        closeBtn.setBackground(makeFocusableButtonBg(accent, accent, 11, 1f));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        btnLp.topMargin = dp(12);
        closeBtn.setLayoutParams(btnLp);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        shell.addView(closeBtn);

        dialog.setContentView(shell);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int w = Math.min(dp(440), Math.round(dm.widthPixels * 0.92f));
            int h = Math.round(dm.heightPixels * 0.72f);
            win.setLayout(w, h);
        }
        dialog.show();
    }

    private void showLicenseDialog() {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        int bg = darkVisualMode ? 0xFF15171D : 0xFFFAF7F2;
        int surface = darkVisualMode ? 0xFF1E2028 : 0xFFFFFFFF;
        int fg = darkVisualMode ? 0xFFF4F1EC : 0xFF1A1918;
        int muted = darkVisualMode ? 0xFFA29B92 : 0xFF6B655E;
        int accent = colorAccent;
        int borderColor = darkVisualMode ? 0xFF312F2C : 0xFFE4DCD1;

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(dp(18), dp(18), dp(18), dp(16));
        shell.setBackground(makeCardBackground(bg, KeyboardTheme.blend(borderColor, accent, 0.40f), 18, 1.2f));

        TextView titleView = new TextView(this);
        titleView.setText("开源许可与数据署名");
        titleView.setTextColor(fg);
        titleView.setTextSize(18);
        titleView.setTypeface(null, Typeface.BOLD);
        shell.addView(titleView);

        TextView metaView = new TextView(this);
        metaView.setText("MiniIME 1.62.0 " + (BuildFlags.IS_PRO ? "Pro" : "Lite")
                + " 商用净室版 · Copyright © 2026 tonghuatuo, jiayuan");
        metaView.setTextColor(muted);
        metaView.setTextSize(11.5f);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = dp(4);
        metaView.setLayoutParams(metaLp);
        shell.addView(metaView);

        TextView pill = new TextView(this);
        pill.setText("纯离线运行 · 无网络权限 · 零未授权词库");
        pill.setTextColor(accent);
        pill.setTextSize(11.5f);
        pill.setTypeface(null, Typeface.BOLD);
        pill.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(KeyboardTheme.blend(bg, accent, darkVisualMode ? 0.16f : 0.10f));
        pillBg.setStroke(dp(1), KeyboardTheme.blend(borderColor, accent, 0.45f));
        pillBg.setCornerRadius(dp(99));
        pill.setBackground(pillBg);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.topMargin = dp(10);
        pillLp.bottomMargin = dp(12);
        pill.setLayoutParams(pillLp);
        shell.addView(pill);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scroll.setLayoutParams(scrollLp);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);

        LinearLayout card1 = makeLicenseCard(content, surface, borderColor, accent, "一、代码分离与隐私承诺");
        addCardParagraph(card1, fg,
                "应用源码（Java / Android / JNI）由本项目独立编写并独立授权，运行时以独立数据文件读取离线资产，不构成对任何 ShareAlike 数据集的代码派生。");
        addCardParagraph(card1, muted,
                "应用未申请 INTERNET 权限，您的输入内容、剪贴板历史、自学习词库与硬件加密保险箱均仅留存在本机应用私有目录。");

        LinearLayout card2 = makeLicenseCard(content, surface, borderColor, accent, "二、随包离线资产与许可");
        addAssetItem(card2, fg, muted, accent, bg, darkVisualMode,
                "中文词库 dict.bin", "CC BY-SA 4.0",
                "整合 FineWeb-2 现代词频/新词、OPUS-OpenSubtitles 与开放基础词库构建；衍生词库及全部修改按 CC BY-SA 4.0 相同方式共享，不附加额外限制。");
        addAssetItem(card2, fg, muted, accent, bg, darkVisualMode,
                "双字搭配 bigram.bgq", "ODC-By 1.0 + CC BY 4.0",
                "零 ShareAlike 现代语料从头统计（500,000 条搭配），基于 FineWeb-2 cmn_Hani 与 OPUS-OpenSubtitles，无传染性条款。");
        addAssetItem(card2, fg, muted, accent, bg, darkVisualMode,
                "轻量字符三元模型 charlm.bin", "ODC-By 1.0 + CC BY 4.0",
                "基于 OPUS-OpenSubtitles 口语字幕与 FineWeb-2 现代中文统计的 CSR 量化字符三元组（仅用于 4 字及以上长句离线流畅度重排），无传染性条款。");
        addAssetItem(card2, fg, muted, accent, bg, darkVisualMode,
                "本地神经网络重排模型", "Apache-2.0 / Skywork",
                "权重按 Apache-2.0 授权；由 SkyPile-150B 精选分片（Skywork Community License）及项目原创合成短句训练，不含仅限科研语料。");
        addAssetItem(card2, fg, muted, accent, bg, darkVisualMode,
                "离线联想表 next_phrases.tsv", "CC0 1.0 + 原创",
                "由 CC0 1.0 Universal 原创联想词表（679 句尾 / 45 场景）与项目自研短锚点合并构建，可自由商用。");
        addAssetItem(card2, fg, muted, accent, bg, darkVisualMode,
                "英文 / 混合词表与皮肤素材", "MIT-like / 原创",
                "english.tsv 源自 SCOWL en_US（MIT-like）；mixed.tsv 与三款圣诞树动态皮肤底图均为项目独立原创，不含未授权素材。");

        LinearLayout card3 = makeLicenseCard(content, surface, borderColor, accent, "三、上游开源项目与语料致谢");
        addBulletRow(card3, fg, muted, "FineWeb-2 (cmn_Hani)", "HuggingFaceFW · ODC-By 1.0");
        addBulletRow(card3, fg, muted, "OPUS-OpenSubtitles", "影视对话口语语料 · CC BY 4.0");
        addBulletRow(card3, fg, muted, "SkyPile-150B", "Skywork Community License");
        addBulletRow(card3, fg, muted, "CC-CEDICT / wordfreq / 中文维基百科 / Wikidata", "CC BY-SA 4.0 / CC0 1.0（仅用于 dict.bin 词条）");
        addBulletRow(card3, fg, muted, "THUOCL / phrase-pinyin-data / pinyin-data / jieba", "MIT License");
        addBulletRow(card3, fg, muted, "Administrative-divisions-of-China / SCOWL en_US", "WTFPL v2 / MIT-like");

        LinearLayout card4 = makeLicenseCard(content, surface, borderColor, accent, "四、完整协议原文与溯源清单");
        addCardParagraph(card4, muted,
                "全部上游许可原文与分片 SHA-256 溯源清单均已随包分发于 APK 内 assets/licenses/ 目录（含 ODC-BY-1.0.txt、CC-BY-4.0.txt、CC-BY-SA-4.0.txt、Skywork-Community-License.pdf 与 corpus_provenance.json）及源码根目录 NOTICE。");

        shell.addView(scroll);

        TextView closeBtn = new TextView(this);
        closeBtn.setText("知道了");
        closeBtn.setTextColor(colorAccentText);
        closeBtn.setTextSize(14.5f);
        closeBtn.setTypeface(null, Typeface.BOLD);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setMinHeight(dp(44));
        closeBtn.setFocusable(true);
        closeBtn.setClickable(true);
        closeBtn.setBackground(makeFocusableButtonBg(accent, accent, 11, 1f));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        btnLp.topMargin = dp(12);
        closeBtn.setLayoutParams(btnLp);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        shell.addView(closeBtn);

        dialog.setContentView(shell);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int w = Math.min(dp(440), Math.round(dm.widthPixels * 0.92f));
            int h = Math.round(dm.heightPixels * 0.80f);
            win.setLayout(w, h);
        }
        dialog.show();
    }

    private LinearLayout makeLicenseCard(LinearLayout parent, int surface, int borderColor,
                                         int accent, String heading) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(makeCardBackground(surface, borderColor, 12, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(heading);
        title.setTextColor(accent);
        title.setTextSize(13.5f);
        title.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(6);
        title.setLayoutParams(tlp);
        card.addView(title);

        parent.addView(card);
        return card;
    }

    private void addCardParagraph(LinearLayout card, int color, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(12.5f);
        tv.setLineSpacing(0, 1.42f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        tv.setLayoutParams(lp);
        card.addView(tv);
    }

    private void addAssetItem(LinearLayout card, int fg, int muted, int accent, int bg,
                              boolean night, String name, String license, String desc) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(4);
        row.setLayoutParams(rlp);

        TextView nameTv = new TextView(this);
        nameTv.setText(name);
        nameTv.setTextColor(fg);
        nameTv.setTextSize(12.5f);
        nameTv.setTypeface(null, Typeface.BOLD);
        nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(nameTv);

        TextView tag = new TextView(this);
        tag.setText(license);
        tag.setTextColor(accent);
        tag.setTextSize(10.5f);
        tag.setPadding(dp(7), dp(2), dp(7), dp(2));
        GradientDrawable tagBg = new GradientDrawable();
        tagBg.setColor(KeyboardTheme.blend(bg, accent, night ? 0.18f : 0.10f));
        tagBg.setCornerRadius(dp(6));
        tag.setBackground(tagBg);
        row.addView(tag);
        card.addView(row);

        TextView descTv = new TextView(this);
        descTv.setText(desc);
        descTv.setTextColor(muted);
        descTv.setTextSize(12f);
        descTv.setLineSpacing(0, 1.38f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(3);
        dlp.bottomMargin = dp(6);
        descTv.setLayoutParams(dlp);
        card.addView(descTv);
    }

    private void addBulletRow(LinearLayout card, int fg, int muted, String name, String license) {
        TextView tv = new TextView(this);
        tv.setText("• " + name + "  —  " + license);
        tv.setTextColor(fg);
        tv.setTextSize(12f);
        tv.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        tv.setLayoutParams(lp);
        card.addView(tv);
    }
}
