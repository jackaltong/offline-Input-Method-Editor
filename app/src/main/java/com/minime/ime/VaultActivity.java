package com.minime.ime;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.PersistableBundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Hidden fingerprint-protected encrypted local vault.
 *
 * Security invariants:
 *   - FLAG_SECURE prevents screenshots and recents preview; excluded from recents & non-exported.
 *   - Hardware-backed Android Keystore KEK gated by BiometricPrompt CryptoObject (BIOMETRIC_STRONG).
 *   - Leaving the activity (Return to IME / Home / app switch / screen off) wipes DEK & plaintext
 *     immediately and finishes, so every subsequent entry requires a fresh fingerprint scan.
 */
public final class VaultActivity extends Activity {

    private static final String KEYSTORE_PROVIDER = AppStrings.KEYSTORE_PROVIDER;
    private static final String KEY_ALIAS = AppStrings.VAULT_KEY_ALIAS;

    private KeyboardTheme theme;
    private VaultStore store;
    private byte[] dek;
    private final List<VaultStore.Record> records = new ArrayList<VaultStore.Record>();
    private final Set<String> revealedIds = new HashSet<String>();
    private String pendingDeleteId;
    private String searchQuery = "";
    private VaultStore.Record editingRecord;
    private boolean unlocked;
    private boolean authenticating;
    private CancellationSignal cancelSignal;

    private LinearLayout root;
    private LinearLayout listContainer;
    private TextView headerCount;
    private EditText searchBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        theme = KeyboardTheme.load(this);
        store = new VaultStore(getFilesDir());

        getWindow().setStatusBarColor(theme.background);
        getWindow().setNavigationBarColor(theme.background);
        if (Build.VERSION.SDK_INT >= 23 && theme.text() == 0xFF17232E) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.background);
        setContentView(root);

        showLockedPlaceholder("正在验证指纹…");
        startFingerprintAuth();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (unlocked) {
            // Immediately lock and wipe memory whenever user leaves vault or turns off screen.
            lockAndFinish();
        }
    }

    @Override
    protected void onDestroy() {
        if (cancelSignal != null) {
            cancelSignal.cancel();
            cancelSignal = null;
        }
        wipeMemory();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (unlocked && editingRecord != null) {
            editingRecord = null;
            renderListScreen();
            return;
        }
        lockAndFinish();
    }

    private void wipeMemory() {
        unlocked = false;
        VaultStore.wipe(dek);
        dek = null;
        for (VaultStore.Record r : records) r.clear();
        records.clear();
        revealedIds.clear();
        editingRecord = null;
        pendingDeleteId = null;
    }

    private void lockAndFinish() {
        wipeMemory();
        if (!isFinishing()) finish();
    }

    // --------------------------------------------------- biometric + keystore

    private void showLockedPlaceholder(String msg) {
        root.removeAllViews();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(24), dp(48), dp(24), dp(48));

        TextView icon = new TextView(this);
        icon.setText("🔒");
        icon.setTextSize(36);
        icon.setGravity(Gravity.CENTER);
        box.addView(icon);

        TextView label = new TextView(this);
        label.setText(msg);
        label.setTextSize(16);
        label.setTextColor(theme.text());
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(12), 0, dp(24));
        box.addView(label);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);
        Button retry = makeButton("重新验证指纹", () -> {
            if (!authenticating) startFingerprintAuth();
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, dp(44));
        rlp.setMargins(dp(6), 0, dp(6), 0);
        actions.addView(retry, rlp);

        Button back = makeButton("‹ 返回输入法", this::lockAndFinish);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, dp(44));
        blp.setMargins(dp(6), 0, dp(6), 0);
        actions.addView(back, blp);

        box.addView(actions);
        root.addView(box, new LinearLayout.LayoutParams(-1, -1));
    }

    private void startFingerprintAuth() {
        if (Build.VERSION.SDK_INT < 28) {
            Toast.makeText(this, "保险箱需要 Android 9.0 及以上指纹硬件支持", Toast.LENGTH_LONG).show();
            lockAndFinish();
            return;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            BiometricManager bm = getSystemService(BiometricManager.class);
            if (bm != null) {
                int can = Build.VERSION.SDK_INT >= 30
                        ? bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                        : bm.canAuthenticate();
                if (can != BiometricManager.BIOMETRIC_SUCCESS) {
                    String hint = can == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
                            ? "请先在系统设置中录入指纹后再使用保险箱"
                            : "当前设备不支持强指纹识别，无法开启保险箱";
                    Toast.makeText(this, hint, Toast.LENGTH_LONG).show();
                    lockAndFinish();
                    return;
                }
            }
        }
        final boolean initializing = !store.hasWrappedKey();
        Cipher cipher;
        try {
            SecretKey kek = getOrCreateKek();
            cipher = Cipher.getInstance(AppStrings.CIPHER_AES_GCM);
            if (initializing) {
                cipher.init(Cipher.ENCRYPT_MODE, kek);
            } else {
                byte[] iv = store.readWrappedKeyIv();
                cipher.init(Cipher.DECRYPT_MODE, kek, new GCMParameterSpec(128, iv));
            }
        } catch (KeyPermanentlyInvalidatedException e) {
            Toast.makeText(this, "系统指纹安全密钥已失效，无法解密旧保险箱数据", Toast.LENGTH_LONG).show();
            lockAndFinish();
            return;
        } catch (Exception e) {
            Toast.makeText(this, "无法初始化指纹安全环境：" + e.getMessage(), Toast.LENGTH_LONG).show();
            lockAndFinish();
            return;
        }

        authenticating = true;
        cancelSignal = new CancellationSignal();
        BiometricPrompt.Builder builder = new BiometricPrompt.Builder(this)
                .setTitle("指纹验证")
                .setSubtitle(initializing ? "首次启用加密保险箱" : "验证指纹以解锁本地保险箱")
                .setNegativeButton("返回输入法", getMainExecutor(), (dialog, which) -> {
                    authenticating = false;
                    lockAndFinish();
                });
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        }
        BiometricPrompt prompt = builder.build();
        prompt.authenticate(
                new BiometricPrompt.CryptoObject(cipher),
                cancelSignal,
                getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        authenticating = false;
                        try {
                            Cipher authed = result.getCryptoObject().getCipher();
                            if (initializing) {
                                dek = VaultStore.generateDek();
                                store.saveWrappedKey(authed, dek);
                                records.clear();
                                store.saveRecords(dek, records);
                            } else {
                                dek = store.unwrapKey(authed);
                                records.clear();
                                records.addAll(store.loadRecords(dek));
                                sortRecords();
                            }
                            unlocked = true;
                            renderListScreen();
                        } catch (Exception e) {
                            Toast.makeText(VaultActivity.this, "解密失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                            lockAndFinish();
                        }
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, CharSequence errString) {
                        authenticating = false;
                        if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED
                                || errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                            lockAndFinish();
                        } else {
                            showLockedPlaceholder("指纹验证未通过：" + errString);
                        }
                    }

                    @Override
                    public void onAuthenticationFailed() {
                        // System dialog stays open and lets user retry finger.
                    }
                });
    }

    private static SecretKey getOrCreateKek() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER);
        KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true);
        if (Build.VERSION.SDK_INT >= 30) {
            spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        } else {
            spec.setUserAuthenticationValidityDurationSeconds(-1);
        }
        if (Build.VERSION.SDK_INT >= 24) {
            spec.setInvalidatedByBiometricEnrollment(false);
        }
        kg.init(spec.build());
        return kg.generateKey();
    }

    // --------------------------------------------------------- list UI

    private void sortRecords() {
        Collections.sort(records, new Comparator<VaultStore.Record>() {
            @Override
            public int compare(VaultStore.Record a, VaultStore.Record b) {
                return Long.compare(b.updatedAt, a.updatedAt);
            }
        });
    }

    private void renderListScreen() {
        if (!unlocked) return;
        root.removeAllViews();
        root.setPadding(dp(12), dp(10), dp(12), dp(10));

        // Header: Return to IME | Title | + New
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(8));

        Button backBtn = makeButton("‹ 返回输入法", this::lockAndFinish);
        header.addView(backBtn, new LinearLayout.LayoutParams(-2, dp(42)));

        headerCount = new TextView(this);
        headerCount.setText("保险箱 (" + records.size() + ")");
        headerCount.setTextSize(17);
        headerCount.setTypeface(null, Typeface.BOLD);
        headerCount.setTextColor(theme.text());
        headerCount.setGravity(Gravity.CENTER);
        header.addView(headerCount, new LinearLayout.LayoutParams(0, -2, 1));

        Button addBtn = makeAccentButton("+ 新增", () -> {
            editingRecord = new VaultStore.Record();
            renderEditorScreen(true);
        });
        header.addView(addBtn, new LinearLayout.LayoutParams(-2, dp(42)));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // Search input
        searchBox = makeInput("搜索渠道 / 账号 / 提示词 / 备忘 / 自定义文本", false);
        searchBox.setSingleLine(true);
        searchBox.setText(searchQuery);
        searchBox.setSelection(searchQuery.length());
        searchBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) {
                searchQuery = s == null ? "" : s.toString();
                populateList();
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, 0, 0, dp(8));
        root.addView(searchBox, slp);

        TextView note = new TextView(this);
        note.setText("AES-256-GCM 本地硬件加密 · 退出自动锁定 · 复制不进剪贴板历史");
        note.setTextSize(12);
        note.setTextColor(theme.muted());
        note.setPadding(dp(4), 0, dp(4), dp(8));
        root.addView(note);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer, new LinearLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        populateList();
    }

    private void populateList() {
        if (listContainer == null) return;
        listContainer.removeAllViews();
        if (headerCount != null) headerCount.setText("保险箱 (" + records.size() + ")");

        int shown = 0;
        for (final VaultStore.Record r : records) {
            if (!r.matches(searchQuery)) continue;
            shown++;
            listContainer.addView(buildRecordCard(r));
        }
        if (shown == 0) {
            TextView empty = new TextView(this);
            empty.setText(records.isEmpty()
                    ? "暂无记录\n点击右上角「+ 新增」添加第一条加密记录\n（6 个字段任意填写至少 1 项即可保存）"
                    : "没有匹配的记录");
            empty.setTextSize(14);
            empty.setTextColor(theme.muted());
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(48), dp(16), dp(48));
            listContainer.addView(empty, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    private View buildRecordCard(final VaultStore.Record r) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surface());
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), KeyboardTheme.blend(theme.background, theme.accent, .22f));
        card.setBackground(bg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.setMargins(0, dp(4), 0, dp(4));
        card.setLayoutParams(clp);

        // Card header: title + Edit / Delete
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(r.displayTitle());
        title.setTextSize(16);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(theme.accent);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        Button editBtn = makeSmallButton("编辑", () -> {
            pendingDeleteId = null;
            editingRecord = r;
            renderEditorScreen(false);
        });
        top.addView(editBtn, smallBtnParams());

        boolean confirmDel = r.id.equals(pendingDeleteId);
        Button delBtn = makeSmallButton(confirmDel ? "确认删除" : "删除", () -> {
            if (!r.id.equals(pendingDeleteId)) {
                pendingDeleteId = r.id;
                populateList();
            } else {
                pendingDeleteId = null;
                r.clear();
                records.remove(r);
                persistRecords();
                populateList();
            }
        });
        if (confirmDel) delBtn.setTextColor(0xFFFF6B6B);
        top.addView(delBtn, smallBtnParams());
        card.addView(top);

        // Non-empty fields with one-tap sensitive copy (and reveal toggle for password)
        addFieldRow(card, "渠道", r.channel, false, r.id);
        addFieldRow(card, "账号", r.account, false, r.id);
        addFieldRow(card, "密码", r.password, true, r.id);
        addFieldRow(card, "提示词", r.hint, false, r.id);
        addFieldRow(card, "备忘", r.memo, false, r.id);
        addFieldRow(card, "自定义", r.customText, false, r.id);

        return card;
    }

    private void addFieldRow(LinearLayout card, final String label, final String value,
                             boolean isPassword, final String recordId) {
        if (value == null || value.trim().isEmpty()) return;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(2));

        TextView kView = new TextView(this);
        kView.setText(label);
        kView.setTextSize(12);
        kView.setTextColor(theme.muted());
        row.addView(kView, new LinearLayout.LayoutParams(dp(46), -2));

        final boolean revealed = !isPassword || revealedIds.contains(recordId);
        TextView vView = new TextView(this);
        vView.setText(revealed ? value : "••••••••");
        vView.setTextSize(14);
        vView.setTextColor(theme.text());
        row.addView(vView, new LinearLayout.LayoutParams(0, -2, 1));

        if (isPassword) {
            Button eye = makeSmallButton(revealed ? "隐藏" : "显示", () -> {
                if (revealedIds.contains(recordId)) revealedIds.remove(recordId);
                else revealedIds.add(recordId);
                populateList();
            });
            row.addView(eye, smallBtnParams());
        }

        Button copy = makeSmallButton("复制", () -> copySensitive(label, value));
        row.addView(copy, smallBtnParams());
        card.addView(row);
    }

    private void copySensitive(String label, String value) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null) return;
        ClipData clip = ClipData.newPlainText(label, value);
        if (Build.VERSION.SDK_INT >= 24) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
        }
        cm.setPrimaryClip(clip);
        Toast.makeText(this, "已复制「" + label + "」（敏感标记，不进剪贴板历史）", Toast.LENGTH_SHORT).show();
    }

    // -------------------------------------------------------- editor UI

    private void renderEditorScreen(final boolean isNew) {
        if (!unlocked || editingRecord == null) return;
        root.removeAllViews();
        root.setPadding(dp(12), dp(10), dp(12), dp(10));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(8));

        Button cancelBtn = makeButton("‹ 返回列表", () -> {
            editingRecord = null;
            renderListScreen();
        });
        header.addView(cancelBtn, new LinearLayout.LayoutParams(-2, dp(42)));

        TextView title = new TextView(this);
        title.setText(isNew ? "新增记录" : "编辑记录");
        title.setTextSize(17);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(theme.text());
        title.setGravity(Gravity.CENTER);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        final EditText[] fields = new EditText[6];
        Button saveBtn = makeAccentButton("保存", () -> {
            String ch = textOf(fields[0]);
            String ac = textOf(fields[1]);
            String pw = textOf(fields[2]);
            String hi = textOf(fields[3]);
            String me = textOf(fields[4]);
            String cu = textOf(fields[5]);
            VaultStore.Record candidate = new VaultStore.Record(
                    editingRecord.id, ch, ac, pw, hi, me, cu, System.currentTimeMillis());
            if (!candidate.hasAnyContent()) {
                Toast.makeText(this, "请至少填写 6 项中的任意 1 项", Toast.LENGTH_SHORT).show();
                return;
            }
            if (isNew) {
                records.add(0, candidate);
            } else {
                editingRecord.channel = candidate.channel;
                editingRecord.account = candidate.account;
                editingRecord.password = candidate.password;
                editingRecord.hint = candidate.hint;
                editingRecord.memo = candidate.memo;
                editingRecord.customText = candidate.customText;
                editingRecord.updatedAt = candidate.updatedAt;
            }
            sortRecords();
            if (persistRecords()) {
                editingRecord = null;
                renderListScreen();
            }
        });
        header.addView(saveBtn, new LinearLayout.LayoutParams(-2, dp(42)));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));

        TextView tip = new TextView(this);
        tip.setText("以下 6 项均为选填，至少填写其中任意 1 项即可加密保存");
        tip.setTextSize(12);
        tip.setTextColor(theme.muted());
        tip.setPadding(dp(4), 0, dp(4), dp(8));
        root.addView(tip);

        ScrollView scroll = new ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(0, 0, 0, dp(24));

        fields[0] = addEditorField(form, "渠道", "例如：微信 / 招商银行 / 公司邮箱", editingRecord.channel, false, false);
        fields[1] = addEditorField(form, "账号", "手机号 / 邮箱 / 用户名", editingRecord.account, false, false);
        fields[2] = addEditorField(form, "密码", "密码或 PIN（支持切换显示）", editingRecord.password, true, false);
        fields[3] = addEditorField(form, "提示词", "密码提示、安全问题或关键词", editingRecord.hint, false, false);
        fields[4] = addEditorField(form, "备忘", "备注信息（支持多行）", editingRecord.memo, false, true);
        fields[5] = addEditorField(form, "自定义文本", "任意私密文本、恢复码或笔记（支持多行）", editingRecord.customText, false, true);

        scroll.addView(form, new LinearLayout.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private EditText addEditorField(LinearLayout form, String label, String hint,
                                    String initial, boolean isPassword, boolean multiLine) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(13);
        tv.setTextColor(theme.muted());
        tv.setPadding(dp(4), dp(8), dp(4), dp(4));
        form.addView(tv);

        EditText et = makeInput(hint, isPassword);
        if (multiLine) {
            et.setSingleLine(false);
            et.setMinLines(2);
            et.setMaxLines(5);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setSingleLine(true);
        }
        et.setText(initial == null ? "" : initial);
        if (isPassword) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(et, new LinearLayout.LayoutParams(0, -2, 1));
            final boolean[] visible = {false};
            Button toggle = makeSmallButton("显示", () -> {});
            toggle.setOnClickListener(v -> {
                visible[0] = !visible[0];
                int sel = et.getSelectionEnd();
                et.setInputType(InputType.TYPE_CLASS_TEXT | (visible[0]
                        ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        : InputType.TYPE_TEXT_VARIATION_PASSWORD));
                if (sel >= 0) et.setSelection(Math.min(sel, et.length()));
                toggle.setText(visible[0] ? "隐藏" : "显示");
            });
            row.addView(toggle, smallBtnParams());
            form.addView(row, new LinearLayout.LayoutParams(-1, -2));
        } else {
            form.addView(et, new LinearLayout.LayoutParams(-1, -2));
        }
        return et;
    }

    private boolean persistRecords() {
        if (!unlocked || dek == null) return false;
        try {
            store.saveRecords(dek, records);
            return true;
        } catch (Exception e) {
            Toast.makeText(this, "加密保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    // --------------------------------------------------------- view helpers

    private static String textOf(EditText et) {
        return et == null || et.getText() == null ? "" : et.getText().toString();
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private EditText makeInput(String hint, boolean isPassword) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setTextSize(15);
        et.setTextColor(theme.text());
        et.setHintTextColor(theme.muted());
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (isPassword) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surface());
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), KeyboardTheme.blend(theme.background, theme.accent, .25f));
        et.setBackground(bg);
        return et;
    }

    private Button makeButton(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(theme.text());
        b.setStateListAnimator(null);
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.surface());
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), KeyboardTheme.blend(theme.background, theme.accent, .22f));
        b.setBackground(bg);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private Button makeAccentButton(String label, Runnable action) {
        Button b = makeButton(label, action);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(theme.accent);
        bg.setCornerRadius(dp(8));
        b.setBackground(bg);
        b.setTextColor(theme.accentText());
        return b;
    }

    private Button makeSmallButton(String label, Runnable action) {
        Button b = makeButton(label, action);
        b.setTextSize(12);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(30));
        b.setMinimumHeight(dp(30));
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        return b;
    }

    private LinearLayout.LayoutParams smallBtnParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(30));
        lp.setMargins(dp(6), 0, 0, 0);
        return lp;
    }
}
