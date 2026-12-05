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
        v.setText(value); v.setTextSize(16); v.setTextColor(KeyboardTheme.load(c).text());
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
        LinearLayout root = column(c);
        root.setBackgroundColor(KeyboardTheme.load(c).background);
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
        TextView heading = text(c, header, title);
        heading.setTextSize(14);
        heading.setSingleLine(true);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.END);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        heading.setPadding(dp(c, 4), 0, dp(c, 6), 0);
        heading.setLayoutParams(new LinearLayout.LayoutParams(0, dp(c, 42), 1f));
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
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(t.surface()); bg.setCornerRadius(dp(b.getContext(), 8));
        bg.setStroke(dp(b.getContext(), 1), KeyboardTheme.blend(t.background, t.accent, .18f));
        b.setBackground(bg); b.setTextColor(t.text());
        b.setMinHeight(dp(b.getContext(), 44)); b.setMinimumHeight(dp(b.getContext(), 44));
        b.setStateListAnimator(null);
        b.setPadding(dp(b.getContext(), 8), dp(b.getContext(), 4), dp(b.getContext(), 8), dp(b.getContext(), 4));
    }
    static void recolor(View root, KeyboardTheme t) {
        if (root instanceof Button) styleButton((Button)root, t);
        else if (root instanceof TextView) ((TextView)root).setTextColor(t.text());
        if (root instanceof SeekBar) {
            ((SeekBar)root).setProgressTintList(android.content.res.ColorStateList.valueOf(t.accent));
            ((SeekBar)root).setThumbTintList(android.content.res.ColorStateList.valueOf(t.accent));
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup)root;
            for (int i = 0; i < group.getChildCount(); i++) recolor(group.getChildAt(i), t);
        }
    }
    static View settings(Context c, KeyboardTheme theme, Runnable apply, Runnable back,
                         Runnable clear, Runnable editing, Runnable chooseBackground,
                         Runnable reloadBackground, Runnable onAiRerankChanged,
                         Runnable onFrequentHintChanged, Runnable onKeepScreenOnChanged) {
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
            for (int i = 0; i < 3; i++) {
                tabButtons[i].setText((selectedTab[0] == i ? "● " : "") + tabNames[i]);
                tabButtons[i].setTextColor(selectedTab[0] == i ? theme.accent : theme.muted());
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
        Button haptic = button(c, experience, prefs.getBoolean("haptic", false) ? "触感 · 已开启" : "触感 · 已关闭", () -> {});
        haptic.setOnClickListener(v -> {
            boolean enabled = !prefs.getBoolean("haptic", false);
            prefs.edit().putBoolean("haptic", enabled).apply();
            haptic.setText(enabled ? "触感 · 已开启" : "触感 · 已关闭");
            if (enabled) haptic.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        });
        Button night = button(c, experience, theme.night ? "夜间模式 · 已开启" : "夜间模式 · 已关闭", () -> {});
        Button aiRerank = button(c, experience,
                prefs.getBoolean("ai_rerank", true) ? "本地 AI 重排 · 已开启" : "本地 AI 重排 · 已关闭", () -> {});
        aiRerank.setOnClickListener(v -> {
            boolean enabled = !prefs.getBoolean("ai_rerank", true);
            prefs.edit().putBoolean("ai_rerank", enabled).apply();
            aiRerank.setText(enabled ? "本地 AI 重排 · 已开启" : "本地 AI 重排 · 已关闭");
            if (onAiRerankChanged != null) onAiRerankChanged.run();
        });
        Button freqHint = button(c, experience,
                prefs.getBoolean("frequent_hint_pulse", true)
                        ? "自用高频词辅助提醒 · 已开启" : "自用高频词辅助提醒 · 已关闭", () -> {});
        freqHint.setOnClickListener(v -> {
            boolean enabled = !prefs.getBoolean("frequent_hint_pulse", true);
            prefs.edit().putBoolean("frequent_hint_pulse", enabled).apply();
            freqHint.setText(enabled ? "自用高频词辅助提醒 · 已开启" : "自用高频词辅助提醒 · 已关闭");
            if (onFrequentHintChanged != null) onFrequentHintChanged.run();
        });
        Button keepScreenOn = button(c, experience,
                prefs.getBoolean("keep_screen_on", true)
                        ? "唤起时屏幕常亮 · 已开启" : "唤起时屏幕常亮 · 已关闭", () -> {});
        keepScreenOn.setOnClickListener(v -> {
            boolean enabled = !prefs.getBoolean("keep_screen_on", true);
            prefs.edit().putBoolean("keep_screen_on", enabled).apply();
            keepScreenOn.setText(enabled ? "唤起时屏幕常亮 · 已开启" : "唤起时屏幕常亮 · 已关闭");
            if (onKeepScreenOnChanged != null) onKeepScreenOnChanged.run();
        });
        button(c, experience, "文本编辑  ›", editing);
        TextView preview = text(c, appearance, "你好     世界     空格");
        preview.setTextSize(17); preview.setSingleLine(true);
        preview.setGravity(android.view.Gravity.CENTER_VERTICAL);
        preview.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        preview.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(c, 40)));
        Runnable refresh = () -> {
            if (root[0] != null) {
                root[0].setBackgroundColor(theme.background); recolor(root[0], theme);
            }
            night.setText(theme.night ? "夜间模式 · 已开启" : "夜间模式 · 已关闭");
            GradientDrawable bg = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{theme.glass ? KeyboardTheme.blend(theme.background, Color.WHITE, theme.night ? .06f : .28f)
                            : theme.background, theme.background});
            bg.setCornerRadius(dp(c, 10));
            bg.setStroke(dp(c, 1), KeyboardTheme.blend(theme.background, theme.accent, .35f));
            preview.setBackground(bg);
            preview.setTextColor(theme.text());
            tabStyle.run();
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
        night.setOnClickListener(v -> { theme.setNight(!theme.night); sync.run(); });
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
            for (int i = 0; i < skinButtons.length; i++) {
                boolean on = DynamicSkinRenderer.SKIN_IDS[i].equals(active);
                skinButtons[i].setText((on ? "✓ " : "") + DynamicSkinRenderer.SKIN_LABELS[i]);
                skinButtons[i].setTextColor(on ? theme.accent : theme.text());
            }
        };
        for (int i = 0; i < DynamicSkinRenderer.SKIN_IDS.length; i += 2) {
            LinearLayout skinRow = row(c, background);
            for (int j = 0; j < 2 && i + j < DynamicSkinRenderer.SKIN_IDS.length; j++) {
                final int idx = i + j;
                skinButtons[idx] = button(c, skinRow, DynamicSkinRenderer.SKIN_LABELS[idx], () -> {
                    DynamicSkinRenderer.saveId(c, DynamicSkinRenderer.SKIN_IDS[idx]);
                    updateSkinLabels.run();
                    reloadBackground.run();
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
        Button clearButton = button(c, experience, "清除学习词库", clear);
        clearButton.setOnClickListener(v -> {
            clear.run(); clearButton.setText("学习词库已清除");
        });
        spaceSettings(body);
        root[0] = wrap(c, "键盘设置", body, back);
        sync.run();
        updateSkinLabels.run();
        return root[0];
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
