package com.minime.ime;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Plain setup screen: enable the IME and pick it. Everything is drawn in code,
 * there is nothing to download and nothing to configure remotely.
 */
public final class SetupActivity extends Activity {

    private KeyboardTheme currentTheme;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad * 2, pad, pad);
        KeyboardTheme theme = KeyboardTheme.load(this);
        currentTheme = theme;
        root.setBackgroundColor(theme.background);

        TextView title = new TextView(this);
        title.setText("MiniIME");
        title.setTextColor(0xFFF2F3F5);
        title.setTextSize(28);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("离线拼音输入法 · 无广告 · 无网络权限");
        sub.setTextColor(0xFF8A9099);
        sub.setTextSize(14);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = pad / 3;
        sub.setLayoutParams(subLp);
        root.addView(sub);

        TextView body = new TextView(this);
        body.setText("用法\n\n"
                + "1. 点击「启用 MiniIME」，在系统输入法列表里打开 MiniIME\n"
                + "2. 点击「选择输入法」，切换到 MiniIME\n"
                + "3. 在任意输入框里输入拼音，候选栏点选即可上屏\n\n"
                + "拼音与智能辅助\n\n"
                + "· 点拼音字母之间移动光标，再点「分词」插入隔音符号；26 键支持首字母简拼/简全混拼、高速颠倒/邻键纠错、lue/nue 兼容、中英免切直出（ok/wifi/pdf 等）、顶排长按输数字、按键预览气泡与顶部「×」一键清空\n"
                + "· 全拼和九键：回车输入当前拼音，空格选择首个候选词\n"
                + "· 没有待输入拼音时，回车执行输入框的换行或发送动作\n"
                + "· 离线下一词联想：中文上屏后自动预测后续短语，支持横向滑动选择与右上角「×」一键清空，继续打拼音即刻让位\n"
                + "· 右侧「贴」快捷面板：保留顶部剪贴板编辑栏不变，点击键盘右侧「贴」图标直接进入「最近记录 / 快捷回复」双页签（默认展示最近记录），支持一键上屏与自定义快捷回复短句\n"
                + "· 自用高频词辅助提醒：您常选的单字以及用过的词语所含单字会自动靠前排序；翻页寻找时若折返到常用字/词所在页，会以轻量化呼吸灯轻闪提示一次（可在键盘「设置 → 体验 → 自用高频词辅助提醒」中关闭）\n\n"
                + "隐私说明\n\n"
                + "· 应用未申请 INTERNET 权限，物理上无法联网\n"
                + "· 剪贴板文本仅存本机，保留最近 20 条，可删除或清空\n"
                + "· 不读屏、不采集设备标识\n"
                + "· 用户词库只存在应用私有目录，可随时清空\n"
                + "· 密码输入框自动关闭学习与记忆\n\n"
                + "开源与数据说明\n\n"
                + "· 内置离线词库、联想词表与本地重排模型基于公开开放语料与自研词表构建，全程在手机本地运行，不上传任何输入内容");
        body.setTextColor(0xFFC9CDD4);
        body.setTextSize(14.5f);
        body.setLineSpacing(0, 1.32f);
        LinearLayout infoBox = new LinearLayout(this);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.addView(body);

        TextView licenseLink = new TextView(this);
        licenseLink.setText("查看开源许可与数据署名 ›");
        licenseLink.setTextColor(theme.accent);
        licenseLink.setTextSize(14);
        licenseLink.setTypeface(null, Typeface.BOLD);
        licenseLink.setPadding(0, dp(12), 0, dp(14));
        licenseLink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLicenseDialog();
            }
        });
        infoBox.addView(licenseLink);

        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = pad;
        ScrollView info = new ScrollView(this);
        info.setLayoutParams(bodyLp);
        info.addView(infoBox);
        root.addView(info);

        Button enable = new Button(this);
        enable.setText("启用 MiniIME");
        enable.setAllCaps(false);
        LinearLayout.LayoutParams enableLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        enableLp.topMargin = dp(12);
        enable.setLayoutParams(enableLp);
        enable.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
            }
        });
        root.addView(enable);

        Button pick = new Button(this);
        pick.setText("选择输入法");
        pick.setAllCaps(false);
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        pickLp.topMargin = dp(12);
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
        root.addView(pick);

        TextView foot = new TextView(this);
        String version = "";
        try {
            version = "v" + getPackageManager().getPackageInfo(getPackageName(), 0).versionName + " · ";
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
        foot.setText(version + "离线输入 · 无网络权限");
        foot.setTextColor(0xFF6B7078);
        foot.setTextSize(12);
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.topMargin = pad;
        foot.setLayoutParams(footLp);
        root.addView(foot);

        ImePanels.recolor(root, theme);
        licenseLink.setTextColor(theme.accent);
        setContentView(root);
        getWindow().setStatusBarColor(theme.background);
        getWindow().setNavigationBarColor(theme.background);
        if (android.os.Build.VERSION.SDK_INT >= 23)
            getWindow().getDecorView().setSystemUiVisibility(theme.text() == 0xFF17232E
                    ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : 0);
    }

    private void showLicenseDialog() {
        final KeyboardTheme theme = currentTheme != null ? currentTheme : KeyboardTheme.load(this);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        int bg = theme.background;
        int surface = theme.surface();
        int fg = theme.text();
        int muted = theme.muted();
        int accent = theme.accent;
        int borderColor = KeyboardTheme.blend(surface, fg, theme.night ? 0.12f : 0.10f);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(dp(18), dp(18), dp(18), dp(16));
        GradientDrawable shellBg = new GradientDrawable();
        shellBg.setColor(bg);
        shellBg.setCornerRadius(dp(18));
        shellBg.setStroke(dp(1), borderColor);
        shell.setBackground(shellBg);

        // Header block
        TextView titleView = new TextView(this);
        titleView.setText("开源许可与数据署名");
        titleView.setTextColor(fg);
        titleView.setTextSize(18);
        titleView.setTypeface(null, Typeface.BOLD);
        shell.addView(titleView);

        TextView metaView = new TextView(this);
        metaView.setText("MiniIME 1.44.1 商用净室版 · Copyright © 2026 tonghuatuo, jiayuan");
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
        pillBg.setColor(KeyboardTheme.blend(bg, accent, theme.night ? 0.16f : 0.12f));
        pillBg.setCornerRadius(dp(99));
        pill.setBackground(pillBg);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.topMargin = dp(10);
        pillLp.bottomMargin = dp(12);
        pill.setLayoutParams(pillLp);
        shell.addView(pill);

        // Scrollable card stack
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scroll.setLayoutParams(scrollLp);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);

        // Card 1: Architecture & Privacy
        LinearLayout card1 = makeLicenseCard(content, surface, borderColor, accent, "一、代码分离与隐私承诺");
        addCardParagraph(card1, fg,
                "应用源码（Java / Android / JNI）由本项目独立编写并独立授权，运行时以独立数据文件读取离线资产，不构成对任何 ShareAlike 数据集的代码派生。");
        addCardParagraph(card1, muted,
                "应用未申请 INTERNET 权限，您的输入内容、剪贴板历史、自学习词库与硬件加密保险箱均仅留存在本机应用私有目录。");

        // Card 2: Shipped Assets
        LinearLayout card2 = makeLicenseCard(content, surface, borderColor, accent, "二、随包离线资产与许可");
        addAssetItem(card2, fg, muted, accent, bg, theme.night,
                "中文词库 dict.bin", "CC BY-SA 4.0",
                "整合 FineWeb-2 现代词频/新词、OPUS-OpenSubtitles 与开放基础词库构建；衍生词库及全部修改按 CC BY-SA 4.0 相同方式共享，不附加额外限制。");
        addAssetItem(card2, fg, muted, accent, bg, theme.night,
                "双字搭配 bigram.bgq", "ODC-By 1.0 + CC BY 4.0",
                "零 ShareAlike 现代语料从头统计（500,000 条搭配），基于 FineWeb-2 cmn_Hani 与 OPUS-OpenSubtitles，无传染性条款。");
        addAssetItem(card2, fg, muted, accent, bg, theme.night,
                "本地 4M 重排模型", "Apache-2.0 / Skywork",
                "权重按 Apache-2.0 授权；由 SkyPile-150B 精选分片（Skywork Community License）及项目原创合成短句训练，不含仅限科研语料。");
        addAssetItem(card2, fg, muted, accent, bg, theme.night,
                "离线联想表 next_phrases.tsv", "CC0 1.0 + 原创",
                "由 CC0 1.0 Universal 原创联想词表（679 句尾 / 45 场景）与项目自研短锚点合并构建，可自由商用。");
        addAssetItem(card2, fg, muted, accent, bg, theme.night,
                "英文 / 混合词表与皮肤素材", "MIT-like / 原创",
                "english.tsv 源自 SCOWL en_US（MIT-like）；mixed.tsv 与三款圣诞树动态皮肤底图均为项目独立原创，不含未授权素材。");

        // Card 3: Upstream Attributions
        LinearLayout card3 = makeLicenseCard(content, surface, borderColor, accent, "三、上游开源项目与语料致谢");
        addBulletRow(card3, fg, muted, "FineWeb-2 (cmn_Hani)", "HuggingFaceFW · ODC-By 1.0");
        addBulletRow(card3, fg, muted, "OPUS-OpenSubtitles", "影视对话口语语料 · CC BY 4.0");
        addBulletRow(card3, fg, muted, "SkyPile-150B", "Skywork Community License");
        addBulletRow(card3, fg, muted, "CC-CEDICT / wordfreq", "含 SUBTLEX-CH 等署名 · CC BY-SA 4.0");
        addBulletRow(card3, fg, muted, "THUOCL / phrase-pinyin-data / pinyin-data / jieba", "MIT License");
        addBulletRow(card3, fg, muted, "Administrative-divisions-of-China / SCOWL en_US", "WTFPL v2 / MIT-like");

        // Card 4: Bundled License Texts
        LinearLayout card4 = makeLicenseCard(content, surface, borderColor, accent, "四、完整协议原文与溯源清单");
        addCardParagraph(card4, muted,
                "全部上游许可原文与分片 SHA-256 溯源清单均已随包分发于 APK 内 assets/licenses/ 目录（含 ODC-BY-1.0.txt、CC-BY-4.0.txt、CC-BY-SA-4.0.txt、Skywork-Community-License.pdf 与 corpus_provenance.json）及源码根目录 NOTICE。");

        shell.addView(scroll);

        // Bottom rounded primary button
        TextView closeBtn = new TextView(this);
        closeBtn.setText("知道了");
        closeBtn.setTextColor(theme.accentText());
        closeBtn.setTextSize(14.5f);
        closeBtn.setTypeface(null, Typeface.BOLD);
        closeBtn.setGravity(Gravity.CENTER);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(accent);
        btnBg.setCornerRadius(dp(11));
        closeBtn.setBackground(btnBg);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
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
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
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
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(surface);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), borderColor);
        card.setBackground(bg);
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
        tagBg.setColor(KeyboardTheme.blend(bg, accent, night ? 0.18f : 0.12f));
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
