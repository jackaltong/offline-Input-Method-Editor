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

    private final Dict dict = new Dict();
    private final BigramLm bigramLm = new BigramLm();
    private final NeuralReranker neuralReranker = new NeuralReranker();
    private final CompletionLexicon englishLexicon = new CompletionLexicon();
    private final CompletionLexicon mixedLexicon = new CompletionLexicon();
    private final CompletionLexicon stockLexicon = new CompletionLexicon();
    private final java.util.Map<String, CompletionLexicon.Entry> mixedCandidates = new java.util.HashMap<>();
    private final List<String> candidates = new ArrayList<>();
    private PinyinEngine engine;
    private UserLexicon userLexicon;
    private ClipboardHistory clipboardHistory;
    private android.content.ClipboardManager clipboardManager;
    private android.content.ClipboardManager.OnPrimaryClipChangedListener clipboardListener;
    private android.widget.LinearLayout clipboardBody;

    private KeyboardView keyboardView;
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
    private boolean nineKey;
    private int page;
    private int selectionAnchor = -1;
    private int emojiCategory;
    private UndoSelection undo;
    private String lastCommittedWord = "";
    private char lastDeletedDigit;
    private long lastDeletedTimeMs;
    private static final class UndoSelection {
        String raw, inserted, before, after, phraseText, phraseKey, prevCommittedWord;
        List<String> locks;
        List<Integer> breaks;
        int cursor, composingCursor;
        boolean wasCorrection;
        UserLexicon.LearnReceipt receipt;
    }
    private volatile boolean dictReady;
    private volatile boolean aiRerankEnabled = true;
    private boolean destroyed;
    /** Unresolved T9 keys survive a hide/show of the same editor, never a new editor. */
    private boolean resumeUnresolvedInput;

    @Override
    public void onCreate() {
        super.onCreate();
        engine = new PinyinEngine(dict);
        userLexicon = new UserLexicon(getFilesDir());
        userLexicon.load();
        engine.setUserLexicon(userLexicon);
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        nineKey = p.getBoolean(KEY_NINE, false);
        aiRerankEnabled = p.getBoolean(KEY_AI_RERANK, true);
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
                try { englishLexicon.load(getAssets().open("english.tsv")); }
                catch (Exception e) { android.util.Log.w(TAG, "English load failed", e); }
                try { mixedLexicon.load(getAssets().open("mixed.tsv")); }
                catch (Exception e) { android.util.Log.w(TAG, "Mixed load failed", e); }
                try { stockLexicon.load(getAssets().open("stocks.tsv")); }
                catch (Exception e) { android.util.Log.w(TAG, "Stock load failed", e); }
                try (InputStream in = getAssets().open("dict.bin")) {
                    dict.load(in);
                    dictReady = true;
                    android.util.Log.i(TAG, "dict loaded: " + dict.size() + " records in "
                            + (System.currentTimeMillis() - t0) + " ms");
                } catch (Exception e) {
                    dictReady = false;
                    android.util.Log.w(TAG, "dict load failed", e);
                }
                try (InputStream in = getAssets().open("bigram.bgq")) {
                    long tb = System.currentTimeMillis();
                    bigramLm.load(in);
                    engine.setBigramLm(bigramLm);
                    android.util.Log.i(TAG, "bigram loaded: " + bigramLm.edgeCount() + " edges in "
                            + (System.currentTimeMillis() - tb) + " ms");
                } catch (Exception e) {
                    android.util.Log.w(TAG, "bigram load failed", e);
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
                return;
            }
            try (InputStream in = getAssets().open("reranker-4m.safetensors")) {
                long tn = System.currentTimeMillis();
                neuralReranker.load(in);
                if (!aiRerankEnabled || destroyed) {
                    neuralReranker.close();
                    engine.setNeuralReranker(null);
                    return;
                }
                engine.setNeuralReranker(neuralReranker);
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
            new Thread(() -> {
                synchronized (neuralReranker) {
                    if (!aiRerankEnabled || destroyed) neuralReranker.close();
                }
            }, "reranker-unload").start();
            refreshCandidates();
        } else if (neuralReranker.isLoaded()) {
            engine.setNeuralReranker(neuralReranker);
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

    @Override
    public View onCreateInputView() {
        startClipboardTracking();
        keyboardView = new KeyboardView(this);
        keyboardView.setListener(this);
        keyboardView.setNineKey(nineKey);
        keyboardView.setChineseMode(chinese);
        keyboardView.setPage(page);
        inputRoot = new android.widget.FrameLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                keyboardView.measure(widthSpec, heightSpec);
                // MATCH_PARENT overlays otherwise expand a WRAP_CONTENT IME
                // to their scroll content height during FrameLayout's first pass.
                super.onMeasure(widthSpec, View.MeasureSpec.makeMeasureSpec(
                        keyboardView.getMeasuredHeight(), View.MeasureSpec.EXACTLY));
            }
        };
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
        undo = null;
        lastCommittedWord = "";
        lastDeletedDigit = 0;
        selectionAnchor = -1;
        configureField(info);
        if (engine != null) {
            engine.setUserLexicon(secureField ? null : userLexicon);
            engine.setCorrectionEnabled(!secureField);
            engine.setContextWord(null);
            engine.setContextText(null);
            engine.setLandscape(isLandscape());
        }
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
        if (!resume) {
            clearRaw();
            composingShown = "";
            candidates.clear();
            lockedSyllables.clear();
            resetPicker();
            phraseText = phraseKey = "";
        }
        closePanel();
        if (keyboardView != null) {
            applyKeyboardTheme(KeyboardTheme.load(this));
            keyboardView.reloadBackground();
            keyboardView.setSecure(secureField);
            keyboardView.setNineKey(nineKey);
            keyboardView.setChineseMode(chinese);
            keyboardView.setPage(page);
            keyboardView.setComposing("");
            keyboardView.setCandidates(candidates);
            keyboardView.setSyllables(null);
            if (resume) refreshCandidates();
        }
    }

    @Override
    public void onFinishInput() {
        resumeUnresolvedInput = false;
        finishEnglishPreview();
        super.onFinishInput();
        undo = null;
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
        if (clipboardManager != null && clipboardListener != null)
            clipboardManager.removePrimaryClipChangedListener(clipboardListener);
        clipboardBody = null;
        // Final lifecycle barrier: a replacement service must load the latest
        // history. Ordinary field switches save in the background above.
        if (userLexicon != null) userLexicon.flush();
        if (engine != null) engine.setNeuralReranker(null);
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
        if (!chinese && !composingShown.isEmpty()) {
            InputConnection ic = getCurrentInputConnection();
            if (ic != null) ic.finishComposingText();
        }
    }

    // ------------------------------------------------------------------ keys

    private void configureField(EditorInfo info) {
        int cls = info == null ? 0 : info.inputType & InputType.TYPE_MASK_CLASS;
        int variation = info == null ? 0 : info.inputType & InputType.TYPE_MASK_VARIATION;
        englishSuggestions = !secureField && (info == null
                || (info.inputType & InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) == 0)
                && !(cls == InputType.TYPE_CLASS_TEXT && (
                    variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                    || variation == InputType.TYPE_TEXT_VARIATION_URI));
        page = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
                || cls == InputType.TYPE_CLASS_DATETIME
                ? KeyboardView.PAGE_NUMBERS : KeyboardView.PAGE_LETTERS;
        if (keyboardView != null) keyboardView.setPage(page);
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
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        undo = null;
        if (!chinese && page == KeyboardView.PAGE_LETTERS && englishSuggestions && !secureField
                && ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) {
            if (composing.length() >= 80) commitPending(ic);
            composing.insert(composingCursor++, c);
            updateComposing(ic);
            return;
        }
        if (page != KeyboardView.PAGE_LETTERS || !chinese) {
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
        if (composingCursor < composing.length()) lockedSyllables.clear();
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
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            undo = null;
            return;
        }
        // One-tap undo when user immediately hits backspace after a T9 auto-correction,
        // restoring raw digits and recording negative feedback to avoid repeating it.
        if (composing.length() == 0 && undo != null && undo.wasCorrection) {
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
            if (composingCursor < composing.length()) lockedSyllables.clear();
            char deleted = composing.charAt(--composingCursor);
            composing.deleteCharAt(composingCursor);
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
        clearLastCommittedWord();
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
    }

    @Override
    public void onSpace() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (!chinese) {
            commitLiteral(ic, " ");
            return;
        }
        if (!candidates.isEmpty()) {
            commitCandidate(0, true);
        } else if (composing.length() > 0) {
            if (!nineKey) commitText(ic, withBreaks(composing.toString()));
        } else {
            clearLastCommittedWord();
            commitText(ic, " ");
        }
    }

    @Override
    public void onEnter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (!chinese) commitPending(ic);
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
        }
    }

    @Override
    public void onModeToggle() {
        InputConnection ic = getCurrentInputConnection();
        if (composing.length() > 0 && ic != null) {
            commitPending(ic);
        }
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
        undo = null;
        page = value;
        if (keyboardView != null) keyboardView.setPage(page);
    }

    @Override
    public void onCandidate(int index) {
        commitCandidate(index, true);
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
        if (nineKey && chinese && page == KeyboardView.PAGE_LETTERS && Syllables.isSyllable(reading)) {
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
        if (index < 0 || index >= syllableRanges.size() || !Syllables.isSyllable(reading)) return;
        int start = syllableRanges.get(index)[0];
        if (!fitsBreaks(start, reading.length())) return;
        if (!composing.toString().startsWith(Syllables.code(reading), start)) return;
        List<String> prefix = new ArrayList<>();
        for (int i = 0; i < index; i++) {
            String part = syllableTexts.get(i);
            if (!Syllables.isSyllable(part)) return;
            prefix.add(part);
        }
        prefix.add(reading);
        // Only the confirmed prefix is constrained. An automatically guessed
        // suffix must remain free to change from wu/ge to zu/he, for example.
        lockedSyllables.clear(); lockedSyllables.addAll(prefix);
        confirmedCount = prefix.size();
        sequentialIndex = prefix.size();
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
        List<String> result = new ArrayList<>(sequentialIndex < 0
                ? Syllables.leadingReadings(raw) : Syllables.readings(raw, 0, null));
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
        if (index >= syllableRanges.size() || !Syllables.isSyllable(reading)) return;
        int start = syllableRanges.get(index)[0];
        if (!fitsBreaks(start, reading.length())) return;
        if (!composing.toString().startsWith(Syllables.code(reading), start)) return;
        // A same-length change edits only this chip. Preserve the displayed
        // tail as well as explicit locks, so jiu→liu cannot turn jian into jiao.
        List<String> next = new ArrayList<>();
        for (int i = 0; i < index; i++) {
            String s = syllableTexts.get(i);
            if (!Syllables.isSyllable(s)) return;
            next.add(s);
        }
        next.add(reading);
        if (syllableTexts.get(index).length() == reading.length()) {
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
                .apply();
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
        if ((!nineKey || !chinese) && ic != null) {
            // 26-key: the editor shows what the user actually typed (pinyin keys)
            composingShown = withBreaks(composing.toString());
            ic.setComposingText(composingShown, 1);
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
            keyboardView.setComposing("");
            keyboardView.setCandidates(candidates);
            keyboardView.setSyllables(null);
        }
    }

    private void refreshCandidates() {
        if (resumeUnresolvedInput) return; // Do not republish a hidden, unresolved preview.
        candidates.clear();
        partialCandidates.clear();
        mixedCandidates.clear();
        if (!chinese) {
            if (englishSuggestions && !secureField)
                candidates.addAll(englishLexicon.english(composing.toString(), 40));
            if (keyboardView != null) {
                keyboardView.setComposing(composing.toString());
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
        List<String> chips = nineKey ? buildSyllables() : null;
        focusedCandidates.clear();
        List<String> readings = null;
        String selectedReading = null;
        if (nineKey && sideReading != null) {
            focusedCandidates.addAll(engine.leadingCharacters(composing.toString(), sideReading));
            showFocusedCandidates(wholePreview);
        } else if (nineKey && focusedSyllable >= 0 && focusedSyllable < syllableRanges.size()) {
            int[] range = syllableRanges.get(focusedSyllable);
            selectedReading = chips.get(focusedSyllable);
            readings = Syllables.readings(composing.toString(), range[0], selectedReading);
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
            keyboardView.setComposing(nineKey ? "" : withBreaks(composing.toString()));
            keyboardView.setCandidates(candidates);
            keyboardView.setPartialCandidates(partialCandidates.keySet());
            keyboardView.setSyllables(chips);
            keyboardView.setReadings(readings, focusedSyllable, lockedSyllables.size(), selectedReading);
            keyboardView.setReadingProgress(sequentialIndex >= 0, Math.min(confirmedCount, lockedSyllables.size()));
            keyboardView.setSideReadings(nineKey && chinese && page == KeyboardView.PAGE_LETTERS
                    ? sidebarReadings() : null, sideReading, sidebarRaw());
            updateCompositionEditor();
        }
    }

    private void showFocusedCandidates(String wholePreview) {
        candidates.clear();
        if (!wholePreview.isEmpty()) candidates.add(wholePreview);
        // Route prefix selections by their word, not their former list index:
        // the preserved whole phrase now occupies the first visible position.
        for (PinyinEngine.Prefix prefix : focusedCandidates)
            if (!prefix.word.equals(wholePreview)) addPartial(prefix);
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
                    composing.toString(), lockedSyllables.get(0))) addPartial(p);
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

    private void addPartial(PinyinEngine.Prefix p) {
        if (candidates.contains(p.word)) return;
        candidates.add(p.word);
        partialCandidates.put(p.word, p);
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
        for (String s : lockedSyllables) {
            if (!digits.startsWith(Syllables.code(s), used)) break;
            chips.add(s);
            used += s.length();
        }
        int offset = 0;
        for (String s : engine.lastTopSyllables()) {
            if (offset == used && Syllables.isSyllable(s) && digits.startsWith(Syllables.code(s), used)) {
                chips.add(s);
                used += s.length();
            }
            offset += s.length();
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

    private void commitCandidate(int index, boolean explicitPick) {
        if (index < 0 || index >= candidates.size()) {
            return;
        }
        String word = candidates.get(index);
        if (partialCandidates.containsKey(word)) {
            commitPrefix(partialCandidates.get(word));
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) {
            return;
        }
        if (!chinese || mixedCandidates.containsKey(word)) {
            // Explicit completions replace the whole composition and never
            // enter the Chinese-only learned-phrase or undo-pinyin paths.
            commitText(ic, word);
            clearLastCommittedWord();
            return;
        }
        UndoSelection snapshot = snapshotSelection(word);
        boolean wasEdited = nineKey && engine.isEditedCandidate(word);
        if (snapshot != null) snapshot.wasCorrection = wasEdited;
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
        selectionAnchor = -1;
        boolean ok = ic.commitText(text, 1);
        clearRaw();
        composingShown = "";
        candidates.clear();
        syllableRanges.clear();
        lockedSyllables.clear();
        resetPicker();
        phraseText = phraseKey = "";
        if (keyboardView != null) {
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
    }

    private void commitPending(InputConnection ic) {
        if (composing.length() == 0) return;
        if (!chinese) {
            commitText(ic, composing.toString());
            return;
        }
        // Punctuation/mode changes confirm the entire composition, not just
        // the front segment currently displayed in the picker.
        if (focusedSyllable >= 0 || sideReading != null) { resetPicker(); refreshCandidates(); }
        while (composing.length() > 0) {
            int before = composing.length();
            if (!candidates.isEmpty()) commitCandidate(0, false);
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
        }
        // user moved the cursor: drop the pending input so it cannot jump.
        // In 9-key mode there is no composing region until a candidate exists,
        // so the check only applies once something is actually shown.
        if (composing.length() == 0 || composingShown.length() == 0) {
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

    private void trimLocks() {
        int used = 0;
        for (int i = 0; i < lockedSyllables.size(); i++) {
            used += lockedSyllables.get(i).length();
            if (used > effectivePinyin().length()) {
                lockedSyllables.subList(i, lockedSyllables.size()).clear();
                return;
            }
        }
    }

    private void showPanel(View panel) {
        closePanel();
        if (inputRoot == null) return;
        activePanel = panel;
        keyboardView.setVisibility(View.INVISIBLE); // retain the keyboard's measured height
        android.widget.FrameLayout.LayoutParams params = new android.widget.FrameLayout.LayoutParams(-1, -1);
        params.topMargin = keyboardView.floatingHeight();
        inputRoot.addView(panel, params);
    }

    private void closePanel() {
        clipboardBody = null;
        if (inputRoot != null && activePanel != null) inputRoot.removeView(activePanel);
        activePanel = null;
        if (keyboardView != null) keyboardView.setVisibility(View.VISIBLE);
    }

    @Override public void onSettings() {
        KeyboardTheme theme = KeyboardTheme.load(this);
        showPanel(ImePanels.settings(this, theme, () -> applyKeyboardTheme(theme),
                this::closePanel, this::onClearUserDict, this::onEditing, () -> {
                    if (!canFinishForEditing()) return;
                    InputConnection connection = getCurrentInputConnection();
                    if (connection != null) commitPending(connection);
                    android.content.Intent intent = new android.content.Intent(this, BackgroundActivity.class);
                    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (keyboardView.getWidth() > 0)
                        intent.putExtra("ratio", keyboardView.getWidth()
                                / (float)(keyboardView.getHeight() - keyboardView.floatingHeight()));
                    startActivity(intent);
                }, () -> keyboardView.reloadBackground(), this::onAiRerankChanged));
    }

    private void applyKeyboardTheme(KeyboardTheme theme) {
        if (keyboardView != null) keyboardView.setTheme(theme);
        if (getWindow() == null || getWindow().getWindow() == null) return;
        android.view.Window window = getWindow().getWindow();
        window.setNavigationBarColor(theme.background);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            int flags = window.getDecorView().getSystemUiVisibility();
            if (theme.text() == 0xFF17232E) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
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
        ImePanels.text(this, body, "九键 / 全拼 / 英文\n无广告，无网络权限；词库与背景图片只保存在本机。");
        ImePanels.button(this, body, "选择输入法", () -> {
            android.view.inputmethod.InputMethodManager manager =
                    (android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            if (manager != null) manager.showInputMethodPicker();
        });
        ImePanels.button(this, body, "键盘布局 · 九键 / 全拼 / 英文", this::onKeyboardPicker);
        showPanel(ImePanels.wrap(this, "关于 MiniIME", body, this::closePanel));
    }

    @Override public void onHideKeyboard() {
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
        android.widget.LinearLayout body = ImePanels.column(this);
        ImePanels.button(this, body, "九键拼音", () -> chooseKeyboard(true, true));
        ImePanels.button(this, body, "26键全拼", () -> chooseKeyboard(true, false));
        ImePanels.button(this, body, "英文", () -> chooseKeyboard(false, nineKey));
        showPanel(ImePanels.wrap(this, "选择键盘", body, this::closePanel));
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
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || steps == 0 || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null;
        clearLastCommittedWord();
        android.view.inputmethod.ExtractedText e = extracted(ic);
        if (e != null && e.text != null) {
            int pos = Math.max(0, Math.min(e.text.length(), e.selectionEnd));
            // Move by Unicode code points so emoji surrogate pairs stay intact.
            for (int i = 0; i < Math.abs(steps); i++) {
                if (steps < 0 && pos > 0) pos = Character.offsetByCodePoints(e.text, pos, -1);
                else if (steps > 0 && pos < e.text.length()) pos = Character.offsetByCodePoints(e.text, pos, 1);
            }
            int target = e.startOffset + pos;
            ic.setSelection(selectionAnchor < 0 ? target : selectionAnchor, target);
        } else {
            int code = steps < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
            for (int i = 0; i < Math.min(40, Math.abs(steps)); i++) {
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
            }
        }
    }

    void onCursorVertical(int direction) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null;
        clearLastCommittedWord();
        android.view.inputmethod.ExtractedText e = extracted(ic);
        if (e != null && e.text != null) {
            String text = e.text.toString();
            int pos = Math.max(0, Math.min(text.length(), e.selectionEnd));
            int start = text.lastIndexOf('\n', pos - 1) + 1;
            int column = text.codePointCount(start, pos);
            int targetStart, targetEnd;
            if (direction < 0) {
                targetEnd = Math.max(0, start - 1);
                targetStart = start == 0 ? 0 : text.lastIndexOf('\n', targetEnd - 1) + 1;
            } else {
                int end = text.indexOf('\n', pos);
                targetStart = end < 0 ? text.length() : end + 1;
                targetEnd = text.indexOf('\n', targetStart);
                if (targetEnd < 0) targetEnd = text.length();
            }
            int target = e.startOffset + text.offsetByCodePoints(targetStart,
                    Math.min(column, text.codePointCount(targetStart, targetEnd)));
            ic.setSelection(selectionAnchor < 0 ? target : selectionAnchor, target);
        } else {
            int code = direction < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN;
            int meta = selectionAnchor < 0 ? 0 : KeyEvent.META_SHIFT_ON;
            long now = android.os.SystemClock.uptimeMillis();
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta));
            ic.sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta));
        }
    }

    void deleteEditingCharacter() {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()) return;
        commitPending(ic);
        undo = null; selectionAnchor = -1;
        clearLastCommittedWord();
        CharSequence selected = ic.getSelectedText(0);
        if (selected != null && selected.length() > 0) ic.commitText("", 1);
        else {
            CharSequence before = ic.getTextBeforeCursor(64, 0);
            if (before != null && before.length() > 0) {
                int count = EmojiCatalog.trailingLength(before);
                if (count == 0) count = Character.charCount(Character.codePointBefore(before, before.length()));
                ic.deleteSurroundingText(count, 0);
            }
        }
    }

    @Override public void onEditing() {
        android.widget.LinearLayout body = ImePanels.column(this);
        ImePanels.text(this, body, "空格左右滑动移动光标；开启选择后用箭头扩选。");
        android.widget.LinearLayout arrows = ImePanels.row(this, body);
        ImePanels.button(this, arrows, "←", () -> onCursorMove(-1));
        android.widget.Button select = ImePanels.button(this, arrows,
                selectionAnchor < 0 ? "开始选择" : "结束选择", () -> {});
        select.setOnClickListener(v -> {
            InputConnection ic = getCurrentInputConnection();
            if (ic == null || !canFinishForEditing()) return;
            commitPending(ic); undo = null;
            android.view.inputmethod.ExtractedText e = extracted(ic);
            selectionAnchor = selectionAnchor >= 0 || e == null ? -1 : e.startOffset + e.selectionStart;
            select.setText(selectionAnchor < 0 ? "开始选择" : "结束选择");
        });
        ImePanels.button(this, arrows, "→", () -> onCursorMove(1));
        android.widget.LinearLayout vertical = ImePanels.row(this, body);
        ImePanels.button(this, vertical, "↑", () -> onCursorVertical(-1));
        ImePanels.button(this, vertical, "逐字删除", this::deleteEditingCharacter);
        ImePanels.button(this, vertical, "↓", () -> onCursorVertical(1));
        android.widget.LinearLayout actions = ImePanels.row(this, body);
        ImePanels.button(this, actions, "全选", () -> editAction(android.R.id.selectAll));
        android.widget.Button copy = ImePanels.button(this, actions, "复制", () -> editAction(android.R.id.copy));
        android.widget.Button cut = ImePanels.button(this, actions, "剪切", () -> editAction(android.R.id.cut));
        ImePanels.button(this, actions, "粘贴", () -> editAction(android.R.id.paste));
        copy.setEnabled(!secureField); cut.setEnabled(!secureField);
        android.widget.Button history = ImePanels.button(this, body, "剪贴板 · 最近记录", this::onClipboard);
        history.setEnabled(!secureField);
        android.widget.Button restore = ImePanels.button(this, body, "恢复上次误选的拼音", () -> {});
        restore.setEnabled(undo != null);
        restore.setOnClickListener(v -> {
            if (!restoreSelection()) { restore.setText("文本已变化，无法恢复"); restore.setEnabled(false); }
        });
        showPanel(ImePanels.wrap(this, "文本编辑", body, this::closePanel));
    }

    void editAction(int id) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null || !canFinishForEditing()
                || (secureField && (id == android.R.id.copy || id == android.R.id.cut))) return;
        commitPending(ic); undo = null; selectionAnchor = -1;
        if (id == android.R.id.copy || id == android.R.id.cut) {
            CharSequence selected = ic.getSelectedText(0);
            if (selected == null || selected.length() == 0) {
                android.widget.Toast.makeText(this, "请先选择文字", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
        }
        if (!ic.performContextMenuAction(id))
            android.widget.Toast.makeText(this, "当前应用不支持此编辑操作", android.widget.Toast.LENGTH_SHORT).show();
        else if (id == android.R.id.copy || id == android.R.id.cut) captureClipboard(false);
    }

    private void startClipboardTracking() {
        if (clipboardHistory != null) return;
        clipboardHistory = new ClipboardHistory(getSharedPreferences("clipboard_history", MODE_PRIVATE));
        clipboardManager = (android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        if (clipboardManager != null) {
            clipboardListener = () -> {
                if (!destroyed) captureClipboard(true);
            };
            clipboardManager.addPrimaryClipChangedListener(clipboardListener);
        }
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
        if (secureField) return;
        startClipboardTracking();
        captureClipboard(false);
        android.widget.LinearLayout body = ImePanels.column(this);
        showPanel(ImePanels.wrap(this, "剪贴板", body, this::closePanel));
        clipboardBody = body;
        renderClipboard();
    }

    private void renderClipboard() {
        if (clipboardBody == null) return;
        clipboardBody.removeAllViews();
        if (secureField) return;
        android.widget.TextView hint = ImePanels.text(this, clipboardBody, "最近 20 条 · 点按粘贴 · 仅保存在本机");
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
            return;
        }
        int padH = ImePanels.dp(this, 12), padV = ImePanels.dp(this, 8);
        int gap = ImePanels.dp(this, 6), rowGap = ImePanels.dp(this, 4);
        int removeSize = ImePanels.dp(this, 44);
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

            android.widget.Button remove = ImePanels.button(this, row, "×", () -> {
                clipboardHistory.remove(text); renderClipboard();
            });
            remove.setContentDescription("删除这条记录");
            remove.setLayoutParams(new android.widget.LinearLayout.LayoutParams(removeSize, removeSize));
        }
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
