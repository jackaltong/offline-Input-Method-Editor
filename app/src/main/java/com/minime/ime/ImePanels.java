package com.minime.ime;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** Embedded panels avoid focus-stealing dialogs while an editor is composing. */
final class ImePanels {
    static boolean isDynamicSkin(Context c) {
        return DynamicSkinRenderer.isEnabled(DynamicSkinRenderer.currentId(c));
    }
    static int panelText(Context c, KeyboardTheme t) {
        return isDynamicSkin(c) ? 0xFFF2F6FC : t.text();
    }
    static int panelMuted(Context c, KeyboardTheme t) {
        return isDynamicSkin(c) ? 0xFFAAB8CC : t.muted();
    }
    static int panelAccent(Context c, KeyboardTheme t) {
        return isDynamicSkin(c) ? t.accentOnDark() : t.accent;
    }
    static int panelSurface(Context c, KeyboardTheme t) {
        return isDynamicSkin(c) ? 0xB8151E30 : t.surface();
    }
    static int panelBorder(Context c, KeyboardTheme t) {
        return isDynamicSkin(c) ? 0x33FFFFFF : KeyboardTheme.blend(t.background, t.accent, .18f);
    }
    static int dp(Context c, int value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }
    static LinearLayout column(Context c) {
        LinearLayout v = new LinearLayout(c);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(c, 12), dp(c, 4), dp(c, 12), dp(c, 8));
        return v;
    }
    static TextView text(Context c, LinearLayout parent, String value) {
        TextView v = new TextView(c);
        v.setText(value); v.setTextSize(16); v.setTextColor(panelText(c, KeyboardTheme.load(c)));
        v.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8));
        parent.addView(v); return v;
    }
    static Button button(Context c, LinearLayout parent, String label, Runnable action) {
        Button b = new Button(c);
        b.setText(label); b.setAllCaps(false); b.setTextSize(14);
        styleButton(b, KeyboardTheme.load(c));
        b.setOnClickListener(v -> action.run());
        if (parent.getOrientation() == LinearLayout.HORIZONTAL) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(c, 46), 1);
            lp.setMargins(dp(c, 3), dp(c, 4), dp(c, 3), dp(c, 4)); parent.addView(b, lp);
        } else {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(c, 4), 0, dp(c, 4)); parent.addView(b, lp);
        }
        return b;
    }
    static LinearLayout row(Context c, LinearLayout parent) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL); parent.addView(r); return r;
    }
    static View wrap(Context c, String title, LinearLayout content, Runnable back) {
        return wrap(c, title, content, back, null);
    }
    static View wrap(Context c, String title, LinearLayout content, Runnable back, View headerExtra) {
        LinearLayout root = column(c);
        root.setBackgroundColor(isDynamicSkin(c) ? Color.TRANSPARENT : KeyboardTheme.load(c).background);
        LinearLayout header = row(c, root);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        Button returnButton = button(c, header, "‹ 返回键盘", back);
        returnButton.setTextSize(12.5f);
        returnButton.setSingleLine(true);
        returnButton.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        LinearLayout.LayoutParams retLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(c, 40));
        retLp.setMargins(0, dp(c, 2), dp(c, 4), dp(c, 2));
        returnButton.setLayoutParams(retLp);
        if (headerExtra != null) {
            LinearLayout.LayoutParams extraLp = new LinearLayout.LayoutParams(0, dp(c, 40), 1f);
            extraLp.setMargins(dp(c, 4), dp(c, 2), dp(c, 4), dp(c, 2));
            header.addView(headerExtra, extraLp);
        }
        if (title != null && !title.isEmpty()) {
            TextView heading = text(c, header, title);
            heading.setTextSize(14);
            heading.setSingleLine(true);
            heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
            heading.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.END);
            heading.setTypeface(null, android.graphics.Typeface.BOLD);
            heading.setPadding(dp(c, 4), 0, dp(c, 6), 0);
            heading.setLayoutParams(new LinearLayout.LayoutParams(
                    headerExtra != null ? LinearLayout.LayoutParams.WRAP_CONTENT : 0,
                    dp(c, 42), headerExtra != null ? 0f : 1f));
        } else if (headerExtra == null) {
            View spacer = new View(c);
            header.addView(spacer, new LinearLayout.LayoutParams(0, dp(c, 40), 1f));
        }
        if (c instanceof ImeService) {
            Button hide = button(c, header, "↓", () -> ((ImeService)c).onHideKeyboard());
            hide.setTextSize(21); hide.setContentDescription("隐藏键盘");
            hide.setPadding(0, 0, 0, 0);
            LinearLayout.LayoutParams hideLp = new LinearLayout.LayoutParams(dp(c, 40), dp(c, 40));
            hideLp.setMargins(dp(c, 2), dp(c, 2), 0, dp(c, 2));
            hide.setLayoutParams(hideLp);
        }
        ScrollView scroll = new ScrollView(c);
        scroll.setFillViewport(false);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return root;
    }
    private static void styleButton(Button b, KeyboardTheme t) {
        Context c = b.getContext();
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(panelSurface(c, t)); bg.setCornerRadius(dp(c, 8));
        bg.setStroke(dp(c, 1), panelBorder(c, t));
        b.setBackground(bg); b.setTextColor(panelText(c, t));
        b.setMinHeight(dp(c, 44)); b.setMinimumHeight(dp(c, 44));
        b.setStateListAnimator(null);
        b.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
    }
    static void recolor(View root, KeyboardTheme t) {
        Context c = root.getContext();
        if (root instanceof CursorPadView) ((CursorPadView)root).setTheme(t);
        else if (root instanceof AnimatedSwitchView) ((AnimatedSwitchView)root).setTheme(t);
        else if (root instanceof Button) styleButton((Button)root, t);
        else if (root instanceof TextView) ((TextView)root).setTextColor(panelText(c, t));
        if (root instanceof SeekBar) {
            int ac = panelAccent(c, t);
            ((SeekBar)root).setProgressTintList(android.content.res.ColorStateList.valueOf(ac));
            ((SeekBar)root).setThumbTintList(android.content.res.ColorStateList.valueOf(ac));
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup)root;
            for (int i = 0; i < group.getChildCount(); i++) recolor(group.getChildAt(i), t);
        }
    }
    static View settings(Context c, KeyboardTheme theme, Runnable apply, Runnable back,
                         Runnable clear, Runnable editing, Runnable chooseBackground,
                         Runnable reloadBackground, Runnable onAiRerankChanged,
                         Runnable onFrequentHintChanged, Runnable onKeepScreenOnChanged,
                         Runnable onSelectOnMoveChanged, Runnable onAutoCapChanged) {
        LinearLayout body = column(c);
        body.setPadding(0, 0, 0, 0);
        final View[] root = {null};
        android.content.SharedPreferences prefs = c.getSharedPreferences("minime", 0);
        LinearLayout tabs = row(c, body);
        LinearLayout appearance = column(c), background = column(c), experience = column(c);
        appearance.setPadding(dp(c, 4), dp(c, 6), dp(c, 4), 0);
        background.setPadding(dp(c, 4), dp(c, 6), dp(c, 4), 0);
        experience.setPadding(dp(c, 4), dp(c, 6), dp(c, 4), 0);
        body.addView(appearance); body.addView(background); body.addView(experience);
        background.setVisibility(View.GONE); experience.setVisibility(View.GONE);
        LinearLayout[] pages = {appearance, background, experience};
        String[] tabNames = {"外观", "背景", "体验"};
        Button[] tabButtons = new Button[3];
        final int[] selectedTab = {0};
        Runnable tabStyle = () -> {
            int ac = panelAccent(c, theme);
            int mu = panelMuted(c, theme);
            for (int i = 0; i < 3; i++) {
                tabButtons[i].setText((selectedTab[0] == i ? "● " : "") + tabNames[i]);
                tabButtons[i].setTextColor(selectedTab[0] == i ? ac : mu);
            }
        };
        for (int i = 0; i < 3; i++) {
            final int index = i;
            tabButtons[i] = button(c, tabs, tabNames[i], () -> {
                selectedTab[0] = index;
                for (int j = 0; j < 3; j++) pages[j].setVisibility(j == index ? View.VISIBLE : View.GONE);
                tabStyle.run();
            });
        }
        android.widget.FrameLayout overlayHost = new android.widget.FrameLayout(c);
        final java.util.List<Runnable> experienceRecolor = new java.util.ArrayList<>();
        final Runnable[] syncRef = {null};
        final FeatureInfoOpener openInfo = (title, desc, checked) ->
                showFeatureInfoOverlay(c, overlayHost, theme, title, desc, checked);

        // Group 1: Smart input toggles
        LinearLayout smartCard = addSectionCard(c, experience, "智能输入", theme, experienceRecolor);
        addSwitchRow(c, smartCard, "本地 AI 重排",
                "使用设备本地 4M 神经网络模型，结合已上屏上下文自动优化长句与同音候选词排序。全程离线运行，不联网也不上传任何输入内容。",
                prefs.getBoolean("ai_rerank", true),
                () -> prefs.getBoolean("ai_rerank", true),
                enabled -> {
                    prefs.edit().putBoolean("ai_rerank", enabled).apply();
                    if (onAiRerankChanged != null) onAiRerankChanged.run();
                },
                theme, experienceRecolor, openInfo, false);
        addSwitchRow(c, smartCard, "自用高频词辅助提醒",
                "展开候选页翻找生僻字/常用词后，若折返到个人高频字词所在页，会轻闪一次低开销呼吸灯提醒，帮助快速定位常用字词。",
                prefs.getBoolean("frequent_hint_pulse", true),
                () -> prefs.getBoolean("frequent_hint_pulse", true),
                enabled -> {
                    prefs.edit().putBoolean("frequent_hint_pulse", enabled).apply();
                    if (onFrequentHintChanged != null) onFrequentHintChanged.run();
                },
                theme, experienceRecolor, openInfo, true);
        addSwitchRow(c, smartCard, "光标移动时选字",
                "开启后，在剪贴板遥控圆盘点按上下左右、拖动摇杆或跳段首/段尾时，将从当前光标位置向移动方向逐字选中文本；关闭时仅移动光标不选字。",
                prefs.getBoolean("select_on_move", false),
                () -> prefs.getBoolean("select_on_move", false),
                enabled -> {
                    prefs.edit().putBoolean("select_on_move", enabled).apply();
                    if (onSelectOnMoveChanged != null) onSelectOnMoveChanged.run();
                },
                theme, experienceRecolor, openInfo, true);
        addSwitchRow(c, smartCard, "英文句首自动大写",
                "英文输入时在段首、换行后及句末标点（. ! ? 。！？）后自动抬起单次大写 Shift，打完首字母自动回落小写；自动避开密码/邮箱/网址框与常见缩写（如 Mr. / e.g. / .com），且单独输入 i / i'm / i'll 时首位自动给出 I / I'm / I'll。",
                prefs.getBoolean("english_auto_cap", true),
                () -> prefs.getBoolean("english_auto_cap", true),
                enabled -> {
                    prefs.edit().putBoolean("english_auto_cap", enabled).apply();
                    if (onAutoCapChanged != null) onAutoCapChanged.run();
                },
                theme, experienceRecolor, openInfo, true);

        // Group 2: Interaction & display toggles
        LinearLayout uiCard = addSectionCard(c, experience, "交互与显示", theme, experienceRecolor);
        addSwitchRow(c, uiCard, "按键触感反馈",
                "按下键盘按键或操作遥控圆盘时触发轻微震动反馈，增强打字手感；关闭后完全静音无震动。",
                prefs.getBoolean("haptic", false),
                () -> prefs.getBoolean("haptic", false),
                enabled -> prefs.edit().putBoolean("haptic", enabled).apply(),
                theme, experienceRecolor, openInfo, false);
        final AnimatedSwitchView[] nightSwitch = {null};
        nightSwitch[0] = addSwitchRow(c, uiCard, "夜间模式",
                "切换深色护眼键盘配色，适合暗光或夜间长时间打字；关闭后恢复清爽浅色配色。",
                theme.night,
                () -> theme.night,
                enabled -> {
                    theme.setNight(enabled);
                    if (syncRef[0] != null) syncRef[0].run();
                },
                theme, experienceRecolor, openInfo, true);
        addSwitchRow(c, uiCard, "唤起时屏幕常亮",
                "开启后，键盘处于弹出输入状态时保持屏幕常亮不自动熄灭；关闭后恢复跟随手机系统自身的暗屏与息屏策略。",
                prefs.getBoolean("keep_screen_on", true),
                () -> prefs.getBoolean("keep_screen_on", true),
                enabled -> {
                    prefs.edit().putBoolean("keep_screen_on", enabled).apply();
                    if (onKeepScreenOnChanged != null) onKeepScreenOnChanged.run();
                },
                theme, experienceRecolor, openInfo, true);

        // Group 3: Compact tools row (2 side-by-side actions)
        TextView toolsLabel = text(c, experience, "工具与维护");
        toolsLabel.setTextSize(11.5f);
        toolsLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        toolsLabel.setPadding(dp(c, 4), dp(c, 8), dp(c, 4), dp(c, 3));
        experienceRecolor.add(() -> toolsLabel.setTextColor(panelMuted(c, theme)));
        LinearLayout expTools = row(c, experience);
        button(c, expTools, "文本编辑  ›", editing);
        Button clearButton = button(c, expTools, "清除学习词库", clear);
        clearButton.setOnClickListener(v -> {
            clear.run(); clearButton.setText("✓ 词库已清除");
        });
        TextView preview = text(c, appearance, "你好     世界     空格");
        preview.setTextSize(17); preview.setSingleLine(true);
        preview.setGravity(android.view.Gravity.CENTER_VERTICAL);
        preview.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        preview.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(c, 40)));
        final Runnable[] updateSkinLabelsRef = {null};
        Runnable refresh = () -> {
            boolean dyn = isDynamicSkin(c);
            if (root[0] != null) {
                root[0].setBackgroundColor(dyn ? Color.TRANSPARENT : theme.background);
                recolor(root[0], theme);
            }
            if (nightSwitch[0] != null) nightSwitch[0].setChecked(theme.night, false);
            for (Runnable r : experienceRecolor) r.run();
            GradientDrawable bg = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{theme.glass ? KeyboardTheme.blend(theme.background, Color.WHITE, theme.night ? .06f : .28f)
                            : theme.background, theme.background});
            bg.setCornerRadius(dp(c, 10));
            bg.setStroke(dp(c, 1), KeyboardTheme.blend(theme.background, theme.accent, .35f));
            preview.setBackground(bg);
            preview.setTextColor(theme.text());
            tabStyle.run();
            if (updateSkinLabelsRef[0] != null) updateSkinLabelsRef[0].run();
            theme.save(c); apply.run();
        };
        LinearLayout presets = row(c, appearance);
        String[] names = {"深夜", "浅色", "薄荷", "海蓝"};
        int[] backgrounds = {0xFF1B1E22, 0xFFF2F5FA, 0xFF163A32, 0xFF142D49};
        int[] accents = {0xFF6BB6FF, 0xFF3263BC, 0xFF88E0B9, 0xFF75CDF4};
        // Recreate sliders after presets so values and preview always agree.
        final SeekBar[][] sliders = new SeekBar[2][3];
        final boolean[] syncing = {false};
        Runnable sync = () -> {
            syncing[0] = true;
            for (int target = 0; target < 2; target++) {
                int value = target == 0 ? theme.background : theme.accent;
                int[] rgb = {Color.red(value), Color.green(value), Color.blue(value)};
                for (int channel = 0; channel < 3; channel++) {
                    if (sliders[target][channel] != null) sliders[target][channel].setProgress(rgb[channel]);
                }
            }
            syncing[0] = false; refresh.run();
        };
        syncRef[0] = sync;
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            button(c, presets, names[i], () -> {
                theme.setNight(index == 0);
                if (index != 0) { theme.background = backgrounds[index]; theme.accent = accents[index]; }
                sync.run();
            });
        }
        LinearLayout styles = row(c, appearance);
        button(c, styles, "纯色", () -> { theme.glass = false; refresh.run(); });
        button(c, styles, "液态玻璃", () -> { theme.glass = true; refresh.run(); });
        LinearLayout advanced = column(c);
        Button advancedButton = button(c, appearance, "精细调色  ⌄", () -> {});
        appearance.addView(advanced); advanced.setVisibility(View.GONE);
        advancedButton.setOnClickListener(v -> {
            boolean visible = advanced.getVisibility() == View.VISIBLE;
            advanced.setVisibility(visible ? View.GONE : View.VISIBLE);
            advancedButton.setText(visible ? "精细调色  ⌄" : "收起调色  ⌃");
        });
        for (int target = 0; target < 2; target++) {
            text(c, advanced, target == 0 ? "键盘底色" : "强调色（首选词 / 回车）");
            for (int channel = 0; channel < 3; channel++) {
                LinearLayout line = row(c, advanced);
                text(c, line, new String[]{"红", "绿", "蓝"}[channel]);
                SeekBar slider = new SeekBar(c);
                slider.setMax(255);
                slider.setContentDescription((target == 0 ? "底色" : "强调色")
                        + new String[]{"红", "绿", "蓝"}[channel]);
                line.addView(slider, new LinearLayout.LayoutParams(0, dp(c, 48), 1));
                sliders[target][channel] = slider;
                final int t = target, ch = channel;
                slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    public void onStartTrackingTouch(SeekBar s) {}
                    public void onStopTrackingTouch(SeekBar s) {}
                    public void onProgressChanged(SeekBar s, int value, boolean user) {
                        if (syncing[0]) return;
                        int color = t == 0 ? theme.background : theme.accent;
                        int shift = (2 - ch) * 8;
                        color = (color & ~(255 << shift)) | (value << shift);
                        if (t == 0) theme.background = color; else theme.accent = color;
                        refresh.run();
                    }
                });
            }
        }
        TextView skinNote = text(c, background, "动态特效皮肤（选动态皮肤时自动隐藏本地照片）");
        skinNote.setTextSize(13);
        final Button[] skinButtons = new Button[DynamicSkinRenderer.SKIN_IDS.length];
        Runnable updateSkinLabels = () -> {
            String active = DynamicSkinRenderer.currentId(c);
            int ac = panelAccent(c, theme);
            int fg = panelText(c, theme);
            for (int i = 0; i < skinButtons.length; i++) {
                boolean on = DynamicSkinRenderer.SKIN_IDS[i].equals(active);
                skinButtons[i].setText((on ? "✓ " : "") + DynamicSkinRenderer.SKIN_LABELS[i]);
                skinButtons[i].setTextColor(on ? ac : fg);
            }
        };
        updateSkinLabelsRef[0] = updateSkinLabels;
        for (int i = 0; i < DynamicSkinRenderer.SKIN_IDS.length; i += 2) {
            LinearLayout skinRow = row(c, background);
            for (int j = 0; j < 2 && i + j < DynamicSkinRenderer.SKIN_IDS.length; j++) {
                final int idx = i + j;
                skinButtons[idx] = button(c, skinRow, DynamicSkinRenderer.SKIN_LABELS[idx], () -> {
                    DynamicSkinRenderer.saveId(c, DynamicSkinRenderer.SKIN_IDS[idx]);
                    reloadBackground.run();
                    refresh.run();
                });
            }
        }
        TextView imageNote = text(c, background, KeyboardBackground.exists(c)
                ? "本地图片 · 仅保存在本机（关闭动态皮肤后生效）" : "本地图片 · 把喜欢的风景，放进键盘");
        imageNote.setTextSize(13);
        button(c, background, "选择本地图片  ›", chooseBackground);
        TextView alphaLabel = text(c, background, "透明度 / 动效柔和度  " + KeyboardBackground.transparency(c) + "%");
        alphaLabel.setTextSize(13);
        SeekBar alpha = new SeekBar(c);
        alpha.setMax(100); alpha.setProgress(KeyboardBackground.transparency(c));
        alpha.setContentDescription("背景透明度");
        background.addView(alpha, new LinearLayout.LayoutParams(-1, dp(c, 44)));
        alpha.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) { reloadBackground.run(); }
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                alphaLabel.setText("透明度 / 动效柔和度  " + value + "%");
                if (user) prefs.edit().putInt("background_transparency", value).apply();
            }
        });
        button(c, background, "移除背景图片", () -> {
            new android.util.AtomicFile(KeyboardBackground.file(c)).delete();
            reloadBackground.run(); imageNote.setText("已恢复主题底色");
        });
        spaceSettings(body);
        View wrapped = wrap(c, "键盘设置", body, back);
        root[0] = wrapped;
        overlayHost.addView(wrapped, new android.widget.FrameLayout.LayoutParams(-1, -1));
        sync.run();
        updateSkinLabels.run();
        return overlayHost;
    }

    private interface BooleanSupplier {
        boolean get();
    }

    private interface FeatureInfoOpener {
        void open(String title, String description, boolean currentlyEnabled);
    }

    private static LinearLayout addSectionCard(Context c, LinearLayout parent, String heading,
                                               KeyboardTheme theme, java.util.List<Runnable> recolorHooks) {
        TextView lbl = text(c, parent, heading);
        lbl.setTextSize(11.5f);
        lbl.setTypeface(null, android.graphics.Typeface.BOLD);
        lbl.setPadding(dp(c, 4), dp(c, 6), dp(c, 4), dp(c, 3));

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(c, 1), 0, dp(c, 4));
        parent.addView(card, lp);

        Runnable styleCard = () -> {
            boolean dyn = isDynamicSkin(c);
            lbl.setTextColor(panelMuted(c, theme));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(dyn ? 0xB011192A : theme.surface());
            bg.setCornerRadius(dp(c, 10));
            bg.setStroke(dp(c, 1), dyn ? 0x2EFFFFFF : KeyboardTheme.blend(theme.background, theme.accent, 0.16f));
            card.setBackground(bg);
        };
        styleCard.run();
        recolorHooks.add(styleCard);
        return card;
    }

    private static AnimatedSwitchView addSwitchRow(Context c, LinearLayout card,
                                                   String title, String description,
                                                   boolean initialChecked,
                                                   BooleanSupplier stateSupplier,
                                                   AnimatedSwitchView.OnCheckedChangeListener onToggle,
                                                   KeyboardTheme theme,
                                                   java.util.List<Runnable> recolorHooks,
                                                   FeatureInfoOpener infoOpener,
                                                   boolean addTopDivider) {
        if (addTopDivider) {
            View div = new View(c);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(c, 1));
            dlp.setMargins(dp(c, 12), 0, dp(c, 12), 0);
            card.addView(div, dlp);
            recolorHooks.add(() -> div.setBackgroundColor(isDynamicSkin(c)
                    ? 0x22FFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.08f)));
            div.setBackgroundColor(isDynamicSkin(c)
                    ? 0x22FFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.08f));
        }

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 12), dp(c, 5), dp(c, 6), dp(c, 5));
        card.addView(row, new LinearLayout.LayoutParams(-1, dp(c, 42)));

        TextView titleView = new TextView(c);
        titleView.setText(title);
        titleView.setTextSize(13.5f);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setTextColor(theme.text());
        row.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView stateBadge = new TextView(c);
        stateBadge.setTextSize(11.5f);
        stateBadge.setSingleLine(true);
        stateBadge.setPadding(dp(c, 4), 0, dp(c, 6), 0);
        row.addView(stateBadge, new LinearLayout.LayoutParams(-2, -2));

        final Runnable updateStateBadge = () -> {
            boolean on = stateSupplier.get();
            stateBadge.setText(on ? "已开" : "已关");
            stateBadge.setTextColor(on ? panelAccent(c, theme) : panelMuted(c, theme));
            stateBadge.setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        };

        AnimatedSwitchView toggle = new AnimatedSwitchView(c, theme, initialChecked, checked -> {
            onToggle.onCheckedChanged(checked);
            updateStateBadge.run();
        });
        toggle.setContentDescription(title);
        row.addView(toggle, new LinearLayout.LayoutParams(dp(c, 44), dp(c, 25)));

        // Tapping the feature name also toggles the switch naturally
        titleView.setOnClickListener(v -> toggle.toggle());
        stateBadge.setOnClickListener(v -> toggle.toggle());

        // Small refined clickable "!" info button with generous touch hit-area (30x36dp)
        android.widget.FrameLayout infoHit = new android.widget.FrameLayout(c);
        infoHit.setClickable(true);
        infoHit.setContentDescription(title + "说明");
        LinearLayout.LayoutParams hitLp = new LinearLayout.LayoutParams(dp(c, 30), dp(c, 36));
        hitLp.setMargins(dp(c, 2), 0, 0, 0);
        row.addView(infoHit, hitLp);

        TextView infoIcon = new TextView(c);
        infoIcon.setText("!");
        infoIcon.setTextSize(10.5f);
        infoIcon.setTypeface(null, android.graphics.Typeface.BOLD);
        infoIcon.setGravity(android.view.Gravity.CENTER);
        android.widget.FrameLayout.LayoutParams iconLp = new android.widget.FrameLayout.LayoutParams(
                dp(c, 17), dp(c, 17), android.view.Gravity.CENTER);
        infoHit.addView(infoIcon, iconLp);

        Runnable styleInfo = () -> {
            boolean dyn = isDynamicSkin(c);
            titleView.setTextColor(panelText(c, theme));
            updateStateBadge.run();
            toggle.setTheme(theme);
            GradientDrawable badge = new GradientDrawable();
            badge.setShape(GradientDrawable.OVAL);
            badge.setColor(Color.TRANSPARENT);
            badge.setStroke(dp(c, 1), dyn ? 0x66AAB8CC : KeyboardTheme.blend(theme.surface(), theme.muted(), 0.72f));
            infoIcon.setBackground(badge);
            infoIcon.setTextColor(panelMuted(c, theme));
        };
        styleInfo.run();
        recolorHooks.add(styleInfo);

        infoHit.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            infoOpener.open(title, description, stateSupplier.get());
        });
        return toggle;
    }

    /**
     * In-panel modal card explaining a toggle feature and explicitly restating its live
     * ON/OFF status at the bottom of the popup (avoids focus-stealing IME window dialogs).
     */
    private static void showFeatureInfoOverlay(Context c, android.widget.FrameLayout host,
                                               KeyboardTheme theme, String title,
                                               String description, boolean currentlyEnabled) {
        final String tag = "feature_info_overlay";
        View existing = host.findViewWithTag(tag);
        if (existing != null) host.removeView(existing);

        android.widget.FrameLayout scrim = new android.widget.FrameLayout(c);
        scrim.setTag(tag);
        scrim.setBackgroundColor(0x99000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> host.removeView(scrim));

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 12));
        card.setClickable(true); // swallow clicks inside card
        boolean dyn = isDynamicSkin(c);
        int modalSurf = dyn ? 0xF0151E30 : theme.surface();
        int modalText = panelText(c, theme);
        int modalMuted = panelMuted(c, theme);
        int modalAccent = panelAccent(c, theme);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(modalSurf);
        cardBg.setCornerRadius(dp(c, 14));
        cardBg.setStroke(dp(c, 1), dyn ? 0x44FFFFFF : KeyboardTheme.blend(theme.background, theme.accent, 0.32f));
        card.setBackground(cardBg);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView titleView = new TextView(c);
        titleView.setText(title);
        titleView.setTextSize(15f);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        titleView.setTextColor(modalText);
        header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView closeX = new TextView(c);
        closeX.setText("×");
        closeX.setTextSize(18f);
        closeX.setTextColor(modalMuted);
        closeX.setPadding(dp(c, 8), 0, dp(c, 2), 0);
        closeX.setOnClickListener(v -> host.removeView(scrim));
        header.addView(closeX, new LinearLayout.LayoutParams(-2, -2));

        TextView descView = new TextView(c);
        descView.setText(description);
        descView.setTextSize(13f);
        descView.setLineSpacing(0f, 1.32f);
        descView.setTextColor(dyn ? 0xFFD6E0F0 : KeyboardTheme.blend(theme.text(), theme.muted(), 0.25f));
        descView.setPadding(0, dp(c, 8), 0, dp(c, 10));
        card.addView(descView, new LinearLayout.LayoutParams(-1, -2));

        // Bottom live-status pill + dismiss button
        LinearLayout footer = new LinearLayout(c);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(android.view.Gravity.CENTER_VERTICAL);
        GradientDrawable statusBg = new GradientDrawable();
        statusBg.setColor(currentlyEnabled
                ? (dyn ? ((0x2E << 24) | (modalAccent & 0x00FFFFFF)) : KeyboardTheme.blend(theme.surface(), theme.accent, 0.16f))
                : (dyn ? 0x1AFFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.06f)));
        statusBg.setCornerRadius(dp(c, 9));
        footer.setBackground(statusBg);
        footer.setPadding(dp(c, 10), dp(c, 7), dp(c, 10), dp(c, 7));
        card.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        TextView statusText = new TextView(c);
        statusText.setText(currentlyEnabled ? "● 当前状态：已开启" : "○ 当前状态：已关闭");
        statusText.setTextSize(12.5f);
        statusText.setTypeface(null, android.graphics.Typeface.BOLD);
        statusText.setTextColor(currentlyEnabled ? modalAccent : modalMuted);
        footer.addView(statusText, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView okBtn = new TextView(c);
        okBtn.setText("知道了");
        okBtn.setTextSize(12.5f);
        okBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        okBtn.setTextColor(theme.accent);
        okBtn.setPadding(dp(c, 10), dp(c, 3), dp(c, 4), dp(c, 3));
        okBtn.setOnClickListener(v -> host.removeView(scrim));
        footer.addView(okBtn, new LinearLayout.LayoutParams(-2, -2));

        android.widget.FrameLayout.LayoutParams cardLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER);
        cardLp.setMargins(dp(c, 22), dp(c, 12), dp(c, 22), dp(c, 12));
        scrim.addView(card, cardLp);
        host.addView(scrim, new android.widget.FrameLayout.LayoutParams(-1, -1));
    }

    private static void spaceSettings(View view) {
        if (view instanceof Button) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams)view.getLayoutParams();
            lp.height = dp(view.getContext(), 44);
            lp.topMargin = lp.bottomMargin = dp(view.getContext(), 2);
            view.setLayoutParams(lp);
        } else if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) spaceSettings(group.getChildAt(i));
        }
    }
}
