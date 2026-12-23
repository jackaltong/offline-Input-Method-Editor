package com.minime.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Keyboard + candidate bar drawn by hand.
 *
 * Keys are drawn locally. The optional background is a bounded private bitmap;
 * no component can pull anything from the network.
 *
 * Two layouts are supported and can be switched at runtime:
 *   26-key QWERTY (full pinyin or English)
 *   9-key phone pad (digits, ambiguous pinyin decoding in PinyinEngine)
 */
public final class KeyboardView extends View {

    public interface Listener {
        void onChar(char c);
        /** 9-key tap carrying normalized key-center offset and event timestamp. */
        default void onT9Tap(char digit, float nx, float ny, long timeMs) { onChar(digit); }

        void onBackspace();

        void onEnter();

        void onSpace();

        void onModeToggle();
        default void onShiftManualChange(int newShift) {}

        void onLayoutToggle();
        default void onKeyboardPicker() { onLayoutToggle(); }
        default void onEnglishKeyboard() { onKeyboardPicker(); }
        default void onChineseKeyboard() { onKeyboardPicker(); }
        default void onEmoji() {}
        default void onHome() {}
        default void onVault() {}
        default void onHideKeyboard() {}
        default void onCompositionSyllable(int index) {}

        void onPage(int page);
        void onEditing();
        void onCursorMove(int steps);
        default void onComposingCursor(int position) {}

        void onCandidate(int index);

        /** Long-press confirmed deletion of a candidate (learned, composed, or predicted). */
        default void onCandidateDelete(int index, String word) {}

        void onClearUserDict();

        /** Long press on a 9-key digit: the user really wants that digit. */
        void onDigitLongPress(char digit);

        /** Tap a syllable to choose its reading and prefix characters. */
        void onSyllableTap(int index);
        default void onReading(String reading) {}
        default void onReadingToggle() {}
        default void onReadingReset() {}
        default void onSideReading(String reading) {}

        /** Tap on the clear mark of the pinyin strip: drop the whole input. */
        void onClearInput();

        void onSettings();

        void onSegment();

        /** One-tap paste of newly copied clipboard text shown in the idle toolbar. */
        default void onQuickClipPaste() {}

        /** Dismiss the one-tap clipboard suggestion without pasting. */
        default void onQuickClipDismiss() {}

        /** Manually clear post-commit next-word prediction candidates. */
        default void onClearPredictions() {}

        /** Open the dual-tab paste hub (recent clipboard history + custom quick replies). */
        default void onPasteHub() { onEditing(); }

        /** Open the built-in Simple / Scientific calculator from the number pad left rail. */
        default void onCalculator() {}

        /** Switch between right-hand and left-hand one-handed mode from the side rail. */
        default void onOneHandedSwitchHand() {}

        /** Exit one-handed mode back to full-width keyboard from the side rail "全" button. */
        default void onOneHandedExit() {}

        /** Switch English fancy font style (0=default, 1=bold, 2=script/花体, 3=magazine/杂志斜体, 4=italic). */
        default void onEnglishFontStyle(int style) {}
    }

    private static final int KEY_CHAR = 0;
    private static final int KEY_BACKSPACE = 1;
    private static final int KEY_ENTER = 2;
    private static final int KEY_SPACE = 3;
    private static final int KEY_MODE = 4;
    private static final int KEY_PAGE = 5;
    private static final int KEY_LAYOUT = 6;
    private static final int KEY_SHIFT = 7;
    private static final int KEY_SEGMENT = 8;
    private static final int KEY_EDIT = 9;
    private static final int KEY_CLEAR = 10;
    private static final int KEY_ENGLISH = 11, KEY_CHINESE = 12;
    private static final int KEY_PASTE_HUB = 13;
    public static final int PAGE_LETTERS = 0, PAGE_NUMBERS = 1, PAGE_SYMBOLS = 2;

    private static final String[] Q_ROW0 = {"q", "w", "e", "r", "t", "y", "u", "i", "o", "p"};
    private static final String[] Q_ROW1 = {"a", "s", "d", "f", "g", "h", "j", "k", "l"};
    private static final String NUMBER_CALC_TOKEN = "算";
    /** Number pad left rail: common %, arithmetic, comma/period, followed by calculator "算". */
    private static final List<String> NUMBER_SYMBOLS = java.util.Arrays.asList(
            "%", "+", "-", "*", "/", ",", ".", NUMBER_CALC_TOKEN);
    /** 9-key Chinese left rail: keeps ，。？！ on the first screen, scrollable for more. */
    private static final List<String> NINE_SYMBOLS = java.util.Arrays.asList(
            "，", "。", "？", "！",
            "、", "：", "；", "“",
            "”", "（", "）", "…",
            "—", "~", "·", "《",
            "》", "【", "】", "@",
            "#", "%", "/", "￥");
    private static final List<String> SYMBOL_CATEGORIES = java.util.Arrays.asList(
            "常用", "中文", "英文", "数学", "货币", "序号", "箭头", "特殊");
    private static final String[] SYMBOL_GROUPS = {
            ".@,?!:#_-/\\&*+=%()[]{}~$￥",
            "，。？！、；：“”‘’（）【】《》〈〉「」『』…—",
            ".,?!:;'\"()[]{}<>_-/\\|~`@#",
            "+−×÷=≠≈≡<>≤≥±∓√∛∞∑∏∫∂∆∴∵∝",
            "￥$€£¥₩₽₹¢₫฿₱₴₦₲₡₵₭₮₺₼₸₿¤元",
            "①②③④⑤⑥⑦⑧⑨⑩⑪⑫ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ零",
            "←↑→↓↔↕↖↗↘↙⇐⇑⇒⇓⇔⇕↩↪↶↷➔➜➤➥➦",
            "°℃℉‰‱§¶©®™✓✗★☆●○■□▲△◆◇♥♪·"
    };
    private int symbolCategory;
    /**
     * 9-key grid: {main label, small corner badge}. The pinyin letters own the
     * key face, the digit is only a small badge in the corner.
     */
    private static final String[][] NINE_GRID = {
            {"分词", "长按清空"}, {"abc", "2"}, {"def", "3"},
            {"ghi", "4"}, {"jkl", "5"}, {"mno", "6"},
            {"pqrs", "7"}, {"tuv", "8"}, {"wxyz", "9"}
    };

    private static final class Key {
        int type;
        String label;
        String sub;
        char ch;
        RectF rect = new RectF();
        float weight = 1f;
    }

    private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chipBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final List<Key> keys = new ArrayList<>();
    private final List<String> candidates = new ArrayList<>();
    private final List<RectF> candidateRects = new ArrayList<>();
    private String[] candidateLabels = new String[0];
    private float[] candidateWidths = new float[0];
    private float candidateTotalWidth;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Listener listener;
    private static final class TouchPointer {
        float x, y;
        final long downTime;
        boolean retired;
        TouchPointer(float x, float y, long downTime) {
            this.x = x;
            this.y = y;
            this.downTime = downTime;
        }
    }
    private final android.util.SparseArray<TouchPointer> touchPointers = new android.util.SparseArray<>();
    /** Newest unconsumed pointer owns the existing scroll/long-press gesture. */
    private int gesturePointer = -1;
    private Key pressedKey;
    private int pressedCandidate = -1;
    private String composing = "";
    private String editText = "";
    private final List<String> editCells = new ArrayList<>();
    private byte[] editCellStates = new byte[0];
    private final List<Integer> compositionBreaks = new ArrayList<>();
    private int editCursor, pressedCaret = -1;
    private float editScroll, editMaxScroll;
    private final Paint editPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean chinese = true;
    private boolean secure;
    private boolean nineKey;
    private int page;
    private int shift; // 0 lowercase, 1 next letter, 2 caps lock
    private long lastShift;

    private int[] rowCounts = new int[0];

    private final float density;
    private float barHeight;
    private float rowHeight;
    /** Height of each reading row and the raw-key editing row. */
    private float stripHeight;
    private float toolbarHeight;
    private float footerHeight;
    private float t9BlockHeight;
    private float symbolRowHeight;
    private float layoutTextScale = 1.0f;
    private int expandedRows = 5;
    private boolean compactLayout;
    private final RectF homeRect = new RectF(), clockRect = new RectF();
    private final RectF oneHandSwitchRect = new RectF(), oneHandFullRect = new RectF();
    private final Paint oneHandPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int oneHandedMode = OneHandedLayout.MODE_OFF;
    private float oneHandAnimFromLeft, oneHandAnimFromWidth;
    private float oneHandCurLeft, oneHandCurWidth;
    private long oneHandAnimStartMs;
    private static final long ONE_HAND_ANIM_MS = 170L;
    private final RectF quickClipPasteRect = new RectF(), quickClipDismissRect = new RectF();
    private final RectF clipIconRect = new RectF();
    private final Paint clipIconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String quickClipPreview;
    private final android.text.TextPaint clipTextPaint = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
    private boolean clockVisible;
    private int footerPressed = -1;
    private float footerDownX, footerDownY;
    private long footerDownTime, lastClockTapTime, lastVaultTapTime, lastVaultLaunchTime;
    private int clockTapCount, vaultTapCount;
    private static final long CLOCK_TAP_MAX_DURATION = 250, CLOCK_TAP_MAX_GAP = 400;
    private static final long VAULT_TAP_MAX_DURATION = 420, VAULT_TAP_MAX_GAP = 650;
    private static final long SKIN_FRAME_MS = 33L;
    private final DynamicSkinRenderer dynamicSkin;
    private final RectF bgArea = new RectF();
    private boolean sequentialReading;
    private int confirmedCount;
    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            invalidate();
            if (isShown() && clockVisible) handler.postDelayed(this, 60000 - System.currentTimeMillis() % 60000);
        }
    };
    private final Runnable skinTick = new Runnable() {
        @Override public void run() {
            if (shouldAnimateSkin()) {
                invalidate();
                handler.postDelayed(this, SKIN_FRAME_MS);
            }
        }
    };

    private final List<String> syllables = new ArrayList<>();
    private final List<RectF> syllableRects = new ArrayList<>();
    private final RectF clearRect = new RectF();
    private int pressedSyllable = -1;
    private boolean pressedClear;
    private final List<String> readings = new ArrayList<>();
    private final List<RectF> readingRects = new ArrayList<>();
    private final RectF readingToggleRect = new RectF();
    private final RectF readingResetRect = new RectF();
    private int focusedSyllable = -1, lockedCount, pressedReading = -1;
    private String selectedReading;
    private boolean pressedReadingToggle;
    private boolean pressedReadingReset;
    private float readingScroll, readingMaxScroll;
    private final List<String> sideReadings = new ArrayList<>();
    private final List<RectF> sideRects = new ArrayList<>();
    private final RectF sideRect = new RectF();
    private String selectedSide, sideRaw = "";
    private float sideScroll, sideMaxScroll, downY, lastY;
    private int pressedSide = -1;
    private final java.util.Set<String> partialCandidates = new java.util.HashSet<>();

    private Key longPressKey;
    private boolean longPressFired;
    private boolean deleteRepeated;
    private float candidateScroll, candidateMaxScroll, stripScroll, stripMaxScroll;
    private float downX, lastX;
    private int scrollArea; // 1 candidates, 2 syllables, 3 readings, 4 sidebar, 5 edit
    private boolean dragged;
    private KeyboardTheme theme;
    private android.graphics.Bitmap backgroundImage;
    private int backgroundTransparency = 65;
    private boolean expanded;
    private int pageStart, pageEnd;
    private final List<Integer> pageHistory = new ArrayList<>();
    private final RectF settingsRect = new RectF(), expandRect = new RectF();
    private final RectF clipboardRect = new RectF(), keyboardRect = new RectF();
    private final RectF emojiRect = new RectF();
    private final RectF enFontBtnRect = new RectF();
    private final RectF enFontBarRect = new RectF();
    private final RectF enFontCloseRect = new RectF();
    private final RectF[] enFontItemRects = new RectF[]{
            new RectF(), new RectF(), new RectF(), new RectF(), new RectF()
    };
    private boolean enFontBarOpen;
    private int englishFontStyle = EnglishFontStyle.STYLE_DEFAULT;
    private boolean englishFontAutoBypassed;
    private int englishFontBypassReason = EnglishFontStyle.BYPASS_NONE;
    private boolean seniorUpper26;
    private final RectF hideRect = new RectF();
    private final RectF clearPredRect = new RectF();
    private final RectF segmentRect = new RectF();
    private final RectF editClearRect = new RectF();
    private final RectF previewRect = new RectF();
    private final Paint previewBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF previousRect = new RectF(), nextRect = new RectF();
    private final RectF expandedBackRect = new RectF();
    private final Paint barIconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int longPressCandIndex = -1;
    private boolean candLongPressFired;
    private int confirmDeleteIndex = -1;
    private String confirmDeleteWord;
    private final RectF deleteCardRect = new RectF();
    private final RectF deleteCancelBtnRect = new RectF();
    private final RectF deleteConfirmBtnRect = new RectF();
    private int deleteDialogPressed;
    private boolean predictionMode;
    private boolean frequentHintEnabled = true;
    private final java.util.Set<String> frequentCandidates = new java.util.HashSet<>();
    private final Paint hintPulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long hintPulseStartMs;
    private int maxExpandedPageDepth;
    static final long HINT_PULSE_DURATION_MS = 1100L;
    private int panelPressed = -1;
    private float panelDownX, panelDownY;

    private final Runnable digitLongPress = new Runnable() {
        @Override
        public void run() {
            Key k = pressedKey;
            if (k == null || k != longPressKey) {
                return;
            }
            longPressFired = true;
            feedback();
            if (listener != null) {
                if (k.type == KEY_SEGMENT) listener.onClearInput();
                else if (hasStrip()) listener.onDigitLongPress(k.ch);
                else if (k.sub != null && k.sub.length() == 1 && Character.isDigit(k.sub.charAt(0))) {
                    listener.onDigitLongPress(k.sub.charAt(0));
                }
            }
            invalidate();
        }
    };

    private final Runnable repeatDelete = new Runnable() {
        @Override
        public void run() {
            if (pressedKey != null && pressedKey.type == KEY_BACKSPACE) {
                deleteRepeated = true;
                feedback();
                if (listener != null) {
                    listener.onBackspace();
                }
                handler.postDelayed(this, 70);
            }
        }
    };

    private final Runnable candLongPress = new Runnable() {
        @Override
        public void run() {
            int idx = longPressCandIndex;
            if (idx < 0 || idx >= candidates.size()) return;
            boolean validBar = !expanded && scrollArea == 1 && !dragged && pressedCandidate == idx;
            boolean validGrid = expanded && panelPressed == idx;
            if (!validBar && !validGrid) return;
            String word = candidates.get(idx);
            if (!hasHanzi(word)) return;
            candLongPressFired = true;
            pressedCandidate = -1;
            panelPressed = -1;
            longPressCandIndex = -1;
            confirmDeleteIndex = idx;
            confirmDeleteWord = word;
            deleteDialogPressed = 0;
            feedback();
            invalidate();
        }
    };

    private static boolean hasHanzi(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x3400 && c <= 0x9FFF) || (c >= 0xF900 && c <= 0xFAFF)) return true;
        }
        return false;
    }

    private static String stripLeadingPunctForDelete(String s) {
        if (s == null || s.isEmpty()) return "";
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '，' || c == '。' || c == '？' || c == '！' || c == '、'
                    || c == ',' || c == '.' || c == ' ') {
                i++;
            } else {
                break;
            }
        }
        return i > 0 ? s.substring(i) : s;
    }

    private void dismissDeleteConfirm() {
        confirmDeleteIndex = -1;
        confirmDeleteWord = null;
        deleteDialogPressed = 0;
    }

    public KeyboardView(Context context) {
        this(context, null);
    }

    public KeyboardView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        dynamicSkin = new DynamicSkinRenderer(context.getApplicationContext(), density);
        refreshAdaptiveMetrics(0);
        clockVisible = context.getSharedPreferences("minime", 0).getBoolean("show_clock", true);

        keyPaint.setColor(0xFF3B3F46);
        barPaint.setColor(0xFF22252A);
        textPaint.setColor(0xFFF2F3F5);
        textPaint.setTextSize(20 * density);
        textPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setColor(0xFF8A9099);
        hintPaint.setTextSize(13 * density);
        hintPaint.setTextAlign(Paint.Align.LEFT);
        subPaint.setColor(0xFFAEB5BF);
        subPaint.setTextSize(11 * density);
        subPaint.setTextAlign(Paint.Align.RIGHT);
        chipPaint.setColor(0xFFD8DDE5);
        chipPaint.setTextSize(16 * density);
        chipPaint.setTextAlign(Paint.Align.CENTER);
        chipBgPaint.setColor(0xFF2E3238);

        buildKeys();
        setTheme(KeyboardTheme.load(context));
        reloadBackground();
    }

    DynamicSkinRenderer dynamicSkin() { return dynamicSkin; }

    public void reloadBackground() {
        android.graphics.Bitmap old = backgroundImage;
        backgroundImage = KeyboardBackground.load(getContext());
        backgroundTransparency = KeyboardBackground.transparency(getContext());
        dynamicSkin.setSkin(DynamicSkinRenderer.currentId(getContext()));
        if (old != null) old.recycle();
        syncSkinLoop();
        invalidate();
    }

    private boolean shouldAnimateSkin() {
        return dynamicSkin.isActive() && isAttachedToWindow()
                && getVisibility() == VISIBLE && getWindowVisibility() == VISIBLE;
    }

    private void syncSkinLoop() {
        if (handler == null) return;
        handler.removeCallbacks(skinTick);
        if (shouldAnimateSkin()) {
            dynamicSkin.resetClock();
            handler.postDelayed(skinTick, SKIN_FRAME_MS);
        }
    }

    public void setTheme(KeyboardTheme value) {
        theme = value;
        setBackgroundColor(android.graphics.Color.TRANSPARENT);
        barPaint.setColor(theme.background);
        hintPaint.setColor(theme.muted());
        subPaint.setColor(theme.muted());
        invalidate();
    }

    public int floatingHeight() { return Math.round(stripHeight); }

    private int activeLayoutKind() {
        if (page == PAGE_SYMBOLS) return KeyboardLayoutMetrics.LAYOUT_SYMBOLS;
        if (page == PAGE_NUMBERS) return KeyboardLayoutMetrics.LAYOUT_NUMBERS;
        if (hasStrip()) return KeyboardLayoutMetrics.LAYOUT_T9;
        return KeyboardLayoutMetrics.LAYOUT_QWERTY;
    }

    private void refreshAdaptiveMetrics(int maxWindowHeightPx) {
        android.content.res.Resources res = getResources();
        android.util.DisplayMetrics dm = res.getDisplayMetrics();
        boolean isLand = res.getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int rows = rowCounts.length > 0 ? rowCounts.length : 5;
        KeyboardLayoutMetrics.Metrics m = KeyboardLayoutMetrics.compute(
                dm.widthPixels, dm.heightPixels, density, isLand, maxWindowHeightPx,
                activeLayoutKind(), rows);
        stripHeight = m.stripHeight;
        barHeight = m.barHeight;
        toolbarHeight = m.barHeight;
        rowHeight = m.rowHeight;
        t9BlockHeight = m.t9BlockHeight;
        symbolRowHeight = m.symbolRowHeight;
        footerHeight = m.footerHeight;
        layoutTextScale = m.textScale;
        expandedRows = m.expandedRows;
        compactLayout = m.compact;
    }

    /** Recomputes responsive vertical metrics after orientation or multi-window resize. */
    public void updateAdaptiveMetrics() {
        refreshAdaptiveMetrics(0);
        if (getWidth() > 0) layoutKeys(getWidth());
        requestLayout();
        invalidate();
    }

    @Override
    protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateAdaptiveMetrics();
    }
    public boolean hasFloatingComposition() { return hasEditStrip() && !editText.isEmpty(); }
    public void setClockVisible(boolean visible) {
        resetClockTaps();
        clockVisible = visible;
        getContext().getSharedPreferences("minime", 0).edit().putBoolean("show_clock", visible).apply();
        handler.removeCallbacks(clockTick);
        if (visible && isShown()) handler.post(clockTick);
        invalidate();
    }
    private void feedback() {
        feedback(false);
    }
    private void feedback(boolean specialKey) {
        if (getContext().getSharedPreferences("minime", 0).getBoolean("haptic", false))
            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        KeySoundEngine.playKey(getContext(), specialKey);
    }
    public void setReadingProgress(boolean active, int confirmed) {
        sequentialReading = active; confirmedCount = confirmed; invalidate();
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    // ------------------------------------------------------------- key layout

    private Key addKey(int type, String label, String sub, char ch, float weight) {
        Key k = new Key();
        k.type = type;
        k.label = label;
        k.sub = sub;
        k.ch = ch;
        k.weight = weight;
        keys.add(k);
        return k;
    }

    private void buildKeys() {
        cancelTouch();
        keys.clear();
        if (page != PAGE_LETTERS) {
            buildLiteralPage();
        } else if (nineKey && chinese) {
            buildNineKey();
        } else {
            buildQwerty();
        }
        // Rollover can fire Shift and press the next letter in the same event,
        // before Android has performed the requested layout.
        if (getWidth() > 0) layoutKeys(getWidth());
    }

    private void buildQwerty() {
        for (int i = 0; i < Q_ROW0.length; i++) {
            String s = Q_ROW0[i];
            String digitSub = String.valueOf((i + 1) % 10);
            addKey(KEY_CHAR, s, digitSub, s.charAt(0), 1f);
        }
        for (String s : Q_ROW1) {
            addKey(KEY_CHAR, s, null, s.charAt(0), 1f);
        }
        addKey(chinese ? KEY_SEGMENT : KEY_SHIFT, chinese ? "分词" : shift == 2 ? "⇪" : "⇧",
                chinese ? "长按清空" : null, '\0', 1.4f);
        for (String s : new String[]{"z","x","c","v","b","n","m"}) {
            addKey(KEY_CHAR, s, chinese && "v".equals(s) ? "ü" : null, s.charAt(0), 1f);
        }
        addKey(KEY_BACKSPACE, "⌫", null, '\0', 1.4f);
        punctuationRow();
        bottomRow();
        rowCounts = new int[]{10, 9, 9, 6, 5};
        if (!chinese && shift > 0) {
            for (Key k : keys) if (k.type == KEY_CHAR && k.ch >= 'a' && k.ch <= 'z') {
                k.ch = Character.toUpperCase(k.ch); k.label = String.valueOf(k.ch);
            }
        }
    }

    private void buildNineKey() {
        for (String[] g : NINE_GRID) {
            int type = KEY_CHAR;
            char ch = 0;
            if ("分词".equals(g[0])) {
                type = chinese ? KEY_SEGMENT : KEY_CHAR;
                ch = '1';
            } else if (!g[1].isEmpty()) {
                ch = g[1].charAt(0);
            } else if (g[0].length() == 1) {
                ch = g[0].charAt(0);
            }
            if ("⌫".equals(g[0])) {
                type = KEY_BACKSPACE;
                ch = '\0';
            }
            addKey(type, "分词".equals(g[0]) && !chinese ? "1" : g[0],
                    "分词".equals(g[0]) && !chinese ? null : g[1].isEmpty() ? null : g[1], ch,
                    "⌫".equals(g[0]) ? 1.3f : 1f);
        }
        punctuationRow();
        addKey(KEY_BACKSPACE, "⌫", null, '\0', 1.3f);
        bottomRow();
        rowCounts = new int[]{3, 3, 3, 7, 5};
    }

    private void punctuationRow() {
        for (char c : (chinese ? "，。？！" : ",.?!").toCharArray())
            addKey(KEY_CHAR, String.valueOf(c), null, c, 1);
        addKey(KEY_PASTE_HUB, "贴", null, '\0', 1.4f);
        addKey(hasStrip() ? KEY_CLEAR : KEY_LAYOUT, hasStrip() ? "重输" : "键盘",
                null, '\0', 1.4f);
    }

    private void bottomRow() {
        addKey(KEY_PAGE, "符", null, (char)PAGE_SYMBOLS, 1.4f);
        addKey(KEY_PAGE, "123", null, (char)PAGE_NUMBERS, 1.6f);
        addKey(KEY_SPACE, "空格", null, ' ', 4f);
        addKey(KEY_MODE, chinese ? "中/英" : "英/中", null, '\0', 1.6f);
        addKey(KEY_ENTER, "↵", null, '\n', 1.4f);
    }

    private void buildLiteralPage() {
        if (page == PAGE_NUMBERS) { buildNumbers(); return; }
        for (char c : SYMBOL_GROUPS[symbolCategory].toCharArray())
            addKey(KEY_CHAR, String.valueOf(c), null, c, 1);
        addKey(KEY_CHINESE, "中文", null, '\0', 1.4f);
        addKey(KEY_ENGLISH, "英文", null, '\0', 1.4f);
        addKey(KEY_PAGE, "123", null, (char)PAGE_NUMBERS, 1.4f);
        addKey(KEY_SPACE, "空格", null, ' ', 4.6f);
        addKey(KEY_BACKSPACE, "⌫", null, '\0', 1.2f);
        rowCounts = new int[]{5, 5, 5, 5, 5, 5};
    }

    private void buildNumbers() {
        for (char c : "1234567890".toCharArray())
            addKey(KEY_CHAR, String.valueOf(c), null, c, 1);
        addKey(KEY_PAGE, "返回", null, (char)PAGE_LETTERS, 1);
        addKey(KEY_BACKSPACE, "⌫", null, '\0', 1);
        addKey(KEY_CHINESE, "中文", null, '\0', 2f);
        addKey(KEY_ENGLISH, "英文", null, '\0', 2f);
        addKey(KEY_PAGE, "符号", null, (char)PAGE_SYMBOLS, 2f);
        addKey(KEY_SPACE, "空格", null, ' ', 4f);
        addKey(KEY_ENTER, "↵", null, '\n', 1);
        rowCounts = new int[]{3, 3, 3, 3, 5};
    }

    public void setNineKey(boolean nine) {
        if (nineKey == nine) {
            return;
        }
        nineKey = nine;
        sideScroll = 0;
        sideRects.clear();
        buildKeys();
        requestLayout();
        invalidate();
    }

    public boolean isNineKey() {
        return nineKey;
    }

    public void setOneHandedMode(int mode, boolean animate) {
        int next = OneHandedLayout.sanitizeMode(mode);
        if (oneHandedMode == next) return;
        int w = getWidth();
        if (animate && w > 0 && oneHandCurWidth > 0f) {
            oneHandAnimFromLeft = oneHandCurLeft;
            oneHandAnimFromWidth = oneHandCurWidth;
            oneHandAnimStartMs = android.os.SystemClock.uptimeMillis();
        } else {
            oneHandAnimStartMs = 0L;
        }
        oneHandedMode = next;
        cancelTouch();
        if (w > 0) layoutKeys(w);
        if (oneHandAnimStartMs > 0L) postInvalidateOnAnimation();
        else invalidate();
    }

    public int getOneHandedMode() {
        return oneHandedMode;
    }

    public void setPage(int value) {
        if (page != value) { sideScroll = 0; sideRects.clear(); }
        page = value;
        buildKeys();
        requestLayout();
        invalidate();
    }

    private boolean hasStrip() { return nineKey && chinese && page == PAGE_LETTERS; }
    private boolean hasEditStrip() { return chinese && page == PAGE_LETTERS; }
    private float editTop() { return 0; }
    private float candidateTop() { return stripHeight; }
    private float keyTop() { return stripHeight + toolbarHeight; }
    private float keyAreaHeight() {
        return hasStrip() ? (t9BlockHeight + rowHeight)
                : page == PAGE_SYMBOLS ? (5f * symbolRowHeight + rowHeight)
                : rowHeight * rowCounts.length;
    }
    private float footerTop() { return keyTop() + keyAreaHeight(); }
    private boolean idle() { return composing.isEmpty() && editText.isEmpty() && candidates.isEmpty(); }
    private boolean showStripSegmentAction() {
        return selectedSide != null || focusedSyllable >= 0 || sequentialReading;
    }

    private float editRight() {
        float right = getWidth();
        if (!nineKey) right -= 38 * density;
        if (showStripSegmentAction()) right -= 52 * density;
        return right;
    }
    private float editCellWidth(int index) {
        int length = editCells.get(index).length();
        // 18dp monospace glyphs advance about 10.8dp. A 12dp cell leaves
        // a small readable gap without making a syllable look space-separated.
        return ((length == 1 ? 12 : 8 * length + 8) + (syllableEnd(index) ? 6 : 0)) * density;
    }
    private boolean syllableEnd(int index) {
        if (compositionBreaks.contains(index + 1)) return true;
        if (!hasEditStrip() || index >= editCells.size() - 1) return false;
        int offset = 0;
        for (String s : syllables) {
            offset += s.length();
            if (index + 1 == offset) return true;
        }
        return false;
    }
    private float editBoundary(int index) {
        float x = 16 * density;
        for (int i = 0; i < index; i++) x += editCellWidth(i);
        return x;
    }
    private boolean inEditStrip(float y) {
        return hasEditStrip() && !editText.isEmpty() && y >= editTop() && y < editTop() + stripHeight;
    }
    private int caretAt(float x) {
        float target = x + editScroll, left = 16 * density;
        for (int i = 0; i < editCells.size(); i++) {
            float width = editCellWidth(i);
            if (target < left + width / 2) return i;
            left += width;
        }
        return editCells.size();
    }

    public void setCompositionEditor(String text, int cursor) {
        text = text == null ? "" : text;
        List<String> cells = new ArrayList<>();
        for (int i = 0; i < text.length(); i++) cells.add(text.substring(i, i + 1));
        setCompositionEditor(cells, cursor);
    }

    public void setCompositionBreaks(List<Integer> breaks) {
        compositionBreaks.clear();
        compositionBreaks.addAll(breaks);
        invalidate();
    }

    public void setCompositionEditor(List<String> cells, int cursor) {
        setCompositionEditor(cells, null, cursor);
    }

    public void setCompositionEditor(List<String> cells, byte[] states, int cursor) {
        float oldTop = keyTop();
        cursor = Math.max(0, Math.min(cells.size(), cursor));
        byte[] nextStates = (states != null && states.length == cells.size())
                ? java.util.Arrays.copyOf(states, states.length) : new byte[cells.size()];
        boolean contentChanged = !editCells.equals(cells);
        boolean stateChanged = !java.util.Arrays.equals(editCellStates, nextStates);
        boolean changed = contentChanged || stateChanged || editCursor != cursor;
        editCells.clear();
        editCells.addAll(cells);
        editCellStates = nextStates;
        StringBuilder text = new StringBuilder();
        for (String cell : cells) text.append(cell);
        editText = text.toString();
        editCursor = cursor;
        if (contentChanged) {
            candidateScroll = 0;
            expanded = false;
            pageStart = 0;
            pageHistory.clear();
        }
        if (changed) revealEditCursor();
        if (oldTop != keyTop()) requestLayout();
        invalidate();
    }

    private void revealEditCursor() {
        editMaxScroll = Math.max(0, editBoundary(editCells.size()) + 16 * density - editRight());
        float caret = editBoundary(editCursor);
        if (caret - editScroll < 16 * density) editScroll = caret - 16 * density;
        if (caret - editScroll > editRight() - 16 * density)
            editScroll = caret - editRight() + 16 * density;
        editScroll = Math.max(0, Math.min(editMaxScroll, editScroll));
    }

    // ---------------------------------------------------------------- state

    public void setComposing(String text) {
        float oldTop = keyTop();
        composing = text == null ? "" : text;
        if (oldTop != keyTop()) requestLayout();
        invalidate();
    }

    /** Sets or clears the one-tap clipboard preview shown in the idle toolbar across all layouts. */
    public void setQuickClipPreview(String preview) {
        String next = (preview == null || preview.isEmpty()) ? null : preview;
        if (next == null ? quickClipPreview == null : next.equals(quickClipPreview)) return;
        quickClipPreview = next;
        invalidate();
    }

    public void setPredictionMode(boolean active) {
        if (predictionMode == active) return;
        predictionMode = active;
        if (active) hintPulseStartMs = 0L;
        invalidate();
    }

    public void setFrequentHintEnabled(boolean enabled) {
        frequentHintEnabled = enabled;
        if (!enabled) hintPulseStartMs = 0L;
    }

    public void setFrequentCandidates(java.util.Set<String> words) {
        frequentCandidates.clear();
        if (words != null) frequentCandidates.addAll(words);
    }

    public void setCandidates(List<String> list) {
        float oldTop = keyTop();
        if (list == null || !candidates.equals(list)) {
            candidateScroll = 0;
            dismissDeleteConfirm();
            if (list == null || list.isEmpty() || !expanded) {
                pageStart = 0;
                pageHistory.clear();
                maxExpandedPageDepth = 0;
                hintPulseStartMs = 0L;
            } else if (pageStart >= list.size()) {
                pageStart = 0;
                pageHistory.clear();
                maxExpandedPageDepth = 0;
                hintPulseStartMs = 0L;
            }
        }
        candidates.clear();
        if (list != null) {
            candidates.addAll(list);
        }
        rebuildCandidateWidths();
        if (candidates.isEmpty()) {
            expanded = false;
            hintPulseStartMs = 0L;
        }
        if (oldTop != keyTop()) requestLayout();
        invalidate();
    }

    private void rebuildCandidateWidths() {
        int n = candidates.size();
        candidateLabels = new String[n];
        candidateWidths = new float[n];
        float savedSize = textPaint.getTextSize();
        textPaint.setTextSize(20 * density);
        float total = 4 * density;
        for (int i = 0; i < n; i++) {
            String lbl = candidateLabel(i);
            candidateLabels[i] = lbl;
            float w = textPaint.measureText(lbl) + 18 * density;
            candidateWidths[i] = w;
            total += w;
        }
        candidateTotalWidth = total;
        textPaint.setTextSize(savedSize);
    }

    /** Pinyin chips of the editable strip; null or empty hides the chips. */
    public void setSyllables(List<String> list) {
        if (list == null || !syllables.equals(list)) stripScroll = 0;
        syllables.clear();
        if (list != null) {
            syllables.addAll(list);
        }
        invalidate();
    }

    public void setReadings(List<String> list, int focus, int locks, String selected) {
        if (focus != focusedSyllable || list == null || !readings.equals(list)) readingScroll = 0;
        focusedSyllable = focus;
        lockedCount = locks;
        selectedReading = selected;
        readings.clear();
        if (list != null) readings.addAll(list);
        invalidate();
    }

    public void setSideReadings(List<String> list, String selected, String raw) {
        if (page == PAGE_LETTERS && !sideRaw.equals(raw)) sideScroll = 0;
        sideRaw = raw;
        selectedSide = selected;
        sideReadings.clear();
        if (list != null) sideReadings.addAll(list);
        invalidate();
    }

    public void setPartialCandidates(java.util.Set<String> words) {
        partialCandidates.clear();
        partialCandidates.addAll(words);
        rebuildCandidateWidths();
        invalidate();
    }

    private String candidateLabel(int index) {
        String word = candidates.get(index);
        return partialCandidates.contains(word) ? word + "›" : word;
    }

    private boolean sideShowingReadings() { return page == PAGE_LETTERS && hasStrip() && !sideReadings.isEmpty(); }
    private boolean sideShowingSymbols() { return page == PAGE_LETTERS && hasStrip() && sideReadings.isEmpty(); }
    private boolean sideActive() { return page != PAGE_LETTERS || hasStrip(); }
    private List<String> sideItems() {
        if (page == PAGE_NUMBERS) return NUMBER_SYMBOLS;
        if (page == PAGE_SYMBOLS) return SYMBOL_CATEGORIES;
        return sideReadings.isEmpty() ? NINE_SYMBOLS : sideReadings;
    }

    public void setChineseMode(boolean zh) {
        chinese = zh;
        if (chinese) enFontBarOpen = false;
        shift = 0;
        sideScroll = 0;
        sideRects.clear();
        buildKeys();
        requestLayout();
        invalidate();
    }

    /** Updates Shift state automatically without ever overriding user Caps Lock (shift == 2). */
    public void setAutoShift(int targetShift, boolean allowCapsLock) {
        if (chinese || page != PAGE_LETTERS) return;
        if (!allowCapsLock && shift == 2) return;
        if (targetShift < 0 || targetShift > 2) return;
        if (shift == targetShift) return;
        shift = targetShift;
        buildKeys();
        requestLayout();
        invalidate();
    }

    public void setSeniorUpper26(boolean enabled) {
        if (seniorUpper26 == enabled) return;
        seniorUpper26 = enabled;
        invalidate();
    }

    public void setEnglishFontStyle(int style) {
        setEnglishFontState(style, false, EnglishFontStyle.BYPASS_NONE);
    }

    public void setEnglishFontState(int effectiveStyle, boolean autoBypassed, int bypassReason) {
        int s = EnglishFontStyle.sanitize(effectiveStyle);
        if (englishFontStyle == s && englishFontAutoBypassed == autoBypassed
                && englishFontBypassReason == bypassReason) return;
        englishFontStyle = s;
        englishFontAutoBypassed = autoBypassed;
        englishFontBypassReason = bypassReason;
        invalidate();
    }

    public void setSecure(boolean secureInput) {
        secure = secureInput;
        invalidate();
    }

    // -------------------------------------------------------------- drawing

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int hMode = MeasureSpec.getMode(heightMeasureSpec);
        int hCap = (hMode == MeasureSpec.AT_MOST || hMode == MeasureSpec.EXACTLY)
                ? MeasureSpec.getSize(heightMeasureSpec) : 0;
        refreshAdaptiveMetrics(hCap);
        int height = Math.round(footerTop() + footerHeight);
        if (hMode == MeasureSpec.EXACTLY && hCap > 0) {
            height = hCap;
        } else if (hMode == MeasureSpec.AT_MOST && hCap > 0 && height > hCap) {
            height = hCap;
        }
        setMeasuredDimension(width, height);
        layoutKeys(width);
    }

    private void layoutKeys(int totalWidth) {
        sideRect.setEmpty();
        oneHandSwitchRect.setEmpty();
        oneHandFullRect.setEmpty();
        float top = keyTop();
        int idx = 0;
        float gap = (hasStrip() ? 3.2f : 2.6f) * density;
        float vGap = (compactLayout ? 2.0f : 3.0f) * density;
        OneHandedLayout.Metrics oh = OneHandedLayout.compute(
                totalWidth, density, oneHandedMode, hasStrip(), top, footerTop());
        float side = oh.kbLeft;
        float width = oh.kbWidth;
        if (oneHandAnimStartMs > 0L && totalWidth > 0) {
            long elapsed = android.os.SystemClock.uptimeMillis() - oneHandAnimStartMs;
            if (elapsed >= ONE_HAND_ANIM_MS) {
                oneHandAnimStartMs = 0L;
            } else {
                float p = OneHandedLayout.easeOutCubic(Math.max(0f, elapsed / (float) ONE_HAND_ANIM_MS));
                side = OneHandedLayout.lerp(oneHandAnimFromLeft, oh.kbLeft, p);
                width = OneHandedLayout.lerp(oneHandAnimFromWidth, oh.kbWidth, p);
            }
        }
        oneHandCurLeft = side;
        oneHandCurWidth = width;
        if (oh.active) {
            oneHandSwitchRect.set(oh.switchLeft, oh.switchTop, oh.switchRight, oh.switchBottom);
            oneHandFullRect.set(oh.fullLeft, oh.fullTop, oh.fullRight, oh.fullBottom);
        }
        if (page == PAGE_SYMBOLS) {
            float left = width * .14f, cell = (width - left) / 5;
            float symbolRow = symbolRowHeight, block = 5 * symbolRow;
            int count = SYMBOL_GROUPS[symbolCategory].length();
            sideRect.set(side, top + vGap, side + left - gap, top + block - vGap);
            for (int i = 0; i < count; i++) {
                float x = side + left + (i % 5) * cell, y = top + (i / 5) * symbolRow;
                keys.get(i).rect.set(x, y + vGap, x + cell - gap, y + symbolRow - vGap);
            }
            float x = side;
            for (int i = count; i < keys.size(); i++) {
                Key k = keys.get(i);
                float w = width * k.weight / 10;
                k.rect.set(x, top + block + vGap, x + w - gap, top + block + rowHeight - vGap);
                x += w;
            }
            return;
        }
        if (page == PAGE_NUMBERS) {
            float left = width * .14f;
            float cell = (width - left) / 3;
            for (int i = 0; i < 9; i++) {
                float x = side + left + (i % 3) * cell, y = top + (i / 3) * rowHeight;
                keys.get(i).rect.set(x, y + vGap, x + cell - gap, y + rowHeight - vGap);
            }
            for (int i = 0; i < 3; i++) {
                float x = side + left + i * cell;
                keys.get(new int[]{10, 9, 11}[i]).rect.set(x, top + 3 * rowHeight + vGap,
                        x + cell - gap, top + 4 * rowHeight - vGap);
            }
            sideRect.set(side, top + vGap, side + left - gap, top + 4 * rowHeight - vGap);
            layoutActionRow(12, 5, side, top + 4 * rowHeight, width);
            return;
        }
        if (hasStrip()) {
            float left = width * .14f, right = width * .18f;
            float cell = (width - left - right) / 3;
            float block = t9BlockHeight;
            float sideRow = block / 4;
            for (int i = 0; i < 9; i++) {
                float x = side + left + (i % 3) * cell;
                float y = top + (i / 3) * block / 3;
                keys.get(i).rect.set(x, y + vGap, x + cell - gap, y + block / 3 - vGap);
            }
            for (int i = 0; i < 4; i++)
                keys.get(9 + i).rect.set(side, top + i * sideRow + vGap,
                        side + left - gap, top + (i + 1) * sideRow - vGap);
            sideRect.set(side, top + vGap, side + left - gap, top + block - vGap);
            // Right column (top to bottom): Backspace (moderate height ~36%) -> 重输 (~32%) -> 贴 (~32%)
            float x = side + width - right;
            float yDelEnd = top + block * 0.36f;
            float yClearEnd = top + block * 0.68f;
            keys.get(15).rect.set(x, top + vGap, side + width - gap, yDelEnd - vGap);
            keys.get(14).rect.set(x, yDelEnd + vGap, side + width - gap, yClearEnd - vGap);
            keys.get(13).rect.set(x, yClearEnd + vGap, side + width - gap, top + block - vGap);
            layoutActionRow(16, 5, side, top + block, width);
            return;
        }
        for (int row = 0; row < rowCounts.length; row++) {
            int n = rowCounts[row];
            if (row == rowCounts.length - 1) {
                layoutActionRow(idx, n, side, top, width);
                break;
            }
            float totalWeight = 0;
            for (int i = 0; i < n; i++) {
                totalWeight += keys.get(idx + i).weight;
            }
            float x = side;
            for (int i = 0; i < n; i++) {
                Key k = keys.get(idx + i);
                float w = width * (k.weight / totalWeight) - gap;
                k.rect.set(x, top + vGap, x + w, top + rowHeight - vGap);
                x += w + gap;
            }
            idx += n;
            top += rowHeight;
        }
    }

    /** Every text/number layout shares a balanced main action key (adaptive in one-handed mode). */
    private void layoutActionRow(int first, int count, float side, float top, float width) {
        float gap = 3.0f * density;
        float vGap = (compactLayout ? 2.0f : 3.0f) * density;
        float action = Math.min(64 * density, width * 0.21f);
        float remaining = width - action - gap, weight = 0, x = side;
        for (int i = 0; i < count - 1; i++) weight += keys.get(first + i).weight;
        for (int i = 0; i < count - 1; i++) {
            Key k = keys.get(first + i);
            float w = remaining * k.weight / weight;
            k.rect.set(x, top + vGap, x + w - gap, top + rowHeight - vGap);
            x += w;
        }
        keys.get(first + count - 1).rect.set(side + width - action - gap, top + vGap,
                side + width - gap, top + rowHeight - vGap);
    }

    private static boolean isLatinLabel(String label) {
        if (label.length() < 2) {
            return false;
        }
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c < 'a' || c > 'z') {
                return false;
            }
        }
        return true;
    }

    private String modeHint() {
        if (secure) {
            return "安全输入：不学习、不记忆";
        }
        if (page == PAGE_NUMBERS) return "左侧下滑开「算」计算器 · 空格滑动移光标";
        if (page == PAGE_SYMBOLS) return "左侧滑动选分类 · 点按输入符号";
        if (!chinese) {
            return shift == 2 ? "英文补全 · 大写锁定" : "英文 · 点候选补全，空格保留原文";
        }
        if (nineKey) {
            return "九键拼音 · 长按数字键可输入数字";
        }
        return "全拼 · 支持简拼/混拼 · 长按顶排输数字";
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        revealEditCursor();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        boolean hasDynamic = dynamicSkin.isActive();
        int fgText = hasDynamic ? 0xFFF2F6FC : theme.text();
        int mutedFg = hasDynamic ? 0xFFAAB8CC : theme.muted();
        int accentFg = hasDynamic ? theme.accentOnDark() : theme.accent;
        hintPaint.setColor(mutedFg);
        subPaint.setColor(mutedFg);
        canvas.drawRect(0, candidateTop(), getWidth(), getHeight(), barPaint);
        drawCompositionEditor(canvas);
        float top = candidateTop(), bottom = keyTop();
        canvas.drawRect(0, top, getWidth(), bottom, barPaint);
        bgArea.set(0, candidateTop(), getWidth(), getHeight());
        if (hasDynamic) {
            dynamicSkin.draw(canvas, bgArea, backgroundTransparency, android.os.SystemClock.uptimeMillis());
            barPaint.setColor(0xA60B101D);
            canvas.drawRect(0, top, getWidth(), bottom, barPaint);
            canvas.drawRect(0, footerTop(), getWidth(), getHeight(), barPaint);
            barPaint.setColor(theme.background);
        } else {
            KeyboardBackground.draw(canvas, backgroundImage, bgArea, backgroundTransparency);
            if (backgroundImage != null) {
                barPaint.setAlpha(215);
                canvas.drawRect(0, top, getWidth(), bottom, barPaint);
                canvas.drawRect(0, footerTop(), getWidth(), getHeight(), barPaint);
                barPaint.setAlpha(255);
            }
        }
        settingsRect.setEmpty();
        clipboardRect.setEmpty();
        keyboardRect.setEmpty();
        emojiRect.setEmpty();
        enFontBtnRect.setEmpty();
        enFontBarRect.setEmpty();
        enFontCloseRect.setEmpty();
        for (RectF rf : enFontItemRects) rf.setEmpty();
        quickClipPasteRect.setEmpty();
        quickClipDismissRect.setEmpty();
        clearPredRect.setEmpty();
        boolean showClearPred = !idle() && !candidates.isEmpty() && predictionMode;
        if (showClearPred) {
            hideRect.set(getWidth() - 38 * density, top, getWidth(), bottom);
            clearPredRect.set(hideRect.left - 36 * density, top, hideRect.left, bottom);
            expandRect.set(clearPredRect.left - 44 * density, top, clearPredRect.left, bottom);
        } else {
            hideRect.set(getWidth() - 40 * density, top, getWidth(), bottom);
            expandRect.set(hideRect.left - 48 * density, top, hideRect.left, bottom);
        }
        boolean showEnFontBar = idle() && !chinese && enFontBarOpen;
        boolean showQuickClip = !showEnFontBar && idle() && quickClipPreview != null && !quickClipPreview.isEmpty();
        if (showEnFontBar) {
            enFontBarRect.set(6 * density, top + 4 * density, hideRect.left - 2 * density, bottom - 4 * density);
            float closeW = 34 * density;
            enFontCloseRect.set(enFontBarRect.right - closeW, enFontBarRect.top, enFontBarRect.right, enFontBarRect.bottom);
            float avail = Math.max(80 * density, enFontCloseRect.left - enFontBarRect.left - 6 * density);
            float[] weights = {1.45f, 1.0f, 1.0f, 1.0f, 1.0f};
            float wSum = 5.45f;
            float fx = enFontBarRect.left + 4 * density;
            for (int fi = 0; fi < EnglishFontStyle.STYLE_COUNT; fi++) {
                float iw = avail * (weights[fi] / wSum);
                enFontItemRects[fi].set(fx, enFontBarRect.top, fx + iw, enFontBarRect.bottom);
                fx += iw;
            }
            expandRect.setEmpty();
        } else if (showQuickClip) {
            quickClipDismissRect.set(hideRect.left - 40 * density, top, hideRect.left, bottom);
            quickClipPasteRect.set(8 * density, top + 5 * density, quickClipDismissRect.left - 2 * density, bottom - 5 * density);
            expandRect.setEmpty();
        } else if (idle()) {
            if (!chinese) {
                float slot = hideRect.left / 5f;
                settingsRect.set(0, top, slot, bottom);
                clipboardRect.set(slot, top, slot * 2f, bottom);
                keyboardRect.set(slot * 2f, top, slot * 3f, bottom);
                emojiRect.set(slot * 3f, top, slot * 4f, bottom);
                enFontBtnRect.set(slot * 4f, top, hideRect.left, bottom);
            } else {
                settingsRect.set(0, top, hideRect.left / 4f, bottom);
                clipboardRect.set(settingsRect.right, top, hideRect.left / 2f, bottom);
                keyboardRect.set(clipboardRect.right, top, hideRect.left * 3 / 4f, bottom);
                emojiRect.set(keyboardRect.right, top, hideRect.left, bottom);
            }
            expandRect.setEmpty();
        }

        textPaint.setTextSize(20 * density);
        float x = 4 * density - candidateScroll;
        float baseline = top + barHeight * 0.62f;
        canvas.save();
        canvas.clipRect(0, top, expandRect.left, bottom);
        if (!candidates.isEmpty() && !expanded) {
            int n = candidates.size();
            while (candidateRects.size() < n) candidateRects.add(new RectF());
            while (candidateRects.size() > n) candidateRects.remove(candidateRects.size() - 1);
            textPaint.setTextAlign(Paint.Align.LEFT);
            canvas.save();
            canvas.clipRect(0, top, expandRect.left, bottom);
            for (int i = 0; i < n; i++) {
                float w = candidateWidths[i];
                candidateRects.get(i).set(x, top, x + w, bottom);
                if (x + w >= 0f && x <= expandRect.left) {
                    textPaint.setColor(i == 0 ? accentFg : fgText);
                    canvas.drawText(candidateLabels[i], x + 9 * density, baseline, textPaint);
                }
                x += w;
            }
            candidateMaxScroll = Math.max(0, candidateTotalWidth - expandRect.left);
            canvas.restore();
            textPaint.setTextAlign(Paint.Align.CENTER);
        } else {
            candidateRects.clear();
            if (expanded) {
                canvas.drawText((predictionMode ? "联想词 · 第 " : "候选词 · 第 ") + (pageHistory.size() + 1) + " 页",
                        14 * density, baseline, hintPaint);
            } else if (!idle()) {
                canvas.drawText("继续输入拼音", 12 * density, baseline, hintPaint);
            }
        }
        canvas.restore();
        textPaint.setColor(fgText);
        if (showEnFontBar) {
            // Reference floating pill font selector bar: 默认字体 | 𝗔𝗯𝗰 | 𝓐𝓫𝓬 | 𝑨𝒃𝒄 | 𝐴𝑏𝑐 | ×
            int barBg = hasDynamic ? 0xEB152034 : (theme.night ? 0xFF252D3D : 0xFFFFFFFF);
            chipBgPaint.setColor(barBg);
            float rad = enFontBarRect.height() * 0.5f;
            canvas.drawRoundRect(enFontBarRect, rad, rad, chipBgPaint);
            barIconPaint.setStyle(Paint.Style.STROKE);
            barIconPaint.setStrokeWidth(1.0f * density);
            barIconPaint.setColor(hasDynamic || theme.night ? 0x33FFFFFF : 0x1A000000);
            canvas.drawRoundRect(enFontBarRect, rad, rad, barIconPaint);
            for (int fi = 0; fi < EnglishFontStyle.STYLE_COUNT; fi++) {
                RectF r = enFontItemRects[fi];
                boolean active = englishFontStyle == fi;
                textPaint.setTextSize((fi == 0 ? 13.5f : 16.5f) * density);
                textPaint.setFakeBoldText(active);
                textPaint.setColor(active ? accentFg : fgText);
                float cy = r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f;
                canvas.drawText(EnglishFontStyle.LABELS[fi], r.centerX(), cy, textPaint);
            }
            textPaint.setFakeBoldText(false);
            int divCol = (mutedFg & 0x00FFFFFF) | 0x44000000;
            chipBgPaint.setColor(divCol);
            canvas.drawRect(enFontCloseRect.left, enFontBarRect.top + 8 * density,
                    enFontCloseRect.left + density, enFontBarRect.bottom - 8 * density, chipBgPaint);
            textPaint.setColor(mutedFg);
            textPaint.setTextSize(17.5f * density);
            canvas.drawText("×", enFontCloseRect.centerX(),
                    enFontCloseRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
            textPaint.setColor(fgText);
        } else if (showQuickClip) {
            // Pill card for one-tap clipboard paste across 9-key, 26-key, English, numbers & symbols
            int pillBg = hasDynamic ? 0xCC162236 : theme.surface();
            if (panelPressed == -12) pillBg = KeyboardTheme.blend(pillBg, fgText, .16f);
            chipBgPaint.setColor(pillBg);
            canvas.drawRoundRect(quickClipPasteRect, 10 * density, 10 * density, chipBgPaint);
            // Minimalist double-sheet clipboard icon on the left
            float iconLeft = quickClipPasteRect.left + 11 * density;
            float iconCy = quickClipPasteRect.centerY();
            float iw = 10.5f * density, ih = 12.5f * density;
            clipIconPaint.setStyle(Paint.Style.STROKE);
            clipIconPaint.setStrokeWidth(1.5f * density);
            clipIconPaint.setColor(accentFg);
            clipIconRect.set(iconLeft, iconCy - ih * 0.55f, iconLeft + iw, iconCy + ih * 0.35f);
            canvas.drawRoundRect(clipIconRect, 2f * density, 2f * density, clipIconPaint);
            clipIconRect.set(iconLeft + 3.2f * density, iconCy - ih * 0.32f,
                    iconLeft + iw + 3.2f * density, iconCy + ih * 0.58f);
            canvas.drawRoundRect(clipIconRect, 2f * density, 2f * density, clipIconPaint);
            // Ellipsized single-line clipboard text preview
            float textLeft = iconLeft + iw + 11 * density;
            float availW = Math.max(24 * density, quickClipPasteRect.right - textLeft - 10 * density);
            clipTextPaint.setColor(fgText);
            clipTextPaint.setTextSize(15.5f * density);
            clipTextPaint.setTextAlign(Paint.Align.LEFT);
            CharSequence shown = android.text.TextUtils.ellipsize(
                    quickClipPreview, clipTextPaint, availW, android.text.TextUtils.TruncateAt.END);
            float textY = quickClipPasteRect.centerY() - (clipTextPaint.descent() + clipTextPaint.ascent()) / 2f;
            canvas.drawText(shown, 0, shown.length(), textLeft, textY, clipTextPaint);
            // Clean '×' dismiss button
            textPaint.setColor(hasDynamic ? 0xFFAAB8CC : theme.muted());
            textPaint.setTextSize(19 * density);
            canvas.drawText("×", quickClipDismissRect.centerX(),
                    quickClipDismissRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
            textPaint.setColor(fgText);
        } else if (idle()) {
            textPaint.setTextSize((chinese ? 14f : 12.5f) * density);
            float cy = (top + bottom) / 2 - (textPaint.descent() + textPaint.ascent()) / 2;
            canvas.drawText(chinese ? "⚙ 设置" : "⚙设置", settingsRect.centerX(), cy, textPaint);
            canvas.drawText(chinese ? "▣ 剪贴板" : "▣剪贴板", clipboardRect.centerX(), cy, textPaint);
            canvas.drawText(chinese ? "▦ 键盘" : "▦键盘", keyboardRect.centerX(), cy, textPaint);
            canvas.drawText(chinese ? "☺ 表情" : "☺表情", emojiRect.centerX(), cy, textPaint);
            if (!chinese && !enFontBtnRect.isEmpty()) {
                String fontLabel;
                if (englishFontStyle != EnglishFontStyle.STYLE_DEFAULT) {
                    chipBgPaint.setColor((0x24 << 24) | (accentFg & 0x00FFFFFF));
                    canvas.drawRoundRect(
                            enFontBtnRect.left + 3 * density, enFontBtnRect.top + 7 * density,
                            enFontBtnRect.right - 3 * density, enFontBtnRect.bottom - 7 * density,
                            9 * density, 9 * density, chipBgPaint);
                    textPaint.setColor(accentFg);
                    textPaint.setFakeBoldText(true);
                    fontLabel = EnglishFontStyle.LABELS[englishFontStyle];
                } else if (englishFontAutoBypassed) {
                    chipBgPaint.setColor((0x1C << 24) | (mutedFg & 0x00FFFFFF));
                    canvas.drawRoundRect(
                            enFontBtnRect.left + 3 * density, enFontBtnRect.top + 7 * density,
                            enFontBtnRect.right - 3 * density, enFontBtnRect.bottom - 7 * density,
                            9 * density, 9 * density, chipBgPaint);
                    textPaint.setColor(mutedFg);
                    fontLabel = EnglishFontStyle.bypassBadgeLabel(englishFontBypassReason);
                } else {
                    fontLabel = "𝒜字体";
                }
                canvas.drawText(fontLabel, enFontBtnRect.centerX(), cy, textPaint);
                textPaint.setFakeBoldText(false);
                textPaint.setColor(fgText);
            }
        } else if (!candidates.isEmpty()) {
            // Prominent rounded pill + bold vector chevron for expand/collapse candidates
            int pillBg = hasDynamic ? 0x99192438
                    : (theme.night ? 0xFF283040 : KeyboardTheme.blend(theme.surface(), fgText, .06f));
            if (panelPressed == -3) {
                pillBg = KeyboardTheme.blend(pillBg, fgText, .18f);
            } else if (expanded) {
                pillBg = KeyboardTheme.blend(pillBg, accentFg, .16f);
            }
            chipBgPaint.setColor(pillBg);
            canvas.drawRoundRect(
                    expandRect.left + 4 * density, expandRect.top + 6 * density,
                    expandRect.right - 4 * density, expandRect.bottom - 6 * density,
                    9 * density, 9 * density, chipBgPaint);
            barIconPaint.setStyle(Paint.Style.STROKE);
            barIconPaint.setStrokeCap(Paint.Cap.ROUND);
            barIconPaint.setStrokeJoin(Paint.Join.ROUND);
            barIconPaint.setStrokeWidth(2.4f * density);
            barIconPaint.setColor(expanded ? accentFg : fgText);
            float ecx = expandRect.centerX();
            float ecy = expandRect.centerY();
            float cw = 7.2f * density;
            float ch = 3.8f * density;
            if (expanded) {
                canvas.drawLine(ecx - cw, ecy + ch, ecx, ecy - ch, barIconPaint);
                canvas.drawLine(ecx, ecy - ch, ecx + cw, ecy + ch, barIconPaint);
            } else {
                canvas.drawLine(ecx - cw, ecy - ch, ecx, ecy + ch, barIconPaint);
                canvas.drawLine(ecx, ecy + ch, ecx + cw, ecy - ch, barIconPaint);
            }
            if (showClearPred) {
                if (panelPressed == -14) {
                    chipBgPaint.setColor(KeyboardTheme.blend(hasDynamic ? 0xFF151E30 : theme.surface(), fgText, .18f));
                    canvas.drawRoundRect(
                            clearPredRect.left + 4 * density, clearPredRect.top + 6 * density,
                            clearPredRect.right - 4 * density, clearPredRect.bottom - 6 * density,
                            8 * density, 8 * density, chipBgPaint);
                }
                textPaint.setColor(mutedFg);
                textPaint.setTextSize(19 * density);
                canvas.drawText("×", clearPredRect.centerX(),
                        clearPredRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
                textPaint.setColor(fgText);
                textPaint.setTextSize(20 * density);
            }
        }
        // Balanced vector hide-keyboard arrow (cleaner proportion next to expand chevron)
        if (panelPressed == -11) {
            chipBgPaint.setColor(KeyboardTheme.blend(hasDynamic ? 0xFF151E30 : theme.surface(), fgText, .16f));
            canvas.drawRoundRect(
                    hideRect.left + 4 * density, hideRect.top + 6 * density,
                    hideRect.right - 4 * density, hideRect.bottom - 6 * density,
                    8 * density, 8 * density, chipBgPaint);
        }
        barIconPaint.setStyle(Paint.Style.STROKE);
        barIconPaint.setStrokeCap(Paint.Cap.ROUND);
        barIconPaint.setStrokeJoin(Paint.Join.ROUND);
        barIconPaint.setStrokeWidth(2.0f * density);
        barIconPaint.setColor((!candidates.isEmpty() && !idle()) ? mutedFg : fgText);
        float hcx = hideRect.centerX();
        float hcy = hideRect.centerY();
        float hTop = hcy - 6.5f * density;
        float hBot = hcy + 4.2f * density;
        float hWing = 4.6f * density;
        canvas.drawLine(hcx, hTop, hcx, hBot, barIconPaint);
        canvas.drawLine(hcx - hWing, hBot - hWing, hcx, hBot, barIconPaint);
        canvas.drawLine(hcx + hWing, hBot - hWing, hcx, hBot, barIconPaint);
        canvas.drawLine(hcx - 5.2f * density, hBot + 3.4f * density, hcx + 5.2f * density, hBot + 3.4f * density, barIconPaint);
        textPaint.setTextSize(20 * density);
        drawFooter(canvas);
        if (expanded) {
            drawExpanded(canvas);
            drawDeleteConfirmOverlay(canvas, hasDynamic, fgText, mutedFg, accentFg);
            return;
        }
        if (oneHandAnimStartMs > 0L && getWidth() > 0) {
            layoutKeys(getWidth());
            if (oneHandAnimStartMs > 0L) postInvalidateOnAnimation();
        }
        drawOneHandedRail(canvas, hasDynamic, fgText, mutedFg, accentFg);

        syllableRects.clear();
        readingRects.clear();
        readingToggleRect.setEmpty();
        readingResetRect.setEmpty();
        drawSideReadings(canvas);

        for (Key k : keys) {
            if (hasStrip() && sideActive() && k.type == KEY_CHAR && "，。？！".indexOf(k.ch) >= 0) continue;
            boolean pressed = k == pressedKey;
            int color;
            if (k.type == KEY_ENTER) {
                color = theme.accent;
            } else if (k.type == KEY_CHAR) {
                color = hasDynamic ? 0xFF151E30 : theme.surface();
            } else {
                color = hasDynamic ? 0xFF0E1524 : KeyboardTheme.blend(theme.background, theme.text(), .07f);
            }
            if (pressed) color = KeyboardTheme.blend(color, fgText, .18f);
            keyPaint.setColor(color);
            if (hasDynamic && k.type != KEY_ENTER) keyPaint.setAlpha(182);
            else if (backgroundImage != null && k.type != KEY_ENTER) keyPaint.setAlpha(210);
            if (theme.glass && !hasDynamic) keyPaint.setShader(new android.graphics.LinearGradient(
                    k.rect.left, k.rect.top, k.rect.right, k.rect.bottom,
                    KeyboardTheme.blend(color, theme.text(), theme.night ? .06f : .23f), color,
                    android.graphics.Shader.TileMode.CLAMP));
            float keyRadius = (!nineKey && page == PAGE_LETTERS && k.type == KEY_CHAR)
                    ? 7.5f * density : 8.5f * density;
            canvas.drawRoundRect(k.rect, keyRadius, keyRadius, keyPaint);
            keyPaint.setShader(null);
            keyPaint.setAlpha(255);
            if (hasDynamic && k.type != KEY_ENTER) {
                keyPaint.setStyle(Paint.Style.STROKE);
                keyPaint.setStrokeWidth(density);
                keyPaint.setColor(0x2AFFFFFF);
                canvas.drawRoundRect(k.rect, keyRadius, keyRadius, keyPaint);
                keyPaint.setStyle(Paint.Style.FILL);
            } else if (theme.glass) {
                keyPaint.setStyle(Paint.Style.STROKE);
                keyPaint.setStrokeWidth(density);
                keyPaint.setColor(theme.night ? 0x3069EFCD : 0x60FFFFFF);
                canvas.drawRoundRect(k.rect, keyRadius, keyRadius, keyPaint);
                keyPaint.setStyle(Paint.Style.FILL);
            }

            textPaint.setColor(k.type == KEY_ENTER ? theme.accentText() : fgText);
            if (k.type == KEY_ENTER) {
                float cx = k.rect.centerX(), cy = k.rect.centerY();
                textPaint.setStyle(Paint.Style.STROKE);
                textPaint.setStrokeWidth(2 * density);
                textPaint.setStrokeJoin(Paint.Join.ROUND);
                android.graphics.Path arrow = new android.graphics.Path();
                arrow.moveTo(cx + 10 * density, cy - 8 * density);
                arrow.lineTo(cx + 10 * density, cy + 2 * density);
                arrow.lineTo(cx - 10 * density, cy + 2 * density);
                arrow.moveTo(cx - 4 * density, cy - 4 * density);
                arrow.lineTo(cx - 10 * density, cy + 2 * density);
                arrow.lineTo(cx - 4 * density, cy + 8 * density);
                canvas.drawPath(arrow, textPaint);
                textPaint.setStyle(Paint.Style.FILL);
                continue;
            }
            if (k.type == KEY_PASTE_HUB) {
                // Custom minimalist "贴" clipboard-badge logo (zero-GC pre-allocated paints/rects).
                float cx = k.rect.centerX(), cy = k.rect.centerY();
                float bs = Math.min(22f * density, Math.max(16f * density, k.rect.height() * 0.62f));
                clipIconRect.set(cx - bs / 2f, cy - bs / 2f + 1.0f * density,
                        cx + bs / 2f, cy + bs / 2f + 1.0f * density);
                clipIconPaint.setStyle(Paint.Style.FILL);
                clipIconPaint.setColor((0x20 << 24) | (accentFg & 0x00FFFFFF));
                canvas.drawRoundRect(clipIconRect, 5f * density, 5f * density, clipIconPaint);
                clipIconPaint.setStyle(Paint.Style.STROKE);
                clipIconPaint.setStrokeWidth(1.5f * density);
                clipIconPaint.setColor(accentFg);
                canvas.drawRoundRect(clipIconRect, 5f * density, 5f * density, clipIconPaint);
                // Top clipboard clip notch
                clipIconRect.set(cx - bs * 0.22f, cy - bs / 2f - 0.6f * density,
                        cx + bs * 0.22f, cy - bs / 2f + 2.4f * density);
                clipIconPaint.setStyle(Paint.Style.FILL);
                clipIconPaint.setColor(accentFg);
                canvas.drawRoundRect(clipIconRect, 1.6f * density, 1.6f * density, clipIconPaint);
                // Bold "贴" glyph inside badge
                textPaint.setTextSize(bs * 0.60f);
                textPaint.setFakeBoldText(true);
                textPaint.setColor(fgText);
                float ty = (cy + 1.8f * density) - (textPaint.descent() + textPaint.ascent()) / 2f;
                canvas.drawText("贴", cx, ty, textPaint);
                textPaint.setFakeBoldText(false);
                continue;
            }
            String label = k.label;
            boolean seniorCapKey = seniorUpper26 && chinese && !nineKey && page == PAGE_LETTERS
                    && k.type == KEY_CHAR && label.length() == 1
                    && label.charAt(0) >= 'a' && label.charAt(0) <= 'z';
            if (seniorCapKey) {
                label = String.valueOf(Character.toUpperCase(label.charAt(0)));
            }
            float size;
            if ((k.type == KEY_BACKSPACE && (hasStrip() || page == PAGE_NUMBERS))
                    || (k.type == KEY_ENTER && page == PAGE_NUMBERS)) {
                size = 26 * density * layoutTextScale;
            } else if (isLatinLabel(label)) {
                // 9-key letter groups are the main content of the key
                size = (label.length() >= 4 ? 18 : 20) * density * layoutTextScale;
            } else if (seniorCapKey) {
                size = 21.5f * density * layoutTextScale;
            } else if (k.type == KEY_CHAR && label.length() == 1
                    && (label.charAt(0) < 128 || label.charAt(0) > 0xFF00)) {
                size = 21 * density * layoutTextScale;
            } else if (label.length() <= 2) {
                size = 15 * density * Math.max(0.86f, layoutTextScale);
            } else {
                size = 12 * density * Math.max(0.88f, layoutTextScale);
            }
            textPaint.setTextSize(size);
            if (seniorCapKey) textPaint.setFakeBoldText(true);
            float cy = (k.rect.top + k.rect.bottom) / 2 - (textPaint.descent() + textPaint.ascent()) / 2;
            float cx = (k.rect.left + k.rect.right) / 2;
            canvas.drawText(label, cx, cy, textPaint);
            if (seniorCapKey) textPaint.setFakeBoldText(false);
            if (k.sub != null) {
                float savedSubSize = subPaint.getTextSize();
                float subScale = Math.max(0.84f, layoutTextScale);
                if (!nineKey && page == PAGE_LETTERS) {
                    subPaint.setTextSize((k.sub.length() > 2 ? 8.5f : 10f) * density * subScale);
                } else {
                    subPaint.setTextSize(11f * density * subScale);
                }
                float subTopPad = nineKey ? (compactLayout ? 12.5f : 15f) : (compactLayout ? 10.5f : 12.5f);
                canvas.drawText(k.sub, k.rect.right - (nineKey ? 6 : 4) * density,
                        k.rect.top + subTopPad * density, subPaint);
                subPaint.setTextSize(savedSubSize);
            }
        }
        drawKeyPreview(canvas, hasDynamic, fgText, accentFg);
        drawDeleteConfirmOverlay(canvas, hasDynamic, fgText, mutedFg, accentFg);
        textPaint.setTextSize(20 * density);
    }

    /** Side blank-area controls for one-handed mode: vertical "右单"/"左单" hand-switch pill + "全" exit pill. */
    private void drawOneHandedRail(Canvas canvas, boolean hasDynamic, int fgText, int mutedFg, int accentFg) {
        if (oneHandedMode == OneHandedLayout.MODE_OFF || oneHandSwitchRect.isEmpty()) return;
        float radius = 10 * density;

        // 1. Upper vertical hand-switch pill ("右单" / "左单")
        int swBg = hasDynamic ? 0xCC151E30 : theme.surface();
        if (panelPressed == -16) swBg = KeyboardTheme.blend(swBg, fgText, .18f);
        oneHandPaint.setStyle(Paint.Style.FILL);
        oneHandPaint.setColor(swBg);
        canvas.drawRoundRect(oneHandSwitchRect, radius, radius, oneHandPaint);
        oneHandPaint.setStyle(Paint.Style.STROKE);
        oneHandPaint.setStrokeWidth(1.25f * density);
        oneHandPaint.setColor((0x66 << 24) | (accentFg & 0x00FFFFFF));
        canvas.drawRoundRect(oneHandSwitchRect, radius, radius, oneHandPaint);
        oneHandPaint.setStyle(Paint.Style.FILL);

        float cx = oneHandSwitchRect.centerX();
        float swW = oneHandSwitchRect.width();
        float swH = oneHandSwitchRect.height();
        // Subtle top swap chevron cue ("⇄")
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(false);
        textPaint.setTextSize(Math.min(12f * density, swW * 0.28f));
        textPaint.setColor((0xCC << 24) | (accentFg & 0x00FFFFFF));
        float arrowCy = oneHandSwitchRect.top + swH * 0.18f;
        canvas.drawText("⇄", cx, arrowCy - (textPaint.descent() + textPaint.ascent()) * 0.5f, textPaint);

        // Two stacked vertical Han characters ("右"/"单" or "左"/"单") with comfortable line spacing
        String vLabel = OneHandedLayout.railModeLabel(oneHandedMode);
        float glyphSize = Math.min(16f * density, swW * 0.38f);
        textPaint.setTextSize(glyphSize);
        textPaint.setFakeBoldText(true);
        textPaint.setColor(accentFg);
        float textAreaTop = oneHandSwitchRect.top + swH * 0.30f;
        float textAreaBot = oneHandSwitchRect.bottom - swH * 0.08f;
        float midY = (textAreaTop + textAreaBot) * 0.5f;
        float halfStep = Math.max(glyphSize * 0.72f, (textAreaBot - textAreaTop) * 0.26f);
        float baselineOffset = -(textPaint.descent() + textPaint.ascent()) * 0.5f;
        canvas.drawText(vLabel.substring(0, 1), cx, midY - halfStep + baselineOffset, textPaint);
        canvas.drawText(vLabel.substring(1, 2), cx, midY + halfStep + baselineOffset, textPaint);

        // 2. Lower full-width exit pill ("全") with crisp subtle 4-corner expand ticks
        int flBg = hasDynamic ? 0xB80E1524 : KeyboardTheme.blend(theme.background, theme.text(), .07f);
        if (panelPressed == -17) flBg = KeyboardTheme.blend(flBg, fgText, .18f);
        oneHandPaint.setStyle(Paint.Style.FILL);
        oneHandPaint.setColor(flBg);
        canvas.drawRoundRect(oneHandFullRect, radius, radius, oneHandPaint);
        oneHandPaint.setStyle(Paint.Style.STROKE);
        oneHandPaint.setStrokeWidth(1.0f * density);
        oneHandPaint.setColor(hasDynamic ? 0x33FFFFFF : KeyboardTheme.blend(theme.background, theme.text(), .20f));
        canvas.drawRoundRect(oneHandFullRect, radius, radius, oneHandPaint);

        // Subtle 4-corner expand L-ticks inside "全" pill
        float pad = 5.5f * density;
        float tick = 4.0f * density;
        float l = oneHandFullRect.left + pad, t = oneHandFullRect.top + pad;
        float r = oneHandFullRect.right - pad, b = oneHandFullRect.bottom - pad;
        oneHandPaint.setStrokeWidth(1.25f * density);
        oneHandPaint.setColor((0x88 << 24) | (mutedFg & 0x00FFFFFF));
        canvas.drawLine(l, t, l + tick, t, oneHandPaint);
        canvas.drawLine(l, t, l, t + tick, oneHandPaint);
        canvas.drawLine(r, t, r - tick, t, oneHandPaint);
        canvas.drawLine(r, t, r, t + tick, oneHandPaint);
        canvas.drawLine(l, b, l + tick, b, oneHandPaint);
        canvas.drawLine(l, b, l, b - tick, oneHandPaint);
        canvas.drawLine(r, b, r - tick, b, oneHandPaint);
        canvas.drawLine(r, b, r, b - tick, oneHandPaint);
        oneHandPaint.setStyle(Paint.Style.FILL);

        textPaint.setTextSize(Math.min(16f * density, oneHandFullRect.width() * 0.38f));
        textPaint.setColor(fgText);
        canvas.drawText("全", oneHandFullRect.centerX(),
                oneHandFullRect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f, textPaint);
        textPaint.setFakeBoldText(false);
    }

    /** Elevated zero-GC keycap preview bubble for narrow 26-key QWERTY letter taps. */
    private void drawKeyPreview(Canvas canvas, boolean hasDynamic, int fgText, int accentFg) {
        Key k = pressedKey;
        if (k == null || nineKey || page != PAGE_LETTERS || k.type != KEY_CHAR
                || k.label == null || k.label.length() != 1) {
            return;
        }
        String shown = (longPressFired && k.sub != null && k.sub.length() == 1
                && Character.isDigit(k.sub.charAt(0))) ? k.sub
                : (seniorUpper26 && chinese && k.label.charAt(0) >= 'a' && k.label.charAt(0) <= 'z'
                        ? String.valueOf(Character.toUpperCase(k.label.charAt(0))) : k.label);
        float bw = Math.max(k.rect.width() * 1.42f, 44 * density);
        float bh = 52 * density;
        float left = k.rect.centerX() - bw / 2f;
        if (left < 4 * density) left = 4 * density;
        if (left + bw > getWidth() - 4 * density) left = getWidth() - 4 * density - bw;
        float bottom = k.rect.top - 4 * density;
        float top = bottom - bh;
        if (top < 2 * density) {
            top = 2 * density;
            bottom = top + bh;
        }
        previewRect.set(left, top, left + bw, bottom);
        previewBgPaint.setStyle(Paint.Style.FILL);
        previewBgPaint.setColor(hasDynamic ? 0xF51A253B
                : (theme.night ? 0xFF2B3445 : 0xFFFFFFFF));
        canvas.drawRoundRect(previewRect, 10 * density, 10 * density, previewBgPaint);
        previewBgPaint.setStyle(Paint.Style.STROKE);
        previewBgPaint.setStrokeWidth(1.2f * density);
        previewBgPaint.setColor(longPressFired ? accentFg
                : (hasDynamic || theme.night ? 0x55FFFFFF : 0x33000000));
        canvas.drawRoundRect(previewRect, 10 * density, 10 * density, previewBgPaint);
        previewBgPaint.setStyle(Paint.Style.FILL);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(26 * density);
        textPaint.setFakeBoldText(true);
        textPaint.setColor(longPressFired ? accentFg : fgText);
        float cy = previewRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f;
        canvas.drawText(shown, previewRect.centerX(), cy, textPaint);
        textPaint.setFakeBoldText(false);
    }

    private void drawFooter(Canvas canvas) {
        float top = footerTop();
        float bottom = getHeight();
        float h = Math.max(1f, bottom - top);
        homeRect.set(4 * density, top, 52 * density, bottom);
        clockRect.set(getWidth() - 104 * density, top, getWidth() - 4 * density, bottom);
        // In compact/landscape screens, lift the footer glyph center slightly above Android's
        // bottom gesture pill while preserving full-height tap targets.
        float cy = top + h * (compactLayout ? 0.43f : 0.50f);
        float circleR = (compactLayout ? 8.0f : 9.0f) * density;
        Paint p = chipPaint;
        p.setColor(dynamicSkin.isActive() ? 0xFFAAB8CC : theme.muted());
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f * density);
        canvas.drawCircle(homeRect.centerX(), cy, circleR, p);
        p.setStyle(Paint.Style.FILL);
        p.setTextSize((compactLayout ? 12.5f : 14f) * density);
        float infoY = cy - (p.descent() + p.ascent()) * 0.5f;
        canvas.drawText("i", homeRect.centerX(), infoY, p);
        if (clockVisible) {
            p.setTextSize((compactLayout ? 12.5f : 13f) * density);
            float clockY = cy - (p.descent() + p.ascent()) * 0.5f;
            canvas.drawText(android.text.format.DateFormat.getTimeFormat(getContext()).format(new java.util.Date()),
                    clockRect.centerX(), clockY, p);
        }
    }

    /** Editable pinyin strip: one chip per syllable plus a clear mark. */
    private void drawStrip(Canvas canvas) {
        syllableRects.clear();
        clearRect.setEmpty();
        if (!hasStrip()) {
            return;
        }
        float top = barHeight;
        float bottom = barHeight + stripHeight;
        chipBgPaint.setColor(dynamicSkin.isActive() ? 0xCC0E1524 : theme.background);
        canvas.drawRect(0, top, getWidth(), bottom, chipBgPaint);

        if (syllables.isEmpty()) {
            chipPaint.setColor(theme.muted());
            chipPaint.setTextSize(13 * density);
            chipPaint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText("点拼音换读音、选字 · 长按分词清空", 12 * density, top + stripHeight * 0.62f, chipPaint);
            chipPaint.setTextSize(16 * density);
            chipPaint.setTextAlign(Paint.Align.CENTER);
            return;
        }

        float padding = 14 * density;
        float gap = 8 * density;
        float chipTop = top + 2 * density;
        float chipBottom = bottom - 2 * density;
        float reserved = 0;
        float x = 10 * density - stripScroll;
        canvas.save();
        canvas.clipRect(0, top, getWidth() - reserved, bottom);
        for (int i = 0; i < syllables.size(); i++) {
            String text = syllables.get(i) + " ▾";
            float w = chipPaint.measureText(text) + padding * 2;
            RectF r = new RectF(x, chipTop, x + w, chipBottom);
            chipBgPaint.setColor(i == focusedSyllable ? theme.accent : theme.surface());
            canvas.drawRoundRect(r, 5 * density, 5 * density, chipBgPaint);
            chipPaint.setColor(i == focusedSyllable ? theme.accentText()
                    : i < lockedCount ? theme.accent : theme.text());
            float cy = (chipTop + chipBottom) / 2 - (chipPaint.descent() + chipPaint.ascent()) / 2;
            canvas.drawText(text, x + w / 2, cy, chipPaint);
            syllableRects.add(r);
            x += w + gap;
        }
        stripMaxScroll = Math.max(0, x + stripScroll - (getWidth() - reserved));
        canvas.restore();

    }

    private void drawReadings(Canvas canvas) {
        readingRects.clear();
        readingToggleRect.setEmpty();
        readingResetRect.setEmpty();
        if (!hasStrip()) return;
        float top = barHeight + stripHeight, bottom = top + stripHeight;
        readingToggleRect.set(0, top, 58 * density, bottom);
        chipPaint.setTextSize(14 * density);
        chipPaint.setColor(theme.accent);
        canvas.drawText(focusedSyllable < 0 && selectedSide == null ? "选字" : "整句", readingToggleRect.centerX(),
                top + stripHeight * .63f, chipPaint);
        float edge = getWidth();
        if (lockedCount > 0 || selectedSide != null) {
            readingResetRect.set(edge - 48 * density, top, edge, bottom);
            edge = readingResetRect.left;
            canvas.drawText("自动", readingResetRect.centerX(), top + stripHeight * .63f, chipPaint);
        }
        canvas.save();
        canvas.clipRect(readingToggleRect.right, top, edge, bottom);
        if (readings.isEmpty()) {
            chipPaint.setTextAlign(Paint.Align.LEFT);
            chipPaint.setColor(theme.muted());
            canvas.drawText(selectedSide != null ? "单字 · " + selectedSide + " · 选后继续"
                    : focusedSyllable < 0 ? (lockedCount > 0 ? "已选读音 · 点自动重新匹配"
                    : sideShowingReadings() ? "左侧滑动选音 · › 先选前段" : "输入时左侧显示拼音选项") : "继续输入以补全音节",
                    readingToggleRect.right + 4 * density, top + stripHeight * .63f, chipPaint);
            chipPaint.setTextAlign(Paint.Align.CENTER);
        }
        float x = readingToggleRect.right - readingScroll;
        for (String reading : readings) {
            float w = Math.max(48 * density, chipPaint.measureText(reading) + 24 * density);
            RectF r = new RectF(x, top + 2 * density, x + w - 4 * density, bottom - 2 * density);
            boolean selected = reading.equals(selectedReading);
            chipBgPaint.setColor(selected ? KeyboardTheme.blend(theme.background, theme.accent, .2f) : theme.surface());
            canvas.drawRoundRect(r, 5 * density, 5 * density, chipBgPaint);
            chipPaint.setColor(selected ? theme.accent : theme.text());
            canvas.drawText(reading, r.centerX(), r.centerY() - (chipPaint.descent() + chipPaint.ascent()) / 2, chipPaint);
            readingRects.add(r);
            x += w;
        }
        readingMaxScroll = Math.max(0, x + readingScroll - edge);
        canvas.restore();
        chipPaint.setTextSize(16 * density);
    }

    private void drawSideReadings(Canvas canvas) {
        sideRects.clear();
        if (!sideActive()) return;
        boolean hasDynamic = dynamicSkin.isActive();
        int surfaceColor = hasDynamic ? 0xFF151E30 : theme.surface();
        int textColor = hasDynamic ? 0xFFF2F6FC : theme.text();
        int accentFg = hasDynamic ? theme.accentOnDark() : theme.accent;
        int mutedFg = hasDynamic ? 0xFFAAB8CC : theme.muted();
        List<String> items = sideItems();
        keyPaint.setColor(surfaceColor);
        if (hasDynamic) keyPaint.setAlpha(182);
        else if (backgroundImage != null) keyPaint.setAlpha(210);
        canvas.drawRoundRect(sideRect, 6 * density, 6 * density, keyPaint);
        keyPaint.setAlpha(255);
        if (hasDynamic || theme.glass) {
            keyPaint.setStyle(Paint.Style.STROKE);
            keyPaint.setStrokeWidth(density);
            keyPaint.setColor(hasDynamic ? 0x2AFFFFFF : (theme.night ? 0x3069EFCD : 0x60FFFFFF));
            canvas.drawRoundRect(sideRect, 6 * density, 6 * density, keyPaint);
            keyPaint.setStyle(Paint.Style.FILL);
        }
        float cell = sideRect.height() / 4;
        sideMaxScroll = Math.max(0, items.size() * cell - sideRect.height());
        sideScroll = Math.max(0, Math.min(sideScroll, sideMaxScroll));
        canvas.save();
        canvas.clipRect(sideRect);
        int dividerColor = KeyboardTheme.blend(surfaceColor, textColor, .12f);
        for (int i = 0; i < items.size(); i++) {
            String reading = items.get(i);
            float top = sideRect.top + i * cell - sideScroll;
            RectF r = new RectF(sideRect.left, top, sideRect.right, top + cell);
            sideRects.add(r);
            if (r.bottom <= sideRect.top || r.top >= sideRect.bottom) continue;
            if (i > 0) {
                keyPaint.setColor(dividerColor);
                canvas.drawRect(sideRect.left + 8 * density, top,
                        sideRect.right - 8 * density, top + density, keyPaint);
            }
            boolean selected = page == PAGE_SYMBOLS ? i == symbolCategory
                    : sideShowingReadings() && reading.equals(selectedSide);
            if (selected || i == pressedSide) {
                keyPaint.setColor(KeyboardTheme.blend(surfaceColor, accentFg, .28f));
                canvas.drawRoundRect(r, 5 * density, 5 * density, keyPaint);
            }
            if (page == PAGE_NUMBERS && NUMBER_CALC_TOKEN.equals(reading)) {
                // Custom minimalist "算" calculator-badge logo matching "贴" icon style (zero-GC).
                float cx = r.centerX(), cy = r.centerY();
                float bw = 24f * density, bh = 26f * density;
                clipIconRect.set(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f);
                clipIconPaint.setStyle(Paint.Style.FILL);
                clipIconPaint.setColor((0x22 << 24) | (accentFg & 0x00FFFFFF));
                canvas.drawRoundRect(clipIconRect, 5.5f * density, 5.5f * density, clipIconPaint);
                clipIconPaint.setStyle(Paint.Style.STROKE);
                clipIconPaint.setStrokeWidth(1.5f * density);
                clipIconPaint.setColor(accentFg);
                canvas.drawRoundRect(clipIconRect, 5.5f * density, 5.5f * density, clipIconPaint);
                // Top calculator mini-LCD bar
                clipIconRect.set(cx - bw / 2f + 4f * density, cy - bh / 2f + 3.2f * density,
                        cx + bw / 2f - 4f * density, cy - bh / 2f + 6.6f * density);
                clipIconPaint.setStyle(Paint.Style.FILL);
                clipIconPaint.setColor((0x55 << 24) | (accentFg & 0x00FFFFFF));
                canvas.drawRoundRect(clipIconRect, 1.5f * density, 1.5f * density, clipIconPaint);
                // Centered bold "算" glyph
                chipPaint.setTextSize(13f * density);
                chipPaint.setFakeBoldText(true);
                chipPaint.setColor(accentFg);
                float ty = cy + 2.8f * density - (chipPaint.descent() + chipPaint.ascent()) / 2f;
                canvas.drawText(reading, cx, ty, chipPaint);
                chipPaint.setFakeBoldText(false);
            } else {
                float labelSize = (page == PAGE_NUMBERS || sideShowingSymbols() ? 21 : 16) * density;
                chipPaint.setTextSize(labelSize);
                float measured = chipPaint.measureText(reading);
                if (measured > sideRect.width() - 6 * density)
                    chipPaint.setTextSize(labelSize * (sideRect.width() - 6 * density) / measured);
                chipPaint.setColor(selected ? accentFg : textColor);
                canvas.drawText(reading, r.centerX(),
                        r.centerY() - (chipPaint.descent() + chipPaint.ascent()) / 2, chipPaint);
            }
        }
        if (sideMaxScroll > 0) {
            float thumb = Math.max(18 * density, sideRect.height() * 4f / items.size());
            float y = sideRect.top + (sideRect.height() - thumb) * sideScroll / sideMaxScroll;
            keyPaint.setColor(mutedFg);
            canvas.drawRoundRect(new RectF(sideRect.right - 2.5f * density, y + 2 * density,
                    sideRect.right - 0.5f * density, y + thumb - 2 * density), density, density, keyPaint);
        }
        canvas.restore();
        chipPaint.setTextSize(16 * density);
    }

    private int sideAt(float x, float y) {
        if (!sideActive() || !sideRect.contains(x, y)) return -1;
        for (int i = 0; i < sideRects.size(); i++) if (sideRects.get(i).contains(x, y)) return i;
        return -1;
    }

    private int readingAt(float x, float y) {
        if (x < readingToggleRect.right || readingResetRect.contains(x, y)) return -1;
        for (int i = 0; i < readingRects.size(); i++)
            if (readingRects.get(i).contains(x, y)) return i;
        return -1;
    }

    private int syllableAt(float x, float y) {
        if (y < barHeight || y > barHeight + stripHeight) {
            return -1;
        }
        for (int i = 0; i < syllableRects.size(); i++) {
            if (syllableRects.get(i).contains(x, y)) {
                return i;
            }
        }
        return -1;
    }

    private boolean inClearMark(float x, float y) {
        return y >= barHeight && y <= barHeight + stripHeight
                && !clearRect.isEmpty() && clearRect.contains(x, y);
    }

    /** Smooth single-breath intensity in [0, 1] for elapsed ms; 0 once duration finishes. */
    static float computeHintPulseAlpha(long elapsedMs) {
        if (elapsedMs < 0L || elapsedMs >= HINT_PULSE_DURATION_MS) return 0f;
        // Start slightly above zero on Frame 0 so the glow begins immediately on tap,
        // rise smoothly to 1.0 around 450 ms, then fade gently back to 0.0 by 1100 ms.
        float t = elapsedMs / (float) HINT_PULSE_DURATION_MS;
        double s = Math.sin(Math.PI * (0.06 + 0.94 * t));
        return (float) Math.pow(Math.max(0.0, s), 1.35);
    }

    /** Five fixed rows; words wrap, and pages retain original candidate indices. */
    private void drawExpanded(Canvas canvas) {
        boolean hasDynamic = dynamicSkin.isActive();
        int fgText = hasDynamic ? 0xFFF2F6FC : theme.text();
        int mutedFg = hasDynamic ? 0xFFAAB8CC : theme.muted();
        int accentFg = hasDynamic ? theme.accentOnDark() : theme.accent;
        for (int i = 0; i < candidates.size(); i++) candidateRects.add(new RectF());
        float availH = Math.max(80 * density, footerTop() - keyTop());
        float footer = Math.min(40 * density, Math.max(30 * density, availH * 0.21f));
        int maxRows = expandedRows;
        float height = (availH - footer) / maxRows;
        float x = 4 * density;
        int row = 0;
        textPaint.setTextSize((compactLayout ? 17f : 19f) * density);
        boolean pulseActive = false;
        float pulseAlpha = 0f;
        if (hintPulseStartMs > 0L) {
            long elapsed = android.os.SystemClock.uptimeMillis() - hintPulseStartMs;
            if (elapsed >= HINT_PULSE_DURATION_MS || !frequentHintEnabled || predictionMode) {
                hintPulseStartMs = 0L;
            } else {
                pulseActive = true;
                pulseAlpha = computeHintPulseAlpha(Math.max(0L, elapsed));
            }
        }
        boolean pulseMatchedOnPage = false;
        pageEnd = pageStart;
        for (int i = pageStart; i < candidates.size(); i++) {
            String word = candidateLabel(i);
            float width = Math.min(getWidth() - 8 * density,
                    Math.max(58 * density, textPaint.measureText(word) + 24 * density));
            if (x + width > getWidth() - 4 * density && x > 4 * density) {
                row++;
                x = 4 * density;
            }
            if (row >= maxRows) break;
            RectF r = candidateRects.get(i);
            r.set(x, keyTop() + row * height + 2 * density, x + width,
                    keyTop() + (row + 1) * height - 2 * density);
            keyPaint.setColor(hasDynamic ? 0xCC151E30 : theme.surface());
            canvas.drawRoundRect(r, 5 * density, 5 * density, keyPaint);
            if (hasDynamic) {
                keyPaint.setStyle(Paint.Style.STROKE);
                keyPaint.setStrokeWidth(density);
                keyPaint.setColor(0x2AFFFFFF);
                canvas.drawRoundRect(r, 5 * density, 5 * density, keyPaint);
                keyPaint.setStyle(Paint.Style.FILL);
            }
            boolean isPulsedCell = pulseActive && frequentCandidates.contains(candidates.get(i));
            if (isPulsedCell) {
                // Record page match independent of Frame-0 alpha so animation never self-cancels.
                pulseMatchedOnPage = true;
                if (pulseAlpha > 0.005f) {
                    int rgb = accentFg & 0x00FFFFFF;
                    hintPulsePaint.setStyle(Paint.Style.FILL);
                    hintPulsePaint.setColor((Math.round(pulseAlpha * (hasDynamic ? 140f : 115f)) << 24) | rgb);
                    canvas.drawRoundRect(r, 5 * density, 5 * density, hintPulsePaint);
                    hintPulsePaint.setStyle(Paint.Style.STROKE);
                    hintPulsePaint.setStrokeWidth(3.4f * density);
                    hintPulsePaint.setColor((Math.round(pulseAlpha * 95f) << 24) | rgb);
                    canvas.drawRoundRect(r, 5 * density, 5 * density, hintPulsePaint);
                    hintPulsePaint.setStrokeWidth(2.0f * density);
                    hintPulsePaint.setColor((Math.round(pulseAlpha * 255f) << 24) | rgb);
                    canvas.drawRoundRect(r, 5 * density, 5 * density, hintPulsePaint);
                    hintPulsePaint.setStyle(Paint.Style.FILL);
                }
            }
            textPaint.setColor((i == 0 || (isPulsedCell && pulseAlpha > 0.35f)) ? accentFg : fgText);
            // Very long phrases are clipped to their own cell, never neighbours.
            canvas.save();
            canvas.clipRect(r);
            String label = android.text.TextUtils.ellipsize(word,
                    new android.text.TextPaint(textPaint), r.width() - 12 * density,
                    android.text.TextUtils.TruncateAt.END).toString();
            canvas.drawText(label, r.centerX(),
                    r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint);
            canvas.restore();
            x += width + 4 * density;
            pageEnd = i + 1;
        }
        float barTop = footerTop() - footer;
        float barW = getWidth();
        float sideW = barW * 0.34f;
        previousRect.set(0, barTop, sideW, footerTop());
        expandedBackRect.set(sideW + 6 * density, barTop + 5 * density,
                barW - sideW - 6 * density, footerTop() - 5 * density);
        nextRect.set(barW - sideW, barTop, barW, footerTop());

        textPaint.setTextSize(15 * density);
        textPaint.setColor(pageHistory.isEmpty() ? mutedFg : fgText);
        canvas.drawText("‹ 上一页", previousRect.centerX(),
                previousRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);

        int backBg = hasDynamic ? 0xCC182438 : theme.surface();
        if (panelPressed == -18) backBg = KeyboardTheme.blend(backBg, fgText, .18f);
        chipBgPaint.setColor(backBg);
        canvas.drawRoundRect(expandedBackRect, 14 * density, 14 * density, chipBgPaint);
        barIconPaint.setStyle(Paint.Style.STROKE);
        barIconPaint.setStrokeWidth(1.1f * density);
        barIconPaint.setColor(hasDynamic ? 0x44FFFFFF : (theme.night ? 0x33FFFFFF : 0x22000000));
        canvas.drawRoundRect(expandedBackRect, 14 * density, 14 * density, barIconPaint);
        textPaint.setColor(accentFg);
        textPaint.setFakeBoldText(true);
        canvas.drawText("返回", expandedBackRect.centerX(),
                expandedBackRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
        textPaint.setFakeBoldText(false);

        textPaint.setColor(pageEnd == candidates.size() ? mutedFg : fgText);
        canvas.drawText("下一页 ›", nextRect.centerX(),
                nextRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
        textPaint.setTextSize(20 * density);
        if (hintPulseStartMs > 0L) {
            if (pulseMatchedOnPage) postInvalidateOnAnimation();
            else hintPulseStartMs = 0L;
        }
    }

    /** In-canvas long-press candidate delete confirmation modal (zero WindowManager token risk). */
    private void drawDeleteConfirmOverlay(Canvas canvas, boolean hasDynamic,
                                          int fgText, int mutedFg, int accentFg) {
        if (confirmDeleteIndex < 0 || confirmDeleteWord == null) return;
        float top = candidateTop();
        float bot = footerTop();
        chipBgPaint.setColor(hasDynamic || theme.night ? 0x99000000 : 0x66000000);
        canvas.drawRect(0, top, getWidth(), bot, chipBgPaint);

        float cardW = Math.min(getWidth() - 28 * density, 296 * density);
        float cardH = 112 * density;
        float cx = getWidth() * 0.5f;
        float cy = (top + bot) * 0.5f;
        deleteCardRect.set(cx - cardW * 0.5f, cy - cardH * 0.5f, cx + cardW * 0.5f, cy + cardH * 0.5f);

        int cardBg = hasDynamic ? 0xF5162033 : (theme.night ? 0xFF232B3A : 0xFFFFFFFF);
        previewBgPaint.setStyle(Paint.Style.FILL);
        previewBgPaint.setColor(cardBg);
        canvas.drawRoundRect(deleteCardRect, 14 * density, 14 * density, previewBgPaint);
        previewBgPaint.setStyle(Paint.Style.STROKE);
        previewBgPaint.setStrokeWidth(1.2f * density);
        previewBgPaint.setColor(hasDynamic || theme.night ? 0x44FFFFFF : 0x22000000);
        canvas.drawRoundRect(deleteCardRect, 14 * density, 14 * density, previewBgPaint);
        previewBgPaint.setStyle(Paint.Style.FILL);

        String clean = stripLeadingPunctForDelete(confirmDeleteWord);
        boolean isSingleChar = clean.codePointCount(0, clean.length()) == 1;
        String shownWord = clean.isEmpty() ? confirmDeleteWord : clean;
        String title = isSingleChar
                ? ("清除「" + shownWord + "」的个人词频？")
                : ("删除候选词「" + shownWord + "」？");
        String subtitle = isSingleChar
                ? "仅重置排序权重，不影响正常输入该字"
                : "删除后不再推荐该词，清空词库可恢复";

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
        textPaint.setTextSize(15.5f * density);
        textPaint.setColor(fgText);
        String ellTitle = android.text.TextUtils.ellipsize(title,
                new android.text.TextPaint(textPaint), cardW - 24 * density,
                android.text.TextUtils.TruncateAt.END).toString();
        canvas.drawText(ellTitle, cx, deleteCardRect.top + 28 * density, textPaint);
        textPaint.setFakeBoldText(false);

        textPaint.setTextSize(11.5f * density);
        textPaint.setColor(mutedFg);
        canvas.drawText(subtitle, cx, deleteCardRect.top + 48 * density, textPaint);

        float btnTop = deleteCardRect.bottom - 44 * density;
        float btnBot = deleteCardRect.bottom - 10 * density;
        float gap = 10 * density;
        float btnW = (cardW - 28 * density - gap) * 0.5f;
        deleteCancelBtnRect.set(deleteCardRect.left + 14 * density, btnTop,
                deleteCardRect.left + 14 * density + btnW, btnBot);
        deleteConfirmBtnRect.set(deleteCancelBtnRect.right + gap, btnTop,
                deleteCardRect.right - 14 * density, btnBot);

        int cancelBg = hasDynamic ? 0xFF233048 : (theme.night ? 0xFF323C4E : 0xFFE8ECF2);
        if (deleteDialogPressed == 1) cancelBg = KeyboardTheme.blend(cancelBg, fgText, .15f);
        chipBgPaint.setColor(cancelBg);
        canvas.drawRoundRect(deleteCancelBtnRect, 9 * density, 9 * density, chipBgPaint);

        int delBg = deleteDialogPressed == 2 ? 0xFFB8292B : 0xFFD9383A;
        chipBgPaint.setColor(delBg);
        canvas.drawRoundRect(deleteConfirmBtnRect, 9 * density, 9 * density, chipBgPaint);

        textPaint.setTextSize(14.5f * density);
        textPaint.setColor(fgText);
        canvas.drawText("取消", deleteCancelBtnRect.centerX(),
                deleteCancelBtnRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
        textPaint.setFakeBoldText(true);
        textPaint.setColor(0xFFFFFFFF);
        canvas.drawText(isSingleChar ? "清除" : "删除", deleteConfirmBtnRect.centerX(),
                deleteConfirmBtnRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint);
        textPaint.setFakeBoldText(false);
        textPaint.setTextSize(20 * density);
    }

    private boolean deleteConfirmTouch(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            if (deleteCancelBtnRect.contains(x, y)) deleteDialogPressed = 1;
            else if (deleteConfirmBtnRect.contains(x, y)) deleteDialogPressed = 2;
            else if (!deleteCardRect.contains(x, y)) deleteDialogPressed = -1;
            else deleteDialogPressed = 0;
            invalidate();
            return true;
        } else if (a == MotionEvent.ACTION_CANCEL) {
            deleteDialogPressed = 0;
            invalidate();
            return true;
        } else if (a == MotionEvent.ACTION_UP) {
            int p = deleteDialogPressed;
            deleteDialogPressed = 0;
            if (p == 2 && deleteConfirmBtnRect.contains(x, y)) {
                int idx = confirmDeleteIndex;
                String word = confirmDeleteWord;
                dismissDeleteConfirm();
                feedback();
                if (listener != null && word != null) listener.onCandidateDelete(idx, word);
                invalidate();
                return true;
            }
            if ((p == 1 && deleteCancelBtnRect.contains(x, y))
                    || (p == -1 && !deleteCardRect.contains(x, y))) {
                dismissDeleteConfirm();
                feedback();
                invalidate();
                return true;
            }
            invalidate();
            return true;
        }
        return true;
    }

    private int panelAt(float x, float y) {
        if (hideRect.contains(x, y)) return -11;
        if (!enFontCloseRect.isEmpty() && enFontCloseRect.contains(x, y)) return -20;
        for (int fi = 0; fi < enFontItemRects.length; fi++) {
            if (!enFontItemRects[fi].isEmpty() && enFontItemRects[fi].contains(x, y)) return -21 - fi;
        }
        if (!enFontBtnRect.isEmpty() && enFontBtnRect.contains(x, y)) return -19;
        if (clearPredRect.contains(x, y)) return -14;
        if (quickClipDismissRect.contains(x, y)) return -13;
        if (quickClipPasteRect.contains(x, y)) return -12;
        if (emojiRect.contains(x, y)) return -10;
        if (clipboardRect.contains(x, y)) return -7;
        if (keyboardRect.contains(x, y)) return -8;
        if (segmentRect.contains(x, y)) return -9;
        if (editClearRect.contains(x, y)) return -15;
        if (!expanded && !oneHandSwitchRect.isEmpty() && oneHandSwitchRect.contains(x, y)) return -16;
        if (!expanded && !oneHandFullRect.isEmpty() && oneHandFullRect.contains(x, y)) return -17;
        if (settingsRect.contains(x, y)) return -2;
        if (expandRect.contains(x, y)) return -3;
        if (expanded) {
            if (expandedBackRect.contains(x, y)) return -18;
            if (previousRect.contains(x, y)) return -4;
            if (nextRect.contains(x, y)) return -5;
            for (int i = 0; i < candidateRects.size(); i++) {
                if (candidateRects.get(i).contains(x, y)) return i;
            }
        }
        return -6;
    }

    private boolean panelTouch(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            cancelTouch();
            panelPressed = panelAt(x, y);
            panelDownX = x; panelDownY = y;
            candLongPressFired = false;
            if (expanded && panelPressed >= 0 && panelPressed < candidates.size()) {
                longPressCandIndex = panelPressed;
                handler.postDelayed(candLongPress, 420);
            }
            invalidate();
        } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
            if (Math.abs(x - panelDownX) > 8 * density || Math.abs(y - panelDownY) > 8 * density) {
                panelPressed = -6;
                longPressCandIndex = -1;
                handler.removeCallbacks(candLongPress);
                invalidate();
            }
        } else if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            panelPressed = -1;
            longPressCandIndex = -1;
            candLongPressFired = false;
            handler.removeCallbacks(candLongPress);
            invalidate();
        } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            handler.removeCallbacks(candLongPress);
            longPressCandIndex = -1;
            if (candLongPressFired) {
                candLongPressFired = false;
                panelPressed = -1;
                invalidate();
                return true;
            }
            int action = panelPressed;
            panelPressed = -1;
            if (action != panelAt(x, y)) {
                invalidate();
                return true;
            }
            if (action != -6) feedback();
            if (action == -2 && listener != null) listener.onSettings();
            else if (action == -7 && listener != null) listener.onEditing();
            else if (action == -8 && listener != null) listener.onKeyboardPicker();
            else if (action == -9 && listener != null) {
                if (selectedSide != null || focusedSyllable >= 0 || sequentialReading) listener.onReadingToggle();
                else listener.onSegment();
            }
            else if (action == -15 && listener != null) listener.onClearInput();
            else if (action == -16 && listener != null) listener.onOneHandedSwitchHand();
            else if (action == -17 && listener != null) listener.onOneHandedExit();
            else if (action == -18) {
                expanded = false;
                maxExpandedPageDepth = 0;
                hintPulseStartMs = 0L;
            }
            else if (action == -19) {
                enFontBarOpen = true;
            }
            else if (action == -20) {
                enFontBarOpen = false;
            }
            else if (action <= -21 && action >= -25) {
                int style = -(action + 21);
                englishFontStyle = EnglishFontStyle.sanitize(style);
                if (listener != null) listener.onEnglishFontStyle(englishFontStyle);
            }
            else if (action == -10 && listener != null) listener.onEmoji();
            else if (action == -11 && listener != null) listener.onHideKeyboard();
            else if (action == -12 && listener != null) listener.onQuickClipPaste();
            else if (action == -13 && listener != null) listener.onQuickClipDismiss();
            else if (action == -14 && listener != null) {
                expanded = false;
                hintPulseStartMs = 0L;
                listener.onClearPredictions();
            }
            else if (action == -3 && !candidates.isEmpty()) {
                expanded = !expanded;
                if (!expanded) {
                    maxExpandedPageDepth = 0;
                    hintPulseStartMs = 0L;
                }
            }
            else if (action == -3 && listener != null) listener.onEditing();
            else if (action == -4 && !pageHistory.isEmpty()) {
                pageStart = pageHistory.remove(pageHistory.size() - 1);
                if (frequentHintEnabled && !predictionMode && !frequentCandidates.isEmpty()
                        && pageHistory.size() < maxExpandedPageDepth) {
                    hintPulseStartMs = android.os.SystemClock.uptimeMillis();
                } else {
                    hintPulseStartMs = 0L;
                }
            } else if (action == -5 && pageEnd < candidates.size()) {
                pageHistory.add(pageStart);
                pageStart = pageEnd;
                maxExpandedPageDepth = Math.max(maxExpandedPageDepth, pageHistory.size());
                hintPulseStartMs = 0L;
            } else if (action >= 0 && listener != null) {
                expanded = false;
                maxExpandedPageDepth = 0;
                hintPulseStartMs = 0L;
                listener.onCandidate(action);
            }
            invalidate();
        }
        return true;
    }

    // --------------------------------------------------------------- touch

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (confirmDeleteIndex >= 0) {
            return deleteConfirmTouch(event);
        }
        int action = event.getActionMasked();
        if (footerPressed >= 0 || (action == MotionEvent.ACTION_DOWN && event.getY() >= footerTop()))
            return footerTouch(event);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_CANCEL) {
            resetClockTaps();
            resetVaultTaps();
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            cancelPointers();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) cancelPointers();
        int index = event.getActionIndex(), id = event.getPointerId(index);
        // IDs remain stable when the framework reorders pointer indexes.
        for (int i = 0; i < event.getPointerCount(); i++) {
            TouchPointer p = touchPointers.get(event.getPointerId(i));
            if (p != null) { p.x = event.getX(i); p.y = event.getY(i); }
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            TouchPointer next = new TouchPointer(event.getX(index), event.getY(index), event.getEventTime());
            touchPointers.put(id, next);
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                // Extra fingers on candidate bars/panels are not extra clicks.
                // Keep the current gesture and consume this pointer's lifetime.
                if (expanded || panelPressed != -1 || keyAt(next.x, next.y) == null) {
                    next.retired = true;
                    return true;
                }
                TouchPointer previous = touchPointers.get(gesturePointer);
                if (previous != null && !previous.retired) {
                    dispatchPointer(event, MotionEvent.ACTION_MOVE, previous);
                    boolean keyTap = pressedKey != null && !dragged;
                    // The ordinary UP path knows whether a long press/repeat
                    // already consumed this key. Never synthesize another tap.
                    dispatchPointer(event, keyTap ? MotionEvent.ACTION_UP : MotionEvent.ACTION_CANCEL, previous);
                    previous.retired = true;
                }
                // A key callback may detach this view or open an overlay.
                // Do not start another key behind that new UI.
                if (touchPointers.get(id) != next || getVisibility() != View.VISIBLE) {
                    next.retired = true;
                    gesturePointer = -1;
                    cancelTouch();
                    return true;
                }
            }
            gesturePointer = id;
            return dispatchPointer(event, MotionEvent.ACTION_DOWN, next);
        }
        TouchPointer owner = touchPointers.get(gesturePointer);
        if (action == MotionEvent.ACTION_MOVE) {
            if (owner != null && !owner.retired)
                dispatchPointer(event, MotionEvent.ACTION_MOVE, owner);
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            TouchPointer released = touchPointers.get(id);
            if (id == gesturePointer && released != null && !released.retired) {
                dispatchPointer(event, MotionEvent.ACTION_UP, released);
                gesturePointer = -1;
            }
            touchPointers.remove(id);
            if (action == MotionEvent.ACTION_UP) cancelPointers();
            return true;
        }
        return true;
    }

    private boolean dispatchPointer(MotionEvent source, int action, TouchPointer pointer) {
        MotionEvent single = MotionEvent.obtain(pointer.downTime, source.getEventTime(),
                action, pointer.x, pointer.y, source.getMetaState());
        try { return singlePointerTouch(single); }
        finally { single.recycle(); }
    }

    private void cancelPointers() {
        touchPointers.clear();
        gesturePointer = -1;
        panelPressed = -1;
        cancelTouch();
        invalidate();
    }

    private void drawCompositionEditor(Canvas canvas) {
        segmentRect.setEmpty();
        editClearRect.setEmpty();
        if (!hasEditStrip() || editText.isEmpty()) return;
        boolean hasDynamic = dynamicSkin.isActive();
        int normalColor = hasDynamic ? 0xFFF2F6FC : theme.text();
        int accentFg = hasDynamic ? theme.accentOnDark() : theme.accent;
        float top = editTop(), bottom = top + stripHeight;
        RectF pill = new RectF(4 * density, top, getWidth() - 4 * density, bottom + 5 * density);
        if (hasDynamic) {
            // Dark dynamic skin + light appearance previously drew white text on light theme.background.
            // Use a matching dark translucent pill so pinyin text and accent controls always have high contrast.
            barPaint.setColor(0xEB0E1524);
            canvas.drawRoundRect(pill, 7 * density, 7 * density, barPaint);
            barPaint.setStyle(Paint.Style.STROKE);
            barPaint.setStrokeWidth(density);
            barPaint.setColor(0x2EFFFFFF);
            canvas.drawRoundRect(pill, 7 * density, 7 * density, barPaint);
            barPaint.setStyle(Paint.Style.FILL);
            barPaint.setColor(theme.background);
        } else {
            canvas.drawRoundRect(pill, 7 * density, 7 * density, barPaint);
        }
        editPaint.setTextAlign(Paint.Align.CENTER);
        editPaint.setTypeface(android.graphics.Typeface.MONOSPACE);
        editPaint.setTextSize(18 * density);
        editPaint.setColor(normalColor);
        if (editText.isEmpty()) return;
        if (!nineKey) {
            editClearRect.set(getWidth() - 38 * density, top, getWidth(), bottom);
        }
        if (showStripSegmentAction()) {
            segmentRect.set(editRight(), top, !nineKey ? editClearRect.left : getWidth(), bottom);
            editPaint.setTypeface(android.graphics.Typeface.DEFAULT);
            editPaint.setTextSize(14 * density);
            editPaint.setColor(accentFg);
            canvas.drawText("整词", segmentRect.centerX(),
                    top + stripHeight / 2 - (editPaint.ascent() + editPaint.descent()) / 2, editPaint);
        }
        if (!nineKey) {
            int mutedColor = hasDynamic ? 0xFFAAB8CC : theme.muted();
            editPaint.setColor((mutedColor & 0x00FFFFFF) | 0x55000000);
            canvas.drawRect(editClearRect.left, top + 8 * density,
                    editClearRect.left + density, bottom - 8 * density, editPaint);
            editPaint.setColor(mutedColor);
            editPaint.setTextSize(17 * density);
            canvas.drawText("×", editClearRect.centerX(),
                    top + stripHeight / 2 - (editPaint.ascent() + editPaint.descent()) / 2, editPaint);
        }
        editPaint.setColor(normalColor);
        canvas.save();
        canvas.clipRect(0, top, editRight(), bottom);
        int partialColor = (normalColor & 0x00FFFFFF) | 0x9E000000;
        int warnColor = (theme.night || hasDynamic) ? 0xFFF59E0B : 0xFFD97706;
        float start = 16 * density - editScroll;
        for (int i = 0; i < editCells.size(); i++) {
            byte st = i < editCellStates.length ? editCellStates[i] : Syllables.CELL_NORMAL;
            editPaint.setColor(st == Syllables.CELL_WARN ? warnColor
                    : st == Syllables.CELL_PARTIAL ? partialColor : normalColor);
            editPaint.setTypeface(editCells.get(i).length() == 1
                    ? android.graphics.Typeface.MONOSPACE : android.graphics.Typeface.DEFAULT);
            editPaint.setTextSize((editCells.get(i).length() == 1 ? 18 : 12) * density);
            float width = editCellWidth(i);
            float glyphWidth = width - (syllableEnd(i) ? 6 * density : 0);
            canvas.drawText(editCells.get(i), start + glyphWidth / 2,
                    top + stripHeight / 2 - (editPaint.ascent() + editPaint.descent()) / 2, editPaint);
            if (st == Syllables.CELL_WARN) {
                canvas.drawRect(start + density, bottom - 3.5f * density,
                        start + glyphWidth - density, bottom - 2f * density, editPaint);
            }
            if (syllableEnd(i)) {
                editPaint.setColor(partialColor);
                editPaint.setTextSize(13 * density);
                canvas.drawText("’", start + glyphWidth + 3 * density,
                        top + stripHeight / 2 - (editPaint.ascent() + editPaint.descent()) / 2, editPaint);
            }
            start += width;
        }
        int offset = 0;
        editPaint.setColor(accentFg);
        for (int i = 0; i < Math.min(confirmedCount, syllables.size()); i++) {
            int end = Math.min(editCells.size(), offset + syllables.get(i).length());
            canvas.drawRect(editBoundary(offset) - editScroll + density, bottom - 3 * density,
                    editBoundary(end) - editScroll - (end < editCells.size() ? 5 : 1) * density,
                    bottom - 2 * density, editPaint);
            offset = end;
        }
        editPaint.setColor(accentFg);
        float caret = editBoundary(editCursor) - editScroll;
        canvas.drawRect(caret - density, top + 4 * density, caret + density,
                bottom - 4 * density, editPaint);
        canvas.restore();
    }

    private boolean singlePointerTouch(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        if (expanded || panelPressed != -1 || (event.getActionMasked() == MotionEvent.ACTION_DOWN
                && panelAt(x, y) != -6)) {
            return panelTouch(event);
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                cancelTouch();
                downX = lastX = x;
                downY = lastY = y;
                dragged = false;
                if (y >= candidateTop() && y < keyTop()) {
                    scrollArea = 1;
                    pressedCandidate = candidateAt(x);
                    candLongPressFired = false;
                    if (pressedCandidate >= 0 && pressedCandidate < candidates.size()) {
                        longPressCandIndex = pressedCandidate;
                        handler.postDelayed(candLongPress, 420);
                    }
                    invalidate();
                    return true;
                }
                if (inEditStrip(y)) {
                    scrollArea = 5;
                    pressedCaret = editText.isEmpty() ? -1 : caretAt(x);
                    return true;
                }
                if (sideActive() && sideRect.contains(x, y)) {
                    scrollArea = 4;
                    pressedSide = sideAt(x, y);
                    invalidate();
                    return true;
                }
                pressedKey = keyAt(x, y);
                longPressKey = null;
                longPressFired = false;
                if (pressedKey != null) {
                    invalidate();
                    if (pressedKey.type == KEY_BACKSPACE) {
                        handler.postDelayed(repeatDelete, 420);
                    } else if (pressedKey.type == KEY_SEGMENT
                            || (hasStrip() && pressedKey.type == KEY_CHAR && Character.isDigit(pressedKey.ch))
                            || (!nineKey && page == PAGE_LETTERS && pressedKey.type == KEY_CHAR
                                    && pressedKey.sub != null && pressedKey.sub.length() == 1
                                    && Character.isDigit(pressedKey.sub.charAt(0)))) {
                        longPressKey = pressedKey;
                        handler.postDelayed(digitLongPress, 380);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (pressedKey != null && pressedKey.type == KEY_SPACE) {
                    if (y < pressedKey.rect.top - 6 * density || y > pressedKey.rect.bottom + 6 * density) {
                        cancelTouch();
                        return true;
                    }
                    int steps = (int)((x - lastX) / (16 * density));
                    if (steps != 0) {
                        dragged = true;
                        lastX += steps * 16 * density;
                        if (listener != null) listener.onCursorMove(steps);
                    }
                    return true;
                }
                if (scrollArea != 0) {
                    if (Math.abs(x - downX) > 6 * density || Math.abs(y - downY) > 6 * density) {
                        dragged = true;
                        longPressCandIndex = -1;
                        handler.removeCallbacks(candLongPress);
                    }
                    if (dragged) {
                        float dx = lastX - x;
                        if (scrollArea == 5) {
                            editScroll = Math.max(0, Math.min(editMaxScroll, editScroll + dx));
                        } else if (scrollArea == 4) {
                            sideScroll = Math.max(0, Math.min(sideMaxScroll, sideScroll + lastY - y));
                        } else if (scrollArea == 1) {
                            candidateScroll = Math.max(0, Math.min(candidateMaxScroll, candidateScroll + dx));
                        } else if (scrollArea == 2) {
                            stripScroll = Math.max(0, Math.min(stripMaxScroll, stripScroll + dx));
                        } else {
                            readingScroll = Math.max(0, Math.min(readingMaxScroll, readingScroll + dx));
                        }
                        pressedCandidate = pressedSyllable = -1;
                        pressedReading = -1;
                        pressedSide = -1;
                        pressedCaret = -1;
                        pressedReadingToggle = false;
                        pressedReadingReset = false;
                        pressedClear = false;
                        invalidate();
                    }
                    lastX = x;
                    lastY = y;
                    return true;
                }
                if (pressedKey != null && !retainedKey(pressedKey, x, y)) {
                    pressedKey = null;
                    handler.removeCallbacks(repeatDelete);
                    handler.removeCallbacks(digitLongPress);
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(repeatDelete);
                handler.removeCallbacks(digitLongPress);
                handler.removeCallbacks(candLongPress);
                longPressCandIndex = -1;
                if (candLongPressFired) {
                    candLongPressFired = false;
                    cancelTouch();
                    invalidate();
                    return true;
                }
                if (dragged) {
                    cancelTouch();
                    invalidate();
                    return true;
                }
                scrollArea = 0;
                if (pressedCaret >= 0) {
                    pressedCaret = -1;
                    if (listener != null && inEditStrip(y)) {
                        int position = caretAt(x);
                        feedback();
                        listener.onComposingCursor(position);
                        if (sequentialReading) {
                            int offset = 0, index = 0;
                            while (index < syllables.size() - 1 && offset + syllables.get(index).length() <= position)
                                offset += syllables.get(index++).length();
                            listener.onCompositionSyllable(index);
                        }
                    }
                    return true;
                }
                if (pressedSide >= 0) {
                    int idx = pressedSide;
                    pressedSide = -1;
                    if (listener != null && sideAt(x, y) == idx && idx < sideItems().size()) {
                        feedback();
                        if (page == PAGE_NUMBERS) {
                            String tok = NUMBER_SYMBOLS.get(idx);
                            if (NUMBER_CALC_TOKEN.equals(tok)) listener.onCalculator();
                            else listener.onChar(tok.charAt(0));
                        }
                        else if (page == PAGE_SYMBOLS) {
                            symbolCategory = idx;
                            buildKeys(); requestLayout();
                        } else if (sideShowingReadings()) {
                            listener.onSideReading(sideReadings.get(idx));
                        } else {
                            listener.onChar(NINE_SYMBOLS.get(idx).charAt(0));
                        }
                    }
                    invalidate();
                    return true;
                }
                if (pressedReadingReset) {
                    pressedReadingReset = false;
                    if (listener != null && readingResetRect.contains(x, y)) listener.onReadingReset();
                    return true;
                }
                if (pressedReadingToggle) {
                    pressedReadingToggle = false;
                    if (listener != null && readingToggleRect.contains(x, y)) listener.onReadingToggle();
                    return true;
                }
                if (pressedReading >= 0) {
                    int idx = pressedReading;
                    pressedReading = -1;
                    if (listener != null && readingAt(x, y) == idx && idx < readings.size())
                        listener.onReading(readings.get(idx));
                    return true;
                }
                if (pressedClear) {
                    pressedClear = false;
                    pressedSyllable = -1;
                    invalidate();
                    if (listener != null && inClearMark(x, y)) {
                        listener.onClearInput();
                    }
                    return true;
                }
                if (pressedSyllable >= 0) {
                    int idx = pressedSyllable;
                    pressedSyllable = -1;
                    invalidate();
                    if (listener != null && idx < syllables.size() && syllableAt(x, y) == idx) {
                        listener.onSyllableTap(idx);
                    }
                    return true;
                }
                if (pressedCandidate >= 0) {
                    int idx = pressedCandidate;
                    pressedCandidate = -1;
                    if (listener != null && idx < candidates.size() && y >= candidateTop()
                            && y < keyTop() && candidateAt(x) == idx) {
                        feedback();
                        listener.onCandidate(idx);
                    }
                    invalidate();
                    return true;
                }
                Key k = pressedKey;
                boolean consumedByLongPress = longPressFired;
                pressedKey = null;
                longPressKey = null;
                longPressFired = false;
                if (k != null && retainedKey(k, x, y) && !consumedByLongPress
                        && !(k.type == KEY_BACKSPACE && deleteRepeated)) {
                    if (k.type == KEY_CHAR && nineKey && chinese && page == PAGE_LETTERS
                            && k.ch >= '2' && k.ch <= '9' && listener != null) {
                        feedback();
                        float nx = (x - k.rect.centerX()) / Math.max(1f, k.rect.width());
                        float ny = (y - k.rect.centerY()) / Math.max(1f, k.rect.height());
                        listener.onT9Tap(k.ch, nx, ny, event.getDownTime());
                    } else {
                        fire(k);
                    }
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                cancelTouch();
                invalidate();
                return true;
            }
            default:
                return super.onTouchEvent(event);
        }
    }

    private void cancelTouch() {
        handler.removeCallbacks(repeatDelete);
        handler.removeCallbacks(digitLongPress);
        handler.removeCallbacks(candLongPress);
        pressedKey = longPressKey = null;
        pressedCandidate = pressedSyllable = -1;
        longPressCandIndex = -1;
        candLongPressFired = false;
        pressedReading = -1;
        pressedSide = -1;
        pressedCaret = -1;
        pressedReadingToggle = false;
        pressedReadingReset = false;
        pressedClear = longPressFired = deleteRepeated = dragged = false;
        scrollArea = 0;
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelPointers();
        dismissDeleteConfirm();
        handler.removeCallbacks(clockTick);
        handler.removeCallbacks(skinTick);
        dynamicSkin.release();
        hintPulseStartMs = 0L;
        resetClockTaps();
        resetVaultTaps();
        footerPressed = -1;
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (handler == null) return;
        handler.removeCallbacks(clockTick);
        if (visibility == VISIBLE) {
            if (clockVisible) handler.post(clockTick);
        } else { resetClockTaps(); resetVaultTaps(); footerPressed = -1; }
        syncSkinLoop();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        handler.removeCallbacks(clockTick);
        if (clockVisible) handler.post(clockTick);
        syncSkinLoop();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (handler == null) return;
        handler.removeCallbacks(clockTick);
        if (visibility == VISIBLE) {
            if (clockVisible) handler.post(clockTick);
        } else {
            resetClockTaps();
            resetVaultTaps();
            footerPressed = -1;
            cancelPointers();
        }
        syncSkinLoop();
    }

    /** Right-bottom clock zone in both 9-key and 26-key modes. */
    private boolean inClockTouchArea(float x, float y) {
        float left = Math.max(52 * density, getWidth() - 104 * density);
        return x >= left && x < getWidth() && y >= footerTop() && y < getHeight();
    }

    /** Middle-bottom blank zone in both 9-key and 26-key modes: >= 5 rapid taps open the encrypted vault. */
    private boolean inVaultTouchArea(float x, float y) {
        float right = Math.max(52 * density, getWidth() - 104 * density);
        return x >= 52 * density && x < right && y >= footerTop() && y < getHeight();
    }

    private void resetClockTaps() {
        clockTapCount = 0; lastClockTapTime = 0;
    }

    private void resetVaultTaps() {
        vaultTapCount = 0; lastVaultTapTime = 0;
    }

    private boolean footerTouch(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            cancelPointers();
            footerDownX = e.getX(); footerDownY = e.getY();
            footerPressed = homeRect.contains(e.getX(), e.getY()) ? 0
                    : inClockTouchArea(e.getX(), e.getY()) ? 1
                    : inVaultTouchArea(e.getX(), e.getY()) ? 3 : 2;
            footerDownTime = e.getEventTime();
            if (footerPressed != 1 || footerDownTime - lastClockTapTime > CLOCK_TAP_MAX_GAP)
                resetClockTaps();
            if (footerPressed != 3 || footerDownTime - lastVaultTapTime > VAULT_TAP_MAX_GAP)
                resetVaultTaps();
        } else if (action == MotionEvent.ACTION_MOVE) {
            float slop = (footerPressed == 1 || footerPressed == 3) ? Math.max(18 * density,
                    2 * android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop()) : 8 * density;
            if (Math.abs(e.getX() - footerDownX) > slop || Math.abs(e.getY() - footerDownY) > slop
                    || (footerPressed == 1 && !inClockTouchArea(e.getX(), e.getY()))
                    || (footerPressed == 3 && !inVaultTouchArea(e.getX(), e.getY()))) {
                resetClockTaps(); resetVaultTaps(); footerPressed = 2;
            }
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            // Consume the rest of this multi-touch gesture; no orphan UP may
            // count as a tap or type into the editor.
            resetClockTaps(); resetVaultTaps(); footerPressed = 2;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            resetClockTaps(); resetVaultTaps(); footerPressed = -1;
        } else if (action == MotionEvent.ACTION_UP) {
            float slop = Math.max(18 * density,
                    2 * android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop());
            boolean visible = getVisibility() == VISIBLE
                    && (!isAttachedToWindow() || getWindowVisibility() == VISIBLE);
            if (footerPressed == 1 && visible && inClockTouchArea(e.getX(), e.getY())
                    && Math.abs(e.getX() - footerDownX) <= slop && Math.abs(e.getY() - footerDownY) <= slop
                    && e.getEventTime() - footerDownTime >= 0
                    && e.getEventTime() - footerDownTime <= CLOCK_TAP_MAX_DURATION) {
                lastClockTapTime = e.getEventTime();
                if (++clockTapCount == 3) {
                    setClockVisible(!clockVisible);
                    feedback();
                }
            } else {
                resetClockTaps();
            }
            if (footerPressed == 3 && visible && inVaultTouchArea(e.getX(), e.getY())
                    && Math.abs(e.getX() - footerDownX) <= slop && Math.abs(e.getY() - footerDownY) <= slop
                    && e.getEventTime() - footerDownTime >= 0
                    && e.getEventTime() - footerDownTime <= VAULT_TAP_MAX_DURATION) {
                long now = e.getEventTime();
                lastVaultTapTime = now;
                if (++vaultTapCount >= 5 && now - lastVaultLaunchTime > 1200) {
                    resetVaultTaps();
                    lastVaultLaunchTime = now;
                    feedback();
                    if (listener != null) listener.onVault();
                }
            } else {
                resetVaultTaps();
            }
            if (footerPressed == 0 && visible
                    && homeRect.contains(e.getX(), e.getY()) && listener != null) {
                feedback(); listener.onHome();
            }
            footerPressed = -1;
        }
        return true;
    }

    private void fire(Key k) {
        if (listener == null) {
            return;
        }
        feedback(k.type == KEY_SPACE || k.type == KEY_ENTER || k.type == KEY_BACKSPACE);
        switch (k.type) {
            case KEY_CHAR:
                listener.onChar(k.ch);
                if (!chinese && shift == 1 && Character.isLetter(k.ch)) {
                    shift = 0; buildKeys(); requestLayout();
                }
                break;
            case KEY_BACKSPACE:
                listener.onBackspace();
                break;
            case KEY_ENTER:
                listener.onEnter();
                break;
            case KEY_SPACE:
                listener.onSpace();
                break;
            case KEY_MODE:
                listener.onModeToggle();
                break;
            case KEY_LAYOUT:
                listener.onKeyboardPicker();
                break;
            case KEY_CLEAR:
                listener.onClearInput();
                break;
            case KEY_ENGLISH:
                listener.onEnglishKeyboard();
                break;
            case KEY_CHINESE:
                listener.onChineseKeyboard();
                break;
            case KEY_SHIFT:
                long now = android.os.SystemClock.uptimeMillis();
                shift = shift == 2 ? 0 : shift == 1 && now - lastShift < 400 ? 2 : shift == 0 ? 1 : 0;
                lastShift = now;
                buildKeys(); requestLayout();
                listener.onShiftManualChange(shift);
                break;
            case KEY_PAGE:
                listener.onPage(k.ch);
                break;
            case KEY_EDIT:
                listener.onEditing();
                break;
            case KEY_PASTE_HUB:
                listener.onPasteHub();
                break;
            case KEY_SEGMENT:
                listener.onSegment();
                break;
            default:
                break;
        }
    }

    private Key keyAt(float x, float y) {
        if (x < 0 || x >= getWidth() || y < keyTop() || y >= getHeight()) return null;
        if (sideActive() && sideRect.contains(x, y)) return null;
        Key nearest = null;
        float distance = 6 * density;
        for (Key k : keys) {
            if (hasStrip() && sideActive() && k.type == KEY_CHAR && "，。？！".indexOf(k.ch) >= 0) continue;
            if (k.rect.contains(x, y)) {
                return k;
            }
            float dx = Math.max(k.rect.left - x, Math.max(0, x - k.rect.right));
            float dy = Math.max(k.rect.top - y, Math.max(0, y - k.rect.bottom));
            float d = (float)Math.hypot(dx, dy);
            if (d < distance) { distance = d; nearest = k; }
        }
        return nearest;
    }

    private boolean retainedKey(Key key, float x, float y) {
        if (keyAt(x, y) == key) return true;
        if (key.type != KEY_CHAR && key.type != KEY_SPACE) return false;
        if (x < 0 || x >= getWidth() || y < keyTop() || y >= getHeight()
                || (sideActive() && sideRect.contains(x, y))) return false;
        Key target = keyAt(x, y);
        if (target != null && target.type != KEY_CHAR && target.type != KEY_SPACE) return false;
        float tolerance = Math.min(6 * density, key.rect.width() * .22f);
        RectF bounds = new RectF(key.rect);
        bounds.inset(-tolerance, -tolerance);
        return bounds.contains(x, y);
    }

    private int candidateAt(float x) {
        if (x < 0 || x >= expandRect.left) return -1;
        for (int i = 0; i < candidateRects.size(); i++) {
            RectF r = candidateRects.get(i);
            if (x >= r.left && x <= r.right) {
                return i;
            }
        }
        return -1;
    }
}
