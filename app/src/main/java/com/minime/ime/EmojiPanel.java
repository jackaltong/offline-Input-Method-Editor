package com.minime.ime;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** Fixed category tabs above a scrolling six-column emoji grid. */
final class EmojiPanel {
    interface Listener {
        void onPick(String emoji);
        void onCategory(int index);
    }
    private static int dp(Context c, int value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }
    private static void style(Button button, KeyboardTheme theme, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(selected ? theme.accent : theme.surface());
        bg.setCornerRadius(dp(button.getContext(), 7));
        button.setBackground(bg);
        button.setTextColor(selected ? theme.accentText() : theme.text());
        button.setSelected(selected);
    }
    static View create(Context context, int initial, Listener listener, Runnable back, Runnable delete) {
        KeyboardTheme theme = KeyboardTheme.load(context);
        LinearLayout root = ImePanels.column(context);
        root.setBackgroundColor(theme.background);
        LinearLayout header = ImePanels.row(context, root);
        style(ImePanels.button(context, header, "‹ 返回键盘", back), theme, false);
        style(ImePanels.button(context, header, "⌫", delete), theme, false);
        HorizontalScrollView tabScroll = new HorizontalScrollView(context);
        tabScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs = new LinearLayout(context);
        tabScroll.addView(tabs);
        root.addView(tabScroll, new LinearLayout.LayoutParams(-1, dp(context, 48)));
        ScrollView scroll = new ScrollView(context);
        LinearLayout grid = new LinearLayout(context);
        grid.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(grid);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        Button[] buttons = new Button[EmojiCatalog.CATEGORIES.length];
        final int[] category = {Math.max(0, Math.min(initial, buttons.length - 1))};
        Runnable render = () -> {
            grid.removeAllViews();
            for (int i = 0; i < buttons.length; i++) style(buttons[i], theme, i == category[0]);
            String[] items = EmojiCatalog.ITEMS[category[0]];
            LinearLayout row = null;
            for (int i = 0; i < ((items.length + 5) / 6) * 6; i++) {
                if (i % 6 == 0) row = ImePanels.row(context, grid);
                if (i >= items.length) {
                    row.addView(new View(context), new LinearLayout.LayoutParams(0, dp(context, 50), 1));
                    continue;
                }
                String emoji = items[i];
                Button b = ImePanels.button(context, row, emoji, () -> listener.onPick(emoji));
                b.setTag("emoji");
                b.setContentDescription(EmojiCatalog.CATEGORIES[category[0]] + " " + emoji);
                b.setTypeface(android.graphics.Typeface.DEFAULT);
                b.setTextSize(26); b.setPadding(0, 0, 0, 0);
                b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(context, 48), 1);
                params.setMargins(dp(context, 1), dp(context, 1), dp(context, 1), dp(context, 1));
                b.setLayoutParams(params);
                style(b, theme, false);
            }
            scroll.scrollTo(0, 0);
        };
        for (int i = 0; i < buttons.length; i++) {
            final int index = i;
            Button b = new Button(context);
            b.setText(EmojiCatalog.CATEGORIES[i]); b.setTextSize(14); b.setAllCaps(false);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(context, 62), dp(context, 42));
            params.setMargins(dp(context, 2), dp(context, 3), dp(context, 2), dp(context, 3));
            tabs.addView(b, params); buttons[i] = b;
            b.setOnClickListener(v -> { category[0] = index; listener.onCategory(index); render.run(); });
        }
        render.run();
        tabScroll.post(() -> tabScroll.smoothScrollTo(dp(context, category[0] * 66), 0));
        return root;
    }
}
