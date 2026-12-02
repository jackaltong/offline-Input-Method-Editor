package com.minime.ime;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Plain setup screen: enable the IME and pick it. Everything is drawn in code,
 * there is nothing to download and nothing to configure remotely.
 */
public final class SetupActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad * 2, pad, pad);
        KeyboardTheme theme = KeyboardTheme.load(this);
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
                + "拼音输入\n\n"
                + "· 点拼音字母之间移动光标，再点「分词」插入隔音符号\n"
                + "· 全拼和九键：回车输入当前拼音，空格选择首个候选词\n"
                + "· 没有待输入拼音时，回车执行输入框的换行或发送动作\n\n"
                + "隐私说明\n\n"
                + "· 应用未申请 INTERNET 权限，物理上无法联网\n"
                + "· 剪贴板文本仅存本机，保留最近 20 条，可删除或清空\n"
                + "· 不读屏、不采集设备标识\n"
                + "· 用户词库只存在应用私有目录，可随时清空\n"
                + "· 密码输入框自动关闭学习与记忆\n\n"
                + "开源与数据说明\n\n"
                + "· 内置离线词库与本地重排模型基于公开开放语料与自研词表构建，全程在手机本地运行，不上传任何输入内容");
        body.setTextColor(0xFFC9CDD4);
        body.setTextSize(15);
        body.setLineSpacing(0, 1.25f);
        LinearLayout infoBox = new LinearLayout(this);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.addView(body);

        TextView licenseLink = new TextView(this);
        licenseLink.setText("查看开源许可与数据署名 ›");
        licenseLink.setTextColor(theme.accent);
        licenseLink.setTextSize(14);
        licenseLink.setPadding(0, pad / 2, 0, pad / 2);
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
        android.widget.ScrollView info = new android.widget.ScrollView(this);
        info.setLayoutParams(bodyLp);
        info.addView(infoBox);
        root.addView(info);

        Button enable = new Button(this);
        enable.setText("启用 MiniIME");
        enable.setAllCaps(false);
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
        String notice = "MiniIME 离线拼音输入法使用以下公开开放数据与开源组件，所有计算均在本机完成：\n\n"
                + "1. 本地 4M 神经网络重排模型\n"
                + "· 权重许可：Apache-2.0\n"
                + "· 训练语料：SkyPile-150B 精选分片（Skywork Community License，支持商用）及项目自研合成语料，不含仅限科研用途数据集。\n\n"
                + "2. 中文离线词库与拼音数据\n"
                + "· CC-CEDICT（CC BY-SA 4.0）\n"
                + "· wordfreq（Robyn Speer，Apache-2.0；词频统计衍生自 Wikipedia、Google Books Ngrams、Leeds Internet Corpus、ParaCrawl 等，CC BY-SA 4.0）\n"
                + "· THUOCL（THUNLP，MIT License）\n"
                + "· phrase-pinyin-data / pypinyin（mozillazg，MIT License）\n"
                + "· OpenCC（Apache-2.0）、SCOWL 英文词表（MIT-like）\n"
                + "· 中文双字搭配统计（inputx-bigrams，Apache-2.0 / MIT）\n\n"
                + "3. 隐私承诺\n"
                + "· 未申请网络访问权限（无 INTERNET 权限），您的输入内容、自学习词库与本地加密保险箱数据不会离开本机。";
        new android.app.AlertDialog.Builder(this)
                .setTitle("开源许可与数据署名")
                .setMessage(notice)
                .setPositiveButton("知道了", null)
                .show();
    }
}
