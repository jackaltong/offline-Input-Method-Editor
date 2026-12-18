package com.minime.ime;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Offline dictionary pack manager and share-import target.
 *
 * Entry points (zero extra Android permissions):
 *   1. System Share / Open-With (ACTION_SEND / ACTION_VIEW) -> instant smooth import
 *   2. Local file picker via SAF (ACTION_OPEN_DOCUMENT) from Settings -> 体验 -> 工具与维护 -> 词库管理
 *
 * Supports enabling multiple packs simultaneously, toggling any subset on/off,
 * one-tap disable-all / enable-all, and deleting packs with confirmation.
 */
public final class DictManagerActivity extends Activity {

    private static final int REQ_PICK_FILE = 4102;
    private static final int REQ_PICK_TREE = 4103;

    private static final class ScannedFile {
        final Uri uri;
        final String name;
        final long size;
        ScannedFile(Uri uri, String name, long size) {
            this.uri = uri;
            this.name = name;
            this.size = size;
        }
    }

    private KeyboardTheme theme;
    private ImportedLexicon store;
    private LinearLayout root;
    private LinearLayout bannerBox;
    private TextView bannerText;
    private ProgressBar progressBar;
    private TextView summaryText;
    private Button toggleAllBtn;
    private Button pickBtn;
    private Button scanFolderBtn;
    private LinearLayout scannedContainer;
    private LinearLayout listContainer;
    private volatile boolean busy;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "dict-importer");
        t.setDaemon(true);
        return t;
    });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        theme = KeyboardTheme.load(this);
        store = new ImportedLexicon(getFilesDir());

        root = ImePanels.column(this);
        root.setPadding(dp(18), dp(14), dp(18), dp(24));
        root.setBackgroundColor(theme.background);
        getWindow().setStatusBarColor(theme.background);
        getWindow().setNavigationBarColor(theme.background);

        // Top bar
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        Button backBtn = new Button(this);
        backBtn.setText("‹ 返回");
        backBtn.setAllCaps(false);
        backBtn.setTextSize(14);
        backBtn.setTextColor(theme.accent);
        backBtn.setBackgroundColor(Color.TRANSPARENT);
        backBtn.setPadding(0, dp(6), dp(12), dp(6));
        backBtn.setMinWidth(0);
        backBtn.setMinimumWidth(0);
        backBtn.setOnClickListener(v -> finish());
        topRow.addView(backBtn, new LinearLayout.LayoutParams(-2, -2));

        TextView title = new TextView(this);
        title.setText("词库管理");
        title.setTextSize(20);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(theme.text());
        topRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(topRow);

        TextView subtitle = new TextView(this);
        subtitle.setText("支持 .txt / .tsv / .csv / .scel / .dict.yaml · 全程本机离线，不影响主词库权重");
        subtitle.setTextSize(12.5f);
        subtitle.setTextColor(theme.muted());
        subtitle.setPadding(0, dp(4), 0, dp(12));
        root.addView(subtitle, new LinearLayout.LayoutParams(-1, -2));

        // Primary local picker button
        pickBtn = new Button(this);
        pickBtn.setText("＋ 选择本地词库文件导入");
        pickBtn.setAllCaps(false);
        pickBtn.setTextSize(15);
        pickBtn.setTypeface(null, Typeface.BOLD);
        pickBtn.setTextColor(Color.WHITE);
        GradientDrawable primaryBg = new GradientDrawable();
        primaryBg.setColor(theme.accent);
        primaryBg.setCornerRadius(dp(12));
        pickBtn.setBackground(primaryBg);
        pickBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        pickBtn.setOnClickListener(v -> openFilePicker());
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(-1, -2);
        pickLp.bottomMargin = dp(8);
        root.addView(pickBtn, pickLp);

        // Secondary SAF folder scanner (zero storage permissions; finds .dict.yaml / .scel hidden by OEM DocumentsUI)
        scanFolderBtn = new Button(this);
        scanFolderBtn.setText("扫描文件夹查找 .dict.yaml / .scel / .txt");
        scanFolderBtn.setAllCaps(false);
        scanFolderBtn.setTextSize(13.5f);
        scanFolderBtn.setTextColor(theme.accent);
        GradientDrawable scanBg = new GradientDrawable();
        scanBg.setColor(theme.surface());
        scanBg.setCornerRadius(dp(11));
        scanBg.setStroke(dp(1), KeyboardTheme.blend(theme.background, theme.accent, 0.45f));
        scanFolderBtn.setBackground(scanBg);
        scanFolderBtn.setPadding(dp(14), dp(10), dp(14), dp(10));
        scanFolderBtn.setOnClickListener(v -> openFolderScanner());
        LinearLayout.LayoutParams scanLp = new LinearLayout.LayoutParams(-1, -2);
        scanLp.bottomMargin = dp(10);
        root.addView(scanFolderBtn, scanLp);

        scannedContainer = ImePanels.column(this);
        scannedContainer.setVisibility(View.GONE);
        root.addView(scannedContainer, new LinearLayout.LayoutParams(-1, -2));

        // Status / progress banner
        bannerBox = new LinearLayout(this);
        bannerBox.setOrientation(LinearLayout.HORIZONTAL);
        bannerBox.setGravity(Gravity.CENTER_VERTICAL);
        bannerBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bannerBg = new GradientDrawable();
        bannerBg.setColor(KeyboardTheme.blend(theme.background, theme.accent, theme.night ? 0.16f : 0.09f));
        bannerBg.setCornerRadius(dp(10));
        bannerBox.setBackground(bannerBg);
        progressBar = new ProgressBar(this);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        pbLp.rightMargin = dp(10);
        bannerBox.addView(progressBar, pbLp);
        bannerText = new TextView(this);
        bannerText.setTextSize(13);
        bannerText.setTextColor(theme.text());
        bannerBox.addView(bannerText, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
        bLp.bottomMargin = dp(10);
        bannerBox.setVisibility(View.GONE);
        root.addView(bannerBox, bLp);

        // Summary + Toggle-all row
        LinearLayout summaryRow = new LinearLayout(this);
        summaryRow.setOrientation(LinearLayout.HORIZONTAL);
        summaryRow.setGravity(Gravity.CENTER_VERTICAL);
        summaryRow.setPadding(dp(2), dp(4), dp(2), dp(8));
        summaryText = new TextView(this);
        summaryText.setTextSize(12.5f);
        summaryText.setTextColor(theme.muted());
        summaryRow.addView(summaryText, new LinearLayout.LayoutParams(0, -2, 1f));

        toggleAllBtn = new Button(this);
        toggleAllBtn.setAllCaps(false);
        toggleAllBtn.setTextSize(12.5f);
        toggleAllBtn.setTextColor(theme.accent);
        toggleAllBtn.setBackgroundColor(Color.TRANSPARENT);
        toggleAllBtn.setPadding(dp(8), dp(4), dp(4), dp(4));
        toggleAllBtn.setMinWidth(0);
        toggleAllBtn.setMinimumWidth(0);
        toggleAllBtn.setVisibility(View.GONE);
        toggleAllBtn.setOnClickListener(v -> onToggleAll());
        summaryRow.addView(toggleAllBtn, new LinearLayout.LayoutParams(-2, -2));
        root.addView(summaryRow, new LinearLayout.LayoutParams(-1, -2));

        // Pack cards list
        listContainer = ImePanels.column(this);
        root.addView(listContainer, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(theme.background);
        scroll.addView(root);
        setContentView(scroll);

        // Load metadata cleanly off UI thread, then handle any incoming share intent
        final Intent initialIntent = getIntent();
        worker.execute(() -> {
            store.load();
            runOnUiThread(() -> {
                renderPacks();
                handleIncomingIntent(initialIntent);
            });
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri uri = null;
        if (Intent.ACTION_SEND.equals(action)) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        } else if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        }
        if (uri != null) {
            // Clear action so orientation changes never re-import the same share
            intent.setAction(null);
            importFromUri(uri);
        }
    }

    private void openFilePicker() {
        if (busy) return;
        // Prefer ACTION_GET_CONTENT inside a chooser so OEM File Managers ("文件管理" / "下载")
        // appear directly — on Chinese ROMs they list .dict.yaml / .scel files that bare
        // DocumentsUI often hides under "最近". Include ACTION_OPEN_DOCUMENT pre-pointed at Download.
        Intent getContent = new Intent(Intent.ACTION_GET_CONTENT);
        getContent.addCategory(Intent.CATEGORY_OPENABLE);
        getContent.setType("*/*");
        getContent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);

        Intent openDoc = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        openDoc.addCategory(Intent.CATEGORY_OPENABLE);
        openDoc.setType("*/*");
        openDoc.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        if (Build.VERSION.SDK_INT >= 26) {
            openDoc.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                    Uri.parse("content://com.android.externalstorage.documents/document/primary:Download"));
        }

        Intent chooser = Intent.createChooser(getContent, "选择词库文件（可点文件管理找到 .dict.yaml）");
        chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{openDoc});
        try {
            startActivityForResult(chooser, REQ_PICK_FILE);
        } catch (Exception e) {
            try {
                startActivityForResult(openDoc, REQ_PICK_FILE);
            } catch (Exception ignored) {
                showBanner("未找到系统文件选择器，可直接从微信或文件管理分享词库到 MiniIME", false);
            }
        }
    }

    private void openFolderScanner() {
        if (busy) return;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        if (Build.VERSION.SDK_INT >= 26) {
            i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                    Uri.parse("content://com.android.externalstorage.documents/document/primary:Download"));
        }
        try {
            startActivityForResult(i, REQ_PICK_TREE);
        } catch (Exception e) {
            showBanner("当前系统不支持目录授权，可直接从文件管理分享 .dict.yaml 到 MiniIME", false);
        }
    }

    @Override
    protected void onActivityResult(int req, int resultCode, Intent data) {
        super.onActivityResult(req, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (req == REQ_PICK_FILE) {
            importFromUri(data.getData());
        } else if (req == REQ_PICK_TREE) {
            scanFolderTree(data.getData());
        }
    }

    private void scanFolderTree(final Uri treeUri) {
        if (busy || treeUri == null) return;
        busy = true;
        pickBtn.setEnabled(false);
        scanFolderBtn.setEnabled(false);
        showBanner("正在扫描所选目录中的 .dict.yaml / .scel / .txt 词库…", true);
        worker.execute(() -> {
            List<ScannedFile> found = new ArrayList<>();
            try {
                String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
                scanTreeDir(treeUri, rootDocId, 0, found);
                Collections.sort(found, (a, b) -> a.name.compareToIgnoreCase(b.name));
            } catch (Exception ignored) {
            }
            runOnUiThread(() -> {
                busy = false;
                pickBtn.setEnabled(true);
                scanFolderBtn.setEnabled(true);
                if (found.isEmpty()) {
                    scannedContainer.setVisibility(View.GONE);
                    showBanner("该目录下未找到 .dict.yaml / .scel / .txt / .tsv / .csv 词库文件", false);
                } else {
                    showBanner("扫描到 " + found.size() + " 个可导入词库文件，点击即可导入", false);
                    renderScannedFiles(found);
                }
            });
        });
    }

    private void scanTreeDir(Uri treeUri, String parentDocId, int depth, List<ScannedFile> out) {
        if (depth > 2 || out.size() >= 120) return;
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] proj = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
        };
        try (Cursor c = getContentResolver().query(childrenUri, proj, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext() && out.size() < 120) {
                String docId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0L : c.getLong(3);
                if (docId == null || name == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    scanTreeDir(treeUri, docId, depth + 1, out);
                } else if (isSupportedDictFileName(name)) {
                    Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    out.add(new ScannedFile(fileUri, name, size));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean isSupportedDictFileName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".dict.yaml") || lower.endsWith(".yaml") || lower.endsWith(".yml")
                || lower.endsWith(".scel") || lower.endsWith(".txt")
                || lower.endsWith(".tsv") || lower.endsWith(".csv");
    }

    private void renderScannedFiles(List<ScannedFile> files) {
        scannedContainer.removeAllViews();
        scannedContainer.setVisibility(View.VISIBLE);
        LinearLayout box = ImePanels.column(this);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surface());
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), KeyboardTheme.blend(theme.background, theme.accent, 0.35f));
        box.setBackground(bg);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("扫描到的词库文件（点选导入）");
        title.setTextSize(12.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(theme.accent);
        hdr.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        Button closeBtn = new Button(this);
        closeBtn.setText("收起");
        closeBtn.setAllCaps(false);
        closeBtn.setTextSize(12);
        closeBtn.setTextColor(theme.muted());
        closeBtn.setBackgroundColor(Color.TRANSPARENT);
        closeBtn.setMinWidth(0);
        closeBtn.setMinimumWidth(0);
        closeBtn.setPadding(dp(6), dp(2), dp(2), dp(2));
        closeBtn.setOnClickListener(v -> scannedContainer.setVisibility(View.GONE));
        hdr.addView(closeBtn, new LinearLayout.LayoutParams(-2, -2));
        box.addView(hdr, new LinearLayout.LayoutParams(-1, -2));

        for (final ScannedFile sf : files) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(7), 0, dp(7));
            TextView tv = new TextView(this);
            String sz = sf.size > 0 ? (" · " + formatSize(sf.size)) : "";
            tv.setText(sf.name + sz);
            tv.setTextSize(13.5f);
            tv.setTextColor(theme.text());
            row.addView(tv, new LinearLayout.LayoutParams(0, -2, 1f));

            Button imp = new Button(this);
            imp.setText("导入");
            imp.setAllCaps(false);
            imp.setTextSize(12.5f);
            imp.setTextColor(Color.WHITE);
            GradientDrawable impBg = new GradientDrawable();
            impBg.setColor(theme.accent);
            impBg.setCornerRadius(dp(8));
            imp.setBackground(impBg);
            imp.setMinWidth(0);
            imp.setMinimumWidth(0);
            imp.setPadding(dp(12), dp(5), dp(12), dp(5));
            imp.setOnClickListener(v -> importFromUri(sf.uri));
            row.addView(imp, new LinearLayout.LayoutParams(-2, -2));
            box.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(10);
        scannedContainer.addView(box, lp);
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        if (bytes >= 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return bytes + " B";
    }

    private void importFromUri(final Uri uri) {
        if (busy || uri == null) return;
        final String displayName = resolveDisplayName(uri);
        busy = true;
        pickBtn.setEnabled(false);
        showBanner("正在离线解析「" + displayName + "」…", true);

        worker.execute(() -> {
            Dict mainDict = ImeService.sharedDict();
            boolean loadedTemp = false;
            try {
                byte[] raw;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("无法读取该文件");
                    raw = DictImporter.readBounded(in);
                }
                if (mainDict == null || !mainDict.isLoaded()) {
                    mainDict = loadTempDict();
                    loadedTemp = true;
                }
                final ImportedLexicon.ImportOutcome outcome = store.importPack(raw, displayName, mainDict);
                ImeService.notifyImportedChanged();
                runOnUiThread(() -> {
                    busy = false;
                    pickBtn.setEnabled(true);
                    renderPacks();
                    showBanner(formatImportSummary(outcome), false);
                });
            } catch (final Exception e) {
                final String msg = e.getMessage() == null || e.getMessage().isEmpty()
                        ? "导入失败：文件格式不受支持或无法读取" : e.getMessage();
                runOnUiThread(() -> {
                    busy = false;
                    pickBtn.setEnabled(true);
                    showBanner("⚠ " + msg, false);
                });
            } finally {
                if (loadedTemp) mainDict = null;
            }
        });
    }

    private Dict loadTempDict() {
        Dict d = new Dict();
        try (InputStream in = AssetCodec.open(this, AppStrings.ASSET_DICT)) {
            d.load(in);
        } catch (Exception ignored) {
        }
        return d;
    }

    private String formatImportSummary(ImportedLexicon.ImportOutcome o) {
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.CHINA);
        StringBuilder sb = new StringBuilder();
        sb.append(o.autoDisabledDueToLimit ? "✓ 已保存「" : "✓ 已导入「")
                .append(o.pack.name).append("」")
                .append(nf.format(o.pack.entryCount)).append(" 条");
        boolean firstSkip = true;
        if (o.skippedExisting > 0) {
            sb.append("（跳过 ").append(nf.format(o.skippedExisting)).append(" 条主词库已有");
            firstSkip = false;
        }
        if (o.skippedDuplicate > 0) {
            sb.append(firstSkip ? "（跳过 " : "、").append(nf.format(o.skippedDuplicate)).append(" 条重复");
            firstSkip = false;
        }
        if (o.skippedInvalid > 0) {
            sb.append(firstSkip ? "（跳过 " : "、").append(nf.format(o.skippedInvalid)).append(" 条无效/单字");
            firstSkip = false;
        }
        if (o.skippedTruncated > 0) {
            sb.append(firstSkip ? "（跳过 " : "、").append(nf.format(o.skippedTruncated)).append(" 条超单包上限");
            firstSkip = false;
        }
        if (!firstSkip) sb.append("）");
        if (o.autoDisabledDueToLimit) {
            sb.append(" · 因当前生效词条将超 30 万上限，暂未自动启用；停用部分旧词包后即可勾选开启");
        }
        return sb.toString();
    }

    private void onToggleAll() {
        if (busy) return;
        List<ImportedLexicon.PackInfo> packs = store.listPacks();
        if (packs.isEmpty()) return;
        boolean anyEnabled = false;
        for (ImportedLexicon.PackInfo p : packs) {
            if (p.enabled) { anyEnabled = true; break; }
        }
        final boolean target = !anyEnabled;
        busy = true;
        worker.execute(() -> {
            ImportedLexicon.ToggleAllResult res = null;
            try {
                res = store.setAllEnabled(target);
                ImeService.notifyImportedChanged();
            } catch (Exception ignored) {
            }
            final ImportedLexicon.ToggleAllResult finalRes = res;
            runOnUiThread(() -> {
                busy = false;
                renderPacks();
                if (!target) {
                    showBanner("已停用全部导入词包（仅使用主词库，释放全部导入内存）", false);
                } else if (finalRes != null && finalRes.skippedPacks > 0) {
                    NumberFormat nf = NumberFormat.getIntegerInstance(Locale.CHINA);
                    showBanner("✓ 已启用 " + finalRes.enabledPacks + " 个词包（生效 "
                            + nf.format(finalRes.activeEntries) + " / 300,000 条），其余 "
                            + finalRes.skippedPacks + " 个因超出 30 万同时启用上限保持停用", false);
                } else {
                    showBanner("✓ 已启用全部导入词包", false);
                }
            });
        });
    }

    private void renderPacks() {
        listContainer.removeAllViews();
        List<ImportedLexicon.PackInfo> packs = store.listPacks();
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.CHINA);
        int enabledPacks = 0;
        int activeEntries = 0;
        int totalEntries = 0;
        for (ImportedLexicon.PackInfo p : packs) {
            totalEntries += p.entryCount;
            if (p.enabled) {
                enabledPacks++;
                activeEntries += p.entryCount;
            }
        }
        if (packs.isEmpty()) {
            summaryText.setText("暂未导入词包 · 同时启用上限 300,000 条（停用词包不占额度）");
        } else if (totalEntries > activeEntries) {
            summaryText.setText("已启用 " + enabledPacks + " / " + packs.size() + " 个词包 · 生效 "
                    + nf.format(activeEntries) + " / 300,000 条（总存量 " + nf.format(totalEntries) + " 条）");
        } else {
            summaryText.setText("已启用 " + enabledPacks + " / " + packs.size() + " 个词包 · 生效 "
                    + nf.format(activeEntries) + " / 300,000 条");
        }

        if (packs.isEmpty()) {
            toggleAllBtn.setVisibility(View.GONE);
            TextView empty = new TextView(this);
            empty.setText("导入方式：\n1. 点击上方按钮从手机文件里选择词库；\n2. 在微信、浏览器或文件管理里，把词库文件直接「分享」或「用其他应用打开」到 MiniIME。\n\n导入的词包可随时单独勾选启用、停用或删除，不影响原有常用词排序。");
            empty.setTextSize(13.5f);
            empty.setLineSpacing(dp(4), 1f);
            empty.setTextColor(theme.muted());
            empty.setPadding(dp(14), dp(16), dp(14), dp(16));
            GradientDrawable emptyBg = new GradientDrawable();
            emptyBg.setColor(cardBg());
            emptyBg.setCornerRadius(dp(12));
            empty.setBackground(emptyBg);
            listContainer.addView(empty, new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        toggleAllBtn.setVisibility(View.VISIBLE);
        toggleAllBtn.setText(enabledPacks > 0 ? "全部停用" : "全部启用");

        for (final ImportedLexicon.PackInfo pack : packs) {
            listContainer.addView(buildPackCard(pack, nf));
        }
    }

    private View buildPackCard(final ImportedLexicon.PackInfo pack, NumberFormat nf) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cardBg());
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), pack.enabled
                ? KeyboardTheme.blend(theme.background, theme.accent, 0.35f)
                : KeyboardTheme.blend(theme.background, theme.text(), 0.08f));
        card.setBackground(bg);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(-1, -2);
        cardLp.bottomMargin = dp(10);
        card.setLayoutParams(cardLp);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);

        TextView nameView = new TextView(this);
        nameView.setText(pack.name);
        nameView.setTextSize(15.5f);
        nameView.setTypeface(null, Typeface.BOLD);
        nameView.setTextColor(pack.enabled ? theme.text() : theme.muted());
        infoCol.addView(nameView, new LinearLayout.LayoutParams(-1, -2));

        String fmtLabel = pack.format.toUpperCase(Locale.ROOT);
        String freqLabel = pack.hasFreq ? "含词频" : "无词频";
        TextView metaView = new TextView(this);
        metaView.setText(fmtLabel + " · " + nf.format(pack.entryCount) + " 条 · " + freqLabel
                + (pack.enabled ? " · 已生效" : " · 已停用"));
        metaView.setTextSize(12);
        metaView.setTextColor(theme.muted());
        metaView.setPadding(0, dp(3), 0, 0);
        infoCol.addView(metaView, new LinearLayout.LayoutParams(-1, -2));
        header.addView(infoCol, new LinearLayout.LayoutParams(0, -2, 1f));

        final AnimatedSwitchView[] swRef = new AnimatedSwitchView[1];
        AnimatedSwitchView sw = new AnimatedSwitchView(this, theme, pack.enabled, checked -> {
            if (busy) {
                if (swRef[0] != null) swRef[0].setChecked(pack.enabled, false);
                return;
            }
            busy = true;
            worker.execute(() -> {
                String errMsg = null;
                try {
                    store.setPackEnabled(pack.id, checked);
                    ImeService.notifyImportedChanged();
                } catch (Exception e) {
                    errMsg = e.getMessage();
                }
                final String finalErr = errMsg;
                runOnUiThread(() -> {
                    busy = false;
                    renderPacks();
                    if (finalErr != null && !finalErr.isEmpty()) {
                        showBanner("⚠ " + finalErr, false);
                    }
                });
            });
        });
        swRef[0] = sw;
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(44), dp(26));
        swLp.leftMargin = dp(10);
        header.addView(sw, swLp);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // Subtle footer with Delete action
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        footer.setPadding(0, dp(6), 0, 0);

        Button delBtn = new Button(this);
        delBtn.setText("删除词包");
        delBtn.setAllCaps(false);
        delBtn.setTextSize(12);
        delBtn.setTextColor(theme.night ? 0xFFF87171 : 0xFFDC2626);
        delBtn.setBackgroundColor(Color.TRANSPARENT);
        delBtn.setPadding(dp(8), dp(2), 0, dp(2));
        delBtn.setMinWidth(0);
        delBtn.setMinimumWidth(0);
        delBtn.setMinHeight(0);
        delBtn.setMinimumHeight(0);
        delBtn.setOnClickListener(v -> confirmDelete(pack));
        footer.addView(delBtn, new LinearLayout.LayoutParams(-2, -2));
        card.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        return card;
    }

    private void confirmDelete(final ImportedLexicon.PackInfo pack) {
        if (busy) return;
        new AlertDialog.Builder(this)
                .setTitle("删除词包")
                .setMessage("确定删除「" + pack.name + "」？删除后将立即释放空间，主词库与已学会的词不受影响。")
                .setPositiveButton("删除", (d, w) -> {
                    busy = true;
                    worker.execute(() -> {
                        try {
                            store.deletePack(pack.id);
                            ImeService.notifyImportedChanged();
                        } catch (Exception ignored) {
                        }
                        runOnUiThread(() -> {
                            busy = false;
                            renderPacks();
                            showBanner("已删除「" + pack.name + "」", false);
                        });
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showBanner(String text, boolean loading) {
        bannerBox.setVisibility(View.VISIBLE);
        progressBar.setVisibility(loading ? View.VISIBLE : View.GONE);
        bannerText.setText(text);
    }

    private String resolveDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return (last != null && !last.trim().isEmpty()) ? last.trim() : "导入词包.txt";
    }

    private int cardBg() {
        return KeyboardTheme.blend(theme.background, theme.night ? Color.WHITE : Color.BLACK,
                theme.night ? 0.07f : 0.04f);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
