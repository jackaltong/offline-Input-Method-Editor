package com.minime.ime;

import android.content.SharedPreferences;
import android.inputmethodservice.InputMethodService;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Minimal, network-free Chinese input method.
 *
 * The app declares no INTERNET permission at all, so even a compromised
 * dependency cannot phone home: socket creation fails at the platform level.
 *
 * Full pinyin and 9-key digit pinyin share one engine.
 * Fuzzy recall (zh/z, ch/c, sh/s, n/l, ang/an...) is always on as a fallback
 * rank. Frequent fuzzy words can outrank rare literal matches.
 */
public final class ImeService extends InputMethodService implements KeyboardView.Listener {

    private static final String TAG = "MiniIME";
    private static final String PREFS = "minime";
    private static final String KEY_NINE = "nine_key";
    private static final String KEY_AI_RERANK = "ai_rerank";
    private static final String KEY_FREQUENT_HINT = "frequent_hint_pulse";
    private static final String KEY_KEEP_SCREEN_ON = "keep_screen_on";
    private static final String KEY_SELECT_ON_MOVE = "select_on_move";
    private static final String KEY_AUTO_CAP = "english_auto_cap";
    private static final String KEY_ONE_HANDED = "one_handed_mode";
    private static final String KEY_SENIOR_CAPS = "senior_upper_26";
    private static final String KEY_EN_FONT = "english_font_style";

    private static volatile Dict activeSharedDict;
    private static volatile java.lang.ref.WeakReference<ImeService> activeInstance;

    static Dict sharedDict() {
        return activeSharedDict;
    }

    static void notifyImportedChanged() {
        java.lang.ref.WeakReference<ImeService> ref = activeInstance;
        ImeService svc = ref == null ? null : ref.get();
        if (svc != null) svc.reloadImportedAsync();
    }

    private final Dict dict = new Dict();
    private final BigramLm bigramLm = new BigramLm();
    private final CharTrigramLm charTrigramLm = new CharTrigramLm();
    private final PosLm posLm = new PosLm();
    private final NeuralReranker neuralReranker = new NeuralReranker();
    private final CompletionLexicon englishLexicon = new CompletionLexicon();
    private final CompletionLexicon mixedLexicon = new CompletionLexicon();
    private final CompletionLexicon stockLexicon = new CompletionLexicon();
    private final java.util.Map<String, CompletionLexicon.Entry> mixedCandidates = new java.util.HashMap<>();
    private final List<String> candidates = new ArrayList<>();
    private PinyinEngine engine;
    private UserLexicon userLexicon;
    private ImportedLexicon importedLexicon;
    private QuickReplyStore quickReplyStore;
    private ClipboardHistory clipboardHistory;
    private android.content.ClipboardManager clipboardManager;
    private android.content.ClipboardManager.OnPrimaryClipChangedListener clipboardListener;
    private android.widget.LinearLayout clipboardBody;
    private android.widget.LinearLayout quickReplyBody;
    private android.widget.TextView pasteHubBanner;
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable hidePasteHubBanner = () -> {
        if (pasteHubBanner != null) pasteHubBanner.setVisibility(View.GONE);
    };
    private String quickClipText;
    private String lastOfferedClipKey;
    private String lastCopiedOrCutText;

    private KeyboardView keyboardView;
    private DynamicSkinBackdropView panelSkinBackdrop;
    private android.widget.FrameLayout inputRoot;
    private View activePanel;
    private final List<String> lockedSyllables = new ArrayList<>();
    /** Explicit syllable boundaries in raw-key coordinates. */
    private final List<Integer> compositionBreaks = new ArrayList<>();
    private StringBuilder composing = new StringBuilder();
    private final List<T9Corrector.Tap> composingTaps = new ArrayList<>();
    /** Boundary in raw keys, independent of the host editor's cursor. */
    private int composingCursor;
    /** Text currently sitting in the editor's composing region. */
    private String composingShown = "";
    /** Digit ranges of the current 9-key pinyin chips. */
    private final List<int[]> syllableRanges = new ArrayList<>();
    private final List<String> syllableTexts = new ArrayList<>();
    private final List<PinyinEngine.Prefix> focusedCandidates = new ArrayList<>();
    private final java.util.Map<String, PinyinEngine.Prefix> partialCandidates = new java.util.HashMap<>();
    private String sideReading;
    private int focusedSyllable = -1;
    /** Next syllable to confirm, without committing any Chinese characters. */
    private int sequentialIndex = -1, confirmedCount;
    private String phraseText = "", phraseKey = "";
    private boolean chinese = true;
    private boolean secureField;
    private boolean englishSuggestions = true;
    private boolean autoCapEnabled = true;
    private int fieldAutoCapMode = EnglishAutoCap.MODE_SENTENCES;
    private boolean autoShiftManualOverride;
    private String englishPrefix = "";
    private long lastEnglishCommitMs;
    private int englishFontStyle = EnglishFontStyle.STYLE_DEFAULT;
    private int fieldFontBypassReason = EnglishFontStyle.BYPASS_NONE;
    private boolean fieldFontManualOverride;
    private boolean seniorUpper26;
    private boolean nineKey;
    private int oneHandedMode = OneHandedLayout.MODE_OFF;
    private int page;
    private int selectionAnchor = -1;
    private final EditUndoStack editUndoStack = new EditUndoStack();
    private int emojiCategory;
    private UndoSelection undo;
    private String lastCommittedWord = "";
    private final NextWordPredictor predictor = new NextWordPredictor();
    private boolean predictionMode;
    private char lastDeletedDigit;
    private long lastDeletedTimeMs;
    private static final class UndoSelection {
        String raw, inserted, before, after, phraseText, phraseKey, prevCommittedWord;
        List<String> locks;
        List<Integer> breaks;
        int cursor, composingCursor;
        boolean wasCorrection;
        boolean viaSpace;
        long committedAtMs;
        UserLexicon.LearnReceipt receipt;
    }
    private volatile boolean dictReady;
    private volatile boolean aiRerankEnabled = true;
    private volatile boolean frequentHintEnabled = true;
    private volatile boolean keepScreenOnEnabled = true;
    private volatile boolean selectOnMoveEnabled = false;
    private boolean imeWindowVisible;
    private boolean destroyed;
    /** Unresolved T9 keys survive a hide/show of the same editor, never a new editor. */
    private boolean resumeUnresolvedInput;

    @Override
    public void onCreate() {
        super.onCreate();
        if (!NeuralReranker.verifyAppIntegrity(getApplicationContext())) {
            stopSelf();
            return;
        }
        engine = new PinyinEngine(dict);
        userLexicon = new UserLexicon(getFilesDir());
        userLexicon.load();
        importedLexicon = new ImportedLexicon(getFilesDir());
        quickReplyStore = new QuickReplyStore(getFilesDir());
        quickReplyStore.load();
        engine.setUserLexicon(userLexicon);
        engine.setImportedLexicon(importedLexicon);
        predictor.setUserLexicon(userLexicon);
        activeInstance = new java.lang.ref.WeakReference<>(this);
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        nineKey = p.getBoolean(KEY_NINE, false);
        aiRerankEnabled = p.getBoolean(KEY_AI_RERANK, true);
        frequentHintEnabled = p.getBoolean(KEY_FREQUENT_HINT, true);
        keepScreenOnEnabled = p.getBoolean(KEY_KEEP_SCREEN_ON, true);
        selectOnMoveEnabled = p.getBoolean(KEY_SELECT_ON_MOVE, false);
        autoCapEnabled = p.getBoolean(KEY_AUTO_CAP, true);
        seniorUpper26 = p.getBoolean(KEY_SENIOR_CAPS, false);
        englishFontStyle = EnglishFontStyle.sanitize(p.getInt(KEY_EN_FONT, EnglishFontStyle.STYLE_DEFAULT));
        oneHandedMode = OneHandedLayout.sanitizeMode(p.getInt(KEY_ONE_HANDED, OneHandedLayout.MODE_OFF));
        startClipboardTracking();
        loadDictionaryAsync();
    }

    private void loadDictionaryAsync() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                // Independent assets: English and mixed input also work if the
                // large Chinese asset is unavailable.
                try (InputStream in = AssetCodec.open(ImeService.this, AppStrings.ASSET_ENGLISH)) {
                    englishLexicon.load(in);
                } catch (Exception e) { android.util.Log.w(TAG, "English load failed", e); }
                try (InputStream in = AssetCodec.open(ImeService.this, AppStrings.ASSET_MIXED)) {
                    mixedLexicon.load(in);
                } catch (Exception e) { android.util.Log.w(TAG, "Mixed load failed", e); }
                try (InputStream in = AssetCodec.open(ImeService.this, AppStrings.ASSET_STOCKS)) {
                    stockLexicon.load(in);
                } catch (Exception e) { android.util.Log.w(TAG, "Stock load failed", e); }
                try (InputStream in = AssetCodec.open(ImeService.this, AppStrings.ASSET_DICT)) {
                    dict.load(in);
                    dictReady = true;
                    activeSharedDict = dict;
                    android.util.Log.i(TAG, "dict loaded: " + dict.size() + " records in "
                            + (System.currentTimeMillis() - t0) + " ms");
                } catch (Exception e) {
                    dictReady = false;
                    android.util.Log.w(TAG, "dict load failed", e);
                }
                try {
                    if (importedLexicon != null) importedLexicon.load();
                } catch (Exception e) {
                    android.util.Log.w(TAG, "imported lexicon load failed", e);
                }
                try (InputStream in = AssetCodec.open(ImeService.this, AppStrings.ASSET_NEXT_PHRASES)) {
                    predictor.load(in);
                } catch (Exception e) {
                    android.util.Log.w(TAG, "Next-phrase load failed", e);
                }
                try (InputStream in = AssetCodec.open(ImeService.this, AppStrings.ASSET_BIGRAM)) {
                    long tb = System.currentTimeMillis();
                    bigramLm.load(in);
                    engine.setBigramLm(bigramLm);
                    predictor.setBigramLm(bigramLm);
                    android.util.Log.i(TAG, "bigram loaded: " + bigramLm.edgeCount() + " edges in "
                            + (System.currentTimeMillis() - tb) + " ms");
                } catch (Exception e) {
                    android.util.Log.w(TAG, "bigram load failed", e);
                }
                try (InputStream in = AssetCodec.open(ImeService.this, AppStrings.ASSET_CHAR_LM)) {
                    long tc = System.currentTimeMillis();
                    charTrigramLm.load(in);
                    engine.setCharTrigramLm(charTrigramLm);
                    android.util.Log.i(TAG, "charlm loaded: " + charTrigramLm.trigramCount()
                            + " trigrams in " + (System.currentTimeMillis() - tc) + " ms");
                } catch (Exception e) {
                    android.util.Log.w(TAG, "charlm load failed", e);
                }
                try (InputStream in = AssetCodec.open(ImeService.this, AppStrings.ASSET_POS_LM)) {
                    long tp = System.currentTimeMillis();
                    posLm.load(in);
                    engine.setPosLm(posLm);
                    android.util.Log.i(TAG, "poslm loaded: " + posLm.lexiconSize()
                            + " words in " + (System.currentTimeMillis() - tp) + " ms");
                } catch (Exception e) {
                    android.util.Log.w(TAG, "poslm load failed", e);
                }
                if (aiRerankEnabled) {
                    loadNeuralReranker();
                }
                new android.os.Handler(getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (!destroyed) refreshCandidates();
                    }
                });
            }
        }, "dict-loader").start();
    }

    private void loadNeuralReranker() {
        synchronized (neuralReranker) {
            if (!aiRerankEnabled || destroyed) return;
            if (neuralReranker.isLoaded()) {
                engine.setNeuralReranker(neuralReranker);
                predictor.setNeuralReranker(neuralReranker);
                return;
            }
            try (InputStream in = AssetCodec.open(this, AppStrings.ASSET_RERANKER)) {
                long tn = System.currentTimeMillis();
                neuralReranker.load(in);
                if (!aiRerankEnabled || destroyed) {
                    neuralReranker.close();
                    engine.setNeuralReranker(null);
                    predictor.setNeuralReranker(null);
                    return;
                }
                engine.setNeuralReranker(neuralReranker);
                predictor.setNeuralReranker(neuralReranker);
                android.util.Log.i(TAG, "reranker-4m loaded: native=" + neuralReranker.isNativeAccelerated()
                        + " neon=" + neuralReranker.hasNeon() + " in "
                        + (System.currentTimeMillis() - tn) + " ms");
            } catch (Exception e) {
                android.util.Log.w(TAG, "reranker-4m load failed", e);
            }
        }
    }

    private void onAiRerankChanged() {
        boolean enabled = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_AI_RERANK, true);
        aiRerankEnabled = enabled;
        if (!enabled) {
            engine.setNeuralReranker(null);
            predictor.setNeuralReranker(null);
            new Thread(() -> {
                synchronized (neuralReranker) {
                    if (!aiRerankEnabled || destroyed) neuralReranker.close();
                }
            }, "reranker-unload").start();
            refreshCandidates();
        } else if (neuralReranker.isLoaded()) {
            engine.setNeuralReranker(neuralReranker);
            predictor.setNeuralReranker(neuralReranker);
            refreshCandidates();
        } else {
            new Thread(() -> {
                loadNeuralReranker();
                new android.os.Handler(getMainLooper()).post(() -> {
                    if (!destroyed) refreshCandidates();
                });
            }, "reranker-loader").start();
        }
    }

    private void onFrequentHintChanged() {
        frequentHintEnabled = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_FREQUENT_HINT, true);
        if (keyboardView != null) keyboardView.setFrequentHintEnabled(frequentHintEnabled);
    }

    private void onKeepScreenOnChanged() {
        keepScreenOnEnabled = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_KEEP_SCREEN_ON, true);
        applyKeepScreenOn();
    }

    private void onSelectOnMoveChanged() {
        selectOnMoveEnabled = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_SELECT_ON_MOVE, false);
        selectionAnchor = -1;
    }

    private void onAutoCapChanged() {
        autoCapEnabled = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_AUTO_CAP, true);
        autoShiftManualOverride = false;
        if (!autoCapEnabled && keyboardView != null) {
            keyboardView.setAutoShift(0, false);
        } else {
            updateAutoShift(getCurrentInputConnection(), false);
        }
    }

    private void onSeniorUpper26Changed() {
        seniorUpper26 = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_SENIOR_CAPS, false);
        if (keyboardView != null) keyboardView.setSeniorUpper26(seniorUpper26);
    }

    private int effectiveEnglishFontStyle() {
        int reason = secureField ? EnglishFontStyle.BYPASS_PASSWORD : fieldFontBypassReason;
        return EnglishFontStyle.resolveEffectiveStyle(englishFontStyle, reason, fieldFontManualOverride);
    }

    private boolean isEnglishFontAutoBypassed() {
        return EnglishFontStyle.isFancy(englishFontStyle)
                && !secureField
                && fieldFontBypassReason != EnglishFontStyle.BYPASS_NONE
                && !fieldFontManualOverride;
    }

    private void syncKeyboardEnglishFont() {
        if (keyboardView == null) return;
        keyboardView.setEnglishFontState(effectiveEnglishFontStyle(),
                isEnglishFontAutoBypassed(), fieldFontBypassReason);
    }

    @Override
    public void onEnglishFontStyle(int style) {
        int next = EnglishFontStyle.sanitize(style);
        englishFontStyle = next;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_EN_FONT, next).apply();
        if (!secureField && fieldFontBypassReason != EnglishFontStyle.BYPASS_NONE) {
            fieldFontManualOverride = EnglishFontStyle.isFancy(next);
        } else {
            fieldFontManualOverride = false;
        }
        syncKeyboardEnglishFont();
        if (!chinese && !englishPrefix.isEmpty()) {
            publishEnglishCandidates(englishPrefix);
        }
    }

    @Override public void onShiftManualChange(int newShift) {
        autoShiftManualOverride = true;
    }

    /** Synchronizes visual single-shot Shift with sentence/line boundaries in English mode. */
    private void updateAutoShift(InputConnection ic, boolean respectOverride) {
        if (chinese || page != KeyboardView.PAGE_LETTERS || keyboardView == null) return;
        if (!autoCapEnabled || fieldAutoCapMode == EnglishAutoCap.MODE_OFF) return;
        if (respectOverride && autoShiftManualOverride) return;
        if (fieldAutoCapMode == EnglishAutoCap.MODE_CHARACTERS) {
            keyboardView.setAutoShift(2, true);
            return;
        }
        boolean shouldCap;
        CharSequence before = (ic == null) ? null : ic.getTextBeforeCursor(40, 0);
        if (before != null) {
            String decoded = EnglishFontStyle.decodeToAscii(before);
            shouldCap = EnglishAutoCap.shouldCapitalize(decoded, fieldAutoCapMode);
        } else if (ic != null) {
            int req = fieldAutoCapMode == EnglishAutoCap.MODE_WORDS
                    ? InputType.TYPE_TEXT_FLAG_CAP_WORDS : InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
            shouldCap = ic.getCursorCapsMode(req) != 0;
        } else {
            shouldCap = false;
        }
        keyboardView.setAutoShift(shouldCap ? 1 : 0, false);
    }

    /** Keeps screen awake while IME is actively shown when enabled; releases immediately when hidden or disabled. */
    private void applyKeepScreenOn() {
        boolean active = keepScreenOnEnabled && imeWindowVisible && !destroyed;
        if (inputRoot != null) inputRoot.setKeepScreenOn(active);
        if (keyboardView != null) keyboardView.setKeepScreenOn(active);
        if (getWindow() != null && getWindow().getWindow() != null) {
            if (active) {
                getWindow().getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                getWindow().getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        }
    }

    @Override
    public View onCreateInputView() {
        startClipboardTracking();
        keyboardView = new KeyboardView(this);
        keyboardView.setListener(this);
        keyboardView.setNineKey(nineKey);
        keyboardView.setChineseMode(chinese);
        keyboardView.setPage(page);
        keyboardView.setOneHandedMode(oneHandedMode, false);
        keyboardView.setSeniorUpper26(seniorUpper26);
        syncKeyboardEnglishFont();
        keyboardView.setFrequentHintEnabled(frequentHintEnabled);
        inputRoot = new android.widget.FrameLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                keyboardView.measure(widthSpec, heightSpec);
                // MATCH_PARENT overlays otherwise expand a WRAP_CONTENT IME
                // to their scroll content height during FrameLayout's first pass.
                super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(
                        keyboardView.getMeasuredHeight(), View.MeasureSpec.EXACTLY));
            }
        };
        panelSkinBackdrop = new DynamicSkinBackdropView(this, keyboardView.dynamicSkin());
        panelSkinBackdrop.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams skinLp = new android.widget.FrameLayout.LayoutParams(-1, -1);
        skinLp.topMargin = keyboardView.floatingHeight();
        inputRoot.addView(panelSkinBackdrop, skinLp);
        inputRoot.addView(keyboardView, new android.widget.FrameLayout.LayoutParams(-1, -2));
        inputRoot.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        if (getWindow() != null && getWindow().getWindow() != null) {
            getWindow().getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                    android.graphics.Color.TRANSPARENT));
        }
        applyKeyboardTheme(KeyboardTheme.load(this));
        refreshCandidates();
        return inputRoot;
    }

    @Override public void onComputeInsets(Insets outInsets) {
        super.onComputeInsets(outInsets);
        if (keyboardView == null) return;
        int[] location = new int[2]; keyboardView.getLocationInWindow(location);
        int bodyTop = location[1] + keyboardView.floatingHeight();
        outInsets.contentTopInsets = bodyTop;
        outInsets.visibleTopInsets = bodyTop;
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
        int touchTop = activePanel == null && keyboardView.hasFloatingComposition() ? location[1] : bodyTop;
        outInsets.touchableRegion.set(location[0], touchTop,
                location[0] + keyboardView.getWidth(), location[1] + keyboardView.getHeight());
    }

    @Override
    public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        resumeUnresolvedInput = false;
        finishEnglishPreview();
        secureField = isPasswordField(info);
        if (!restarting) fieldFontManualOverride = false;
        undo = null;
        lastCommittedWord = "";
        lastDeletedDigit = 0;
        selectionAnchor = -1;
        editUndoStack.clear();
        configureField(info);
        if (engine != null) {
            engine.setUserLexicon(secureField ? null : userLexicon);
            engine.setCorrectionEnabled(!secureField);
            engine.setContextWord(null);
            engine.setContextText(null);
            engine.setLandscape(isLandscape());
        }
        predictor.setUserLexicon(secureField ? null : userLexicon);
        predictionMode = false;
        englishPrefix = "";
        clearRaw();
        composingShown = "";
        candidates.clear();
        syllableRanges.clear();
        lockedSyllables.clear();
        resetPicker();
        phraseText = phraseKey = "";
        closePanel();
        captureClipboard(false);
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        boolean resume = resumeUnresolvedInput;
        resumeUnresolvedInput = false;
        finishEnglishPreview();
        undo = null;
        selectionAnchor = -1;
        secureField = isPasswordField(info);
        if (!restarting) fieldFontManualOverride = false;
        configureField(info);
        reloadImportedAsync();
        if (!resume) {
            predictionMode = false;
            englishPrefix = "";
            clearRaw();
            composingShown = "";
            candidates.clear();
            lockedSyllables.clear();
            resetPicker();
            phraseText = phraseKey = "";
        }
        closePanel();
        if (keyboardView != null) {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            frequentHintEnabled = sp.getBoolean(KEY_FREQUENT_HINT, true);
            keepScreenOnEnabled = sp.getBoolean(KEY_KEEP_SCREEN_ON, true);
            selectOnMoveEnabled = sp.getBoolean(KEY_SELECT_ON_MOVE, false);
            autoCapEnabled = sp.getBoolean(KEY_AUTO_CAP, true);
            autoShiftManualOverride = false;
            if (secureField) editUndoStack.clear();
            imeWindowVisible = true;
            applyKeepScreenOn();
            applyKeyboardTheme(KeyboardTheme.load(this));
            keyboardView.reloadBackground();
            keyboardView.setSecure(secureField);
            syncKeyboardEnglishFont();
            keyboardView.setNineKey(nineKey);
            keyboardView.setChineseMode(chinese);
            keyboardView.setPage(page);
            keyboardView.setFrequentHintEnabled(frequentHintEnabled);
            keyboardView.setPredictionMode(false);
            keyboardView.setFrequentCandidates(Collections.<String>emptySet());
            keyboardView.setComposing("");
            keyboardView.setCandidates(candidates);
            keyboardView.setSyllables(null);
            if (resume) {
                dismissQuickClip();
                refreshCandidates();
            } else {
                startClipboardTracking();
                captureClipboard(false);
                refreshQuickClipOffer();
            }
            updateAutoShift(getCurrentInputConnection(), false);
        }
    }

    @Override
    public void onWindowShown() {
        super.onWindowShown();
        imeWindowVisible = true;
        applyKeepScreenOn();
    }

    @Override
    public void onWindowHidden() {
        imeWindowVisible = false;
        applyKeepScreenOn();
        super.onWindowHidden();
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        imeWindowVisible = false;
        applyKeepScreenOn();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onFinishInput() {
        imeWindowVisible = false;
        applyKeepScreenOn();
        dismissQuickClip();
        resumeUnresolvedInput = false;
        finishEnglishPreview();
        super.onFinishInput();
        undo = null;
        predictionMode = false;
        englishPrefix = "";
        selectionAnchor = -1;
        clearRaw();
        composingShown = "";
        candidates.clear();
        syllableRanges.clear();
        lockedSyllables.clear();
        resetPicker();
        phraseText = phraseKey = "";
        closePanel();
        if (userLexicon != null) {
            userLexicon.flushAsync();
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        imeWindowVisible = false;
        applyKeepScreenOn();
        mainHandler.removeCallbacks(hidePasteHubBanner);
        if (clipboardManager != null && clipboardListener != null)
            clipboardManager.removePrimaryClipChangedListener(clipboardListener);
        clipboardBody = null;
        quickReplyBody = null;
        pasteHubBanner = null;
        // Final lifecycle barrier: a replacement service must load the latest
        // history. Ordinary field switches save in the background above.
        if (userLexicon != null) userLexicon.flush();
        if (engine != null) engine.setNeuralReranker(null);
        predictor.setNeuralReranker(null);
        neuralReranker.close();
        super.onDestroy();
    }

    private static boolean isPasswordField(EditorInfo info) {
        if (info == null) {
            return false;
        }
        int type = info.inputType;
        int variation = type & InputType.TYPE_MASK_VARIATION;
        int cls = type & InputType.TYPE_MASK_CLASS;
        if (cls == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        if (cls == InputType.TYPE_CLASS_NUMBER) {
            return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
        return false;
    }

    private void finishEnglishPreview() {
        englishPrefix = "";
    }

    private void clearEnglishSuggestions() {
        if (englishPrefix.isEmpty() && (chinese || candidates.isEmpty())) return;
        englishPrefix = "";
        if (!chinese) {
            candidates.clear();
            if (keyboardView != null) {
                keyboardView.setPredictionMode(false);
                keyboardView.setFrequentCandidates(Collections.<String>emptySet());
                keyboardView.setComposing("");
                keyboardView.setCandidates(candidates);
                keyboardView.setPartialCandidates(Collections.<String>emptySet());
            }
        }
    }

    private void refreshEnglishSuggestions(InputConnection ic, String optimisticPrefix) {
        if (chinese || page != KeyboardView.PAGE_LETTERS || !englishSuggestions || secureField || ic == null) {
            clearEnglishSuggestions();
            return;
        }
        CharSequence rawBefore = ic.getTextBeforeCursor(64, 0);
        String decodedBefore = rawBefore == null ? "" : EnglishFontStyle.decodeToAscii(rawBefore);
        String prefix;
        if (optimisticPrefix != null && !optimisticPrefix.isEmpty()) {
            // If editor already flushed the typed text, honor delimiter suppression (@qq, .com, a1b)
            // and extend to any preceding word letters; if IPC hasn't flushed yet, keep optimisticPrefix.
            if (!decodedBefore.isEmpty() && decodedBefore.endsWith(optimisticPrefix)) {
                prefix = CompletionLexicon.extractEnglishPrefix(decodedBefore);
            } else if (!decodedBefore.isEmpty() && optimisticPrefix.length() >= 2
                    && decodedBefore.endsWith(optimisticPrefix.substring(0, optimisticPrefix.length() - 1))) {
                String probe = decodedBefore + optimisticPrefix.charAt(optimisticPrefix.length() - 1);
                prefix = CompletionLexicon.extractEnglishPrefix(probe);
            } else {
                prefix = optimisticPrefix;
            }
        } else {
            prefix = CompletionLexicon.extractEnglishPrefix(decodedBefore);
        }
        publishEnglishCandidates(prefix);
    }

    private void publishEnglishCandidates(String prefix) {
        englishPrefix = prefix == null ? "" : prefix;
        candidates.clear();
        partialCandidates.clear();
        mixedCandidates.clear();
        if (!englishPrefix.isEmpty()) {
            List<String> rawCands = englishLexicon.english(englishPrefix, 40);
            int activeFont = effectiveEnglishFontStyle();
            if (EnglishFontStyle.isFancy(activeFont)) {
                for (String w : rawCands) {
                    candidates.add(EnglishFontStyle.encode(w, activeFont));
                }
            } else {
                candidates.addAll(rawCands);
            }
        }
        if (keyboardView != null) {
            keyboardView.setPredictionMode(false);
            keyboardView.setFrequentCandidates(Collections.<String>emptySet());
            keyboardView.setComposing("");
            keyboardView.setCandidates(candidates);
            keyboardView.setPartialCandidates(Collections.<String>emptySet());
            keyboardView.setSyllables(null);
            keyboardView.setReadings(null, -1, 0, null);
            keyboardView.setSideReadings(null, null, "");
        }
    }

    // ------------------------------------------------------------------ keys

    private void configureField(EditorInfo info) {
        int cls = info == null ? 0 : info.inputType & InputType.TYPE_MASK_CLASS;
        int variation = info == null ? 0 : info.inputType & InputType.TYPE_MASK_VARIATION;
        // Many chat/search apps (e.g. WeChat) set TYPE_TEXT_FLAG_NO_SUGGESTIONS solely to suppress
        // red spellcheck underlines; keep offline English word completion active except on sensitive
        // or literal-token fields (passwords, emails, URLs, numeric/phone inputs).
        englishSuggestions = !secureField
                && cls != InputType.TYPE_CLASS_NUMBER
                && cls != InputType.TYPE_CLASS_PHONE
                && cls != InputType.TYPE_CLASS_DATETIME
                && !(cls == InputType.TYPE_CLASS_TEXT && (
                    variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                    || variation == InputType.TYPE_TEXT_VARIATION_URI
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
        page = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
                || cls == InputType.TYPE_CLASS_DATETIME
                ? KeyboardView.PAGE_NUMBERS : KeyboardView.PAGE_LETTERS;
        if (secureField || cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
                || cls == InputType.TYPE_CLASS_DATETIME) {
            fieldAutoCapMode = EnglishAutoCap.MODE_OFF;
        } else if (cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                || variation == InputType.TYPE_TEXT_VARIATION_URI
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_FILTER)) {
            fieldAutoCapMode = EnglishAutoCap.MODE_OFF;
        } else if (info != null && (info.inputType & InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0) {
            fieldAutoCapMode = EnglishAutoCap.MODE_CHARACTERS;
        } else if (info != null && (info.inputType & InputType.TYPE_TEXT_FLAG_CAP_WORDS) != 0) {
            fieldAutoCapMode = EnglishAutoCap.MODE_WORDS;
        } else {
            fieldAutoCapMode = EnglishAutoCap.MODE_SENTENCES;
        }
        fieldFontBypassReason = (info == null)
                ? EnglishFontStyle.BYPASS_NONE
                : EnglishFontStyle.classifyFieldBypass(info.inputType, info.imeOptions, info.hintText, info.fieldName);
        if (secureField) fieldFontBypassReason = EnglishFontStyle.BYPASS_PASSWORD;
        if (keyboardView != null) {
            keyboardView.setPage(page);
            syncKeyboardEnglishFont();
        }
    }

    @Override
    public void onT9Tap(char digit, float nx, float ny, long timeMs) {
        insertChar(digit, new T9Corrector.Tap(digit, nx, ny, timeMs));
    }

    @Override
    public void onChar(char c) {
        insertChar(c, new T9Corrector.Tap(c, Float.NaN, Float.NaN, 0L));
    }

    private void insertChar(char c, T9Corrector.Tap tap) {
        dismissQuickClip();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        undo = null;
        if (!chinese) {
            // English mode commits every literal character directly (never calling
            // setComposingText) so editors that strip or ignore composing spans
            // (WebView, email/login inputs, custom TextWatchers) can NEVER duplicate
            // characters such as "@qq" -> "qqq" or ".com" -> ".ccocom".
            CharSequence prevSel = secureField ? null : ic.getSelectedText(0);
            int activeFont = (page == KeyboardView.PAGE_LETTERS)
                    ? effectiveEnglishFontStyle() : EnglishFontStyle.STYLE_DEFAULT;
            String chStr = EnglishFontStyle.encodeChar(c, activeFont);
            ic.commitText(chStr, 1);
            lastEnglishCommitMs = android.os.SystemClock.uptimeMillis();
            if (!secureField) {
                editUndoStack.recordReplace(prevSel == null ? "" : prevSel.toString(), chStr);
            }
            clearLastCommittedWord();
            boolean isWordChar = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '\'' || c == '’';
            if (page == KeyboardView.PAGE_LETTERS && englishSuggestions && !secureField && isWordChar) {
                String optimistic = (englishPrefix.length() < 38) ? (englishPrefix + c) : String.valueOf(c);
                refreshEnglishSuggestions(ic, optimistic);
            } else {
                clearEnglishSuggestions();
            }
            autoShiftManualOverride = false;
            updateAutoShift(ic, false);
            return;
        }
        if (page != KeyboardView.PAGE_LETTERS) {
            // literal text: letters, digits and the punctuation keys
            commitLiteral(ic, String.valueOf(c));
            return;
        }
        if (!(c >= 'a' && c <= 'z') && !(c >= '0' && c <= '9')) {
            commitLiteral(ic, String.valueOf(c));
            return;
        }
        if (c >= '0' && c <= '9') {
            if (!nineKey) {
                commitLiteral(ic, String.valueOf(c));
                return;
            }
            if (c == '0') {
                // 9-key convention: 0 acts as space / select first candidate
                onSpace();
                return;
            }
            if (c == '1') {
                onSegment();
                return;
            }
        }
        if (c < '0' || c > '9') {
            if (c < 'a' || c > 'z') {
                return;
            }
        }
        if (composing.length() >= 40) {
            return;
        }
        if (composingCursor < composing.length()) trimLocksFrom(composingCursor);
        for (int i = 0; i < compositionBreaks.size(); i++)
            if (compositionBreaks.get(i) > composingCursor)
                compositionBreaks.set(i, compositionBreaks.get(i) + 1);
        int insertAt = composingCursor;
        composing.insert(composingCursor++, c);
        if (nineKey && !secureField && userLexicon != null && c >= '2' && c <= '9'
                && lastDeletedDigit >= '2' && lastDeletedDigit <= '9' && lastDeletedDigit != c
                && System.currentTimeMillis() - lastDeletedTimeMs <= 2000L
                && T9Corrector.isNeighbour(lastDeletedDigit, c)) {
            userLexicon.learnErrorPair(lastDeletedDigit, c);
        }
        lastDeletedDigit = 0;
        if (nineKey && composingTaps.size() == composing.length() - 1) {
            composingTaps.add(insertAt, tap);
        } else {
            composingTaps.clear();
        }
        resetPicker();
        updateComposing(ic);
    }

    @Override
    public void onBackspace() {
        dismissQuickClip();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            undo = null;
            return;
        }
        // Plan B one-tap undo: only when user blind-committed a T9 auto-correction
        // via Space and hits backspace within 2 seconds (never after explicit finger tap or pause).
        if (composing.length() == 0 && undo != null
                && EditUndoStack.shouldRestoreOnBackspace(
                        undo.wasCorrection, undo.viaSpace, undo.committedAtMs,
                        android.os.SystemClock.uptimeMillis())) {
            String rejectedRaw = undo.raw;
            String rejectedWord = undo.inserted;
            if (restoreSelection()) {
                if (!secureField && userLexicon != null) {
                    userLexicon.rejectCorrection(rejectedRaw, rejectedWord);
                }
                return;
            }
        }
        undo = null;
        if (composing.length() > 0) {
            if (composingCursor == 0) return;
            resetPicker();
            if (compositionBreaks.remove(Integer.valueOf(composingCursor))) {
                lockedSyllables.clear();
                updateComposing(ic);
                return;
            }
            char deleted = composing.charAt(--composingCursor);
            composing.deleteCharAt(composingCursor);
            trimLocksFrom(composingCursor);
            if (nineKey && deleted >= '2' && deleted <= '9') {
                lastDeletedDigit = deleted;
                lastDeletedTimeMs = System.currentTimeMillis();
            } else {
                lastDeletedDigit = 0;
            }
            if (composingCursor < composingTaps.size()) composingTaps.remove(composingCursor);
            else composingTaps.clear();
            for (int i = compositionBreaks.size() - 1; i >= 0; i--) {
                int boundary = compositionBreaks.get(i);
                if (boundary > composingCursor) compositionBreaks.set(i, boundary - 1);
                if (compositionBreaks.get(i) == 0) compositionBreaks.remove(i);
            }
            trimLocks();
            updateComposing(ic);
            return;
        }
        clearPredictions();
        clearLastCommittedWord();
        if (!chinese && !englishPrefix.isEmpty()) {
            CharSequence selected = ic.getSelectedText(0);
            if (selected == null || selected.length() == 0) {
                CharSequence before = ic.getTextBeforeCursor(Math.max(8, englishPrefix.length() * 2 + 4), 0);
                if (before != null && before.length() > 0) {
                    int delUnits = Character.charCount(Character.codePointBefore(before, before.length()));
                    String delCh = before.subSequence(before.length() - delUnits, before.length()).toString();
                    ic.deleteSurroundingText(delUnits, 0);
                    lastEnglishCommitMs = android.os.SystemClock.uptimeMillis();
                    if (!secureField) editUndoStack.recordDelete(delCh);
                    String nextPref = englishPrefix.length() > 1
                            ? englishPrefix.substring(0, englishPrefix.length() - 1) : "";
                    if (nextPref.isEmpty()) clearEnglishSuggestions();
                    else refreshEnglishSuggestions(ic, nextPref);
                    autoShiftManualOverride = false;
                    updateAutoShift(ic, false);
                    return;
                }
            }
            clearEnglishSuggestions();
        }
        if (!secureField) {
            CharSequence sel = ic.getSelectedText(0);
            if (sel != null && sel.length() > 0) {
                editUndoStack.recordDelete(sel.toString());
            } else {
                CharSequence before = ic.getTextBeforeCursor(16, 0);
                if (before != null && before.length() > 0) {
                    int cnt = EmojiCatalog.trailingLength(before);
                    if (cnt == 0) cnt = Character.charCount(Character.codePointBefore(before, before.length()));
                    editUndoStack.recordDelete(before.subSequence(before.length() - cnt, before.length()).toString());
                }
            }
        }
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
        if (!chinese) {
            autoShiftManualOverride = false;
            mainHandler.post(() -> updateAutoShift(getCurrentInputConnection(), false));
        }
    }

    @Override
    public void onSpace() {
        dismissQuickClip();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (!chinese) {
            clearEnglishSuggestions();
            commitLiteral(ic, " ");
            autoShiftManualOverride = false;
            updateAutoShift(ic, false);
            return;
        }
        if (!candidates.isEmpty() && !predictionMode) {
            commitCandidate(0, true, true);
        } else if (composing.length() > 0) {
            if (!nineKey) commitText(ic, withBreaks(composing.toString()));
        } else {
            clearPredictions();
            clearLastCommittedWord();
            commitText(ic, " ");
        }
    }

    @Override
    public void onEnter() {
        dismissQuickClip();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (!chinese) {
            clearEnglishSuggestions();
            commitPending(ic);
        }
        if (composing.length() > 0) {
            if (nineKey) {
                String topKey = engine == null ? null : engine.lastTopKey();
                List<String> cells = Syllables.editingCells(composing.toString(), syllableTexts, sideReading,
                        topKey, false, null);
                StringBuilder pinyin = new StringBuilder();
                for (String cell : cells) {
                    if (cell.length() != 1 || cell.charAt(0) < 'a' || cell.charAt(0) > 'z') return;
                    pinyin.append(cell);
                }
                commitText(ic, withBreaks(pinyin.toString()));
            } else {
                commitText(ic, withBreaks(composing.toString()));
            }
            return;
        }
        clearPredictions();
        EditorInfo info = getCurrentInputEditorInfo();
        undo = null;
        int action = info == null ? EditorInfo.IME_ACTION_NONE
                : info.imeOptions & EditorInfo.IME_MASK_ACTION;
        if (info != null && (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0
                && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action);
        } else {
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
            if (!chinese) {
                autoShiftManualOverride = false;
                mainHandler.post(() -> updateAutoShift(getCurrentInputConnection(), false));
            }
        }
    }

    @Override
    public void onModeToggle() {
        InputConnection ic = getCurrentInputConnection();
        if (composing.length() > 0 && ic != null) {
            commitPending(ic);
        }
        clearEnglishSuggestions();
        clearPredictions();
        chinese = !chinese;
        undo = null;
        page = KeyboardView.PAGE_LETTERS;
        composingShown = "";
        if (keyboardView != null) {
            keyboardView.setChineseMode(chinese);
            keyboardView.setPage(page);
            keyboardView.setComposing("");
            keyboardView.setCandidates(candidates);
            keyboardView.setSyllables(null);
        }
        autoShiftManualOverride = false;
        updateAutoShift(getCurrentInputConnection(), false);
    }

    @Override
    public void onLayoutToggle() {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) commitPending(ic);
        nineKey = !nineKey;
        undo = null;
        clearRaw();
        clearComposing(getCurrentInputConnection());
        candidates.clear();
        saveFlags();
        if (keyboardView != null) {
            keyboardView.setNineKey(nineKey);
            keyboardView.setComposing("");
            keyboardView.setCandidates(candidates);
        }
        refreshCandidates();
    }

    @Override public void onPage(int value) {
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) commitPending(ic);
        clearPredictions();
        undo = null;
        page = value;
        if (keyboardView != null) keyboardView.setPage(page);
        if (!chinese && page == KeyboardView.PAGE_LETTERS) {
            autoShiftManualOverride = false;
            updateAutoShift(getCurrentInputConnection(), false);
        }
    }

    @Override
    public void onCandidate(int index) {
        commitCandidate(index, true, false);
    }

    @Override
    public void onCandidateDelete(int index, String word) {
        if (word == null || word.isEmpty() || userLexicon == null) return;
        String clean = predictionMode ? NextWordPredictor.stripLeadingPunct(word) : word;
        if (clean.isEmpty()) clean = word;
        userLexicon.deleteCandidate(clean);
        userLexicon.flushAsync();
        if (predictionMode && composing.length() == 0) {
            showNextWordPredictions();
        } else {
            refreshCandidates();
        }
    }

    @Override
    public void onDigitLongPress(char digit) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        commitLiteral(ic, String.valueOf(digit));
    }

    @Override
    public void onSyllableTap(int index) {
        undo = null;
        if (index < 0 || index >= syllableRanges.size() || composing.length() == 0) {
            return;
        }
        sideReading = null;
        sequentialIndex = -1;
        focusedSyllable = index;
        lockReading(index, syllableTexts.get(index));
        refreshCandidates();
    }

    @Override public void onReading(String reading) {
        if (focusedSyllable < 0) return;
        undo = null;
        sideReading = null;
        lockReading(focusedSyllable, reading);
        refreshCandidates();
    }

    @Override public void onSideReading(String reading) {
        if (nineKey && chinese && page == KeyboardView.PAGE_LETTERS
                && (Syllables.isSyllable(reading)
                || (Syllables.isInitial(reading) && (sequentialIndex >= 0 || composing.length() >= 2)))) {
            selectReadingSequence(Math.max(0, sequentialIndex), reading);
            return;
        }
        if (!nineKey || !chinese || page != KeyboardView.PAGE_LETTERS
                || sequentialIndex >= 0
                || !Syllables.leadingReadings(composing.toString()).contains(reading)) return;
        undo = null;
        focusedSyllable = -1;
        focusedCandidates.clear();
        partialCandidates.clear();
        if (Syllables.isSyllable(reading)) {
            lockReading(0, reading);
        } else lockedSyllables.clear();
        sideReading = reading;
        refreshCandidates();
        // The final sidebar entry is an explicit literal, not a pronunciation.
        if (reading.length() == 1 && Character.isDigit(reading.charAt(0))
                && !focusedCandidates.isEmpty()) commitPrefix(focusedCandidates.get(0));
    }

    private void selectReadingSequence(int index, String reading) {
        boolean isFull = Syllables.isSyllable(reading);
        if (index < 0 || index >= syllableRanges.size() || (!isFull && !Syllables.isInitial(reading))) return;
        int start = syllableRanges.get(index)[0];
        if (!fitsBreaks(start, reading.length())) return;
        String readingCode = Syllables.code(reading);
        if (readingCode == null || !composing.toString().startsWith(readingCode, start)) return;
        List<String> prefix = new ArrayList<>();
        for (int i = 0; i < index; i++) {
            String part = syllableTexts.get(i);
            if (!Syllables.isSyllable(part) && !Syllables.isInitial(part)) return;
            prefix.add(part);
        }
        prefix.add(reading);
        // Only the confirmed prefix is constrained. An automatically guessed
        // suffix must remain free to change from wu/ge to zu/he, for example.
        lockedSyllables.clear(); lockedSyllables.addAll(prefix);
        confirmedCount = prefix.size();
        int lockedDigits = start + reading.length();
        // Advance to the next slot when more digits remain (both full syllables and
        // multi-key T9 jianpin initials like 55 -> lock 'l' -> lock 'l'); keep on current
        // slot at the final digit so the user can still switch trailing initials freely.
        sequentialIndex = (lockedDigits < composing.length()) ? prefix.size() : index;
        sideReading = null; focusedSyllable = -1; undo = null;
        refreshCandidates();
    }

    @Override public void onCompositionSyllable(int index) {
        if (!nineKey || index < 0 || index >= syllableRanges.size()) return;
        sequentialIndex = index; sideReading = null; focusedSyllable = -1;
        refreshCandidates();
    }

    private String sidebarRaw() {
        if (sequentialIndex < 0) return composing.toString();
        return sequentialIndex < syllableRanges.size()
                ? composing.substring(syllableRanges.get(sequentialIndex)[0]) : "";
    }

    private List<String> sidebarReadings() {
        String raw = sidebarRaw();
        List<String> result = new ArrayList<>(Syllables.sidebarReadings(raw, sequentialIndex < 0));
        int start = composing.length() - raw.length();
        for (int i = result.size() - 1; i >= 0; i--)
            if (!fitsBreaks(start, result.get(i).length())) result.remove(i);
        return result;
    }

    private boolean fitsBreaks(int start, int length) {
        for (int boundary : compositionBreaks)
            if (boundary > start && boundary < start + length) return false;
        return true;
    }

    private void lockReading(int index, String reading) {
        boolean isFull = Syllables.isSyllable(reading);
        if (index >= syllableRanges.size() || (!isFull && !Syllables.isInitial(reading))) return;
        int start = syllableRanges.get(index)[0];
        if (!fitsBreaks(start, reading.length())) return;
        String readingCode = Syllables.code(reading);
        if (readingCode == null || !composing.toString().startsWith(readingCode, start)) return;
        // A same-length change edits only this chip. Preserve the displayed
        // tail as well as explicit locks, so jiu→liu cannot turn jian into jiao.
        List<String> next = new ArrayList<>();
        for (int i = 0; i < index; i++) {
            String s = syllableTexts.get(i);
            if (!Syllables.isSyllable(s) && !Syllables.isInitial(s)) return;
            next.add(s);
        }
        next.add(reading);
        if (isFull && syllableTexts.get(index).length() == reading.length()) {
            for (int i = index + 1; i < syllableTexts.size(); i++) {
                String s = syllableTexts.get(i);
                if (!Syllables.isSyllable(s)) break;
                next.add(s);
            }
        }
        lockedSyllables.clear();
        lockedSyllables.addAll(next);
    }

    @Override public void onReadingToggle() {
        if (composing.length() == 0) return;
        if (focusedSyllable < 0 && sideReading == null && sequentialIndex < 0) onSyllableTap(0);
        else {
            resetPicker();
            refreshCandidates();
        }
    }

    @Override public void onReadingReset() {
        undo = null;
        compositionBreaks.clear();
        lockedSyllables.clear();
        resetPicker();
        updateComposing(getCurrentInputConnection());
    }

    private void resetPicker() {
        focusedSyllable = -1;
        sequentialIndex = -1;
        confirmedCount = Math.min(confirmedCount, lockedSyllables.size());
        focusedCandidates.clear();
        partialCandidates.clear();
        sideReading = null;
        if (keyboardView != null) {
            keyboardView.setReadings(null, -1, 0, null);
            keyboardView.setSideReadings(null, null, "");
        }
    }

    @Override
    public void onClearInput() {
        undo = null;
        if (composing.length() == 0) {
            return;
        }
        clearRaw();
        updateComposing(getCurrentInputConnection());
    }

    @Override
    public void onClearUserDict() {
        if (userLexicon != null) {
            userLexicon.clear();
        }
        refreshCandidates();
    }

    private void saveFlags() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_NINE, nineKey)
                .putInt(KEY_ONE_HANDED, oneHandedMode)
                .apply();
    }

    void setOneHandedMode(int mode, boolean animate) {
        int next = OneHandedLayout.sanitizeMode(mode);
        if (oneHandedMode == next) return;
        oneHandedMode = next;
        saveFlags();
        if (keyboardView != null) keyboardView.setOneHandedMode(oneHandedMode, animate);
    }

    @Override public void onOneHandedSwitchHand() {
        setOneHandedMode(OneHandedLayout.toggleHand(oneHandedMode), true);
    }

    @Override public void onOneHandedExit() {
        setOneHandedMode(OneHandedLayout.MODE_OFF, true);
    }

    // -------------------------------------------------------------- helpers

    private void clearRaw() {
        compositionBreaks.clear();
        confirmedCount = 0; sequentialIndex = -1;
        composing.setLength(0);
        composingTaps.clear();
        composingCursor = 0;
        if (keyboardView != null) {
            keyboardView.setCompositionBreaks(compositionBreaks);
            keyboardView.setCompositionEditor("", 0);
        }
    }

    @Override public void onComposingCursor(int position) {
        if (!chinese || page != KeyboardView.PAGE_LETTERS || composing.length() == 0) return;
        composingCursor = Math.max(0, Math.min(composing.length(), position));
        undo = null;
        updateCompositionEditor();
    }

    private void updateCompositionEditor() {
        if (keyboardView == null) return;
        keyboardView.setCompositionBreaks(compositionBreaks);
        String raw = composing.toString();
        if (nineKey && chinese) {
            String topKey = engine == null ? null : engine.lastTopKey();
            boolean topEdited = engine != null && !candidates.isEmpty()
                    && engine.isEditedCandidate(candidates.get(0));
            byte[] states = new byte[raw.length()];
            List<String> cells = Syllables.editingCells(raw, syllableTexts, sideReading,
                    topKey, topEdited, states);
            keyboardView.setCompositionEditor(cells, states, composingCursor);
        } else keyboardView.setCompositionEditor(raw, composingCursor);
    }

    /** Pinyin the engine should look up for the raw keys currently typed. */
    private String effectivePinyin() {
        return composing.toString();
    }

    private String withBreaks(String raw) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            result.append(raw.charAt(i));
            if (compositionBreaks.contains(i + 1)) result.append('\'');
        }
        return result.toString();
    }

    private void updateComposing(InputConnection ic) {
        if (composing.length() == 0) {
            clearComposing(ic);
            return;
        }
        // 26-key Chinese keeps pending pinyin strictly inside the keyboard's own
        // floating composition strip (no duplicate raw pinyin in the host editor and
        // zero WebView/TextWatcher composing-span corruption).
        if (!nineKey) {
            composingShown = "";
        }
        refreshCandidates();
    }

    private void clearComposing(InputConnection ic) {
        clearRaw();
        lockedSyllables.clear();
        resetPicker();
        phraseText = phraseKey = "";
        if (ic != null && composingShown.length() > 0) {
            ic.setComposingText("", 1);
        }
        composingShown = "";
        candidates.clear();
        syllableRanges.clear();
        if (keyboardView != null) {
            keyboardView.setPredictionMode(false);
            keyboardView.setFrequentCandidates(Collections.<String>emptySet());
            keyboardView.setComposing("");
            keyboardView.setCandidates(candidates);
            keyboardView.setSyllables(null);
        }
    }

    private void refreshCandidates() {
        if (resumeUnresolvedInput) return; // Do not republish a hidden, unresolved preview.
        predictionMode = false;
        candidates.clear();
        partialCandidates.clear();
        mixedCandidates.clear();
        if (!chinese) {
            if (englishSuggestions && !secureField && !englishPrefix.isEmpty()) {
                int activeFont = effectiveEnglishFontStyle();
                for (String w : englishLexicon.english(englishPrefix, 40)) {
                    candidates.add(EnglishFontStyle.isFancy(activeFont)
                            ? EnglishFontStyle.encode(w, activeFont) : w);
                }
            }
            if (keyboardView != null) {
                keyboardView.setPredictionMode(false);
                keyboardView.setFrequentCandidates(Collections.<String>emptySet());
                keyboardView.setComposing("");
                keyboardView.setCandidates(candidates);
                keyboardView.setPartialCandidates(partialCandidates.keySet());
                keyboardView.setSyllables(null);
                keyboardView.setReadings(null, -1, 0, null);
                keyboardView.setSideReadings(null, null, "");
                updateCompositionEditor();
            }
            return;
        }
        if (dictReady && composing.length() > 0) {
            String query = effectivePinyin();
            if (!query.isEmpty()) {
                engine.setLandscape(isLandscape());
                engine.setCorrectionEnabled(!secureField);
                String committedCtx = secureField ? null : readCommittedContext();
                if (!lastCommittedWord.isEmpty()
                        && (committedCtx == null || !committedCtx.endsWith(lastCommittedWord))) {
                    clearLastCommittedWord();
                }
                engine.setContextText(committedCtx);
                List<T9Corrector.Tap> taps = (nineKey && composingTaps.size() == query.length())
                        ? composingTaps : null;
                candidates.addAll(engine.candidates(query, 160,
                        nineKey ? Dict.MODE_T9 : Dict.MODE_FULL, lockedSyllables, compositionBreaks, taps));
            }
        }
        String wholePreview = candidates.isEmpty() ? "" : candidates.get(0);
        List<String> chips = nineKey ? buildSyllables() : buildFullSyllables();
        focusedCandidates.clear();
        List<String> readings = null;
        String selectedReading = null;
        if (nineKey && sideReading != null) {
            focusedCandidates.addAll(engine.leadingCharacters(composing.toString(), sideReading));
            showFocusedCandidates(wholePreview);
        } else if (nineKey && focusedSyllable >= 0 && focusedSyllable < syllableRanges.size()) {
            int[] range = syllableRanges.get(focusedSyllable);
            selectedReading = chips.get(focusedSyllable);
            readings = Syllables.readingsWithInitials(composing.toString(), range[0], selectedReading);
            focusedCandidates.addAll(engine.prefixAt(composing.toString(), range[1],
                    Dict.MODE_T9, lockedSyllables, compositionBreaks));
            showFocusedCandidates(wholePreview);
        } else {
            focusedSyllable = -1;
            if (dictReady && composing.length() > 0) mixPrefixCandidates();
        }
        // Mixed words have literal-letter segments, so do not inject them into
        // a manual Chinese syllable/character picker.
        if (lockedSyllables.isEmpty() && compositionBreaks.isEmpty() && focusedSyllable < 0 && sideReading == null
                && composing.length() >= 2) {
            int at = Math.min(1, candidates.size());
            for (CompletionLexicon.Entry e : mixedLexicon.matches(composing.toString(), nineKey, 24)) {
                if (candidates.contains(e.word)) continue;
                if (!secureField && userLexicon != null && userLexicon.isDeleted(e.word)) continue;
                // Only complete mixed-word codes earn early placement.
                // Prefix guesses such as 李sir for li must not displace the
                // Chinese character pool from the first row or expanded page.
                String key = nineKey ? e.digits : e.key;
                if (key.equals(composing.toString())) candidates.add(at++, e.word);
                else candidates.add(e.word);
                mixedCandidates.put(e.word, e);
            }
            for (CompletionLexicon.Entry e : stockLexicon.exact(composing.toString(), nineKey)) {
                // Treat exchange names as whole completions, including literal
                // letters, punctuation and long legal-name aliases.
                partialCandidates.remove(e.word);
                mixedCandidates.put(e.word, e);
                if (!candidates.contains(e.word)) candidates.add(at++, e.word);
            }
            if (!nineKey && englishSuggestions && !secureField) {
                String raw = composing.toString();
                CompletionLexicon.InlineEnglish inlineEn = englishLexicon.inlineEnglishForChinese(
                        raw, engine.lastCleanFullMatch(), engine.lastTopSingleWord(), candidates.isEmpty());
                if (!inlineEn.words.isEmpty()) {
                    int insertAt = inlineEn.promoteFirst ? 0 : Math.min(2, candidates.size());
                    for (String enWord : inlineEn.words) {
                        partialCandidates.remove(enWord);
                        mixedCandidates.put(enWord, new CompletionLexicon.Entry(enWord, raw, 1));
                        if (!candidates.contains(enWord)) {
                            candidates.add(insertAt++, enWord);
                        }
                    }
                }
                if (!engine.lastCleanFullMatch() && !candidates.contains(raw)) {
                    int rawAt = Math.min(4, candidates.size());
                    partialCandidates.remove(raw);
                    mixedCandidates.put(raw, new CompletionLexicon.Entry(raw, raw, 1));
                    candidates.add(rawAt, raw);
                }
            }
        }
        if (nineKey) {
            // Publish only the final visible first candidate. Picker filtering
            // and mixed-word insertion must never leave an unselectable preview.
            String preview = candidates.isEmpty() ? "" : candidates.get(0);
            if (!preview.equals(composingShown)) {
                composingShown = preview;
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) ic.setComposingText(preview, 1);
            }
        }
        if (keyboardView != null) {
            // 9-key shows the pinyin strip instead of the raw digit string
            keyboardView.setPredictionMode(false);
            keyboardView.setComposing(nineKey ? "" : withBreaks(composing.toString()));
            keyboardView.setCandidates(candidates);
            keyboardView.setPartialCandidates(visiblePartialWords());
            pushFrequentCandidates();
            keyboardView.setSyllables(chips);
            keyboardView.setReadings(readings, focusedSyllable, lockedSyllables.size(), selectedReading);
            keyboardView.setReadingProgress(sequentialIndex >= 0, Math.min(confirmedCount, lockedSyllables.size()));
            String highlightSide = sideReading;
            if (highlightSide == null && sequentialIndex >= 0 && sequentialIndex < lockedSyllables.size()) {
                highlightSide = lockedSyllables.get(sequentialIndex);
            }
            keyboardView.setSideReadings(nineKey && chinese && page == KeyboardView.PAGE_LETTERS
                    ? sidebarReadings() : null, highlightSide, sidebarRaw());
            updateCompositionEditor();
        }
    }

    private void showFocusedCandidates(String wholePreview) {
        candidates.clear();
        if (!wholePreview.isEmpty()) candidates.add(wholePreview);
        // Route prefix selections by their word, not their former list index:
        // the preserved whole phrase now occupies the first visible position.
        // If the user's explicit front-segment pick matches wholePreview AND
        // leaves genuine remaining keys (e.g. 242 + sideReading "c"/"ch" -> 差,
        // or 74243 + focusedSyllable "shai" -> 晒), retain its prefix action
        // instead of dropping it during deduplication.
        for (PinyinEngine.Prefix prefix : focusedCandidates) {
            if (prefix.word.equals(wholePreview)) {
                if (isValidPrefix(prefix)) partialCandidates.put(prefix.word, prefix);
            } else {
                addPartial(prefix);
            }
        }
    }

    /** Keep the first three complete candidates together before offering
     * prefixes. Partial words must not displace the runner-up off the first row. */
    private void mixPrefixCandidates() {
        List<String> full = new ArrayList<>(candidates);
        if (sequentialIndex >= 0 && !lockedSyllables.isEmpty()) {
            // Explicit sidebar reading filters whole-word candidates first (so runner-up
            // exact words like 肠镜/襄樊 are never buried behind 100+ single characters),
            // then exposes single-character choices for the locked first syllable.
            int lockedLen = 0;
            for (String s : lockedSyllables) lockedLen += s.length();
            int wholeFrontLimit = lockedLen >= composing.length() ? 12 : 8;
            candidates.clear();
            int addedWhole = 0;
            for (String word : full) {
                if (addedWhole >= wholeFrontLimit) break;
                if (addedWhole > 0 && engine.isEditedCandidate(word)) continue;
                if (!candidates.contains(word)) {
                    candidates.add(word);
                    addedWhole++;
                }
            }
            for (PinyinEngine.Prefix p : engine.leadingCharacters(
                    composing.toString(), lockedSyllables.get(0))) {
                addOrBindPartial(p);
            }
            if (lockedSyllables.size() > 1 && lockedLen < composing.length()) {
                for (PinyinEngine.Prefix p : engine.prefixAt(composing.toString(), lockedLen,
                        Dict.MODE_T9, lockedSyllables, compositionBreaks)) {
                    addOrBindPartial(p);
                }
            }
            for (String word : full) if (!candidates.contains(word)) candidates.add(word);
            return;
        }
        List<PinyinEngine.Prefix> prefixes = engine.prefixCandidates(composing.toString(),
                nineKey ? Dict.MODE_T9 : Dict.MODE_FULL, lockedSyllables, compositionBreaks);
        candidates.clear();
        for (int i = 0; i < Math.min(3, full.size()); i++) candidates.add(full.get(i));
        String best = full.isEmpty() ? "" : full.get(0);
        for (PinyinEngine.Prefix p : prefixes) {
            if (p.word.codePointCount(0, p.word.length()) > 1
                    && best.startsWith(p.word) && !full.contains(p.word)) {
                addPartial(p); break;
            }
        }
        String firstCharacter = full.isEmpty() ? "" : full.get(0).substring(0,
                full.get(0).offsetByCodePoints(0, 1));
        PinyinEngine.Prefix single = null;
        for (PinyinEngine.Prefix p : prefixes) {
            if (p.word.codePointCount(0, p.word.length()) != 1 || full.contains(p.word)) continue;
            if (single == null) single = p;
            if (p.word.equals(firstCharacter)) { single = p; break; }
        }
        if (single != null) addPartial(single);
        // Unrelated partial matches remain available after the whole choices,
        // instead of occupying the first row (e.g. 卢比 for kuailai).
        for (String word : full) if (!candidates.contains(word)) candidates.add(word);
        for (PinyinEngine.Prefix p : prefixes) if (!full.contains(p.word)) addPartial(p);
    }

    private boolean isValidPrefix(PinyinEngine.Prefix p) {
        if (p == null || p.consumed <= 0 || p.consumed >= composing.length()) return false;
        String expected = p.typed != null ? p.typed : (nineKey ? Dict.digitsOf(p.key) : p.key);
        return expected != null && expected.length() == p.consumed
                && composing.toString().startsWith(expected);
    }

    private java.util.Set<String> visiblePartialWords() {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (java.util.Map.Entry<String, PinyinEngine.Prefix> e : partialCandidates.entrySet()) {
            if (isValidPrefix(e.getValue())) out.add(e.getKey());
        }
        return out;
    }

    private void addOrBindPartial(PinyinEngine.Prefix p) {
        if (candidates.contains(p.word)) {
            if (isValidPrefix(p)) partialCandidates.put(p.word, p);
            return;
        }
        addPartial(p);
    }

    private void addPartial(PinyinEngine.Prefix p) {
        if (candidates.contains(p.word)) return;
        candidates.add(p.word);
        partialCandidates.put(p.word, p);
    }

    /**
     * Auto-segments 26-key pinyin (full, jianpin, or mixed) into display syllables
     * so the floating composition strip renders crisp "’" boundaries (e.g. jin’tian, z’m’shou’fei).
     */
    private List<String> buildFullSyllables() {
        List<String> chips = new ArrayList<>();
        String raw = composing.toString();
        if (raw.isEmpty()) return chips;
        if (compositionBreaks.isEmpty()) {
            String topKey = engine == null ? null : engine.lastTopKey();
            List<String> topSyls = engine == null ? Collections.<String>emptyList() : engine.lastTopSyllables();
            if (topKey != null && topKey.equals(raw) && !topSyls.isEmpty()) {
                int sum = 0;
                for (String s : topSyls) sum += s.length();
                if (sum == raw.length()) {
                    chips.addAll(topSyls);
                    return chips;
                }
            }
            chips.addAll(Syllables.split(raw));
            return chips;
        }
        int used = 0;
        for (int boundary : compositionBreaks) {
            if (boundary <= used || boundary > raw.length()) continue;
            chips.addAll(Syllables.split(raw.substring(used, boundary)));
            used = boundary;
        }
        if (used < raw.length()) {
            chips.addAll(Syllables.split(raw.substring(used)));
        }
        return chips;
    }

    /**
     * Splits the pending 9-key input into editable pinyin chips and remembers
     * which digit range each chip covers. Explicit readings win over predictions.
     */
    private List<String> buildSyllables() {
        syllableRanges.clear();
        List<String> chips = new ArrayList<>();
        String digits = composing.toString();
        syllableTexts.clear();
        if (digits.isEmpty()) return chips;
        int used = 0;
        for (int li = 0; li < lockedSyllables.size(); li++) {
            String s = lockedSyllables.get(li);
            String sCode = Syllables.code(s);
            if (sCode == null || !digits.startsWith(sCode, used)) break;
            if (Syllables.isSyllable(s)) {
                chips.add(s);
                used += s.length();
            } else if (li + 1 < lockedSyllables.size()) {
                // Non-final locked initial (e.g. "l" in ["l", "l"] on "55")
                chips.add(s);
                used += s.length();
            } else {
                // Trailing initial lock (e.g. "b"): expand to matching full syllable from top decode
                // once more digits are typed (22642264 -> bang'bang), or show best matching prefix (bang'b / bang'ba).
                String resolved = null;
                int topOff = 0;
                for (String ts : engine.lastTopSyllables()) {
                    if (topOff == used && Syllables.isSyllable(ts) && ts.startsWith(s)
                            && digits.startsWith(Syllables.code(ts), used)) {
                        resolved = ts;
                        break;
                    }
                    topOff += ts.length();
                }
                if (resolved == null) {
                    resolved = Syllables.bestPrefixWithInitial(digits.substring(used), s);
                }
                chips.add(resolved);
                used += resolved.length();
                break;
            }
        }
        List<String> topSyls = engine.lastTopSyllables();
        int offset = 0;
        for (String s : topSyls) {
            if (offset == used && Syllables.isSyllable(s)) {
                String sCode = Syllables.code(s);
                if (sCode != null && digits.startsWith(sCode, used)) {
                    chips.add(s);
                    used += s.length();
                } else if (sCode != null && used < digits.length() && compositionBreaks.isEmpty()
                        && sCode.startsWith(digits.substring(used))) {
                    // Render active unfinished trailing syllable of #1 completion cleanly
                    // (e.g. "5468" -> 今天 ["jin","tian"] displays "jin’t" instead of "li’mu").
                    int rem = digits.length() - used;
                    chips.add(s.substring(0, rem));
                    used = digits.length();
                    break;
                }
            }
            offset += s.length();
        }
        // Also align intra-word mixed initial+full top candidates (e.g. "58426" -> 今天 -> "j’tian").
        if (used < digits.length() && compositionBreaks.isEmpty() && !topSyls.isEmpty()) {
            List<String> aligned = alignMixedTopChips(digits.substring(used), topSyls, chips.size());
            if (aligned != null) {
                chips.addAll(aligned);
                used = digits.length();
            }
        }
        // If top candidate was a T9 jianpin word (e.g. "来了" for "55", "什么" for "76"),
        // display its matching initial letters ("l'l", "s'm") cleanly in the composition strip.
        if (used < digits.length() && compositionBreaks.isEmpty()
                && topSyls.size() == digits.length()) {
            boolean allMatch = true;
            for (int k = used; k < digits.length(); k++) {
                String ts = topSyls.get(k);
                if (ts == null || ts.isEmpty() || Syllables.digitOf(ts.charAt(0)) != digits.charAt(k)) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) {
                for (int k = used; k < digits.length(); k++) {
                    chips.add(topSyls.get(k).substring(0, 1));
                }
                used = digits.length();
            }
        }
        for (int boundary : compositionBreaks) {
            if (boundary <= used) continue;
            chips.addAll(Syllables.splitDigits(digits.substring(used, boundary)));
            used = boundary;
        }
        chips.addAll(Syllables.splitDigits(digits.substring(used)));
        used = 0;
        for (String s : chips) {
            syllableRanges.add(new int[]{used, used + s.length()});
            used += s.length();
        }
        syllableTexts.addAll(chips);
        return chips;
    }

    /** Aligns remaining raw digits against remaining top-candidate syllables via full or prefix/initial match. */
    private static List<String> alignMixedTopChips(String remDigits, List<String> topSyls, int startSyl) {
        if (startSyl >= topSyls.size() || remDigits.isEmpty()) return null;
        int remSyls = topSyls.size() - startSyl;
        if (remDigits.length() < remSyls) return null;
        List<String> out = new ArrayList<>(remSyls);
        return dfsAlignChips(remDigits, 0, topSyls, startSyl, out) ? out : null;
    }

    private static boolean dfsAlignChips(String remDigits, int dPos, List<String> topSyls,
                                         int sIdx, List<String> out) {
        if (sIdx == topSyls.size()) return dPos == remDigits.length();
        int leftDigits = remDigits.length() - dPos;
        int leftSyls = topSyls.size() - sIdx;
        if (leftDigits < leftSyls) return false;
        String syl = topSyls.get(sIdx);
        String sc = syl == null ? null : Syllables.code(syl);
        if (sc == null || sc.isEmpty()) return false;
        // Try full syllable match first
        if (remDigits.startsWith(sc, dPos)) {
            out.add(syl);
            if (dfsAlignChips(remDigits, dPos + sc.length(), topSyls, sIdx + 1, out)) return true;
            out.remove(out.size() - 1);
        }
        // Try trailing prefix (last syllable) or 1-digit initial match
        int maxPref = (sIdx + 1 == topSyls.size()) ? Math.min(sc.length() - 1, leftDigits) : 1;
        for (int l = maxPref; l >= 1; l--) {
            if (dPos + l <= remDigits.length() && sc.regionMatches(0, remDigits, dPos, l)) {
                out.add(syl.substring(0, l));
                if (dfsAlignChips(remDigits, dPos + l, topSyls, sIdx + 1, out)) return true;
                out.remove(out.size() - 1);
            }
        }
        return false;
    }

    private void commitCandidate(int index, boolean explicitPick, boolean viaSpace) {
        if (index < 0 || index >= candidates.size()) {
            return;
        }
        String word = candidates.get(index);
        if (predictionMode && composing.length() == 0) {
            InputConnection ic = getCurrentInputConnection();
            if (ic == null) return;
            String prevCommitted = validLastCommitted(ic) ? lastCommittedWord : "";
            if (!commitText(ic, word)) return;
            String cleanWord = NextWordPredictor.stripLeadingPunct(word);
            if (!secureField && userLexicon != null && !cleanWord.isEmpty() && cleanWord.indexOf('，') < 0) {
                if (!prevCommitted.isEmpty()) userLexicon.learnBigram(prevCommitted, cleanWord);
                userLexicon.learn(cleanWord);
            }
            lastCommittedWord = secureField ? "" : cleanWord;
            if (engine != null) engine.setContextWord(lastCommittedWord);
            showNextWordPredictions();
            return;
        }
        if (partialCandidates.containsKey(word)) {
            commitPrefix(partialCandidates.get(word));
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (!chinese) {
            // Direct-commit English completion (supports both default ASCII and Unicode fancy fonts):
            // verify live text before cursor matches styled/plain prefix before replacing or appending.
            String prefix = englishPrefix;
            int activeFont = effectiveEnglishFontStyle();
            clearEnglishSuggestions();
            clearLastCommittedWord();
            if (!prefix.isEmpty()) {
                String styledPrefix = EnglishFontStyle.encode(prefix, activeFont);
                ic.beginBatchEdit();
                try {
                    CharSequence before = ic.getTextBeforeCursor(Math.max(styledPrefix.length(), prefix.length()) + 4, 0);
                    String beforeStr = before == null ? "" : before.toString();
                    if (beforeStr.endsWith(styledPrefix)) {
                        if (word.startsWith(styledPrefix)) {
                            String suffix = word.substring(styledPrefix.length());
                            if (!suffix.isEmpty()) ic.commitText(suffix, 1);
                        } else {
                            ic.deleteSurroundingText(styledPrefix.length(), 0);
                            ic.commitText(word, 1);
                        }
                    } else if (beforeStr.endsWith(prefix)) {
                        ic.deleteSurroundingText(prefix.length(), 0);
                        ic.commitText(word, 1);
                    } else if (word.startsWith(styledPrefix)) {
                        String suffix = word.substring(styledPrefix.length());
                        if (!suffix.isEmpty()) ic.commitText(suffix, 1);
                    } else {
                        ic.deleteSurroundingText(styledPrefix.length(), 0);
                        ic.commitText(word, 1);
                    }
                    lastEnglishCommitMs = android.os.SystemClock.uptimeMillis();
                } finally {
                    ic.endBatchEdit();
                }
            }
            return;
        }
        if (mixedCandidates.containsKey(word)) {
            // Explicit completions replace the whole composition and never
            // enter the Chinese-only learned-phrase or undo-pinyin paths.
            commitText(ic, word);
            clearLastCommittedWord();
            return;
        }
        UndoSelection snapshot = snapshotSelection(word);
        boolean wasEdited = nineKey && engine.isEditedCandidate(word);
        if (snapshot != null) {
            snapshot.wasCorrection = wasEdited;
            snapshot.viaSpace = viaSpace;
            snapshot.committedAtMs = android.os.SystemClock.uptimeMillis();
        }
        String rawDigits = composing.toString();
        List<T9Corrector.Tap> tapsCopy = nineKey ? new ArrayList<>(composingTaps) : null;
        String reading = engine.keyForCandidate(word);
        String previousText = validPhrase(ic) ? phraseText : "";
        String previousKey = previousText.isEmpty() ? "" : phraseKey;
        String prevCommitted = validLastCommitted(ic) ? lastCommittedWord : "";
        if (snapshot != null) snapshot.prevCommittedWord = prevCommitted;
        if (!commitText(ic, word)) {
            return;
        }
        if (!secureField && userLexicon != null) {
            UserLexicon.LearnReceipt receipt = userLexicon.learnCommit(
                    word, reading, previousText, previousKey, prevCommitted,
                    explicitPick, nineKey, isLandscape(), rawDigits, tapsCopy);
            if (snapshot != null) snapshot.receipt = receipt;
        }
        rememberSelection(ic, snapshot);
        lastCommittedWord = secureField ? "" : word;
        if (engine != null) engine.setContextWord(lastCommittedWord);
        if (explicitPick) showNextWordPredictions();
    }

    private void pushFrequentCandidates() {
        if (keyboardView == null) return;
        if (secureField || predictionMode || !frequentHintEnabled || userLexicon == null || candidates.isEmpty()) {
            keyboardView.setFrequentCandidates(Collections.<String>emptySet());
            return;
        }
        // Keep up to top-4 strongest personal frequent matches so long-term histories
        // never turn a returned page into visual noise.
        List<String> matched = null;
        for (int i = 0; i < candidates.size(); i++) {
            String w = candidates.get(i);
            if (userLexicon.personalFrequentScore(w) > 0) {
                if (matched == null) matched = new ArrayList<String>();
                matched.add(w);
            }
        }
        if (matched == null) {
            keyboardView.setFrequentCandidates(Collections.<String>emptySet());
            return;
        }
        if (matched.size() > 4) {
            Collections.sort(matched, (a, b) -> Integer.compare(
                    userLexicon.personalFrequentScore(b), userLexicon.personalFrequentScore(a)));
            matched = matched.subList(0, 4);
        }
        keyboardView.setFrequentCandidates(new java.util.HashSet<String>(matched));
    }

    private void clearPredictions() {
        if (!predictionMode) return;
        predictionMode = false;
        if (composing.length() == 0) {
            candidates.clear();
            if (keyboardView != null) {
                keyboardView.setPredictionMode(false);
                keyboardView.setFrequentCandidates(Collections.<String>emptySet());
                keyboardView.setCandidates(candidates);
                keyboardView.setPartialCandidates(Collections.<String>emptySet());
            }
        }
    }

    private void showNextWordPredictions() {
        predictionMode = false;
        if (keyboardView != null) keyboardView.setPredictionMode(false);
        if (!chinese || secureField || composing.length() > 0
                || page != KeyboardView.PAGE_LETTERS
                || (quickClipText != null && !quickClipText.isEmpty())
                || !predictor.isLoaded()) {
            return;
        }
        String ctx = readCommittedContext();
        List<String> preds = predictor.predict(ctx, lastCommittedWord, 16, aiRerankEnabled);
        if (preds.isEmpty()) return;
        predictionMode = true;
        candidates.clear();
        partialCandidates.clear();
        mixedCandidates.clear();
        candidates.addAll(preds);
        if (keyboardView != null) {
            keyboardView.setPredictionMode(true);
            keyboardView.setFrequentCandidates(Collections.<String>emptySet());
            keyboardView.setCandidates(candidates);
            keyboardView.setPartialCandidates(Collections.<String>emptySet());
        }
    }

    private boolean validLastCommitted(InputConnection ic) {
        if (secureField || lastCommittedWord.isEmpty() || ic == null) return false;
        String expected = lastCommittedWord + (composingShown == null ? "" : composingShown);
        CharSequence before = ic.getTextBeforeCursor(expected.length(), 0);
        return before != null && expected.contentEquals(before);
    }

    private void clearLastCommittedWord() {
        lastCommittedWord = "";
        if (engine != null) engine.setContextWord("");
    }

    private boolean isLandscape() {
        return getResources() != null && getResources().getConfiguration() != null
                && getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    /** Reads up to 32 committed chars before the active composing text for neural reranking. */
    private String readCommittedContext() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return null;
        int extra = composingShown == null ? 0 : composingShown.length();
        CharSequence before = ic.getTextBeforeCursor(32 + extra, 0);
        if (before == null || before.length() <= extra) return null;
        String text = before.toString();
        if (extra > 0 && text.endsWith(composingShown)) {
            text = text.substring(0, text.length() - extra);
        }
        return text.length() > 32 ? text.substring(text.length() - 32) : text;
    }

    private boolean commitText(InputConnection ic, String text) {
        undo = null;
        predictionMode = false;
        englishPrefix = "";
        selectionAnchor = -1;
        CharSequence prevSel = secureField ? null : ic.getSelectedText(0);
        boolean ok = ic.commitText(text, 1);
        if (ok && !secureField) {
            editUndoStack.recordReplace(prevSel == null ? "" : prevSel.toString(), text);
        }
        clearRaw();
        composingShown = "";
        candidates.clear();
        syllableRanges.clear();
        lockedSyllables.clear();
        resetPicker();
        phraseText = phraseKey = "";
        if (keyboardView != null) {
            keyboardView.setPredictionMode(false);
            keyboardView.setFrequentCandidates(Collections.<String>emptySet());
            keyboardView.setComposing("");
            keyboardView.setCandidates(candidates);
            keyboardView.setSyllables(null);
        }
        return ok;
    }

    /** Confirm pending Chinese before inserting punctuation or a literal digit. */
    private void commitLiteral(InputConnection ic, String text) {
        ic.beginBatchEdit();
        try {
            commitPending(ic);
            commitText(ic, text);
            clearLastCommittedWord();
        } finally {
            ic.endBatchEdit();
        }
        if (chinese && !secureField && page == KeyboardView.PAGE_LETTERS
                && ("，".equals(text) || ",".equals(text))) {
            showNextWordPredictions();
        }
    }

    private void commitPending(InputConnection ic) {
        if (!chinese) {
            clearEnglishSuggestions();
            if (composing.length() == 0) return;
            commitText(ic, composing.toString());
            return;
        }
        if (composing.length() == 0) return;
        // Punctuation/mode changes confirm the entire composition, not just
        // the front segment currently displayed in the picker or locked sidebar.
        if (focusedSyllable >= 0 || sideReading != null || sequentialIndex >= 0) {
            resetPicker();
            refreshCandidates();
        }
        while (composing.length() > 0) {
            int before = composing.length();
            if (!candidates.isEmpty()) commitCandidate(0, false, false);
            else if (!nineKey) commitText(ic, composing.toString());
            if (composing.length() == before) {
                clearRaw();
                clearComposing(ic);
            }
        }
    }

    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart, int newSelEnd,
                                  int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd);
        if (undo != null && (newSelStart != undo.cursor || newSelEnd != undo.cursor)) undo = null;
        if (!lastCommittedWord.isEmpty() && (newSelStart != newSelEnd
                || !validLastCommitted(getCurrentInputConnection()))) {
            clearLastCommittedWord();
            clearPredictions();
        }
        if (!chinese) {
            InputConnection curIc = getCurrentInputConnection();
            long sinceCommit = android.os.SystemClock.uptimeMillis() - lastEnglishCommitMs;
            if (!englishPrefix.isEmpty()) {
                if (newSelStart != newSelEnd) {
                    clearEnglishSuggestions();
                } else if (sinceCommit > 220L) {
                    CharSequence before = curIc == null ? null
                            : curIc.getTextBeforeCursor(Math.max(8, englishPrefix.length() * 2 + 4), 0);
                    String decoded = before == null ? "" : EnglishFontStyle.decodeToAscii(before);
                    if (!decoded.endsWith(englishPrefix)) {
                        clearEnglishSuggestions();
                    }
                }
            }
            if (newSelStart != oldSelStart || newSelEnd != oldSelEnd) {
                autoShiftManualOverride = false;
            }
            updateAutoShift(curIc, true);
        }
        // user moved the cursor: drop the pending input so it cannot jump.
        // In 26-key Chinese mode composing stays strictly in the keyboard strip
        // (composingShown is empty), so only clear on genuine editor cursor moves.
        if (composing.length() == 0) {
            return;
        }
        if (composingShown.length() == 0) {
            if (!nineKey && chinese && oldSelStart >= 0
                    && (newSelStart != oldSelStart || newSelEnd != oldSelEnd)) {
                undo = null;
                clearComposing(getCurrentInputConnection());
            }
            return;
        }
        // candidatesStart < 0 means the editor dropped the composing region
        // (cursor moved / text replaced), so the pending keys are stale.
        // A pure length mismatch is NOT a reliable signal: the callback can
        // arrive with the region of the previous keystroke, which used to
        // wipe freshly typed keys (e.g. typing "nihc" kept only "c").
        boolean movedOutside = candidatesStart >= 0
                && (newSelStart != candidatesEnd || newSelEnd != candidatesEnd);
        boolean cancelled = candidatesStart < 0;
        if (movedOutside || cancelled) {
            undo = null;
            // Some editors cancel composition while keeping the cursor in
            // place. Finish that preview rather than retaining stale keys and
            // appending the next preview a second time. Never ignore genuine
            // cursor movement based on a 500 ms timing guess.
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.finishComposingText();
            clearRaw();
            candidates.clear();
            composingShown = "";
            syllableRanges.clear();
            lockedSyllables.clear();
            resetPicker();
            phraseText = phraseKey = "";
            closePanel();
            if (keyboardView != null) {
                keyboardView.setComposing("");
                keyboardView.setCandidates(candidates);
                keyboardView.setSyllables(null);
            }
        }
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (keyboardView != null) {
            keyboardView.updateAdaptiveMetrics();
            int topM = keyboardView.floatingHeight();
            if (panelSkinBackdrop != null && panelSkinBackdrop.getLayoutParams() instanceof android.widget.FrameLayout.LayoutParams) {
                android.widget.FrameLayout.LayoutParams lp =
                        (android.widget.FrameLayout.LayoutParams) panelSkinBackdrop.getLayoutParams();
                if (lp.topMargin != topM) {
                    lp.topMargin = topM;
                    panelSkinBackdrop.setLayoutParams(lp);
                }
            }
            if (activePanel != null && activePanel.getLayoutParams() instanceof android.widget.FrameLayout.LayoutParams) {
                android.widget.FrameLayout.LayoutParams lp =
                        (android.widget.FrameLayout.LayoutParams) activePanel.getLayoutParams();
                if (lp.topMargin != topM) {
                    lp.topMargin = topM;
                    activePanel.setLayoutParams(lp);
                }
            }
            if (inputRoot != null) inputRoot.requestLayout();
        }
    }

    private void trimLocks() {
        trimLocksFrom(effectivePinyin().length());
    }

    /** Retains locked prefix syllables strictly before {@code editPos} and unlocks any overlap/tail. */
    private void trimLocksFrom(int editPos) {
        int used = 0;
        for (int i = 0; i < lockedSyllables.size(); i++) {
            used += lockedSyllables.get(i).length();
            if (used > editPos) {
                lockedSyllables.subList(i, lockedSyllables.size()).clear();
                confirmedCount = Math.min(confirmedCount, lockedSyllables.size());
                return;
            }
        }
        confirmedCount = Math.min(confirmedCount, lockedSyllables.size());
    }

    private void syncPanelSkinBackdrop() {
        if (panelSkinBackdrop == null) return;
        boolean show = activePanel != null && panelSkinBackdrop.isSkinActive();
        panelSkinBackdrop.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            panelSkinBackdrop.reload();
        } else {
            panelSkinBackdrop.syncLoop();
        }
    }

    private void showPanel(View panel) {
        closePanel();
        if (inputRoot == null) return;
        activePanel = panel;
        keyboardView.setVisibility(View.INVISIBLE); // retain the keyboard's measured height
        syncPanelSkinBackdrop();
        android.widget.FrameLayout.LayoutParams params = new android.widget.FrameLayout.LayoutParams(-1, -1);
        params.topMargin = keyboardView.floatingHeight();
        inputRoot.addView(panel, params);
    }

    private void closePanel() {
        mainHandler.removeCallbacks(hidePasteHubBanner);
        clipboardBody = null;
        quickReplyBody = null;
        pasteHubBanner = null;
        if (inputRoot != null && activePanel != null) inputRoot.removeView(activePanel);
        activePanel = null;
        syncPanelSkinBackdrop();
        if (keyboardView != null) keyboardView.setVisibility(View.VISIBLE);
    }

    @Override public void onSettings() {
        KeyboardTheme theme = KeyboardTheme.load(this);
        showPanel(ImePanels.settings(this, theme, () -> applyKeyboardTheme(theme),
                this::closePanel, this::onClearUserDict, this::openDictManager, () -> {
                    if (!canFinishForEditing()) return;
                    InputConnection connection = getCurrentInputConnection();
                    if (connection != null) commitPending(connection);
                    android.content.Intent intent = new android.content.Intent(this, BackgroundActivity.class);
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (keyboardView.getWidth() > 0)
                        intent.putExtra("ratio", keyboardView.getWidth()
                                / (float)(keyboardView.getHeight() - keyboardView.floatingHeight()));
                    startActivity(intent);
                }, () -> {
                    keyboardView.reloadBackground();
                    syncPanelSkinBackdrop();
                    applyKeyboardTheme(KeyboardTheme.load(this));
                },
                this::onAiRerankChanged, this::onFrequentHintChanged,
                this::onKeepScreenOnChanged, this::onSelectOnMoveChanged,
                this::onAutoCapChanged, this::onSeniorUpper26Changed));
    }

    private void applyKeyboardTheme(KeyboardTheme theme) {
        if (keyboardView != null) keyboardView.setTheme(theme);
        if (getWindow() == null || getWindow().getWindow() == null) return;
        android.view.Window window = getWindow().getWindow();
        boolean dyn = ImePanels.isDynamicSkin(this);
        window.setNavigationBarColor(dyn ? 0xFF0B101D : theme.background);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            int flags = window.getDecorView().getSystemUiVisibility();
            if (!dyn && theme.text() == 0xFF17232E) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            window.getDecorView().setSystemUiVisibility(flags);
        }
    }

    @Override public void onVault() {
        if (!canFinishForEditing()) return;
        InputConnection connection = getCurrentInputConnection();
        if (connection != null) commitPending(connection);
        android.content.Intent intent = new android.content.Intent(this, VaultActivity.class);
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
    }

    @Override public void onHome() {
        android.widget.LinearLayout body = ImePanels.column(this);
        ImePanels.text(this, body, "MiniIME · 离线拼音输入");
        ImePanels.text(this, body, "九键 / 全拼 / 英文 · 离线智能联想\n常选单字与词中字自动提权，翻页折返支持「自用高频词辅助提醒」（可在设置关闭）。\n无广告，无网络权限；词库与背景图片只保存在本机。");
        ImePanels.button(this, body, "选择输入法", () -> {
            android.view.inputmethod.InputMethodManager manager =
                    (android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            if (manager != null) manager.showInputMethodPicker();
        });
        ImePanels.button(this, body, "键盘布局 · 九键 / 全拼 / 英文", this::onKeyboardPicker);
        showPanel(ImePanels.wrap(this, "关于 MiniIME", body, this::closePanel));
    }

    @Override public void onCalculator() {
        undo = null;
        dismissQuickClip();
        clearPredictions();
        KeyboardTheme theme = KeyboardTheme.load(this);
        showPanel(CalculatorPanel.create(this, theme, new CalculatorPanel.Actions() {
            @Override public void commitResult(String value) {
                InputConnection ic = getCurrentInputConnection();
                if (ic != null && value != null && !value.isEmpty()) {
                    commitText(ic, value);
                    updateAutoShift(ic, false);
                }
            }
            @Override public void returnNumbers() {
                page = KeyboardView.PAGE_NUMBERS;
                if (keyboardView != null) keyboardView.setPage(page);
                closePanel();
            }
            @Override public void returnNineKey() {
                chooseKeyboard(true, true);
            }
            @Override public void returnQwerty() {
                chooseKeyboard(true, false);
            }
            @Override public void returnEnglish() {
                chooseKeyboard(false, false);
            }
            @Override public void hideKeyboard() {
                onHideKeyboard();
            }
        }));
    }

    @Override public void onHideKeyboard() {
        undo = null;
        InputConnection ic = getCurrentInputConnection();
        resumeUnresolvedInput = chinese && nineKey && composing.length() > 0
                && (!dictReady || candidates.isEmpty());
        if (ic != null) {
            if (!resumeUnresolvedInput) commitPending(ic);
            else if (!composingShown.isEmpty()) {
                ic.setComposingText("", 1);
                composingShown = "";
            }
            ic.finishComposingText();
        }
        closePanel();
        // Ask Android to release the IME window/insets. No persistent disabled
        // state: the next editor tap may show the keyboard normally.
        requestHideSelf(0);
    }

    private boolean panelBack;
    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_BACK && activePanel != null) {
            panelBack = true;
            return true;
        }
        return super.onKeyDown(code, event);
    }
    @Override public boolean onKeyUp(int code, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_BACK && panelBack) {
            panelBack = false;
            if (!event.isCanceled()) closePanel();
            return true;
        }
        return super.onKeyUp(code, event);
    }

    @Override public void onKeyboardPicker() {
        showPanel(ImePanels.keyboardPicker(
                this, KeyboardTheme.load(this), chinese, nineKey, oneHandedMode,
                () -> chooseKeyboard(true, false),
                () -> chooseKeyboard(true, true),
                () -> chooseKeyboard(false, nineKey),
                mode -> setOneHandedMode(mode, true),
                this::closePanel));
    }

    @Override public void onEnglishKeyboard() { chooseKeyboard(false, nineKey); }
    @Override public void onChineseKeyboard() { chooseKeyboard(true, nineKey); }

    @Override public void onEmoji() {
        showPanel(EmojiPanel.create(this, emojiCategory, new EmojiPanel.Listener() {
            @Override public void onPick(String emoji) { insertEmoji(emoji); }
            @Override public void onCategory(int index) { emojiCategory = index; }
        }, this::closePanel, this::deleteEditingCharacter));
    }

    void insertEmoji(String emoji) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !EmojiCatalog.contains(emoji) || !canFinishForEditing()) return;
        // Commit the complete Unicode sequence in a single editor transaction.
        // Keep the panel open so several emoji can be entered consecutively.
        commitLiteral(ic, emoji);
    }

    private boolean canFinishForEditing() {
        if (chinese && nineKey && composing.length() > 0 && candidates.isEmpty()) {
            android.widget.Toast.makeText(this, "请先完成当前拼音", android.widget.Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    void chooseKeyboard(boolean zh, boolean nine) {
        if (!canFinishForEditing()) return;
        InputConnection ic = getCurrentInputConnection();
        if (composing.length() > 0 && ic == null) return;
        if (ic != null) commitPending(ic);
        chinese = zh;
        if (zh) nineKey = nine;
        page = KeyboardView.PAGE_LETTERS;
        undo = null;
        selectionAnchor = -1;
        saveFlags();
        keyboardView.setChineseMode(chinese);
        keyboardView.setNineKey(nineKey);
        keyboardView.setPage(page);
        refreshCandidates();
        closePanel();
        autoShiftManualOverride = false;
        updateAutoShift(getCurrentInputConnection(), false);
    }

    @Override public void onSegment() {
        if (!chinese || page != KeyboardView.PAGE_LETTERS || composingCursor == 0) return;
        if (compositionBreaks.contains(composingCursor)) return;
        undo = null;
        compositionBreaks.add(composingCursor);
        java.util.Collections.sort(compositionBreaks);
        lockedSyllables.clear();
        resetPicker();
        updateComposing(getCurrentInputConnection());
    }

    /** Advanced reading chooser, separate from the direct split key. */
    void showSegmentationOptions() {
        if (nineKey && chinese) {
            showNineSegmentation();
            return;
        }
        android.widget.LinearLayout body = ImePanels.column(this);
        ImePanels.text(this, body, "选择拼音边界和读音；原始按键保留。长按分词键可清空。");
        ImePanels.button(this, body, "分段选词 · 先选前面的字，保留剩余拼音", this::onPrefixPanel);
        if (!chinese || composing.length() == 0 || !dictReady) {
            ImePanels.text(this, body, "先输入拼音，例如 xian，再选择 xian 或 xi’an。");
        } else {
            String query = effectivePinyin();
            int mode = nineKey ? Dict.MODE_T9 : Dict.MODE_FULL;
            List<List<String>> options = engine.segmentationOptions(query, mode);
            ImePanels.button(this, body, "自动分词", () -> {
                lockedSyllables.clear(); refreshCandidates(); closePanel();
            });
            for (List<String> parts : options) {
                List<String> preview = engine.candidates(query, 3, mode, parts);
                if (preview.isEmpty()) continue;
                String title = android.text.TextUtils.join("’", parts) + "   "
                        + android.text.TextUtils.join(" / ", preview);
                ImePanels.button(this, body, title, () -> selectSegmentation(parts));
            }
            if (options.isEmpty()) ImePanels.text(this, body, "请先补全当前音节，再选择分词。");
            // Preview queries must not replace metadata belonging to visible candidates.
            refreshCandidates();
        }
        showPanel(ImePanels.wrap(this, "手动分词", body, this::closePanel));
    }

    private void showNineSegmentation() {
        android.widget.LinearLayout body = ImePanels.column(this);
        ImePanels.text(this, body, "点选音节调整读音或拆分、合并；原始按键保留。");
        if (composing.length() == 0) {
            ImePanels.text(this, body, "先输入拼音，再调整分词。");
        } else {
            android.widget.LinearLayout controls = ImePanels.row(this, body);
            ImePanels.button(this, controls, "自动分词", () -> { onReadingReset(); showNineSegmentation(); });
            ImePanels.button(this, controls, "整句选词", () -> {
                resetPicker(); refreshCandidates(); closePanel();
            });
            android.widget.LinearLayout chips = null;
            for (int i = 0; i < syllableTexts.size(); i++) {
                if (i % 3 == 0) chips = ImePanels.row(this, body);
                final int index = i;
                ImePanels.button(this, chips, (i == focusedSyllable ? "✓ " : "") + syllableTexts.get(i),
                        () -> { onSyllableTap(index); showNineSegmentation(); });
            }
            int focus = focusedSyllable >= 0 ? focusedSyllable : 0;
            if (focus < syllableRanges.size()) {
                ImePanels.text(this, body, "第 " + (focus + 1) + " 音节 · 可选读音");
                List<String> options = Syllables.readings(composing.toString(),
                        syllableRanges.get(focus)[0], syllableTexts.get(focus));
                android.widget.LinearLayout row = null;
                for (int i = 0; i < options.size(); i++) {
                    if (i % 4 == 0) row = ImePanels.row(this, body);
                    String reading = options.get(i);
                    ImePanels.button(this, row, reading, () -> {
                        selectReadingSequence(focus, reading); closePanel();
                    });
                }
            }
            ImePanels.button(this, body, "用当前读音选字", () -> {
                if (focusedSyllable < 0) onSyllableTap(0);
                closePanel();
            });
        }
        showPanel(ImePanels.wrap(this, "拼音分词调整", body, this::closePanel));
    }

    void selectSegmentation(List<String> parts) {
        undo = null;
        compositionBreaks.clear();
        resetPicker();
        lockedSyllables.clear();
        lockedSyllables.addAll(parts);
        refreshCandidates();
        closePanel();
    }

    void onPrefixPanel() {
        android.widget.LinearLayout body = ImePanels.column(this);
        ImePanels.text(this, body, "点选前段后，剩余拼音继续选词。");
        List<PinyinEngine.Prefix> prefixes = engine.prefixCandidates(effectivePinyin(),
                nineKey ? Dict.MODE_T9 : Dict.MODE_FULL, lockedSyllables, compositionBreaks);
        if (prefixes.isEmpty()) ImePanels.text(this, body, "请先输入两个或更多音节。");
        for (PinyinEngine.Prefix p : prefixes)
            ImePanels.button(this, body, p.word + "  ·  " + p.key + "  → 剩余 "
                    + (nineKey ? (composing.length() - p.consumed) + " 键" : composing.substring(p.consumed)),
                    () -> commitPrefix(p));
        showPanel(ImePanels.wrap(this, "分段选词", body, this::closePanel));
    }

    void commitPrefix(PinyinEngine.Prefix p) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || p.consumed <= 0 || p.consumed > composing.length()) return;
        String expected = p.typed != null ? p.typed : nineKey ? Dict.digitsOf(p.key) : p.key;
        if (expected == null || expected.length() != p.consumed || !composing.toString().startsWith(expected)) return;
        boolean continueFocused = (focusedSyllable >= 0 || sequentialIndex >= 0) && sideReading == null;
        UndoSelection snapshot = snapshotSelection(p.word);
        String assembledText = p.key == null ? "" : (validPhrase(ic) ? phraseText : "") + p.word;
        String assembledKey = p.key == null ? "" : (validPhrase(ic) ? phraseKey : "") + p.key;
        String remaining = composing.substring(p.consumed);
        int remainingCursor = Math.max(0, composingCursor - p.consumed);
        List<Integer> remainingBreaks = new ArrayList<>();
        for (int boundary : compositionBreaks)
            if (boundary > p.consumed) remainingBreaks.add(boundary - p.consumed);
        List<String> remainingLocks = new ArrayList<>();
        int used = 0;
        for (String lock : lockedSyllables) {
            if (used >= p.consumed) remainingLocks.add(lock);
            used += lock.length();
        }
        // Preserve the displayed tail when a prefix ends at its boundary.
        // Otherwise selecting 删除 could reinterpret the retained jian as liao.
        if (remainingLocks.isEmpty() && nineKey) {
            for (int i = 0; i < syllableRanges.size(); i++) {
                if (syllableRanges.get(i)[0] != p.consumed) continue;
                for (int j = i; j < syllableTexts.size(); j++) {
                    String s = syllableTexts.get(j);
                    if (!Syllables.isSyllable(s)) break;
                    remainingLocks.add(s);
                }
                break;
            }
        }
        ic.beginBatchEdit();
        try {
            commitText(ic, p.word);
            lastCommittedWord = secureField ? "" : p.word;
            if (engine != null) engine.setContextWord(lastCommittedWord);
            composing.append(remaining);
            composingCursor = remainingCursor;
            compositionBreaks.addAll(remainingBreaks);
            lockedSyllables.addAll(remainingLocks);
            updateComposing(ic);
            if (!remaining.isEmpty()) {
                phraseText = assembledText; phraseKey = assembledKey;
                // Continue selecting the next syllable without another trip to a panel.
                if (nineKey && continueFocused) onSyllableTap(0);
            }
            rememberSelection(ic, snapshot);
        } finally { ic.endBatchEdit(); }
        if (!secureField && userLexicon != null && p.key != null) {
            userLexicon.learn(p.word, p.key);
            if (remaining.isEmpty() && !assembledText.equals(p.word))
                userLexicon.learn(assembledText, assembledKey);
        }
        if (remaining.isEmpty()) showNextWordPredictions();
        closePanel();
    }

    private boolean validPhrase(InputConnection ic) {
        if (secureField || phraseText.isEmpty()) return false;
        String expected = phraseText + composingShown;
        CharSequence before = ic.getTextBeforeCursor(expected.length(), 0);
        return before != null && expected.contentEquals(before);
    }

    private android.view.inputmethod.ExtractedText extracted(InputConnection ic) {
        android.view.inputmethod.ExtractedTextRequest request = new android.view.inputmethod.ExtractedTextRequest();
        return ic.getExtractedText(request, 0);
    }
    private UndoSelection snapshotSelection(String inserted) {
        if (secureField) return null;
        UndoSelection s = new UndoSelection();
        s.raw = composing.toString(); s.locks = new ArrayList<>(lockedSyllables);
        s.breaks = new ArrayList<>(compositionBreaks);
        s.composingCursor = composingCursor;
        s.phraseText = phraseText; s.phraseKey = phraseKey;
        s.inserted = inserted;
        return s;
    }
    private void rememberSelection(InputConnection ic, UndoSelection s) {
        if (s == null) return;
        android.view.inputmethod.ExtractedText e = extracted(ic);
        if (e == null || e.selectionStart < 0 || e.selectionStart != e.selectionEnd) return;
        s.cursor = e.startOffset + e.selectionEnd;
        CharSequence before = ic.getTextBeforeCursor(s.inserted.length() + composingShown.length() + 32, 0);
        CharSequence after = ic.getTextAfterCursor(32, 0);
        if (before == null || after == null) return;
        s.before = before.toString(); s.after = after.toString();
        if (s.before.endsWith(s.inserted + composingShown)) undo = s;
    }
    boolean restoreSelection() {
        InputConnection ic = getCurrentInputConnection();
        UndoSelection s = undo;
        undo = null;
        if (ic == null || s == null) return false;
        android.view.inputmethod.ExtractedText e = extracted(ic);
        CharSequence before = ic.getTextBeforeCursor(s.before.length(), 0);
        CharSequence after = ic.getTextAfterCursor(32, 0);
        if (e == null || e.selectionStart != e.selectionEnd
                || e.startOffset + e.selectionEnd != s.cursor || before == null || after == null
                || !s.before.contentEquals(before) || !s.after.contentEquals(after)) return false;
        ic.beginBatchEdit();
        try {
            ic.finishComposingText();
            if (!ic.deleteSurroundingText(s.inserted.length() + composingShown.length(), 0)) return false;
            if (s.receipt != null && userLexicon != null) userLexicon.rollback(s.receipt);
            lastCommittedWord = s.prevCommittedWord == null ? "" : s.prevCommittedWord;
            if (engine != null) engine.setContextWord(lastCommittedWord);
            clearRaw(); composing.append(s.raw);
            compositionBreaks.addAll(s.breaks);
            composingCursor = s.composingCursor;
            composingShown = "";
            lockedSyllables.clear(); lockedSyllables.addAll(s.locks);
            resetPicker();
            phraseText = s.phraseText; phraseKey = s.phraseKey;
            updateComposing(ic);
        } finally { ic.endBatchEdit(); }
        closePanel();
        return true;
    }

    @Override public void onCursorMove(int steps) {
        moveCursorHorizontal(steps, false);
    }

    private void moveCursorInPanel(int steps) {
        moveCursorHorizontal(steps, selectOnMoveEnabled);
    }

    private void moveCursorHorizontal(int steps, boolean autoSelect) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || steps == 0 || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null;
        clearLastCommittedWord();
        boolean selecting = autoSelect || selectionAnchor >= 0;
        android.view.inputmethod.ExtractedText e = extracted(ic);
        if (e != null && e.text != null) {
            EditUndoStack.SelectionResult r = EditUndoStack.moveHorizontal(
                    e.text, e.startOffset, e.selectionStart, e.selectionEnd,
                    selectionAnchor, autoSelect, steps);
            selectionAnchor = r.anchor;
            ic.setSelection(r.start, r.end);
        } else {
            int code = steps < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
            int meta = selecting ? KeyEvent.META_SHIFT_ON : 0;
            long now = android.os.SystemClock.uptimeMillis();
            for (int i = 0; i < Math.min(40, Math.abs(steps)); i++) {
                ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
                ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
            }
        }
    }

    void onCursorVertical(int direction) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null;
        clearLastCommittedWord();
        boolean selecting = selectOnMoveEnabled || selectionAnchor >= 0;
        android.view.inputmethod.ExtractedText e = extracted(ic);
        if (e != null && e.text != null) {
            EditUndoStack.SelectionResult r = EditUndoStack.moveVertical(
                    e.text.toString(), e.startOffset, e.selectionStart, e.selectionEnd,
                    selectionAnchor, selectOnMoveEnabled, direction);
            selectionAnchor = r.anchor;
            ic.setSelection(r.start, r.end);
        } else {
            int code = direction < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN;
            int meta = selecting ? KeyEvent.META_SHIFT_ON : 0;
            long now = android.os.SystemClock.uptimeMillis();
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
        }
    }

    void onJumpParagraph(boolean toEnd) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null;
        clearLastCommittedWord();
        boolean selecting = selectOnMoveEnabled || selectionAnchor >= 0;
        android.view.inputmethod.ExtractedText e = extracted(ic);
        if (e != null && e.text != null) {
            EditUndoStack.SelectionResult r = EditUndoStack.jumpParagraph(
                    e.text.toString(), e.startOffset, e.selectionStart, e.selectionEnd,
                    selectionAnchor, selectOnMoveEnabled, toEnd);
            selectionAnchor = r.anchor;
            ic.setSelection(r.start, r.end);
        } else {
            int code = toEnd ? KeyEvent.KEYCODE_MOVE_END : KeyEvent.KEYCODE_MOVE_HOME;
            int meta = selecting ? KeyEvent.META_SHIFT_ON : 0;
            long now = android.os.SystemClock.uptimeMillis();
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
        }
    }

    /** Multi-step Ctrl+Z undo: rolls back MiniIME's own edit history, falling back to host undo. */
    void performEditUndo() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null;
        selectionAnchor = -1;
        clearLastCommittedWord();
        if (!secureField) {
            while (!editUndoStack.isEmpty()) {
                EditUndoStack.Step step = editUndoStack.pop();
                if (step == null) break;
                if (!step.inserted.isEmpty()) {
                    CharSequence before = ic.getTextBeforeCursor(step.inserted.length(), 0);
                    if (before != null && step.inserted.contentEquals(before)) {
                        ic.beginBatchEdit();
                        try {
                            ic.deleteSurroundingText(step.inserted.length(), 0);
                            if (!step.deleted.isEmpty()) ic.commitText(step.deleted, 1);
                        } finally {
                            ic.endBatchEdit();
                        }
                        return;
                    }
                    // Editor text diverged externally; fall through to host undo.
                    editUndoStack.clear();
                    break;
                } else if (!step.deleted.isEmpty()) {
                    ic.commitText(step.deleted, 1);
                    return;
                }
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 23 && ic.performContextMenuAction(android.R.id.undo)) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON));
        ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON));
    }

    void insertEditingNewline() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null;
        selectionAnchor = -1;
        clearLastCommittedWord();
        commitText(ic, "\n");
    }

    void deleteEditingCharacter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null; selectionAnchor = -1;
        clearLastCommittedWord();
        CharSequence selected = ic.getSelectedText(0);
        if (selected != null && selected.length() > 0) {
            if (!secureField) editUndoStack.recordDelete(selected.toString());
            ic.commitText("", 1);
        } else {
            CharSequence before = ic.getTextBeforeCursor(64, 0);
            if (before != null && before.length() > 0) {
                int count = EmojiCatalog.trailingLength(before);
                if (count == 0) count = Character.charCount(Character.codePointBefore(before, before.length()));
                if (!secureField) {
                    editUndoStack.recordDelete(before.subSequence(before.length() - count, before.length()).toString());
                }
                ic.deleteSurroundingText(count, 0);
            }
        }
    }

    private void reloadImportedAsync() {
        final ImportedLexicon lex = importedLexicon;
        if (lex == null || destroyed) return;
        new Thread(() -> {
            if (lex.reloadIfChanged() && !destroyed) {
                mainHandler.post(() -> {
                    if (!destroyed && composing.length() > 0) refreshCandidates();
                });
            }
        }, "imported-lexicon-reload").start();
    }

    private void openDictManager() {
        closePanel();
        InputConnection connection = getCurrentInputConnection();
        if (connection != null) commitPending(connection);
        android.content.Intent intent = new android.content.Intent(this, DictManagerActivity.class);
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(intent);
        } catch (Exception e) {
            android.util.Log.w(TAG, "openDictManager failed", e);
        }
    }

    @Override public void onEditing() {
        KeyboardTheme theme = KeyboardTheme.load(this);
        android.widget.LinearLayout body = ImePanels.column(this);
        body.setPadding(ImePanels.dp(this, 10), ImePanels.dp(this, 2), ImePanels.dp(this, 10), ImePanels.dp(this, 6));

        // Header center logo pills: 「首」(段首) & 「尾」(段尾); title "文本编辑" intentionally removed.
        android.widget.LinearLayout headerExtra = new android.widget.LinearLayout(this);
        headerExtra.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        headerExtra.setGravity(android.view.Gravity.CENTER);
        final CursorPadView[] padHolder = {null};
        Runnable syncPad = () -> {
            if (padHolder[0] != null) padHolder[0].setSelectionState(selectionAnchor >= 0, selectOnMoveEnabled);
        };
        android.widget.Button paraStartBtn = makeHeaderEdgeLogo(theme, "|‹ 首", "跳到段首", () -> {
            onJumpParagraph(false); syncPad.run();
        });
        android.widget.Button paraEndBtn = makeHeaderEdgeLogo(theme, "尾 ›|", "跳到段尾", () -> {
            onJumpParagraph(true); syncPad.run();
        });
        android.widget.LinearLayout.LayoutParams edgeLp = new android.widget.LinearLayout.LayoutParams(
                ImePanels.dp(this, 64), ImePanels.dp(this, 36));
        edgeLp.setMargins(ImePanels.dp(this, 4), 0, ImePanels.dp(this, 4), 0);
        headerExtra.addView(paraStartBtn, edgeLp);
        headerExtra.addView(paraEndBtn, edgeLp);

        // Main remote-control zone: 3 compact keys left + LARGE 164dp circular D-Pad + 3 compact keys right.
        // "换行" removed and replaced by "粘贴" at bottom-right; "最近记录" stays immediately visible without scrolling.
        int padSize = ImePanels.dp(this, 164);
        android.widget.LinearLayout remoteRow = new android.widget.LinearLayout(this);
        remoteRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        remoteRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.LinearLayout.LayoutParams remoteLp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, padSize);
        remoteLp.setMargins(0, ImePanels.dp(this, 2), 0, ImePanels.dp(this, 6));
        body.addView(remoteRow, remoteLp);

        android.widget.LinearLayout leftCol = new android.widget.LinearLayout(this);
        leftCol.setOrientation(android.widget.LinearLayout.VERTICAL);
        remoteRow.addView(leftCol, new android.widget.LinearLayout.LayoutParams(0, padSize, 1f));

        android.widget.Button undoBtn = makeSideRemoteBtn(leftCol, "↶ 撤销", () -> {
            performEditUndo(); syncPad.run();
        }, 0);
        undoBtn.setContentDescription("撤销上一步操作");
        android.widget.Button copy = makeSideRemoteBtn(leftCol, "复制", () -> {
            editAction(android.R.id.copy); syncPad.run();
        }, 1);
        android.widget.Button cut = makeSideRemoteBtn(leftCol, "剪切", () -> {
            editAction(android.R.id.cut); syncPad.run();
        }, 2);
        copy.setEnabled(!secureField); cut.setEnabled(!secureField);

        CursorPadView pad = new CursorPadView(this, theme, new CursorPadView.Listener() {
            @Override public void onStep(int dir) {
                if (dir == CursorPadView.DIR_LEFT) moveCursorInPanel(-1);
                else if (dir == CursorPadView.DIR_RIGHT) moveCursorInPanel(1);
                else if (dir == CursorPadView.DIR_UP) onCursorVertical(-1);
                else if (dir == CursorPadView.DIR_DOWN) onCursorVertical(1);
                syncPad.run();
            }
            @Override public void onCenterTap() {
                InputConnection ic = getCurrentInputConnection();
                if (ic == null || !canFinishForEditing()) return;
                commitPending(ic); undo = null;
                android.view.inputmethod.ExtractedText e = extracted(ic);
                if (selectionAnchor >= 0) {
                    selectionAnchor = -1;
                    if (e != null && e.text != null) {
                        int pos = e.startOffset + Math.max(0, Math.min(e.text.length(), e.selectionEnd));
                        ic.setSelection(pos, pos);
                    }
                } else if (e != null) {
                    selectionAnchor = e.startOffset + e.selectionStart;
                }
                syncPad.run();
            }
        });
        padHolder[0] = pad;
        syncPad.run();
        android.widget.LinearLayout.LayoutParams padLp = new android.widget.LinearLayout.LayoutParams(padSize, padSize);
        padLp.setMargins(ImePanels.dp(this, 8), 0, ImePanels.dp(this, 8), 0);
        remoteRow.addView(pad, padLp);

        android.widget.LinearLayout rightCol = new android.widget.LinearLayout(this);
        rightCol.setOrientation(android.widget.LinearLayout.VERTICAL);
        remoteRow.addView(rightCol, new android.widget.LinearLayout.LayoutParams(0, padSize, 1f));

        android.widget.Button delBtn = makeSideRemoteBtn(rightCol, "⌫ 删除", () -> {}, 0);
        final Runnable repeatDel = new Runnable() {
            @Override public void run() {
                if (!delBtn.isPressed() || !delBtn.isAttachedToWindow()) return;
                deleteEditingCharacter();
                syncPad.run();
                mainHandler.postDelayed(this, 80L);
            }
        };
        delBtn.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == android.view.MotionEvent.ACTION_DOWN) {
                v.setPressed(true);
                v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                deleteEditingCharacter();
                syncPad.run();
                mainHandler.removeCallbacks(repeatDel);
                mainHandler.postDelayed(repeatDel, 380L);
                return true;
            } else if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
                v.setPressed(false);
                mainHandler.removeCallbacks(repeatDel);
                return true;
            }
            return false;
        });
        makeSideRemoteBtn(rightCol, "全选", () -> {
            editAction(android.R.id.selectAll); syncPad.run();
        }, 1);
        makeSideRemoteBtn(rightCol, "粘贴", () -> {
            editAction(android.R.id.paste); syncPad.run();
        }, 2);

        // Clean bottom bar: "最近记录" always visible; contextual "撤回重选「词」" appears
        // only when a just-committed word can be pulled back to pinyin (zero confusing jargon).
        android.widget.LinearLayout bottomBar = ImePanels.row(this, body);
        android.widget.Button history = styleEditRowBtn(ImePanels.button(this, bottomBar, "最近记录", this::onClipboard));
        history.setEnabled(!secureField);
        if (undo != null) {
            String reeditLabel = EditUndoStack.formatReeditLabel(undo.inserted);
            android.widget.Button restore = styleEditRowBtn(ImePanels.button(this, bottomBar, reeditLabel, () -> {}));
            restore.setTextColor(ImePanels.panelAccent(this, theme));
            restore.setOnClickListener(v -> {
                if (!restoreSelection()) {
                    restore.setVisibility(View.GONE);
                }
            });
        }
        showPanel(ImePanels.wrap(this, "", body, this::closePanel, headerExtra));
    }

    private android.widget.Button makeHeaderEdgeLogo(KeyboardTheme theme, String label, String desc, Runnable action) {
        android.widget.Button b = new android.widget.Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setTextSize(13f);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setContentDescription(desc);
        b.setPadding(ImePanels.dp(this, 6), 0, ImePanels.dp(this, 6), 0);
        b.setMinHeight(ImePanels.dp(this, 36));
        b.setMinimumHeight(ImePanels.dp(this, 36));
        b.setStateListAnimator(null);
        boolean dyn = ImePanels.isDynamicSkin(this);
        int ac = ImePanels.panelAccent(this, theme);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(dyn ? 0xC4151E30 : KeyboardTheme.blend(theme.surface(), theme.accent, 0.14f));
        bg.setCornerRadius(ImePanels.dp(this, 10));
        bg.setStroke(ImePanels.dp(this, 1), dyn ? ((0x66 << 24) | (ac & 0x00FFFFFF))
                : KeyboardTheme.blend(theme.background, theme.accent, 0.42f));
        b.setBackground(bg);
        b.setTextColor(ac);
        b.setOnClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            action.run();
        });
        return b;
    }

    private android.widget.Button makeSideRemoteBtn(android.widget.LinearLayout col, String label,
                                                    Runnable action, int slotIndex) {
        android.widget.Button b = ImePanels.button(this, col, label, action);
        b.setSingleLine(true);
        b.setTextSize(12.5f);
        b.setPadding(ImePanels.dp(this, 4), 0, ImePanels.dp(this, 4), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        int topM = slotIndex == 0 ? 0 : ImePanels.dp(this, 3);
        int botM = slotIndex == 2 ? 0 : ImePanels.dp(this, 3);
        lp.setMargins(0, topM, 0, botM);
        b.setLayoutParams(lp);
        return b;
    }

    private android.widget.Button styleCompactActionBtn(android.widget.Button b) {
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setTextSize(13);
        int pad = ImePanels.dp(this, 4);
        b.setPadding(pad, 0, pad, 0);
        return b;
    }

    private android.widget.Button styleEditRowBtn(android.widget.Button b) {
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setTextSize(13f);
        b.setMinHeight(ImePanels.dp(this, 38));
        b.setMinimumHeight(ImePanels.dp(this, 38));
        int pad = ImePanels.dp(this, 4);
        b.setPadding(pad, 0, pad, 0);
        android.widget.LinearLayout.LayoutParams lp = (android.widget.LinearLayout.LayoutParams) b.getLayoutParams();
        lp.height = ImePanels.dp(this, 38);
        lp.topMargin = ImePanels.dp(this, 2);
        lp.bottomMargin = ImePanels.dp(this, 2);
        b.setLayoutParams(lp);
        return b;
    }

    private String readClipboardPlainText() {
        startClipboardTracking();
        if (clipboardManager == null) return null;
        try {
            android.content.ClipData clip = clipboardManager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence raw = clip.getItemAt(0).getText();
            return (raw != null && raw.length() > 0) ? raw.toString() : null;
        } catch (SecurityException ignored) {
            return null;
        }
    }

    void editAction(int id) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()
                || (secureField && (id == android.R.id.copy || id == android.R.id.cut))) return;
        commitPending(ic); undo = null; selectionAnchor = -1;
        startClipboardTracking();
        if (id == android.R.id.copy || id == android.R.id.cut) {
            CharSequence selected = ic.getSelectedText(0);
            if (selected == null || selected.length() == 0) {
                android.widget.Toast.makeText(this, "请先选择文字", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            String clipStr = selected.toString();
            boolean handled = ic.performContextMenuAction(id);
            lastCopiedOrCutText = clipStr;
            if (clipboardManager != null) {
                try {
                    String currentClip = readClipboardPlainText();
                    if (!handled || !clipStr.equals(currentClip)) {
                        clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("MiniIME", clipStr));
                    }
                } catch (SecurityException ignored) {
                }
            }
            if (!handled && id == android.R.id.cut) {
                ic.commitText("", 1);
            }
            if (id == android.R.id.cut && !secureField) {
                editUndoStack.recordDelete(clipStr);
            }
            if (clipboardHistory != null && !secureField) {
                clipboardHistory.observe(clipStr, true, true);
            }
            return;
        }
        if (id == android.R.id.paste) {
            // Many custom editors/chat apps silently ignore performContextMenuAction(paste)
            // right after cut/copy. Commit plain clipboard text directly so paste always works.
            String toPaste = readClipboardPlainText();
            if (toPaste == null || toPaste.isEmpty()) toPaste = lastCopiedOrCutText;
            if ((toPaste == null || toPaste.isEmpty()) && !secureField && clipboardHistory != null) {
                List<String> recent = clipboardHistory.entries();
                if (!recent.isEmpty()) toPaste = recent.get(0);
            }
            if (toPaste != null && !toPaste.isEmpty()) {
                CharSequence prevSel = secureField ? null : ic.getSelectedText(0);
                clearLastCommittedWord();
                ic.commitText(toPaste, 1);
                if (!secureField) {
                    editUndoStack.recordReplace(prevSel == null ? "" : prevSel.toString(), toPaste);
                }
                return;
            }
            if (!ic.performContextMenuAction(android.R.id.paste)) {
                android.widget.Toast.makeText(this, "剪贴板为空", android.widget.Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (!ic.performContextMenuAction(id)) {
            android.widget.Toast.makeText(this, "当前应用不支持此编辑操作", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void startClipboardTracking() {
        if (clipboardHistory != null) return;
        android.content.SharedPreferences prefs = getSharedPreferences("clipboard_history", MODE_PRIVATE);
        clipboardHistory = new ClipboardHistory(prefs);
        lastOfferedClipKey = prefs.getString("last_offered_clip", null);
        clipboardManager = (android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        if (clipboardManager != null) {
            clipboardListener = () -> {
                if (!destroyed) {
                    captureClipboard(true);
                    if (composing.length() == 0 && activePanel == null) {
                        refreshQuickClipOffer();
                    }
                }
            };
            clipboardManager.addPrimaryClipChangedListener(clipboardListener);
        }
    }

    private void dismissQuickClip() {
        quickClipText = null;
        if (keyboardView != null) keyboardView.setQuickClipPreview(null);
    }

    private void refreshQuickClipOffer() {
        if (keyboardView == null || clipboardManager == null || composing.length() > 0 || activePanel != null) {
            return;
        }
        try {
            android.content.ClipData clip = clipboardManager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                dismissQuickClip();
                return;
            }
            android.content.ClipDescription description = clip.getDescription();
            boolean sensitive = android.os.Build.VERSION.SDK_INT >= 24
                    && description != null && description.getExtras() != null
                    && description.getExtras().getBoolean("android.content.extra.IS_SENSITIVE", false);
            CharSequence raw = clip.getItemAt(0).getText();
            if (raw == null) {
                dismissQuickClip();
                return;
            }
            String text = raw.toString();
            if (text.trim().isEmpty()) {
                dismissQuickClip();
                return;
            }
            long ts = (android.os.Build.VERSION.SDK_INT >= 26 && description != null)
                    ? description.getTimestamp() : 0L;
            String key = ts + ":" + text.length() + ":" + text.hashCode();
            if (key.equals(lastOfferedClipKey)) {
                return;
            }
            lastOfferedClipKey = key;
            getSharedPreferences("clipboard_history", MODE_PRIVATE)
                    .edit().putString("last_offered_clip", key).apply();
            quickClipText = text;
            String preview;
            if (sensitive) {
                preview = "已复制敏感内容 · 点击一键粘贴";
            } else {
                preview = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
                        .replaceAll(" {2,}", " ").trim();
                if (preview.length() > 64) preview = preview.substring(0, 64) + "…";
            }
            keyboardView.setQuickClipPreview(preview);
        } catch (SecurityException ignored) {
            // Some Android/OEM versions deny clipboard access until focus settles.
        }
    }

    @Override
    public void onQuickClipPaste() {
        String text = quickClipText;
        dismissQuickClip();
        if (text == null || text.isEmpty()) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        commitText(ic, text);
        clearLastCommittedWord();
    }

    @Override
    public void onQuickClipDismiss() {
        dismissQuickClip();
    }

    @Override
    public void onClearPredictions() {
        clearPredictions();
    }

    @Override
    public void onPasteHub() {
        openPasteHub(0);
    }

    private void captureClipboard(boolean newCopy) {
        if (clipboardManager == null || clipboardHistory == null) return;
        try {
            android.content.ClipData clip = clipboardManager.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            android.content.ClipDescription description = clip.getDescription();
            boolean sensitive = android.os.Build.VERSION.SDK_INT >= 24
                    && description != null && description.getExtras() != null
                    && description.getExtras().getBoolean("android.content.extra.IS_SENSITIVE", false);
            // getText only: no URI/file access and no conversion of images into text.
            CharSequence text = clip.getItemAt(0).getText();
            if (text != null) clipboardHistory.observe(text.toString(), newCopy, !secureField && !sensitive);
            if (clipboardBody != null) renderClipboard();
        } catch (SecurityException ignored) {
            // Some Android/OEM versions deny background clipboard access.
        }
    }

    void onClipboard() {
        openPasteHub(0);
    }

    private void openPasteHub(int initialTab) {
        startClipboardTracking();
        if (!secureField) captureClipboard(false);
        if (quickReplyStore == null) quickReplyStore = new QuickReplyStore(getFilesDir());
        quickReplyStore.load();

        final KeyboardTheme theme = KeyboardTheme.load(this);
        android.widget.LinearLayout root = ImePanels.column(this);
        root.setPadding(0, 0, 0, 0);

        android.widget.LinearLayout tabs = ImePanels.row(this, root);
        android.widget.TextView banner = new android.widget.TextView(this);
        banner.setTextSize(12.5f);
        banner.setSingleLine(true);
        banner.setGravity(android.view.Gravity.CENTER);
        banner.setPadding(ImePanels.dp(this, 10), ImePanels.dp(this, 6), ImePanels.dp(this, 10), ImePanels.dp(this, 6));
        banner.setVisibility(View.GONE);
        boolean dynHub = ImePanels.isDynamicSkin(this);
        int hubAccent = ImePanels.panelAccent(this, theme);
        int hubMuted = ImePanels.panelMuted(this, theme);
        android.graphics.drawable.GradientDrawable bannerBg = new android.graphics.drawable.GradientDrawable();
        bannerBg.setColor(dynHub ? 0xC8151E30 : KeyboardTheme.blend(theme.background, theme.accent, theme.night ? 0.22f : 0.14f));
        bannerBg.setCornerRadius(ImePanels.dp(this, 8));
        banner.setBackground(bannerBg);
        banner.setTextColor(hubAccent);
        android.widget.LinearLayout.LayoutParams bannerLp = new android.widget.LinearLayout.LayoutParams(-1, -2);
        bannerLp.setMargins(ImePanels.dp(this, 4), ImePanels.dp(this, 4), ImePanels.dp(this, 4), ImePanels.dp(this, 2));
        banner.setLayoutParams(bannerLp);
        root.addView(banner);

        android.widget.LinearLayout recentPage = ImePanels.column(this);
        android.widget.LinearLayout replyPage = ImePanels.column(this);
        recentPage.setPadding(ImePanels.dp(this, 4), ImePanels.dp(this, 6), ImePanels.dp(this, 4), 0);
        replyPage.setPadding(ImePanels.dp(this, 4), ImePanels.dp(this, 6), ImePanels.dp(this, 4), 0);
        root.addView(recentPage);
        root.addView(replyPage);

        final android.widget.LinearLayout[] pages = {recentPage, replyPage};
        final String[] tabNames = {"最近记录", "快捷回复"};
        final android.widget.Button[] tabButtons = new android.widget.Button[2];
        final int[] selectedTab = {initialTab == 1 ? 1 : 0};
        Runnable syncTabs = () -> {
            for (int i = 0; i < 2; i++) {
                boolean active = selectedTab[0] == i;
                pages[i].setVisibility(active ? View.VISIBLE : View.GONE);
                tabButtons[i].setText((active ? "● " : "") + tabNames[i]);
                tabButtons[i].setTextColor(active ? hubAccent : hubMuted);
            }
        };
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            tabButtons[i] = styleCompactActionBtn(ImePanels.button(this, tabs, tabNames[i], () -> {
                selectedTab[0] = idx;
                if (idx == 1 && quickReplyStore != null) {
                    quickReplyStore.load();
                    renderQuickReplies();
                } else if (idx == 0) {
                    if (!secureField) captureClipboard(false);
                    renderClipboard();
                }
                syncTabs.run();
            }));
        }

        showPanel(ImePanels.wrap(this, "贴 · 剪贴板与快捷回复", root, this::closePanel));
        pasteHubBanner = banner;
        clipboardBody = recentPage;
        quickReplyBody = replyPage;
        renderClipboard();
        renderQuickReplies();
        syncTabs.run();
    }

    /** Shows immediate in-panel feedback (works reliably even when OEM ROMs suppress IME Toasts). */
    private void showPasteHubFeedback(String message) {
        if (pasteHubBanner != null) {
            KeyboardTheme theme = KeyboardTheme.load(this);
            pasteHubBanner.setText(message);
            pasteHubBanner.setTextColor(ImePanels.panelAccent(this, theme));
            pasteHubBanner.setVisibility(View.VISIBLE);
            mainHandler.removeCallbacks(hidePasteHubBanner);
            mainHandler.postDelayed(hidePasteHubBanner, 2200L);
        }
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void renderClipboard() {
        if (clipboardBody == null) return;
        clipboardBody.removeAllViews();
        if (secureField) {
            ImePanels.text(this, clipboardBody, "安全输入框已暂停剪贴板历史记录。");
            ImePanels.recolor(clipboardBody, KeyboardTheme.load(this));
            return;
        }
        android.widget.TextView hint = ImePanels.text(this, clipboardBody, "最近 20 条 · 点按快速上屏 · 仅保存在本机");
        hint.setTextSize(13);
        android.widget.LinearLayout actions = ImePanels.row(this, clipboardBody);
        android.widget.LinearLayout.LayoutParams actionsLp = new android.widget.LinearLayout.LayoutParams(-1, -2);
        actionsLp.setMargins(0, 0, 0, ImePanels.dp(this, 6));
        actions.setLayoutParams(actionsLp);
        ImePanels.button(this, actions, "文本编辑", this::onEditing);
        android.widget.Button clear = ImePanels.button(this, actions, "清空记录", () -> {
            clipboardHistory.clear(); renderClipboard();
        });
        List<String> entries = clipboardHistory.entries();
        clear.setEnabled(!entries.isEmpty());
        if (entries.isEmpty()) {
            ImePanels.text(this, clipboardBody, "暂无记录，复制或剪切文字后会出现在这里。");
            ImePanels.recolor(clipboardBody, KeyboardTheme.load(this));
            return;
        }
        int padH = ImePanels.dp(this, 12), padV = ImePanels.dp(this, 8);
        int gap = ImePanels.dp(this, 5), rowGap = ImePanels.dp(this, 4);
        int removeSize = ImePanels.dp(this, 40);
        int saveWidth = ImePanels.dp(this, 56);
        for (String text : entries) {
            android.widget.LinearLayout row = ImePanels.row(this, clipboardBody);
            row.setBaselineAligned(false);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            android.widget.LinearLayout.LayoutParams rowLp = new android.widget.LinearLayout.LayoutParams(-1, -2);
            rowLp.setMargins(0, rowGap, 0, rowGap);
            row.setLayoutParams(rowLp);

            String preview = text.replace('\r', ' ').replace('\n', ' ').trim();
            if (preview.isEmpty()) preview = text;
            android.widget.Button entry = ImePanels.button(this, row, preview, () -> pasteHistory(text));
            entry.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
            entry.setPadding(padH, padV, padH, padV);
            entry.setMaxLines(2);
            entry.setEllipsize(android.text.TextUtils.TruncateAt.END);
            entry.setLineSpacing(ImePanels.dp(this, 2), 1.0f);
            entry.setIncludeFontPadding(false);
            entry.setContentDescription("粘贴：" + text);
            android.widget.LinearLayout.LayoutParams entryLp = new android.widget.LinearLayout.LayoutParams(0, -2, 1);
            entryLp.setMargins(0, 0, gap, 0);
            entry.setLayoutParams(entryLp);

            boolean alreadySaved = quickReplyStore != null && quickReplyStore.containsText(text);
            android.widget.Button saveReply = ImePanels.button(this, row, alreadySaved ? "✓ 已存" : "存短句", () -> {
                if (quickReplyStore == null) quickReplyStore = new QuickReplyStore(getFilesDir());
                if (quickReplyStore.add(text) != null) {
                    showPasteHubFeedback("✓ 已存为快捷回复短句");
                    renderClipboard();
                    renderQuickReplies();
                } else {
                    showPasteHubFeedback("该短句已在快捷回复中");
                }
            });
            saveReply.setSingleLine(true);
            saveReply.setTextSize(12);
            saveReply.setPadding(0, 0, 0, 0);
            android.widget.LinearLayout.LayoutParams saveLp = new android.widget.LinearLayout.LayoutParams(saveWidth, removeSize);
            saveLp.setMargins(0, 0, gap, 0);
            saveReply.setLayoutParams(saveLp);

            android.widget.Button remove = ImePanels.button(this, row, "×", () -> {
                clipboardHistory.remove(text); renderClipboard();
            });
            remove.setContentDescription("删除这条记录");
            remove.setLayoutParams(new android.widget.LinearLayout.LayoutParams(removeSize, removeSize));
        }
        ImePanels.recolor(clipboardBody, KeyboardTheme.load(this));
    }

    private void renderQuickReplies() {
        if (quickReplyBody == null) return;
        quickReplyBody.removeAllViews();
        if (quickReplyStore == null) {
            quickReplyStore = new QuickReplyStore(getFilesDir());
            quickReplyStore.load();
        }
        android.widget.TextView hint = ImePanels.text(this, quickReplyBody, "点按快速上屏 · 支持新增、编辑与置顶");
        hint.setTextSize(13);
        android.widget.LinearLayout actions = ImePanels.row(this, quickReplyBody);
        android.widget.LinearLayout.LayoutParams actionsLp = new android.widget.LinearLayout.LayoutParams(-1, -2);
        actionsLp.setMargins(0, 0, 0, ImePanels.dp(this, 6));
        actions.setLayoutParams(actionsLp);
        ImePanels.button(this, actions, "+ 新建短句", () -> launchQuickReplyEditor(null));
        List<String> recentClips = (secureField || clipboardHistory == null)
                ? Collections.<String>emptyList() : clipboardHistory.entries();
        android.widget.Button addClip = styleCompactActionBtn(ImePanels.button(this, actions, "+ 存最新剪贴板", () -> {
            if (recentClips.isEmpty()) return;
            if (quickReplyStore.add(recentClips.get(0)) != null) {
                showPasteHubFeedback("✓ 已添加至快捷回复");
                renderClipboard();
                renderQuickReplies();
            } else {
                showPasteHubFeedback("该短句已在快捷回复中");
            }
        }));
        addClip.setEnabled(!recentClips.isEmpty());

        List<QuickReplyStore.Entry> entries = quickReplyStore.entries();
        if (entries.isEmpty()) {
            ImePanels.text(this, quickReplyBody, "暂无快捷回复短句，点击「+ 新建短句」自定义添加。");
            ImePanels.recolor(quickReplyBody, KeyboardTheme.load(this));
            return;
        }
        int padH = ImePanels.dp(this, 12), padV = ImePanels.dp(this, 8);
        int gap = ImePanels.dp(this, 4), rowGap = ImePanels.dp(this, 4);
        int btnSize = ImePanels.dp(this, 38);
        for (final QuickReplyStore.Entry item : entries) {
            android.widget.LinearLayout row = ImePanels.row(this, quickReplyBody);
            row.setBaselineAligned(false);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            android.widget.LinearLayout.LayoutParams rowLp = new android.widget.LinearLayout.LayoutParams(-1, -2);
            rowLp.setMargins(0, rowGap, 0, rowGap);
            row.setLayoutParams(rowLp);

            String preview = item.text.replace('\r', ' ').replace('\n', ' ').trim();
            if (preview.isEmpty()) preview = item.text;
            android.widget.Button entry = ImePanels.button(this, row,
                    (item.pinned ? "★ " : "") + preview, () -> commitQuickReply(item.text));
            entry.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
            entry.setPadding(padH, padV, padH, padV);
            entry.setMaxLines(2);
            entry.setEllipsize(android.text.TextUtils.TruncateAt.END);
            entry.setLineSpacing(ImePanels.dp(this, 2), 1.0f);
            entry.setIncludeFontPadding(false);
            android.widget.LinearLayout.LayoutParams entryLp = new android.widget.LinearLayout.LayoutParams(0, -2, 1);
            entryLp.setMargins(0, 0, gap, 0);
            entry.setLayoutParams(entryLp);

            android.widget.Button pin = ImePanels.button(this, row, item.pinned ? "★" : "顶", () -> {
                quickReplyStore.togglePin(item.id);
                renderQuickReplies();
            });
            pin.setTextSize(13);
            pin.setPadding(0, 0, 0, 0);
            android.widget.LinearLayout.LayoutParams pinLp = new android.widget.LinearLayout.LayoutParams(btnSize, btnSize);
            pinLp.setMargins(0, 0, gap, 0);
            pin.setLayoutParams(pinLp);

            android.widget.Button edit = ImePanels.button(this, row, "改", () -> launchQuickReplyEditor(item.id));
            edit.setTextSize(13);
            edit.setPadding(0, 0, 0, 0);
            android.widget.LinearLayout.LayoutParams editLp = new android.widget.LinearLayout.LayoutParams(btnSize, btnSize);
            editLp.setMargins(0, 0, gap, 0);
            edit.setLayoutParams(editLp);

            android.widget.Button remove = ImePanels.button(this, row, "×", () -> {
                quickReplyStore.remove(item.id);
                renderQuickReplies();
            });
            remove.setPadding(0, 0, 0, 0);
            remove.setLayoutParams(new android.widget.LinearLayout.LayoutParams(btnSize, btnSize));
        }
        ImePanels.recolor(quickReplyBody, KeyboardTheme.load(this));
    }

    private void launchQuickReplyEditor(String replyId) {
        if (!canFinishForEditing()) return;
        InputConnection connection = getCurrentInputConnection();
        if (connection != null) commitPending(connection);
        closePanel();
        android.content.Intent intent = new android.content.Intent(this, QuickReplyActivity.class);
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        if (replyId != null) intent.putExtra(QuickReplyActivity.EXTRA_REPLY_ID, replyId);
        startActivity(intent);
    }

    private void commitQuickReply(String text) {
        if (text == null || text.isEmpty()) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (composing.length() > 0 && candidates.isEmpty()) {
            android.widget.Toast.makeText(this, "请先完成当前拼音", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        commitPending(ic);
        undo = null;
        selectionAnchor = -1;
        phraseText = phraseKey = "";
        clearLastCommittedWord();
        if (ic.commitText(text, 1)) closePanel();
    }

    private void pasteHistory(String text) {
        if (secureField || clipboardHistory == null || !clipboardHistory.entries().contains(text)) return;
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (composing.length() > 0 && candidates.isEmpty()) {
            android.widget.Toast.makeText(this, "请先完成当前拼音", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        commitPending(ic);
        undo = null;
        selectionAnchor = -1;
        phraseText = phraseKey = "";
        clearLastCommittedWord();
        if (ic.commitText(text, 1)) closePanel();
    }
}
