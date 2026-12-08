package com.minime.ime;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/**
 * Lightweight local editor for creating and managing custom quick-reply phrases.
 * Runs as an independent Activity so the user can type phrases directly with MiniIME.
 */
public final class QuickReplyActivity extends Activity {

    public static final String EXTRA_REPLY_ID = "reply_id";

    private QuickReplyStore store;
    private KeyboardTheme theme;
    private EditText input;
    private TextView modeLabel;
    private Button saveBtn;
    private Button cancelEditBtn;
    private LinearLayout listContainer;
    private String editingId;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        theme = KeyboardTheme.load(this);
        store = new QuickReplyStore(getFilesDir());
        store.load();

        boolean dyn = ImePanels.isDynamicSkin(this);
        int bg = dyn ? android.graphics.Color.TRANSPARENT : theme.background;
        int surface = dyn ? 0xC4151E30 : theme.surface();
        int fg = dyn ? 0xFFF2F6FC : theme.text();
        int muted = dyn ? 0xFFAAB8CC : theme.muted();
        int accent = dyn ? theme.accentOnDark() : theme.accent;
        int border = dyn ? 0x33FFFFFF : KeyboardTheme.blend(surface, fg, theme.night ? 0.14f : 0.12f);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.setPadding(dp(18), dp(22), dp(18), dp(16));

        // Top bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("自定义快捷回复短句");
        title.setTextColor(fg);
        title.setTextSize(19);
        title.setTypeface(null, Typeface.BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(title);

        TextView close = new TextView(this);
        close.setText("完成");
        close.setTextColor(accent);
        close.setTextSize(15);
        close.setTypeface(null, Typeface.BOLD);
        close.setPadding(dp(12), dp(6), dp(4), dp(6));
        close.setOnClickListener(v -> finish());
        topBar.addView(close);
        root.addView(topBar);

        TextView sub = new TextView(this);
        sub.setText("仅保存在本机 · 在键盘右侧「贴 → 快捷回复」一键发送");
        sub.setTextColor(muted);
        sub.setTextSize(12);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4);
        subLp.bottomMargin = dp(14);
        sub.setLayoutParams(subLp);
        root.addView(sub);

        modeLabel = new TextView(this);
        modeLabel.setText("新增短句");
        modeLabel.setTextColor(accent);
        modeLabel.setTextSize(13);
        modeLabel.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modeLp.bottomMargin = dp(6);
        modeLabel.setLayoutParams(modeLp);
        root.addView(modeLabel);

        input = new EditText(this);
        input.setHint("输入常用回复，例如：我在开会，稍后联系您");
        input.setHintTextColor(muted);
        input.setTextColor(fg);
        input.setTextSize(15);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(2);
        input.setMaxLines(4);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(surface);
        inputBg.setCornerRadius(dp(10));
        inputBg.setStroke(dp(1), border);
        input.setBackground(inputBg);
        root.addView(input);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnRowLp.topMargin = dp(10);
        btnRowLp.bottomMargin = dp(14);
        btnRow.setLayoutParams(btnRowLp);

        saveBtn = new Button(this);
        saveBtn.setText("添加短句");
        saveBtn.setAllCaps(false);
        saveBtn.setTextColor(theme.accentText());
        saveBtn.setTextSize(14.5f);
        saveBtn.setTypeface(null, Typeface.BOLD);
        GradientDrawable saveBg = new GradientDrawable();
        saveBg.setColor(accent);
        saveBg.setCornerRadius(dp(10));
        saveBtn.setBackground(saveBg);
        saveBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(42), 1f));
        saveBtn.setOnClickListener(v -> saveCurrent());
        btnRow.addView(saveBtn);

        cancelEditBtn = new Button(this);
        cancelEditBtn.setText("取消编辑");
        cancelEditBtn.setAllCaps(false);
        cancelEditBtn.setTextColor(fg);
        cancelEditBtn.setTextSize(14);
        GradientDrawable cancelBg = new GradientDrawable();
        cancelBg.setColor(surface);
        cancelBg.setCornerRadius(dp(10));
        cancelBg.setStroke(dp(1), border);
        cancelEditBtn.setBackground(cancelBg);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        cancelLp.leftMargin = dp(8);
        cancelEditBtn.setLayoutParams(cancelLp);
        cancelEditBtn.setPadding(dp(14), 0, dp(14), 0);
        cancelEditBtn.setVisibility(View.GONE);
        cancelEditBtn.setOnClickListener(v -> resetEditMode());
        btnRow.addView(cancelEditBtn);
        root.addView(btnRow);

        TextView listHeader = new TextView(this);
        listHeader.setText("已保存的快捷短句");
        listHeader.setTextColor(muted);
        listHeader.setTextSize(12.5f);
        LinearLayout.LayoutParams lhLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lhLp.bottomMargin = dp(6);
        listHeader.setLayoutParams(lhLp);
        root.addView(listHeader);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        root.addView(scroll);

        if (dyn) {
            android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
            DynamicSkinBackdropView skinView = new DynamicSkinBackdropView(this);
            skinView.setVeilColor(0x52080D18);
            frame.addView(skinView, new android.widget.FrameLayout.LayoutParams(-1, -1));
            frame.addView(root, new android.widget.FrameLayout.LayoutParams(-1, -1));
            setContentView(frame);
            getWindow().setStatusBarColor(0xFF0B101D);
            getWindow().setNavigationBarColor(0xFF0B101D);
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                getWindow().getDecorView().setSystemUiVisibility(0);
            }
        } else {
            setContentView(root);
            getWindow().setStatusBarColor(bg);
            getWindow().setNavigationBarColor(bg);
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                getWindow().getDecorView().setSystemUiVisibility(
                        theme.text() == 0xFF17232E ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : 0);
            }
        }

        String preEdit = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_REPLY_ID);
        if (preEdit != null) {
            QuickReplyStore.Entry target = store.findById(preEdit);
            if (target != null) enterEditMode(target);
        }
        renderList();
        input.requestFocus();
    }

    private void enterEditMode(QuickReplyStore.Entry entry) {
        editingId = entry.id;
        modeLabel.setText("编辑短句");
        saveBtn.setText("保存修改");
        cancelEditBtn.setVisibility(View.VISIBLE);
        input.setText(entry.text);
        input.setSelection(entry.text.length());
        input.requestFocus();
    }

    private void resetEditMode() {
        editingId = null;
        modeLabel.setText("新增短句");
        saveBtn.setText("添加短句");
        cancelEditBtn.setVisibility(View.GONE);
        input.setText("");
    }

    private void saveCurrent() {
        String text = input.getText().toString().trim();
        if (text.isEmpty()) {
            Toast.makeText(this, "请输入短句内容", Toast.LENGTH_SHORT).show();
            return;
        }
        if (editingId != null) {
            if (store.update(editingId, text)) {
                Toast.makeText(this, "已更新短句", Toast.LENGTH_SHORT).show();
                resetEditMode();
                renderList();
            } else {
                Toast.makeText(this, "更新失败或短句已存在", Toast.LENGTH_SHORT).show();
            }
        } else {
            if (store.add(text) != null) {
                Toast.makeText(this, "已添加短句", Toast.LENGTH_SHORT).show();
                input.setText("");
                renderList();
            } else {
                Toast.makeText(this, "该短句已存在", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void renderList() {
        listContainer.removeAllViews();
        List<QuickReplyStore.Entry> entries = store.entries();
        boolean dyn = ImePanels.isDynamicSkin(this);
        int surface = dyn ? 0xC4151E30 : theme.surface();
        int fg = dyn ? 0xFFF2F6FC : theme.text();
        int muted = dyn ? 0xFFAAB8CC : theme.muted();
        int accent = theme.accent;
        int border = KeyboardTheme.blend(surface, fg, theme.night ? 0.14f : 0.12f);

        if (entries.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无自定义短句，在上方输入并点击「添加短句」即可。");
            empty.setTextColor(muted);
            empty.setTextSize(13);
            empty.setPadding(dp(4), dp(12), dp(4), dp(12));
            listContainer.addView(empty);
            return;
        }
        for (final QuickReplyStore.Entry e : entries) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(12), dp(10), dp(8), dp(10));
            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setColor(surface);
            cardBg.setCornerRadius(dp(10));
            cardBg.setStroke(dp(1), border);
            card.setBackground(cardBg);
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.bottomMargin = dp(8);
            card.setLayoutParams(cardLp);

            TextView tv = new TextView(this);
            tv.setText((e.pinned ? "★ " : "") + e.text);
            tv.setTextColor(fg);
            tv.setTextSize(14);
            tv.setLineSpacing(0, 1.3f);
            tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tv.setOnClickListener(v -> enterEditMode(e));
            card.addView(tv);

            TextView pinBtn = makeChip(e.pinned ? "取消顶" : "置顶", e.pinned ? accent : muted);
            pinBtn.setOnClickListener(v -> {
                store.togglePin(e.id);
                renderList();
            });
            card.addView(pinBtn);

            TextView delBtn = makeChip("删除", muted);
            delBtn.setOnClickListener(v -> {
                if (e.id.equals(editingId)) resetEditMode();
                store.remove(e.id);
                renderList();
            });
            card.addView(delBtn);

            listContainer.addView(card);
        }
    }

    private TextView makeChip(String label, int color) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(color);
        tv.setTextSize(12.5f);
        tv.setPadding(dp(8), dp(6), dp(8), dp(6));
        return tv;
    }
}
