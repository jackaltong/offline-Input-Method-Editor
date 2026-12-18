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
        else if (root instanceof OneHandedStageView) ((OneHandedStageView)root).setTheme(t);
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
                         Runnable onSelectOnMoveChanged, Runnable onAutoCapChanged,
                         Runnable onSeniorUpper26Changed) {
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
        addSwitchRow(c, uiCard, "26 键拼音大写（老年模式）",
                "开启后，26 键中文拼音键盘上的所有字母以更醒目的视觉大写展示，方便长辈和视力偏弱用户辨认；仅改变键盘显示样式，不影响正常拼音输入。",
                prefs.getBoolean("senior_upper_26", false),
                () -> prefs.getBoolean("senior_upper_26", false),
                enabled -> {
                    prefs.edit().putBoolean("senior_upper_26", enabled).apply();
                    if (onSeniorUpper26Changed != null) onSeniorUpper26Changed.run();
                },
                theme, experienceRecolor, openInfo, true);

        // Group 3: Compact tools row (2 side-by-side actions)
        TextView toolsLabel = text(c, experience, "工具与维护");
        toolsLabel.setTextSize(11.5f);
        toolsLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        toolsLabel.setPadding(dp(c, 4), dp(c, 8), dp(c, 4), dp(c, 3));
        experienceRecolor.add(() -> toolsLabel.setTextColor(panelMuted(c, theme)));
        LinearLayout expTools = row(c, experience);
        button(c, expTools, "词库管理  ›", editing);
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
        LinearLayout skinGridContainer = column(c);
        background.addView(skinGridContainer);
        final java.util.List<Button> skinButtons = new java.util.ArrayList<>();
        final java.util.List<String> skinButtonIds = new java.util.ArrayList<>();
        final java.util.List<String> skinButtonLabels = new java.util.ArrayList<>();
        Runnable updateSkinLabels = () -> {
            String active = DynamicSkinRenderer.currentId(c);
            int ac = panelAccent(c, theme);
            int fg = panelText(c, theme);
            for (int i = 0; i < skinButtons.size(); i++) {
                boolean on = skinButtonIds.get(i).equals(active);
                skinButtons.get(i).setText((on ? "✓ " : "") + skinButtonLabels.get(i));
                skinButtons.get(i).setTextColor(on ? ac : fg);
            }
        };
        updateSkinLabelsRef[0] = updateSkinLabels;
        Runnable rebuildSkinGrid = () -> {
            skinGridContainer.removeAllViews();
            skinButtons.clear();
            skinButtonIds.clear();
            skinButtonLabels.clear();
            String[] availIds = DynamicSkinRenderer.availableSkinIds(c);
            String[] availLabels = DynamicSkinRenderer.availableSkinLabels(c);
            for (int i = 0; i < availIds.length; i += 2) {
                LinearLayout skinRow = row(c, skinGridContainer);
                for (int j = 0; j < 2 && i + j < availIds.length; j++) {
                    final String sId = availIds[i + j];
                    final String sLabel = availLabels[i + j];
                    Button sb = button(c, skinRow, sLabel, () -> {
                        DynamicSkinRenderer.saveId(c, sId);
                        reloadBackground.run();
                        refresh.run();
                    });
                    skinButtons.add(sb);
                    skinButtonIds.add(sId);
                    skinButtonLabels.add(sLabel);
                }
            }
            spaceSettings(skinGridContainer);
            recolor(skinGridContainer, theme);
            updateSkinLabels.run();
        };
        rebuildSkinGrid.run();

        // Easter egg & future paid-skin entry: long-press the "背景" tab in Settings
        tabButtons[1].setOnLongClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            selectedTab[0] = 1;
            for (int j = 0; j < 3; j++) pages[j].setVisibility(j == 1 ? View.VISIBLE : View.GONE);
            tabStyle.run();
            showRedeemCodeOverlay(c, overlayHost, theme, unlockedSkinId -> {
                DynamicSkinRenderer.saveId(c, unlockedSkinId);
                rebuildSkinGrid.run();
                reloadBackground.run();
                refresh.run();
            });
            return true;
        });

        // Easter egg & keystroke sound-pack entry: long-press the "体验" tab in Settings
        tabButtons[2].setOnLongClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            selectedTab[0] = 2;
            for (int j = 0; j < 3; j++) pages[j].setVisibility(j == 2 ? View.VISIBLE : View.GONE);
            tabStyle.run();
            if (KeySoundEngine.isUnlocked(c)) {
                showSoundPickerOverlay(c, overlayHost, theme);
            } else {
                showSoundRedeemOverlay(c, overlayHost, theme);
            }
            return true;
        });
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

    private interface RedeemUnlockCallback {
        void onUnlocked(String skinId);
    }

    /**
     * In-panel hidden/premium skin redeem code overlay (triggered by long-pressing "背景" in Settings).
     * Includes a compact built-in QWERTY/123 mini-keypad + 1-tap clipboard paste so users can enter
     * redeem codes seamlessly inside the IME window without focus-stealing or leaving the current app.
     */
    private static void showRedeemCodeOverlay(Context c, android.widget.FrameLayout host,
                                              KeyboardTheme theme,
                                              RedeemUnlockCallback onUnlocked) {
        final String tag = "redeem_code_overlay";
        View existing = host.findViewWithTag(tag);
        if (existing != null) host.removeView(existing);

        android.widget.FrameLayout scrim = new android.widget.FrameLayout(c);
        scrim.setTag(tag);
        scrim.setBackgroundColor(0xB8000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> host.removeView(scrim));

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(c, 10), dp(c, 9), dp(c, 10), dp(c, 8));
        card.setClickable(true);

        boolean dyn = isDynamicSkin(c);
        int modalSurf = dyn ? 0xF5141C2D : theme.surface();
        int modalText = panelText(c, theme);
        int modalMuted = panelMuted(c, theme);
        int modalAccent = panelAccent(c, theme);
        int keyFill = dyn ? 0x2BFFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.08f);
        int keyStroke = dyn ? 0x33FFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.14f);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(modalSurf);
        cardBg.setCornerRadius(dp(c, 13));
        cardBg.setStroke(dp(c, 1), dyn ? 0x44FFFFFF : KeyboardTheme.blend(theme.background, theme.accent, 0.35f));
        card.setBackground(cardBg);

        // Header: title + Paste pill + Close button
        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView titleView = new TextView(c);
        titleView.setText("🎁 皮肤兑换码");
        titleView.setTextSize(14f);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        titleView.setTextColor(modalText);
        header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        final StringBuilder codeBuf = new StringBuilder();
        final TextView codeBox = new TextView(c);
        final TextView feedback = new TextView(c);

        Runnable syncCodeDisplay = () -> {
            if (codeBuf.length() == 0) {
                codeBox.setText("请输入兑换码（支持粘贴）");
                codeBox.setTextColor(modalMuted);
            } else {
                codeBox.setText(codeBuf.toString() + "▏");
                codeBox.setTextColor(modalText);
            }
        };

        TextView pasteBtn = new TextView(c);
        pasteBtn.setText("粘贴");
        pasteBtn.setTextSize(11.5f);
        pasteBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        pasteBtn.setTextColor(modalAccent);
        pasteBtn.setPadding(dp(c, 9), dp(c, 3), dp(c, 9), dp(c, 3));
        GradientDrawable pasteBg = new GradientDrawable();
        pasteBg.setColor(dyn ? 0x22FFFFFF : KeyboardTheme.blend(theme.surface(), theme.accent, 0.14f));
        pasteBg.setCornerRadius(dp(c, 7));
        pasteBtn.setBackground(pasteBg);
        pasteBtn.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                        && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(c);
                    if (clip != null) {
                        String cleaned = clip.toString().trim();
                        if (cleaned.length() > 32) cleaned = cleaned.substring(0, 32);
                        codeBuf.setLength(0);
                        codeBuf.append(cleaned);
                        syncCodeDisplay.run();
                        feedback.setText("已从剪贴板粘贴");
                        feedback.setTextColor(modalMuted);
                        return;
                    }
                }
            } catch (Exception ignored) {}
            feedback.setText("剪贴板暂无可用文本");
            feedback.setTextColor(modalMuted);
        });
        LinearLayout.LayoutParams pasteLp = new LinearLayout.LayoutParams(-2, -2);
        pasteLp.rightMargin = dp(c, 8);
        header.addView(pasteBtn, pasteLp);

        TextView closeX = new TextView(c);
        closeX.setText("×");
        closeX.setTextSize(18f);
        closeX.setTextColor(modalMuted);
        closeX.setPadding(dp(c, 6), 0, dp(c, 2), 0);
        closeX.setOnClickListener(v -> host.removeView(scrim));
        header.addView(closeX, new LinearLayout.LayoutParams(-2, -2));

        // Code display box
        codeBox.setTextSize(14f);
        codeBox.setTypeface(android.graphics.Typeface.MONOSPACE);
        codeBox.setSingleLine(true);
        codeBox.setEllipsize(android.text.TextUtils.TruncateAt.START);
        codeBox.setGravity(android.view.Gravity.CENTER_VERTICAL);
        codeBox.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(dyn ? 0x33000000 : KeyboardTheme.blend(theme.background, theme.text(), 0.04f));
        boxBg.setCornerRadius(dp(c, 8));
        boxBg.setStroke(dp(c, 1), dyn ? 0x44FFFFFF : KeyboardTheme.blend(theme.background, theme.accent, 0.35f));
        codeBox.setBackground(boxBg);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(-1, dp(c, 34));
        boxLp.topMargin = dp(c, 6);
        card.addView(codeBox, boxLp);
        syncCodeDisplay.run();

        feedback.setText("输入专属兑换码即可解锁限定动态皮肤");
        feedback.setTextSize(11f);
        feedback.setSingleLine(true);
        feedback.setTextColor(modalMuted);
        feedback.setPadding(dp(c, 2), dp(c, 4), dp(c, 2), dp(c, 4));
        card.addView(feedback, new LinearLayout.LayoutParams(-1, -2));

        // Compact built-in QWERTY / 123 mini-keypad
        LinearLayout keypadHolder = new LinearLayout(c);
        keypadHolder.setOrientation(LinearLayout.VERTICAL);
        card.addView(keypadHolder, new LinearLayout.LayoutParams(-1, -2));

        final boolean[] numMode = {false};
        final Runnable[] renderKeysRef = {null};
        final Runnable doRedeem = () -> {
            String raw = codeBuf.toString();
            String resolved = SkinRedeemStore.resolveSkinId(raw);
            if (resolved == null) {
                feedback.setText("兑换码无效，请核对后重试");
                feedback.setTextColor(0xFFFF6B7A);
                return;
            }
            boolean already = DynamicSkinRenderer.isHiddenUnlocked(c, resolved);
            DynamicSkinRenderer.redeemSkinCode(c, raw);
            String label = SkinRedeemStore.labelFor(resolved);
            if (onUnlocked != null) onUnlocked.onUnlocked(resolved);
            feedback.setText(already
                    ? ("✓ 已拥有「" + label + "」，已为你切换启用")
                    : ("🎉 解锁成功！已启用隐藏皮肤「" + label + "」"));
            feedback.setTextColor(0xFF4CD98B);
            scrim.postDelayed(() -> {
                if (scrim.getParent() == host) host.removeView(scrim);
            }, 950L);
        };

        Runnable renderKeys = () -> {
            keypadHolder.removeAllViews();
            String[] rows = numMode[0]
                    ? new String[]{"1234567890", "-_@#/.!?", ""}
                    : new String[]{"qwertyuiop", "asdfghjkl", "zxcvbnm"};
            int keyH = dp(c, 32);
            int keyMargin = dp(c, 2);

            for (int r = 0; r < 3; r++) {
                LinearLayout rowView = new LinearLayout(c);
                rowView.setOrientation(LinearLayout.HORIZONTAL);
                rowView.setGravity(android.view.Gravity.CENTER);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, keyH);
                rlp.topMargin = dp(c, 3);
                keypadHolder.addView(rowView, rlp);

                if (r == 2) {
                    // Mode switch button (123 / abc)
                    TextView modeKey = makeMiniKey(c, numMode[0] ? "abc" : "123", 11.5f,
                            modalAccent, keyFill, keyStroke);
                    modeKey.setOnClickListener(v -> {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                        numMode[0] = !numMode[0];
                        if (renderKeysRef[0] != null) renderKeysRef[0].run();
                    });
                    LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, -1, 1.45f);
                    mlp.setMargins(keyMargin, 0, keyMargin, 0);
                    rowView.addView(modeKey, mlp);
                }

                String chars = rows[r];
                for (int i = 0; i < chars.length(); i++) {
                    final char ch = chars.charAt(i);
                    TextView k = makeMiniKey(c, String.valueOf(ch), 13.5f, modalText, keyFill, keyStroke);
                    k.setOnClickListener(v -> {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                        if (codeBuf.length() < 32) {
                            codeBuf.append(ch);
                            syncCodeDisplay.run();
                            feedback.setText("");
                        }
                    });
                    LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, -1, 1f);
                    klp.setMargins(keyMargin, 0, keyMargin, 0);
                    rowView.addView(k, klp);
                }

                if (r == 2) {
                    // Backspace button (tap deletes 1 char, long-press clears all)
                    TextView delKey = makeMiniKey(c, "⌫", 14f, modalText, keyFill, keyStroke);
                    delKey.setOnClickListener(v -> {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                        if (codeBuf.length() > 0) {
                            codeBuf.deleteCharAt(codeBuf.length() - 1);
                            syncCodeDisplay.run();
                        }
                    });
                    delKey.setOnLongClickListener(v -> {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                        codeBuf.setLength(0);
                        syncCodeDisplay.run();
                        return true;
                    });
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, -1, 1.45f);
                    dlp.setMargins(keyMargin, 0, keyMargin, 0);
                    rowView.addView(delKey, dlp);
                }
            }
        };
        renderKeysRef[0] = renderKeys;
        renderKeys.run();

        // Footer actions: Clear | Cancel | Confirm Redeem
        LinearLayout actions = new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, dp(c, 34));
        alp.topMargin = dp(c, 6);
        card.addView(actions, alp);

        TextView clearBtn = makeMiniKey(c, "清空", 12.5f, modalMuted, keyFill, keyStroke);
        clearBtn.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            codeBuf.setLength(0);
            syncCodeDisplay.run();
            feedback.setText("已清空");
            feedback.setTextColor(modalMuted);
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -1, 1f);
        clp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
        actions.addView(clearBtn, clp);

        TextView cancelBtn = makeMiniKey(c, "取消", 12.5f, modalMuted, keyFill, keyStroke);
        cancelBtn.setOnClickListener(v -> host.removeView(scrim));
        LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(0, -1, 1f);
        xlp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
        actions.addView(cancelBtn, xlp);

        TextView confirmBtn = makeMiniKey(c, "确认兑换", 13f, Color.WHITE, theme.accent, theme.accent);
        confirmBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        confirmBtn.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            doRedeem.run();
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, -1, 1.8f);
        olp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
        actions.addView(confirmBtn, olp);

        ScrollView cardScroll = new ScrollView(c);
        cardScroll.setFillViewport(false);
        cardScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        cardScroll.addView(card, new ScrollView.LayoutParams(-1, -2));

        android.widget.FrameLayout.LayoutParams cardLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER);
        cardLp.setMargins(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        scrim.addView(cardScroll, cardLp);
        host.addView(scrim, new android.widget.FrameLayout.LayoutParams(-1, -1));
    }

    /**
     * In-panel keystroke sound-pack redeem overlay (triggered by long-pressing "体验" in Settings
     * before sound packs are unlocked). Reuses the compact built-in QWERTY/123 + Paste keypad.
     */
    private static void showSoundRedeemOverlay(Context c, android.widget.FrameLayout host,
                                               KeyboardTheme theme) {
        final String tag = "sound_redeem_overlay";
        View existing = host.findViewWithTag(tag);
        if (existing != null) host.removeView(existing);

        android.widget.FrameLayout scrim = new android.widget.FrameLayout(c);
        scrim.setTag(tag);
        scrim.setBackgroundColor(0xB8000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> host.removeView(scrim));

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(c, 10), dp(c, 9), dp(c, 10), dp(c, 8));
        card.setClickable(true);

        boolean dyn = isDynamicSkin(c);
        int modalSurf = dyn ? 0xF5141C2D : theme.surface();
        int modalText = panelText(c, theme);
        int modalMuted = panelMuted(c, theme);
        int modalAccent = panelAccent(c, theme);
        int keyFill = dyn ? 0x2BFFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.08f);
        int keyStroke = dyn ? 0x33FFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.14f);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(modalSurf);
        cardBg.setCornerRadius(dp(c, 13));
        cardBg.setStroke(dp(c, 1), dyn ? 0x44FFFFFF : KeyboardTheme.blend(theme.background, theme.accent, 0.35f));
        card.setBackground(cardBg);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView titleView = new TextView(c);
        titleView.setText("🔊 键盘敲击音兑换");
        titleView.setTextSize(14f);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        titleView.setTextColor(modalText);
        header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

        final StringBuilder codeBuf = new StringBuilder();
        final TextView codeBox = new TextView(c);
        final TextView feedback = new TextView(c);

        Runnable syncCodeDisplay = () -> {
            if (codeBuf.length() == 0) {
                codeBox.setText("请输入音效兑换码（支持粘贴）");
                codeBox.setTextColor(modalMuted);
            } else {
                codeBox.setText(codeBuf.toString() + "▏");
                codeBox.setTextColor(modalText);
            }
        };

        TextView pasteBtn = new TextView(c);
        pasteBtn.setText("粘贴");
        pasteBtn.setTextSize(11.5f);
        pasteBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        pasteBtn.setTextColor(modalAccent);
        pasteBtn.setPadding(dp(c, 9), dp(c, 3), dp(c, 9), dp(c, 3));
        GradientDrawable pasteBg = new GradientDrawable();
        pasteBg.setColor(dyn ? 0x22FFFFFF : KeyboardTheme.blend(theme.surface(), theme.accent, 0.14f));
        pasteBg.setCornerRadius(dp(c, 7));
        pasteBtn.setBackground(pasteBg);
        pasteBtn.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                        && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(c);
                    if (clip != null) {
                        String cleaned = clip.toString().trim();
                        if (cleaned.length() > 32) cleaned = cleaned.substring(0, 32);
                        codeBuf.setLength(0);
                        codeBuf.append(cleaned);
                        syncCodeDisplay.run();
                        feedback.setText("已从剪贴板粘贴");
                        feedback.setTextColor(modalMuted);
                        return;
                    }
                }
            } catch (Exception ignored) {}
            feedback.setText("剪贴板暂无可用文本");
            feedback.setTextColor(modalMuted);
        });
        LinearLayout.LayoutParams pasteLp = new LinearLayout.LayoutParams(-2, -2);
        pasteLp.rightMargin = dp(c, 8);
        header.addView(pasteBtn, pasteLp);

        TextView closeX = new TextView(c);
        closeX.setText("×");
        closeX.setTextSize(18f);
        closeX.setTextColor(modalMuted);
        closeX.setPadding(dp(c, 6), 0, dp(c, 2), 0);
        closeX.setOnClickListener(v -> host.removeView(scrim));
        header.addView(closeX, new LinearLayout.LayoutParams(-2, -2));

        codeBox.setTextSize(14f);
        codeBox.setTypeface(android.graphics.Typeface.MONOSPACE);
        codeBox.setSingleLine(true);
        codeBox.setEllipsize(android.text.TextUtils.TruncateAt.START);
        codeBox.setGravity(android.view.Gravity.CENTER_VERTICAL);
        codeBox.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(dyn ? 0x33000000 : KeyboardTheme.blend(theme.background, theme.text(), 0.04f));
        boxBg.setCornerRadius(dp(c, 8));
        boxBg.setStroke(dp(c, 1), dyn ? 0x44FFFFFF : KeyboardTheme.blend(theme.background, theme.accent, 0.35f));
        codeBox.setBackground(boxBg);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(-1, dp(c, 34));
        boxLp.topMargin = dp(c, 6);
        card.addView(codeBox, boxLp);
        syncCodeDisplay.run();

        feedback.setText("解锁气泡音与清脆音");
        feedback.setTextSize(11f);
        feedback.setSingleLine(true);
        feedback.setTextColor(modalMuted);
        feedback.setPadding(dp(c, 2), dp(c, 4), dp(c, 2), dp(c, 4));
        card.addView(feedback, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout keypadHolder = new LinearLayout(c);
        keypadHolder.setOrientation(LinearLayout.VERTICAL);
        card.addView(keypadHolder, new LinearLayout.LayoutParams(-1, -2));

        final boolean[] numMode = {false};
        final Runnable[] renderKeysRef = {null};
        final Runnable doRedeem = () -> {
            if (!KeySoundEngine.redeemCode(c, codeBuf.toString())) {
                feedback.setText("兑换码无效，请核对后重试");
                feedback.setTextColor(0xFFFF6B7A);
                return;
            }
            host.removeView(scrim);
            showSoundPickerOverlay(c, host, theme);
        };

        Runnable renderKeys = () -> {
            keypadHolder.removeAllViews();
            String[] rows = numMode[0]
                    ? new String[]{"1234567890", "-_@#/.!?", ""}
                    : new String[]{"qwertyuiop", "asdfghjkl", "zxcvbnm"};
            int keyH = dp(c, 32);
            int keyMargin = dp(c, 2);
            for (int r = 0; r < 3; r++) {
                LinearLayout rowView = new LinearLayout(c);
                rowView.setOrientation(LinearLayout.HORIZONTAL);
                rowView.setGravity(android.view.Gravity.CENTER);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, keyH);
                rlp.topMargin = dp(c, 3);
                keypadHolder.addView(rowView, rlp);

                if (r == 2) {
                    TextView modeKey = makeMiniKey(c, numMode[0] ? "abc" : "123", 11.5f,
                            modalAccent, keyFill, keyStroke);
                    modeKey.setOnClickListener(v -> {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                        numMode[0] = !numMode[0];
                        if (renderKeysRef[0] != null) renderKeysRef[0].run();
                    });
                    LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, -1, 1.45f);
                    mlp.setMargins(keyMargin, 0, keyMargin, 0);
                    rowView.addView(modeKey, mlp);
                }
                String chars = rows[r];
                for (int i = 0; i < chars.length(); i++) {
                    final char ch = chars.charAt(i);
                    TextView k = makeMiniKey(c, String.valueOf(ch), 13.5f, modalText, keyFill, keyStroke);
                    k.setOnClickListener(v -> {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                        if (codeBuf.length() < 32) {
                            codeBuf.append(ch);
                            syncCodeDisplay.run();
                            feedback.setText("");
                        }
                    });
                    LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, -1, 1f);
                    klp.setMargins(keyMargin, 0, keyMargin, 0);
                    rowView.addView(k, klp);
                }
                if (r == 2) {
                    TextView delKey = makeMiniKey(c, "⌫", 14f, modalText, keyFill, keyStroke);
                    delKey.setOnClickListener(v -> {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                        if (codeBuf.length() > 0) {
                            codeBuf.deleteCharAt(codeBuf.length() - 1);
                            syncCodeDisplay.run();
                        }
                    });
                    delKey.setOnLongClickListener(v -> {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                        codeBuf.setLength(0);
                        syncCodeDisplay.run();
                        return true;
                    });
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, -1, 1.45f);
                    dlp.setMargins(keyMargin, 0, keyMargin, 0);
                    rowView.addView(delKey, dlp);
                }
            }
        };
        renderKeysRef[0] = renderKeys;
        renderKeys.run();

        LinearLayout actions = new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, dp(c, 34));
        alp.topMargin = dp(c, 6);
        card.addView(actions, alp);

        TextView clearBtn = makeMiniKey(c, "清空", 12.5f, modalMuted, keyFill, keyStroke);
        clearBtn.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            codeBuf.setLength(0);
            syncCodeDisplay.run();
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -1, 1f);
        clp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
        actions.addView(clearBtn, clp);

        TextView cancelBtn = makeMiniKey(c, "取消", 12.5f, modalMuted, keyFill, keyStroke);
        cancelBtn.setOnClickListener(v -> host.removeView(scrim));
        LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(0, -1, 1f);
        xlp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
        actions.addView(cancelBtn, xlp);

        TextView confirmBtn = makeMiniKey(c, "确认兑换", 13f, Color.WHITE, theme.accent, theme.accent);
        confirmBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        confirmBtn.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            doRedeem.run();
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, -1, 1.8f);
        olp.setMargins(dp(c, 2), 0, dp(c, 2), 0);
        actions.addView(confirmBtn, olp);

        ScrollView cardScroll = new ScrollView(c);
        cardScroll.setFillViewport(false);
        cardScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        cardScroll.addView(card, new ScrollView.LayoutParams(-1, -2));

        android.widget.FrameLayout.LayoutParams cardLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER);
        cardLp.setMargins(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        scrim.addView(cardScroll, cardLp);
        host.addView(scrim, new android.widget.FrameLayout.LayoutParams(-1, -1));
    }

    /**
     * In-panel keystroke sound-pack picker overlay (opened directly after redeeming "music",
     * or anytime the user long-presses "体验" in Settings). Supports selecting any unlocked
     * sound pack with instant live audition as well as turning keystroke sounds OFF.
     */
    private static void showSoundPickerOverlay(Context c, android.widget.FrameLayout host,
                                               KeyboardTheme theme) {
        final String tag = "sound_picker_overlay";
        View existing = host.findViewWithTag(tag);
        if (existing != null) host.removeView(existing);

        android.widget.FrameLayout scrim = new android.widget.FrameLayout(c);
        scrim.setTag(tag);
        scrim.setBackgroundColor(0xB0000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> host.removeView(scrim));

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        card.setClickable(true);

        boolean dyn = isDynamicSkin(c);
        int modalSurf = dyn ? 0xF5141C2D : theme.surface();
        int modalText = panelText(c, theme);
        int modalMuted = panelMuted(c, theme);
        int modalAccent = panelAccent(c, theme);
        int btnFill = dyn ? 0x24FFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.06f);
        int btnStroke = dyn ? 0x33FFFFFF : KeyboardTheme.blend(theme.surface(), theme.text(), 0.14f);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(modalSurf);
        cardBg.setCornerRadius(dp(c, 14));
        cardBg.setStroke(dp(c, 1), dyn ? 0x44FFFFFF : KeyboardTheme.blend(theme.background, theme.accent, 0.35f));
        card.setBackground(cardBg);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView titleView = new TextView(c);
        titleView.setText("🔊 键盘敲击音");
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

        TextView sub = new TextView(c);
        sub.setText("点选即时试听并生效；长按「体验」可随时切换或关闭");
        sub.setTextSize(11.5f);
        sub.setTextColor(modalMuted);
        sub.setPadding(0, dp(c, 4), 0, dp(c, 8));
        card.addView(sub, new LinearLayout.LayoutParams(-1, -2));

        final TextView[] optionViews = new TextView[KeySoundStore.SOUND_IDS.length];
        final Runnable refreshOptions = () -> {
            String cur = KeySoundEngine.currentPack(c);
            for (int i = 0; i < KeySoundStore.SOUND_IDS.length; i++) {
                boolean on = KeySoundStore.SOUND_IDS[i].equals(cur);
                optionViews[i].setText((on ? "✓  " : "") + KeySoundStore.SOUND_LABELS[i]);
                optionViews[i].setTextColor(on ? modalAccent : modalText);
                optionViews[i].setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(on
                        ? (dyn ? ((0x2E << 24) | (modalAccent & 0x00FFFFFF)) : KeyboardTheme.blend(theme.surface(), theme.accent, 0.16f))
                        : btnFill);
                bg.setCornerRadius(dp(c, 9));
                bg.setStroke(dp(c, 1), on ? modalAccent : btnStroke);
                optionViews[i].setBackground(bg);
            }
        };

        int cols = KeySoundStore.SOUND_IDS.length == 3 ? 3 : 2;
        for (int i = 0; i < KeySoundStore.SOUND_IDS.length; i += cols) {
            LinearLayout gridRow = new LinearLayout(c);
            gridRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, dp(c, 44));
            rlp.topMargin = dp(c, 4);
            card.addView(gridRow, rlp);
            for (int j = 0; j < cols && i + j < KeySoundStore.SOUND_IDS.length; j++) {
                final int idx = i + j;
                final String packId = KeySoundStore.SOUND_IDS[idx];
                TextView opt = makeMiniKey(c, KeySoundStore.SOUND_LABELS[idx], 12.5f, modalText, btnFill, btnStroke);
                opt.setOnClickListener(v -> {
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                    KeySoundEngine.savePack(c, packId);
                    KeySoundEngine.previewPack(c, packId);
                    refreshOptions.run();
                });
                optionViews[idx] = opt;
                LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, -1, 1f);
                olp.setMargins(dp(c, 3), 0, dp(c, 3), 0);
                gridRow.addView(opt, olp);
            }
        }
        refreshOptions.run();

        TextView doneBtn = makeMiniKey(c, "完成", 13f, Color.WHITE, theme.accent, theme.accent);
        doneBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        doneBtn.setOnClickListener(v -> host.removeView(scrim));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, dp(c, 38));
        dlp.topMargin = dp(c, 10);
        card.addView(doneBtn, dlp);

        ScrollView cardScroll = new ScrollView(c);
        cardScroll.setFillViewport(false);
        cardScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        cardScroll.addView(card, new ScrollView.LayoutParams(-1, -2));

        android.widget.FrameLayout.LayoutParams cardLp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER);
        cardLp.setMargins(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 8));
        scrim.addView(cardScroll, cardLp);
        host.addView(scrim, new android.widget.FrameLayout.LayoutParams(-1, -1));
    }

    /**
     * Redesigned "键盘" tab panel:
     *  1. Horizontal 3-card layout selector (left -> right: 26键拼音 | 九键拼音 | 英文)
     *     using equal weight=1 columns so it adapts cleanly across all screen widths.
     *  2. Interactive One-Handed Mode card below: default OFF, bouncy toggle switch
     *     (preferring Right-Hand mode when turned on), animated mini-phone preview
     *     (tap to flip hands), and tactile Left/Right hand selector pills.
     */
    static View keyboardPicker(Context c, KeyboardTheme theme,
                               boolean chinese, boolean nineKey, int initialOneHandedMode,
                               Runnable pickQwertyZh, Runnable pickNineZh, Runnable pickEnglish,
                               java.util.function.IntConsumer onOneHandedChanged,
                               Runnable back) {
        LinearLayout body = column(c);
        body.setPadding(dp(c, 2), dp(c, 4), dp(c, 2), dp(c, 6));

        boolean dark = theme.night || isDynamicSkin(c);
        int fg = panelText(c, theme);
        int muted = panelMuted(c, theme);
        int accent = panelAccent(c, theme);
        int surface = panelSurface(c, theme);
        int border = panelBorder(c, theme);

        // 1. Horizontal 3-card keyboard layout row: 26键拼音 | 九键拼音 | 英文
        LinearLayout layoutRow = row(c, body);
        layoutRow.setPadding(0, dp(c, 2), 0, dp(c, 4));
        String[] titles = {"26键拼音", "九键拼音", "英文"};
        String[] subs = {"全拼 · 简拼", "单指高效", "自动大写"};
        boolean[] selected = {chinese && !nineKey, chinese && nineKey, !chinese};
        Runnable[] actions = {pickQwertyZh, pickNineZh, pickEnglish};
        for (int i = 0; i < 3; i++) {
            final int kind = i;
            final boolean isSel = selected[i];
            LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(android.view.Gravity.CENTER);
            card.setPadding(dp(c, 6), dp(c, 10), dp(c, 6), dp(c, 10));
            GradientDrawable cbg = new GradientDrawable();
            cbg.setCornerRadius(dp(c, 12));
            cbg.setColor(isSel ? ((0x24 << 24) | (accent & 0x00FFFFFF)) : surface);
            cbg.setStroke(dp(c, isSel ? 2 : 1), isSel ? accent : border);
            card.setBackground(cbg);
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> actions[kind].run());

            View glyph = new LayoutGlyphView(c, kind, isSel ? accent : fg, isSel ? accent : muted);
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 24));
            glp.bottomMargin = dp(c, 6);
            card.addView(glyph, glp);

            TextView titleTv = new TextView(c);
            titleTv.setText(titles[i]);
            titleTv.setTextSize(13.5f);
            titleTv.setSingleLine(true);
            titleTv.setTypeface(null, android.graphics.Typeface.BOLD);
            titleTv.setTextColor(isSel ? accent : fg);
            titleTv.setGravity(android.view.Gravity.CENTER);
            card.addView(titleTv);

            TextView subTv = new TextView(c);
            subTv.setText(subs[i]);
            subTv.setTextSize(10.5f);
            subTv.setSingleLine(true);
            subTv.setTextColor(isSel ? ((0xCC << 24) | (accent & 0x00FFFFFF)) : muted);
            subTv.setGravity(android.view.Gravity.CENTER);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
            slp.topMargin = dp(c, 2);
            card.addView(subTv, slp);

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
            clp.setMargins(dp(c, 4), dp(c, 2), dp(c, 4), dp(c, 2));
            layoutRow.addView(card, clp);
        }

        // 2. Interactive One-Handed Mode card below
        LinearLayout ohCard = new LinearLayout(c);
        ohCard.setOrientation(LinearLayout.VERTICAL);
        ohCard.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        GradientDrawable ohBg = new GradientDrawable();
        ohBg.setCornerRadius(dp(c, 12));
        ohBg.setColor(surface);
        ohBg.setStroke(dp(c, 1), border);
        ohCard.setBackground(ohBg);
        LinearLayout.LayoutParams ohLp = new LinearLayout.LayoutParams(-1, -2);
        ohLp.setMargins(dp(c, 4), dp(c, 6), dp(c, 4), dp(c, 2));
        body.addView(ohCard, ohLp);

        final int[] curMode = {OneHandedLayout.sanitizeMode(initialOneHandedMode)};
        final AnimatedSwitchView[] switchRef = {null};
        final OneHandedStageView[] stageRef = {null};
        final TextView[] statusRef = {null};
        final TextView[] leftBtnRef = {null};
        final TextView[] rightBtnRef = {null};

        Runnable syncUi = () -> {
            int m = curMode[0];
            boolean on = m != OneHandedLayout.MODE_OFF;
            if (switchRef[0] != null) switchRef[0].setChecked(on, true);
            if (stageRef[0] != null) stageRef[0].setMode(m, true);
            if (statusRef[0] != null) {
                statusRef[0].setText(m == OneHandedLayout.MODE_RIGHT ? "右手单手 · 点击下方或侧栏换手"
                        : m == OneHandedLayout.MODE_LEFT ? "左手单手 · 点击下方或侧栏换手"
                        : "关闭 · 开启后默认右手单手");
                statusRef[0].setTextColor(on ? accent : muted);
            }
            for (int h = 0; h < 2; h++) {
                TextView btn = h == 0 ? leftBtnRef[0] : rightBtnRef[0];
                if (btn == null) continue;
                boolean active = (h == 0 && m == OneHandedLayout.MODE_LEFT)
                        || (h == 1 && m == OneHandedLayout.MODE_RIGHT);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(c, 9));
                bg.setColor(active ? ((0x28 << 24) | (accent & 0x00FFFFFF))
                        : (dark ? 0x660E1524 : KeyboardTheme.blend(theme.background, fg, 0.05f)));
                bg.setStroke(dp(c, active ? 1 : 1), active ? accent : border);
                btn.setBackground(bg);
                btn.setTextColor(active ? accent : (on ? fg : muted));
                btn.setTypeface(null, active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            }
        };

        java.util.function.IntConsumer applyMode = next -> {
            int clean = OneHandedLayout.sanitizeMode(next);
            curMode[0] = clean;
            syncUi.run();
            if (onOneHandedChanged != null) onOneHandedChanged.accept(clean);
        };

        // Header row: title + status + AnimatedSwitchView
        LinearLayout ohHeader = new LinearLayout(c);
        ohHeader.setOrientation(LinearLayout.HORIZONTAL);
        ohHeader.setGravity(android.view.Gravity.CENTER_VERTICAL);
        ohCard.addView(ohHeader, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout titleCol = new LinearLayout(c);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView ohTitle = new TextView(c);
        ohTitle.setText("单手模式");
        ohTitle.setTextSize(14f);
        ohTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        ohTitle.setTextColor(fg);
        titleCol.addView(ohTitle);

        TextView ohStatus = new TextView(c);
        ohStatus.setTextSize(11f);
        ohStatus.setSingleLine(true);
        ohStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-2, -2);
        stLp.topMargin = dp(c, 1);
        titleCol.addView(ohStatus, stLp);
        statusRef[0] = ohStatus;
        ohHeader.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        AnimatedSwitchView ohSwitch = new AnimatedSwitchView(c, theme,
                curMode[0] != OneHandedLayout.MODE_OFF,
                checked -> applyMode.accept(checked ? OneHandedLayout.MODE_RIGHT : OneHandedLayout.MODE_OFF));
        switchRef[0] = ohSwitch;
        ohHeader.addView(ohSwitch, new LinearLayout.LayoutParams(dp(c, 44), dp(c, 26)));

        // Interactive stage row: clickable mini-phone preview + Left / Right hand selector pills
        LinearLayout stageRow = new LinearLayout(c);
        stageRow.setOrientation(LinearLayout.HORIZONTAL);
        stageRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(-1, -2);
        srLp.topMargin = dp(c, 10);
        ohCard.addView(stageRow, srLp);

        OneHandedStageView stage = new OneHandedStageView(c, theme, curMode[0],
                () -> applyMode.accept(OneHandedLayout.toggleHand(curMode[0])));
        stageRef[0] = stage;
        LinearLayout.LayoutParams stgLp = new LinearLayout.LayoutParams(dp(c, 56), dp(c, 58));
        stgLp.rightMargin = dp(c, 12);
        stageRow.addView(stage, stgLp);

        LinearLayout rightCol = new LinearLayout(c);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        stageRow.addView(rightCol, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout handRow = new LinearLayout(c);
        handRow.setOrientation(LinearLayout.HORIZONTAL);
        rightCol.addView(handRow, new LinearLayout.LayoutParams(-1, dp(c, 36)));

        TextView leftBtn = makeMiniKey(c, "← 左手单手", 12.5f, muted, surface, border);
        leftBtn.setOnClickListener(v -> applyMode.accept(OneHandedLayout.MODE_LEFT));
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(0, -1, 1f);
        lbLp.rightMargin = dp(c, 6);
        handRow.addView(leftBtn, lbLp);
        leftBtnRef[0] = leftBtn;

        TextView rightBtn = makeMiniKey(c, "右手单手 →", 12.5f, muted, surface, border);
        rightBtn.setOnClickListener(v -> applyMode.accept(OneHandedLayout.MODE_RIGHT));
        handRow.addView(rightBtn, new LinearLayout.LayoutParams(0, -1, 1f));
        rightBtnRef[0] = rightBtn;

        TextView tipTv = new TextView(c);
        tipTv.setText("点侧栏「右单/左单」换手 ·「全」恢复全宽");
        tipTv.setTextSize(10.5f);
        tipTv.setMaxLines(2);
        tipTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tipTv.setTextColor(muted);
        LinearLayout.LayoutParams tipLp = new LinearLayout.LayoutParams(-1, -2);
        tipLp.topMargin = dp(c, 6);
        rightCol.addView(tipTv, tipLp);

        syncUi.run();
        return wrap(c, "选择键盘", body, back);
    }

    /** Crisp miniature keyboard icon for the horizontal layout cards (0=26键, 1=九键, 2=英文). */
    private static final class LayoutGlyphView extends View {
        private final int kind;
        private final int primary;
        private final int secondary;
        private final float d;
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();

        LayoutGlyphView(Context c, int kind, int primary, int secondary) {
            super(c);
            this.kind = kind;
            this.primary = primary;
            this.secondary = secondary;
            this.d = c.getResources().getDisplayMetrics().density;
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (kind == 0) {
                // 26-key: 3 miniature staggered keycap rows
                int[] cols = {6, 5, 4};
                float gap = 1.8f * d;
                float rh = (h - gap * 2f) / 3f;
                p.setStyle(android.graphics.Paint.Style.FILL);
                for (int row = 0; row < 3; row++) {
                    int n = cols[row];
                    float cw = (w - gap * 5f) / 6f;
                    float rowW = n * cw + (n - 1) * gap;
                    float sx = (w - rowW) * 0.5f;
                    float y = row * (rh + gap);
                    p.setColor(row == 2 ? primary : secondary);
                    for (int col = 0; col < n; col++) {
                        r.set(sx + col * (cw + gap), y, sx + col * (cw + gap) + cw, y + rh);
                        canvas.drawRoundRect(r, 1.5f * d, 1.5f * d, p);
                    }
                }
            } else if (kind == 1) {
                // 9-key: crisp 3x3 phone-pad grid
                float gap = 2.2f * d;
                float cw = (w - 4f * d - gap * 2f) / 3f;
                float ch = (h - gap * 2f) / 3f;
                float sx = 2f * d;
                p.setStyle(android.graphics.Paint.Style.FILL);
                for (int row = 0; row < 3; row++) {
                    for (int col = 0; col < 3; col++) {
                        p.setColor((row == 1 && col == 1) ? primary : secondary);
                        r.set(sx + col * (cw + gap), row * (ch + gap),
                                sx + col * (cw + gap) + cw, row * (ch + gap) + ch);
                        canvas.drawRoundRect(r, 1.8f * d, 1.8f * d, p);
                    }
                }
            } else {
                // English: crisp outlined keycap with bold "ABC"
                p.setStyle(android.graphics.Paint.Style.STROKE);
                p.setStrokeWidth(1.4f * d);
                p.setColor(primary);
                r.set(2f * d, 1.5f * d, w - 2f * d, h - 1.5f * d);
                canvas.drawRoundRect(r, 5f * d, 5f * d, p);
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setTextAlign(android.graphics.Paint.Align.CENTER);
                p.setFakeBoldText(true);
                p.setTextSize(10.5f * d);
                p.setColor(primary);
                canvas.drawText("ABC", w * 0.5f, h * 0.5f - (p.descent() + p.ascent()) * 0.5f, p);
            }
        }
    }

    private static TextView makeMiniKey(Context c, String label, float textSizeSp,
                                        int textColor, int fillColor, int strokeColor) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(textSizeSp);
        tv.setTextColor(textColor);
        tv.setGravity(android.view.Gravity.CENTER);
        tv.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setCornerRadius(dp(c, 6));
        bg.setStroke(dp(c, 1), strokeColor);
        tv.setBackground(bg);
        tv.setClickable(true);
        return tv;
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
