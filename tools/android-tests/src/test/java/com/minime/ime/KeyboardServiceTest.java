package com.minime.ime;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.Shadows;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, shadows = KeyboardServiceTest.ConnectionShadow.class)
public class KeyboardServiceTest {
    @Implements(android.inputmethodservice.InputMethodService.class)
    public static class ConnectionShadow extends org.robolectric.shadows.ShadowService {
        static InputConnection connection;
        static EditorInfo editorInfo;
        static int hideRequests, hideFlags;
        @Implementation protected InputConnection getCurrentInputConnection() { return connection; }
        @Implementation protected EditorInfo getCurrentInputEditorInfo() { return editorInfo; }
        @Implementation protected void requestHideSelf(int flags) { hideRequests++; hideFlags = flags; }
        // This harness attaches the service without creating a platform IME
        // window. Stub only platform teardown; ImeService.onDestroy still runs.
        @Implementation protected void onDestroy() { }
        // The harness has no platform input frame. Test the production inset
        // override while omitting only the superclass's frame lookup.
        @Implementation protected void onComputeInsets(android.inputmethodservice.InputMethodService.Insets out) { }
    }
    private ImeService service;
    private EditText editor;
    private KeyboardView keyboard;
    private static Dict loaded;

    private static void put(Object instance, String name, Object value) throws Exception {
        Field f = instance.getClass().getDeclaredField(name);
        f.setAccessible(true); f.set(instance, value);
    }
    private static Object get(Object instance, String name) throws Exception {
        Field f = instance.getClass().getDeclaredField(name);
        f.setAccessible(true); return f.get(instance);
    }
    @Before public void setup() throws Exception {
        if (loaded == null) {
            loaded = new Dict();
            loaded.load(new FileInputStream(System.getProperty("minime.root") + "/app/src/main/assets/dict.bin"));
        }
        Application app = RuntimeEnvironment.getApplication();
        ConnectionShadow.hideRequests = 0; ConnectionShadow.hideFlags = -1;
        ConnectionShadow.editorInfo = null;
        app.getSharedPreferences("minime", 0).edit().clear().commit();
        app.getSharedPreferences("clipboard_history", 0).edit().clear().commit();
        editor = new EditText(app);
        ConnectionShadow.connection = new BaseInputConnection(editor, true) {
            @Override public android.text.Editable getEditable() { return editor.getText(); }
            @Override public android.view.inputmethod.ExtractedText getExtractedText(
                    android.view.inputmethod.ExtractedTextRequest request, int flags) {
                android.view.inputmethod.ExtractedText e = new android.view.inputmethod.ExtractedText();
                e.text = editor.getText().toString();
                e.selectionStart = editor.getSelectionStart(); e.selectionEnd = editor.getSelectionEnd();
                return e;
            }
            @Override public boolean performContextMenuAction(int id) {
                return editor.onTextContextMenuItem(id);
            }
        };
        // Attach the actual service without starting its asynchronous asset
        // loader; the production decoder is loaded once above.
        service = Robolectric.buildService(ImeService.class).get();
        put(service, "engine", new PinyinEngine(loaded));
        ((CompletionLexicon)get(service, "englishLexicon")).load(new FileInputStream(
                System.getProperty("minime.root") + "/app/src/main/assets/english.tsv"));
        ((CompletionLexicon)get(service, "mixedLexicon")).load(new FileInputStream(
                System.getProperty("minime.root") + "/app/src/main/assets/mixed.tsv"));
        ((CompletionLexicon)get(service, "stockLexicon")).load(new FileInputStream(
                System.getProperty("minime.root") + "/app/src/main/assets/stocks.tsv"));
        put(service, "dictReady", true);
        put(service, "nineKey", true);
        service.onStartInput(new EditorInfo(), false);
        service.onCreateInputView();
        keyboard = (KeyboardView) get(service, "keyboardView");
        render();
    }
    private void type(String digits) { for (char c : digits.toCharArray()) service.onChar(c); }
    @Test public void equityNamesCommitWholeInBothLayouts() throws Exception {
        String[][] examples = {
            {"贵州茅台", "guizhoumaotai"}, {"宁德时代", "ningdeshidai"},
            {"安徽凤凰", "anhuifenghuang"}, {"腾讯控股", "tengxunkonggu"},
            {"騰訊控股", "tengxunkonggu"}, {"阿里巴巴-W", "alibabaw"},
            {"长和", "changhe"}, {"重庆啤酒", "chongqingpijiu"},
            {"万科A", "wankea"}, {"*ST长投", "stchangtou"},
            {"*ST长投", "changtou"}, {"张家港行", "zhangjiaganghang"},
            {"５１００藏冰川", "wuyilinglingzangbingchuan"},
            {"宁德时代新能源科技股份有限公司", "ndsdxnykjgfyxgs"},
            {"宁德时代新能源科技股份有限公司", "ningdeshidaixinnengyuankejigufenyouxiang"},
            {"大参林", "dashenlin"}, {"乾照光电", "qianzhaoguangdian"},
            {"XD阿拉丁", "alading"}
        };
        for (boolean t9 : new boolean[]{true, false}) {
            service.chooseKeyboard(true, t9);
            for (String[] sample : examples) {
                service.onClearInput(); editor.setText(""); editor.setSelection(0);
                type(t9 ? Dict.digitsOf(sample[1]) : sample[1]);
                assertTrue(sample[0], ((List<?>)get(service, "candidates")).contains(sample[0]));
                choose(sample[0]);
                assertEquals(sample[0], editor.getText().toString());
                assertEquals("", get(service, "composing").toString());
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
            }
        }
    }
    private void useScreenshotCorrectionDictionary() throws Exception {
        // Isolate the screenshot's corrected top candidate from corpus ranking
        // and personal frequency: 748 -> 是/shi(744), literal parse remains qiu.
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        out.writeBytes("MIME1"); out.writeInt(Integer.reverseBytes(1));
        byte[] key = "shi".getBytes("US-ASCII"), word = "是".getBytes("UTF-8");
        out.writeByte(key.length); out.write(key); out.writeByte(word.length); out.write(word);
        out.writeInt(Integer.reverseBytes(100000));
        Dict fixture = new Dict(); fixture.load(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        put(service, "engine", new PinyinEngine(fixture));
    }
    @Test public void screenshot748ShowsParsedPinyinEvenWhenTopCandidateIsCorrected() throws Exception {
        useScreenshotCorrectionDictionary();
        type("748");
        assertEquals("是", ((List<?>)get(service, "candidates")).get(0));
        assertEquals(Arrays.asList("qiu"), get(keyboard, "syllables"));
        assertEquals("qiu", get(keyboard, "editText"));
        assertEquals("748", get(service, "composing").toString());
    }
    private void tapCaret(int position) throws Exception {
        float d = (Float)get(keyboard, "density");
        java.lang.reflect.Method boundary = KeyboardView.class.getDeclaredMethod("editBoundary", int.class);
        boundary.setAccessible(true);
        float x = (Float)boundary.invoke(keyboard, position) - (Float)get(keyboard, "editScroll");
        float y = .5f * (Float)get(keyboard, "stripHeight");
        assertTrue("caret visible " + position, x >= 0 && x <= keyboard.getWidth());
        touch(MotionEvent.ACTION_DOWN, x, y);
        touch(MotionEvent.ACTION_UP, x, y);
        assertEquals(position, get(service, "composingCursor"));
    }
    @Test public void tapEveryBoundaryInsertsAndDeletesWithoutChangingOtherKeys() throws Exception {
        for (boolean t9 : new boolean[]{true, false}) {
            if (!t9) service.onLayoutToggle();
            String raw = t9 ? "244326" : "chifan", addition = t9 ? "926" : "wan";
            for (int pos = 0; pos <= raw.length(); pos++) {
                service.onClearInput(); type(raw); render();
                String preview = editor.getText().toString();
                tapCaret(pos);
                assertEquals(preview, editor.getText().toString());
                type(addition);
                assertEquals(raw.substring(0, pos) + addition + raw.substring(pos),
                        get(service, "composing").toString());
                assertEquals(pos + addition.length(), get(service, "composingCursor"));
                for (int i = 0; i < addition.length(); i++) service.onBackspace();
                assertEquals(raw, get(service, "composing").toString());
                assertEquals(pos, get(service, "composingCursor"));
            }
        }
    }
    @Test public void insertWanIntoChifanOffersAndCommitsDinnerInBothLayouts() throws Exception {
        for (boolean t9 : new boolean[]{true, false}) {
            if (!t9) service.onLayoutToggle();
            type(t9 ? "244326" : "chifan"); render(); tapCaret(3);
            type(t9 ? "926" : "wan");
            assertEquals(t9 ? "244926326" : "chiwanfan", get(service, "composing").toString());
            choose("吃晚饭");
            assertEquals("吃晚饭", editor.getText().toString());
            assertEquals(0, get(service, "composingCursor"));
            assertEquals("", get(keyboard, "editText"));
            editor.setText(""); editor.setSelection(0);
        }
    }
    @Test public void caretAtStartBackspaceKeepsPendingAndCommittedText() throws Exception {
        editor.setText("前文"); editor.setSelection(2);
        type("244326"); render(); tapCaret(0);
        String before = editor.getText().toString();
        service.onBackspace();
        assertEquals("244326", get(service, "composing").toString());
        assertEquals(before, editor.getText().toString());
        service.onClearInput();
        assertEquals(0, get(service, "composingCursor"));
        type("6"); service.onBackspace();
        assertEquals("", get(keyboard, "editText"));
        assertEquals(0, get(service, "composingCursor"));
        type("64"); assertEquals(2, get(service, "composingCursor"));
        service.onStartInput(new EditorInfo(), false);
        assertEquals(0, get(service, "composingCursor"));
        assertEquals("", get(keyboard, "editText"));
    }
    @Test public void middleEditDropsReadingLocksAndPicker() throws Exception {
        type("64426"); service.selectSegmentation(Arrays.asList("ni", "hao"));
        service.onSyllableTap(0); render(); tapCaret(2); type("926");
        assertTrue(((List<?>)get(service, "lockedSyllables")).isEmpty());
        assertEquals(-1, get(service, "focusedSyllable"));
        assertNull(get(service, "sideReading"));
        service.onClearInput(); type("64426");
        service.selectSegmentation(Arrays.asList("ni", "hao"));
        render(); tapCaret(2); service.onBackspace();
        assertEquals("6426", get(service, "composing").toString());
        assertTrue(((List<?>)get(service, "lockedSyllables")).isEmpty());
    }
    @Test public void prefixCommitAndUndoKeepInternalCursor() throws Exception {
        service.onLayoutToggle(); type("nihao"); render(); tapCaret(3);
        service.commitPrefix(prefix("你"));
        assertEquals("hao", get(service, "composing").toString());
        assertEquals(1, get(service, "composingCursor"));
        assertTrue(service.restoreSelection());
        assertEquals("nihao", get(service, "composing").toString());
        assertEquals(3, get(service, "composingCursor"));
        service.onSpace();
        assertTrue(service.restoreSelection());
        assertEquals(3, get(service, "composingCursor"));
        type("x"); assertEquals("nihxao", get(service, "composing").toString());
    }
    @Test public void correctedNineKeyDisplayNeverInventsInsertionBoundaries() throws Exception {
        for (String raw : Arrays.asList("748", "6442", "644426", "64462", "64426", "777", "9")) {
            service.onClearInput(); type(raw);
            String display = (String)get(keyboard, "editText");
            assertFalse(display.matches(".*[0-9].*"));
            List<String> cells = (List<String>)get(keyboard, "editCells");
            assertEquals(raw.length(), cells.size());
            for (int i = 0; i < cells.size(); i++) {
                String letters = cells.get(i).replace("[", "").replace("]", "");
                for (char c : letters.toCharArray()) assertEquals(raw.charAt(i), Syllables.digitOf(c));
            }
        }
    }
    @Test public void letterGroupsKeepOneEditableBoundaryPerOriginalKey() throws Exception {
        for (int pos = 0; pos <= 3; pos++) {
            service.onClearInput(); type("777"); render();
            assertEquals("[pqrs][pqrs][pqrs]", get(keyboard, "editText"));
            tapCaret(pos); type("2");
            assertEquals("777".substring(0, pos) + "2" + "777".substring(pos),
                    get(service, "composing").toString());
            service.onBackspace();
            assertEquals("777", get(service, "composing").toString());
            assertEquals(pos, get(service, "composingCursor"));
        }
    }
    @Test public void editorTracksReadingSelectionAndWorksBeforeDictionaryLoads() throws Exception {
        type("748"); service.onSideReading("shu");
        assertEquals("shu", get(keyboard, "editText"));
        service.onReadingToggle();
        service.onSideReading("p");
        assertTrue(((String)get(keyboard, "editText")).startsWith("p"));
        assertEquals(3, ((List<?>)get(keyboard, "editCells")).size());
        service.onClearInput(); put(service, "dictReady", false);
        put(service, "engine", new PinyinEngine(new Dict()));
        type("748"); assertEquals("qiu", get(keyboard, "editText"));
        service.onClearInput(); type("9");
        assertEquals("[wxyz]", get(keyboard, "editText"));
        service.onBackspace(); assertEquals("", get(keyboard, "editText"));
    }
    @Test public void longLetterGroupsScrollAndInsertAtTailWithoutOffsetDrift() throws Exception {
        type("7777777777"); render();
        assertTrue((Float)get(keyboard, "editScroll") > 0);
        tapCaret(10); type("2"); service.onBackspace();
        assertEquals("7777777777", get(service, "composing").toString());
        float y = .5f * (Float)get(keyboard, "stripHeight");
        touch(MotionEvent.ACTION_DOWN, 10, y);
        touch(MotionEvent.ACTION_MOVE, 350, y);
        touch(MotionEvent.ACTION_UP, 350, y);
        render(); tapCaret(0); type("2");
        assertEquals("27777777777", get(service, "composing").toString());
    }
    @Test public void longCompositionScrollsWithoutMovingCursorAndCanInsertAtStart() throws Exception {
        String raw = "jintiantianqihenhaomingtiantianqi";
        service.onLayoutToggle(); type(raw); render();
        assertTrue((Float)get(keyboard, "editScroll") > 0);
        float y = (Float)get(keyboard, "stripHeight") / 2;
        touch(MotionEvent.ACTION_DOWN, 20, y);
        touch(MotionEvent.ACTION_MOVE, 350, y);
        touch(MotionEvent.ACTION_UP, 350, y);
        render();
        assertEquals(0f, (Float)get(keyboard, "editScroll"), .01f);
        assertEquals(raw.length(), get(service, "composingCursor"));
        tapCaret(0); type("ming");
        assertEquals("ming" + raw, get(service, "composing").toString());
        assertEquals(4, get(service, "composingCursor"));
    }
    @Test public void twoThumbRolloverInsertsAtChosenBoundary() throws Exception {
        type("244326"); render(); tapCaret(3);
        RectF a = new RectF(keyLabel("wxyz")), b = new RectF(keyLabel("abc"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7}, new float[]{a.centerX()}, new float[]{a.centerY()});
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, a, b);
        twoPointers(MotionEvent.ACTION_POINTER_UP, 0, a, b);
        pointers(MotionEvent.ACTION_UP, 0, new int[]{19}, new float[]{b.centerX()}, new float[]{b.centerY()});
        assertEquals("24492326", get(service, "composing").toString());
        assertEquals(5, get(service, "composingCursor"));
        type("6"); choose("吃晚饭");
        assertEquals("吃晚饭", editor.getText().toString());
    }
    @Test public void canceledEditTapAndExtraFingerDoNotMoveCaret() throws Exception {
        type("244326"); render();
        float d = (Float)get(keyboard, "density");
        float x = 16 * d, y = .5f * (Float)get(keyboard, "stripHeight");
        touch(MotionEvent.ACTION_DOWN, x, y);
        touch(MotionEvent.ACTION_CANCEL, x, y);
        assertEquals(6, get(service, "composingCursor"));
        RectF key = new RectF(keyLabel("wxyz")), edit = new RectF(x-1, y-1, x+1, y+1);
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7},
                new float[]{key.centerX()}, new float[]{key.centerY()});
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, key, edit);
        twoPointers(MotionEvent.ACTION_POINTER_UP, 1, key, edit);
        pointers(MotionEvent.ACTION_UP, 0, new int[]{7},
                new float[]{key.centerX()}, new float[]{key.centerY()});
        assertEquals("2443269", get(service, "composing").toString());
        assertEquals(7, get(service, "composingCursor"));
    }
    @Test public void englishCompletionReplacesPrefixAndKeepsChineseLayoutPreference() throws Exception {
        service.onModeToggle();
        type("frien");
        assertEquals("frien", editor.getText().toString());
        assertTrue(((List<?>)get(service, "candidates")).contains("friendship"));
        choose("friendship");
        service.onSpace();
        assertEquals("friendship ", editor.getText().toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
        service.onModeToggle();
        assertEquals(true, get(service, "nineKey"));
        type("64426"); choose("你好");
        assertEquals("friendship 你好", editor.getText().toString());
    }
    @Test public void englishSpacePunctuationAndSwitchKeepLiteralSpelling() throws Exception {
        service.onModeToggle(); type("frien"); service.onSpace();
        type("zzqxy"); service.onChar(',');
        type("hel"); service.onModeToggle();
        assertEquals("frien zzqxy,hel", editor.getText().toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
    }
    @Test public void englishCandidateIsSelectableByTouch() throws Exception {
        service.onModeToggle(); type("friendsh"); render();
        int index = ((List<?>)get(service, "candidates")).indexOf("friendship");
        assertTrue(index > 0);
        RectF rect = ((List<RectF>)get(keyboard, "candidateRects")).get(index);
        assertTrue(rect.centerX() < ((RectF)get(keyboard, "expandRect")).left);
        tap(rect);
        assertEquals("friendship", editor.getText().toString());
    }
    @Test public void englishViewRestartPreservesTypedPrefix() throws Exception {
        service.onModeToggle(); type("hel");
        service.onStartInputView(new EditorInfo(), true);
        assertEquals("hel", editor.getText().toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
        type("lo"); service.onFinishInput();
        assertEquals("hello", editor.getText().toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
    }
    @Test public void englishCompletionFollowsTitleCapsAndMixedCase() throws Exception {
        service.onModeToggle(); type("Frien"); choose("Friendship"); service.onSpace();
        type("FRIEN"); choose("FRIENDSHIP"); service.onSpace();
        type("fRiEn"); choose("fRiEndship");
        assertEquals("Friendship FRIENDSHIP fRiEndship", editor.getText().toString());
    }
    @Test public void englishBackspaceAndClearRefreshWithoutDuplicatingText() throws Exception {
        service.onModeToggle(); type("hello"); service.onBackspace();
        assertEquals("hell", editor.getText().toString());
        assertTrue(((List<?>)get(service, "candidates")).contains("hello"));
        service.onClearInput(); assertEquals("", editor.getText().toString());
        assertTrue(((List<?>)get(service, "candidates")).isEmpty());
        type("hello"); service.onPage(KeyboardView.PAGE_NUMBERS); service.onChar('2');
        assertEquals("hello2", editor.getText().toString());
    }
    @Test public void englishPasswordEmailAndNoSuggestionsAreLiteralOnly() throws Exception {
        service.onModeToggle();
        for (int variation : new int[]{android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                android.text.InputType.TYPE_TEXT_VARIATION_URI,
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS}) {
            editor.setText("");
            EditorInfo info = new EditorInfo();
            info.inputType = android.text.InputType.TYPE_CLASS_TEXT | variation;
            service.onStartInput(info, false);
            type("hello");
            assertEquals("hello", editor.getText().toString());
            assertTrue(((List<?>)get(service, "candidates")).isEmpty());
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
        }
    }
    @Test public void englishCursorMoveDropsStalePrefix() throws Exception {
        service.onModeToggle(); type("hel");
        service.onUpdateSelection(3, 3, 0, 0, 0, 3);
        editor.setSelection(0); type("frien"); choose("friendship");
        assertEquals("friendshiphel", editor.getText().toString());
    }
    @Test public void englishEnterCommitsRawAndPerformsEditorAction() throws Exception {
        final int[] action = {-1};
        ConnectionShadow.connection = new BaseInputConnection(editor, true) {
            @Override public android.text.Editable getEditable() { return editor.getText(); }
            @Override public boolean sendKeyEvent(android.view.KeyEvent event) {
                action[0] = event.getKeyCode(); return true;
            }
        };
        service.onModeToggle(); type("frien"); service.onEnter();
        assertEquals("frien", editor.getText().toString());
        assertEquals(android.view.KeyEvent.KEYCODE_ENTER, action[0]);
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
    }
    @Test public void mixedWordsCommitInFullAndNineKeyWithNumericSpellings() throws Exception {
        type(Dict.digitsOf("qqyouxiang")); choose("QQ邮箱");
        service.onSpace();
        type(Dict.digitsOf("jiulinghou")); choose("90后");
        service.onLayoutToggle(); type("agu"); choose("A股");
        type("yilinghaoxian"); choose("10号线");
        assertEquals("QQ邮箱 90后A股10号线", editor.getText().toString());
    }
    private void render() {
        keyboard.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
        keyboard.layout(0, 0, 360, keyboard.getMeasuredHeight());
        keyboard.draw(new Canvas(Bitmap.createBitmap(360, keyboard.getMeasuredHeight(), Bitmap.Config.ARGB_8888)));
    }
    private void touch(int action, float x, float y) {
        MotionEvent e = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), action, x, y, 0);
        keyboard.onTouchEvent(e); e.recycle();
    }
    private void pointers(int action, int actionIndex, int[] ids, float[] xs, float[] ys) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[ids.length];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[ids.length];
        for (int i = 0; i < ids.length; i++) {
            properties[i] = new MotionEvent.PointerProperties(); properties[i].id = ids[i];
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords(); coords[i].x = xs[i]; coords[i].y = ys[i];
            coords[i].pressure = coords[i].size = 1;
        }
        MotionEvent e = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(),
                action | (actionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT), ids.length,
                properties, coords, 0, 0, 1, 1, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0);
        assertTrue(keyboard.onTouchEvent(e)); e.recycle();
    }
    private void twoPointers(int action, int index, RectF first, RectF second) {
        pointers(action, index, new int[]{7, 19},
                new float[]{first.centerX(), second.centerX()}, new float[]{first.centerY(), second.centerY()});
    }
    @Test public void twoThumbRolloverCommitsInDownOrderForBothReleaseOrders() throws Exception {
        RectF a = new RectF(keyLabel("ghi")), b = new RectF(keyLabel("mno"));
        for (boolean reverse : new boolean[]{false, true}) {
            service.onClearInput();
            pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7}, new float[]{a.centerX()}, new float[]{a.centerY()});
            twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, a, b);
            assertEquals("4", get(service, "composing").toString());
            twoPointers(MotionEvent.ACTION_POINTER_UP, reverse ? 1 : 0, a, b);
            RectF last = reverse ? a : b;
            pointers(MotionEvent.ACTION_UP, 0, new int[]{reverse ? 7 : 19},
                    new float[]{last.centerX()}, new float[]{last.centerY()});
            assertEquals("46", get(service, "composing").toString());
        }
    }
    @Test public void rolloverTracksIdsAfterPointerIndexesChange() throws Exception {
        RectF a = new RectF(keyLabel("ghi")), b = new RectF(keyLabel("mno"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7}, new float[]{a.centerX()}, new float[]{a.centerY()});
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, a, b);
        pointers(MotionEvent.ACTION_MOVE, 0, new int[]{19, 7},
                new float[]{b.centerX(), 0}, new float[]{b.centerY(), 0});
        pointers(MotionEvent.ACTION_POINTER_UP, 0, new int[]{19, 7},
                new float[]{b.centerX(), 0}, new float[]{b.centerY(), 0});
        pointers(MotionEvent.ACTION_UP, 0, new int[]{7}, new float[]{0}, new float[]{0});
        assertEquals("46", get(service, "composing").toString());
    }
    @Test public void cancelledRolloverNeverFiresPendingOrDelayedKey() throws Exception {
        RectF a = new RectF(keyLabel("ghi")), b = new RectF(keyLabel("mno"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7}, new float[]{a.centerX()}, new float[]{a.centerY()});
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, a, b);
        twoPointers(MotionEvent.ACTION_CANCEL, 0, a, b);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700));
        assertEquals("4", get(service, "composing").toString());
        tap(b); assertEquals("46", get(service, "composing").toString());
    }
    @Test public void rolloverAfterDigitLongPressDoesNotAlsoTypePinyin() throws Exception {
        RectF a = new RectF(keyLabel("ghi")), b = new RectF(keyLabel("mno"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7}, new float[]{a.centerX()}, new float[]{a.centerY()});
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400));
        assertEquals("4", editor.getText().toString());
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, a, b);
        twoPointers(MotionEvent.ACTION_POINTER_UP, 0, a, b);
        pointers(MotionEvent.ACTION_UP, 0, new int[]{19}, new float[]{b.centerX()}, new float[]{b.centerY()});
        assertEquals("6", get(service, "composing").toString());
    }
    @Test public void overlappingShiftAndLettersUsesFreshKeysBeforeNextLayout() throws Exception {
        service.onModeToggle(); render();
        RectF shift = new RectF(keyLabel("⇧")), a = new RectF(keyLabel("a")), b = new RectF(keyLabel("b"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7}, new float[]{shift.centerX()}, new float[]{shift.centerY()});
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, shift, a);
        pointers(MotionEvent.ACTION_POINTER_DOWN, 2, new int[]{7, 19, 23},
                new float[]{shift.centerX(), a.centerX(), b.centerX()},
                new float[]{shift.centerY(), a.centerY(), b.centerY()});
        assertEquals("A", editor.getText().toString());
        pointers(MotionEvent.ACTION_POINTER_UP, 2, new int[]{7, 19, 23},
                new float[]{shift.centerX(), a.centerX(), b.centerX()},
                new float[]{shift.centerY(), a.centerY(), b.centerY()});
        twoPointers(MotionEvent.ACTION_POINTER_UP, 1, shift, a);
        pointers(MotionEvent.ACTION_UP, 0, new int[]{7}, new float[]{shift.centerX()}, new float[]{shift.centerY()});
        assertEquals("Ab", editor.getText().toString());
    }
    @Test public void rolloverStopsRepeatedDeleteWhileOldFingerStillDown() throws Exception {
        service.onModeToggle(); type("abc"); render();
        RectF delete = new RectF(keyLabel("⌫")), x = new RectF(keyLabel("x"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7},
                new float[]{delete.centerX()}, new float[]{delete.centerY()});
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(430));
        assertEquals("ab", editor.getText().toString());
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, delete, x);
        twoPointers(MotionEvent.ACTION_POINTER_UP, 1, delete, x);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700));
        pointers(MotionEvent.ACTION_UP, 0, new int[]{7},
                new float[]{delete.centerX()}, new float[]{delete.centerY()});
        assertEquals("abx", editor.getText().toString());
    }
    @Test public void driftingOffFirstKeyBeforeSecondDownCancelsOnlyFirstKey() throws Exception {
        RectF a = new RectF(keyLabel("ghi")), b = new RectF(keyLabel("mno"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7}, new float[]{a.centerX()}, new float[]{a.centerY()});
        pointers(MotionEvent.ACTION_POINTER_DOWN, 1, new int[]{7, 19},
                new float[]{0, b.centerX()}, new float[]{0, b.centerY()});
        pointers(MotionEvent.ACTION_POINTER_UP, 0, new int[]{7, 19},
                new float[]{0, b.centerX()}, new float[]{0, b.centerY()});
        pointers(MotionEvent.ACTION_UP, 0, new int[]{19}, new float[]{b.centerX()}, new float[]{b.centerY()});
        assertEquals("6", get(service, "composing").toString());
    }
    @Test public void candidateGestureDoesNotSelectWhenAnotherFingerStartsTyping() throws Exception {
        type("64426"); render();
        RectF candidate = new RectF(((List<RectF>)get(keyboard, "candidateRects")).get(0));
        RectF key = new RectF(keyLabel("mno"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7},
                new float[]{candidate.centerX()}, new float[]{candidate.centerY()});
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, candidate, key);
        twoPointers(MotionEvent.ACTION_POINTER_UP, 0, candidate, key);
        pointers(MotionEvent.ACTION_UP, 0, new int[]{19},
                new float[]{key.centerX()}, new float[]{key.centerY()});
        assertEquals("644266", get(service, "composing").toString());
    }
    @Test public void t9SingleEditsCommitAndLearnCorrectReadingWhileUndoKeepsTypedKeys() throws Exception {
        UserLexicon personal = new UserLexicon(java.nio.file.Files.createTempDirectory("minime-edit-service").toFile());
        put(service, "userLexicon", personal);
        ((PinyinEngine)get(service, "engine")).setUserLexicon(personal);
        type("487832"); choose("输入法");
        assertEquals("输入法", editor.getText().toString());
        assertEquals("shurufa", personal.exact("7487832", Dict.MODE_T9).get(0).key);
        assertTrue(personal.exact("487832", Dict.MODE_T9).isEmpty());
        service.onEditing();
        // The existing undo action restores the original erroneous keys,
        // leaving the user free to edit them instead of silently rewriting input.
        button((View)get(service, "activePanel"), "恢复上次").performClick();
        assertEquals("487832", get(service, "composing").toString());
        service.onClearInput();
        type("74877832"); choose("输入法");
        type("7487382"); choose("输入法");
        assertEquals("输入法输入法", editor.getText().toString());
    }
    @Test public void duiyaPreviewAndSpace() {
        type("38492"); assertEquals("对呀", editor.getText().toString());
        service.onSpace(); assertEquals("对呀", editor.getText().toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
    }
    @Test public void expandedLexiconNineKeyAndFullPinyinCommit() throws Exception {
        type("5485426");
        List<?> choices = (List<?>)get(service, "candidates");
        assertTrue(choices.indexOf("九键") >= 0 && choices.indexOf("九键") < 12);
        service.onCandidate(choices.indexOf("九键"));
        assertEquals("九键", editor.getText().toString());
        service.onLayoutToggle(); type("qujianma");
        choices = (List<?>)get(service, "candidates");
        assertTrue(choices.contains("取件码"));
        service.onCandidate(choices.indexOf("取件码"));
        assertEquals("九键取件码", editor.getText().toString());
    }
    @Test public void importedReferenceWordsCommitWithCorrectedPinyin() throws Exception {
        type(Dict.digitsOf("henchang")); choose("很长");
        assertEquals("很长", editor.getText().toString());
        service.onLayoutToggle(); type("enhao"); choose("嗯好");
        assertEquals("很长嗯好", editor.getText().toString());
        type("lo"); choose("囖");
        assertEquals("很长嗯好囖", editor.getText().toString());
    }
    @Test public void pinyinReferenceWordsCommitInBothLayouts() throws Exception {
        type(Dict.digitsOf("shoudaoxiexie")); choose("收到谢谢");
        assertEquals("收到谢谢", editor.getText().toString());
        type(Dict.digitsOf("teihaole")); choose("忒好了");
        assertEquals("收到谢谢忒好了", editor.getText().toString());
        service.onLayoutToggle(); type("mingtianzaishuo"); choose("明天再说");
        type("nveshayuanxing"); choose("虐杀原形");
        assertEquals("收到谢谢忒好了明天再说虐杀原形", editor.getText().toString());
    }
    @Test public void punctuationPreservesChinese() {
        type("38492"); service.onChar('，'); assertEquals("对呀，", editor.getText().toString());
        type("64426"); service.onChar('。'); assertEquals("对呀，你好。", editor.getText().toString());
    }
    @Test public void longPressDigitPreservesChinese() {
        type("38492"); service.onDigitLongPress('6'); assertEquals("对呀6", editor.getText().toString());
    }
    @Test public void enterCommitsDisplayedPinyinInsteadOfChineseOrDigits() {
        type("38492"); service.onEnter(); assertEquals("duiya", editor.getText().toString());
    }
    @Test public void directSplitAtCaretFiltersWholeAndPrefixCandidatesInBothLayouts() throws Exception {
        for (boolean t9 : new boolean[]{false, true}) {
            service.chooseKeyboard(true, t9);
            String raw = t9 ? "9426" : "xian";
            type(raw); render(); tapCaret(2);
            tap(keyLabel("分词"));
            assertNull(get(service, "activePanel"));
            assertEquals(raw, get(service, "composing").toString());
            assertEquals(Arrays.asList(2), get(service, "compositionBreaks"));
            List<?> words = (List<?>)get(service, "candidates");
            assertTrue(words.toString(), words.contains("西安"));
            assertFalse(words.contains("先"));
            assertFalse(words.contains("现"));
            if (t9) assertEquals(Arrays.asList("xi", "an"), get(keyboard, "syllables"));
            else assertEquals("xi'an", editor.getText().toString());
            service.onSegment();
            assertEquals(Arrays.asList(2), get(service, "compositionBreaks"));
            service.onSpace();
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
            assertFalse(editor.getText().toString().matches(".*[a-z0-9].*"));
            editor.setText(""); editor.setSelection(0);
        }
    }
    @Test public void directSplitDeleteInsertPrefixAndUndoPreserveRawCoordinates() throws Exception {
        for (boolean t9 : new boolean[]{false, true}) {
            service.chooseKeyboard(true, t9);
            String raw = t9 ? "9426" : "xian";
            type(raw); service.onComposingCursor(0); service.onSegment();
            assertTrue(((List<?>)get(service, "compositionBreaks")).isEmpty());
            service.onComposingCursor(2); service.onSegment();
            service.onBackspace();
            assertEquals(raw, get(service, "composing").toString());
            assertTrue(((List<?>)get(service, "compositionBreaks")).isEmpty());
            service.onSegment(); service.onComposingCursor(0);
            service.onChar(t9 ? '6' : 'n');
            assertEquals(Arrays.asList(3), get(service, "compositionBreaks"));
            service.onBackspace();
            assertEquals(Arrays.asList(2), get(service, "compositionBreaks"));
            service.onComposingCursor(2);
            choose("西");
            assertEquals(t9 ? "26" : "an", get(service, "composing").toString());
            assertTrue(((List<?>)get(service, "compositionBreaks")).isEmpty());
            assertTrue(service.restoreSelection());
            assertEquals(raw, get(service, "composing").toString());
            assertEquals(Arrays.asList(2), get(service, "compositionBreaks"));
            service.onEnter();
            assertEquals("xi'an", editor.getText().toString());
            assertTrue(((List<?>)get(service, "compositionBreaks")).isEmpty());
            editor.setText(""); editor.setSelection(0);
        }
    }
    @Test public void pendingDeEnterCommitsLettersAndDoesNotSendUntilNextEnter() throws Exception {
        for (boolean t9 : new boolean[]{false, true}) {
            service.chooseKeyboard(true, t9);
            int[] actions = {0};
            ConnectionShadow.editorInfo = new EditorInfo();
            ConnectionShadow.editorInfo.imeOptions = EditorInfo.IME_ACTION_SEND;
            ConnectionShadow.connection = new BaseInputConnection(editor, true) {
                @Override public android.text.Editable getEditable() { return editor.getText(); }
                @Override public boolean performEditorAction(int action) {
                    assertEquals(EditorInfo.IME_ACTION_SEND, action); actions[0]++; return true;
                }
            };
            type(t9 ? "33" : "de"); render(); tap(keyLabel("↵"));
            assertEquals("de", editor.getText().toString());
            assertEquals(0, actions[0]);
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
            service.onEnter(); assertEquals(1, actions[0]);
            editor.setText(""); editor.setSelection(0);
            type(t9 ? "33" : "de"); service.onSpace();
            assertEquals("的", editor.getText().toString());
            editor.setText(""); editor.setSelection(0);
        }
    }
    @Test public void financialPriceSalesRatioIsSelectableInBothLayouts() throws Exception {
        for (boolean t9 : new boolean[]{true, false}) {
            service.chooseKeyboard(true, t9);
            type(t9 ? Dict.digitsOf("shixiaolv") : "shixiaolv");
            List<?> words = (List<?>)get(service, "candidates");
            assertTrue(words.toString(), words.indexOf("市销率") >= 0 && words.indexOf("市销率") < 3);
            choose("市销率");
            assertEquals("市销率", editor.getText().toString());
            editor.setText(""); editor.setSelection(0);
        }
    }
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void financialVocabularyCommitsAcrossDomainsAndBothLayouts() throws Exception {
        String[][] examples = {
            {"市现率", "shixianlv"}, {"滚动市盈率", "gundongshiyinglv"},
            {"归母净利润", "guimujinglirun"}, {"扣非净利润", "koufeijinglirun"},
            {"自由现金流", "ziyouxianjinliu"}, {"资产负债率", "zichanfuzhailv"},
            {"业绩预告", "yejiyugao"}, {"换手率", "huanshoulv"},
            {"量比", "liangbi"}, {"最大回撤", "zuidahuiche"},
            {"夏普比率", "xiapubilv"}, {"指数增强", "zhishuzengqiang"},
            {"折溢价", "zheyijia"}, {"转股溢价率", "zhuanguyijialv"},
            {"可转债", "kezhuanzhai"}, {"国债逆回购", "guozhainihuigou"},
            {"票息", "piaoxi"}, {"隐含波动率", "yinhanbodonglv"},
            {"红利低波", "honglidibo"}, {"重置成本", "chongzhichengben"},
            {"缩量回调", "suolianghuitiao"}, {"行权价", "xingquanjia"}
        };
        android.graphics.Typeface font = android.graphics.Typeface.createFromFile(
                "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc");
        KeyboardTheme light = new KeyboardTheme(); light.save(service); keyboard.setTheme(light);
        for (String name : new String[]{"textPaint", "hintPaint", "subPaint", "chipPaint", "editPaint"})
            ((android.graphics.Paint)get(keyboard, name)).setTypeface(font);
        for (boolean t9 : new boolean[]{true, false}) {
            service.chooseKeyboard(true, t9);
            for (int i = 0; i < examples.length; i++) {
                String[] sample = examples[i];
                type(t9 ? Dict.digitsOf(sample[1]) : sample[1]);
                List<?> words = (List<?>)get(service, "candidates");
                assertTrue(sample[0] + ": " + words, words.contains(sample[0]));
                if (t9 && (i == 0 || i == 2 || i == 11 || i == 13 || i == 18 || i == 19))
                    snapshot("finance-124-" + i, font);
                choose(sample[0]);
                assertEquals(sample[0], editor.getText().toString());
                assertEquals("", get(service, "composing").toString());
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
                editor.setText(""); editor.setSelection(0);
            }
        }
    }
    @Test public void allTextAndNumberLayoutsShareActionSizeAndSymbolsHaveNoEnter() throws Exception {
        for (int width : new int[]{320, 360, 412, 480}) {
            for (boolean t9 : new boolean[]{false, true}) {
                for (boolean zh : new boolean[]{false, true}) {
                    service.chooseKeyboard(zh, t9);
                    for (int page : new int[]{0, 1}) {
                        service.onPage(page); drawAtWidth(width);
                        RectF enter = keyLabel("↵"), space = keyLabel("空格");
                        assertEquals(64, enter.width(), .01);
                        assertEquals(48, enter.height(), .01);
                        assertEquals(space.centerY(), enter.centerY(), .01);
                    }
                }
            }
            service.onPage(2); drawAtWidth(width);
            for (Object key : (List<?>)get(keyboard, "keys")) assertNotEquals(2, get(key, "type"));
            RectF space = keyLabel("空格");
            assertTrue(space.width() > width * .44);
            assertEquals(space.centerY(), keyLabel("⌫").centerY(), .01);
        }
    }
    @Test public void explicitBoundarySurvivesReadingChangesAndTailTyping() throws Exception {
        type("94"); service.onSegment(); type("26");
        assertEquals(Arrays.asList("xi", "an"), get(keyboard, "syllables"));
        assertFalse(((List<?>)get(keyboard, "sideReadings")).contains("xian"));
        service.onSideReading("xian");
        assertEquals(Arrays.asList(2), get(service, "compositionBreaks"));
        assertEquals(Arrays.asList("xi", "an"), get(keyboard, "syllables"));
        service.onEnter(); assertEquals("xi'an", editor.getText().toString());
        type("94"); service.onSegment(); service.onBackspace();
        assertEquals("94", get(service, "composing").toString());
        assertTrue(((List<?>)get(service, "compositionBreaks")).isEmpty());
        service.onClearInput();
        assertTrue(((List<?>)get(keyboard, "compositionBreaks")).isEmpty());
    }
    @Test public void syllableTapPreservesInputAndClearStillWorks() throws Exception {
        type("38492"); service.onSyllableTap(1);
        assertEquals("38492", get(service, "composing").toString());
        assertEquals("对呀", editor.getText().toString());
        assertEquals(1, get(service, "focusedSyllable"));
        service.onClearInput(); assertEquals("", editor.getText().toString());
    }
    @Test public void emptyCandidatesDoNotLeakDigits() throws Exception {
        put(service, "dictReady", false);
        type("99999"); service.onSpace(); service.onEnter();
        assertEquals("", editor.getText().toString());
    }
    @Test public void modeTogglePreservesAndKeysRemainTouchable() throws Exception {
        type("38492"); service.onModeToggle(); assertEquals("对呀", editor.getText().toString());
        render();
        List<?> keys = (List<?>) get(keyboard, "keys");
        Object key = keys.get(1);
        Field rectField = key.getClass().getDeclaredField("rect"); rectField.setAccessible(true);
        RectF rect = (RectF) rectField.get(key);
        assertTrue(rect.width() > 0);
        touch(MotionEvent.ACTION_DOWN, rect.centerX(), rect.centerY());
        touch(MotionEvent.ACTION_UP, rect.centerX(), rect.centerY());
        assertEquals("对呀w", editor.getText().toString());
    }
    @Test public void cursorMovementCancelsImmediately() throws Exception {
        type("38492");
        service.onUpdateSelection(2, 2, 0, 0, 0, 2);
        assertEquals("", get(service, "composing").toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
    }
    @Test public void compositionEchoKeepsInput() throws Exception {
        type("38492");
        service.onUpdateSelection(1, 1, 2, 2, 0, 2);
        assertEquals("38492", get(service, "composing").toString());
    }
    @Test public void newEditorClearsStrip() throws Exception {
        type("38492");
        service.onStartInput(new EditorInfo(), false);
        service.onStartInputView(new EditorInfo(), false);
        assertTrue(((List<?>) get(keyboard, "syllables")).isEmpty());
    }
    @Test public void swipeCandidatesDoesNotCommit() throws Exception {
        type("38492"); render();
        List<?> rects = (List<?>) get(keyboard, "candidateRects");
        assertTrue(rects.size() > 6);
        float y = (Float)get(keyboard, "stripHeight") + (Float)get(keyboard, "barHeight") / 2;
        touch(MotionEvent.ACTION_DOWN, ((RectF)get(keyboard, "expandRect")).left - 10, y);
        touch(MotionEvent.ACTION_MOVE, 30, y);
        touch(MotionEvent.ACTION_UP, 30, y);
        render();
        assertTrue((Float) get(keyboard, "candidateScroll") > 0);
        assertEquals("对呀", editor.getText().toString());
        assertEquals("38492", get(service, "composing").toString());
    }
    @Test public void swipeLongStripReachesHiddenPinyin() throws Exception {
        keyboard.setCompositionEditor(java.util.Collections.nCopies(40, "n"), 0);
        render();
        assertTrue("strip must overflow in the test font", (Float) get(keyboard, "editMaxScroll") > 0);
        float y = (Float) get(keyboard, "stripHeight") / 2;
        touch(MotionEvent.ACTION_DOWN, 200, y);
        touch(MotionEvent.ACTION_MOVE, 20, y);
        touch(MotionEvent.ACTION_UP, 20, y);
        assertTrue((Float) get(keyboard, "editScroll") > 0);
    }
    @Test public void layoutTogglePreservesPendingWord() {
        type("38492");
        service.onLayoutToggle();
        assertEquals("对呀", editor.getText().toString());
        service.onChar('n'); service.onChar('i');
        assertEquals("对呀ni", editor.getText().toString());
    }
    @Test public void learnedPhraseUsesCandidateReading() throws Exception {
        UserLexicon lexicon = new UserLexicon(java.nio.file.Files.createTempDirectory("minime-service").toFile());
        put(service, "userLexicon", lexicon);
        type("38492"); service.onSpace();
        assertEquals("duiya", lexicon.exact("38492", Dict.MODE_T9).get(0).key);
    }
    @Test public void changedReadingChoiceIsFirstNextTimeAndAfterReload() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("minime-dazi").toFile();
        UserLexicon lexicon = new UserLexicon(dir);
        put(service, "userLexicon", lexicon);
        service.onStartInput(new EditorInfo(), false);
        // Reproduce fa -> da even though the corrected fresh corpus now starts da.
        type("3294"); service.onSyllableTap(0); service.onReading("fa");
        service.onReading("da"); service.onReadingToggle();
        choose("打字");
        assertEquals("打字", editor.getText().toString());
        assertEquals("dazi", lexicon.exact("3294", Dict.MODE_T9).get(0).key);
        type("3294");
        assertEquals("打字", ((List<?>)get(service, "candidates")).get(0));
        assertEquals(Arrays.asList("da", "zi"), get(service, "syllableTexts"));
        service.onClearInput(); service.onFinishInput();
        lexicon.flush(); // Wait for the lifecycle's asynchronous persistence.
        UserLexicon reloaded = new UserLexicon(dir); reloaded.load();
        put(service, "userLexicon", reloaded);
        put(service, "engine", new PinyinEngine(loaded));
        service.onStartInput(new EditorInfo(), false);
        type("3294");
        assertEquals("打字", ((List<?>)get(service, "candidates")).get(0));
        service.onSpace(); assertEquals("打字打字", editor.getText().toString());
        reloaded.clear(); type("3294");
        assertEquals("大字", ((List<?>)get(service, "candidates")).get(0));
    }
    @Test public void sidePickedDaAndZiLearnWholeWordAsFirstCandidate() throws Exception {
        UserLexicon lexicon = new UserLexicon(java.nio.file.Files.createTempDirectory("minime-da-zi").toFile());
        put(service, "userLexicon", lexicon);
        service.onStartInput(new EditorInfo(), false);
        type("3294"); service.onSideReading("da"); choose("打");
        assertEquals("94", get(service, "composing").toString());
        service.onSideReading("zi"); choose("字");
        assertEquals("打字", editor.getText().toString());
        type("3294");
        assertEquals("打字", ((List<?>)get(service, "candidates")).get(0));
        service.onClearInput();
        EditorInfo info = new EditorInfo();
        info.inputType = android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;
        service.onStartInput(info, false);
        type("3294");
        assertEquals("大字", ((List<?>)get(service, "candidates")).get(0));
    }
    @Test public void sidebarPromotesCharactersAndBuildsAbsentZhipuWithoutRetyping() throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        String[][] rows = {{"zhi","之"},{"zhi","知"},{"zhi","智"},{"pu","普"},{"pu","谱"},
                {"ru","入"},{"zhiru","植入"},{"zhipu","质朴"}};
        out.writeBytes("MIME1"); out.writeInt(Integer.reverseBytes(rows.length));
        for (String[] row : rows) {
            byte[] key = row[0].getBytes("US-ASCII"), word = row[1].getBytes("UTF-8");
            out.writeByte(key.length); out.write(key); out.writeByte(word.length); out.write(word);
            out.writeInt(Integer.reverseBytes(row[1].length() == 1 ? 100 : 100000));
        }
        Dict fixture = new Dict(); fixture.load(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        UserLexicon memory = new UserLexicon(java.nio.file.Files.createTempDirectory("zhipu").toFile());
        PinyinEngine decoder = new PinyinEngine(fixture); decoder.setUserLexicon(memory);
        put(service, "engine", decoder); put(service, "userLexicon", memory);
        type(Dict.digitsOf("zhipu"));
        service.onSideReading("zhi");
        List<?> shown = (List<?>)get(service, "candidates");
        assertTrue(shown.indexOf("智") > 0 && shown.indexOf("智") <= 3);
        assertTrue(shown.indexOf("智") < shown.indexOf("质朴"));
        choose("智");
        assertEquals("78", get(service, "composing").toString());
        assertEquals(0, get(service, "focusedSyllable"));
        service.onSideReading("pu"); choose("谱");
        assertEquals("智谱", editor.getText().toString());
        assertEquals("", get(service, "composing").toString());
        assertEquals(1, memory.count("智谱"));
        type(Dict.digitsOf("zhipu"));
        assertEquals("智谱", ((List<?>)get(service, "candidates")).get(0));
    }
    @Test public void passwordFieldNeverLearns() throws Exception {
        UserLexicon lexicon = new UserLexicon(java.nio.file.Files.createTempDirectory("minime-password").toFile());
        put(service, "userLexicon", lexicon);
        EditorInfo info = new EditorInfo();
        info.inputType = android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;
        service.onStartInput(info, false);
        type("38492"); service.onSpace();
        assertEquals(0, lexicon.count("对呀"));
    }
    @Test public void releaseAfterRepeatedDeleteDoesNotDeleteAgain() throws Exception {
        type("38492"); render();
        RectF r = keyLabel("⌫");
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(425));
        String pending = get(service, "composing").toString();
        assertEquals("3849", pending);
        touch(MotionEvent.ACTION_UP, r.centerX(), r.centerY());
        assertEquals(pending, get(service, "composing").toString());
    }
    @Test public void cancelledDigitLongPressDoesNotType() throws Exception {
        render();
        List<?> keys = (List<?>) get(keyboard, "keys");
        Object key = keys.get(5);
        Field f = key.getClass().getDeclaredField("rect"); f.setAccessible(true);
        RectF r = (RectF) f.get(key);
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        assertEquals("", editor.getText().toString());
    }
    private RectF keyRect(int index) throws Exception {
        Object key = ((List<?>) get(keyboard, "keys")).get(index);
        Field f = key.getClass().getDeclaredField("rect"); f.setAccessible(true);
        return (RectF) f.get(key);
    }
    private void tap(RectF r) {
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_UP, r.centerX(), r.centerY());
    }
private static android.widget.Button button(View root, String prefix) {
        if (root instanceof android.widget.Button &&
                ((android.widget.Button) root).getText().toString().startsWith(prefix)) {
            return (android.widget.Button) root;
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.Button found = button(group.getChildAt(i), prefix);
                if (found != null) return found;
            }
        }
        return null;
    }
    private static android.widget.Button exactButton(View root, String label) {
        if (root instanceof android.widget.Button
                && ((android.widget.Button)root).getText().toString().equals(label))
            return (android.widget.Button)root;
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup)root;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.Button found = exactButton(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }
    @Test public void shortSegmentSplitsAtCursorWithoutOpeningPanel() throws Exception {
        type("9426"); service.onComposingCursor(2); render(); tap(keyRect(0));
        assertEquals("9426", get(service, "composing").toString());
        assertEquals(Arrays.asList(2), get(service, "compositionBreaks"));
        assertNull(get(service, "activePanel"));
        List<?> candidates = (List<?>) get(service, "candidates");
        assertTrue(candidates.contains("西安")); assertFalse(candidates.contains("现"));
        assertEquals(Arrays.asList("xi", "an"), get(keyboard, "syllables"));
        service.onCandidate(candidates.indexOf("西安"));
        assertEquals("西安", editor.getText().toString());
    }
    @Test public void segmentLongPressOnlyClearsAndReleaseDoesNotOpenPanel() throws Exception {
        type("9426"); render(); RectF r = keyRect(0);
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400));
        touch(MotionEvent.ACTION_UP, r.centerX(), r.centerY());
        assertEquals("", editor.getText().toString());
        assertEquals("", get(service, "composing").toString());
        assertNull(get(service, "activePanel"));
    }
    @Test public void cancelledSegmentHoldPreservesInput() throws Exception {
        type("9426"); render(); RectF r = keyRect(0);
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(450));
        assertEquals("9426", get(service, "composing").toString());
        assertNull(get(service, "activePanel"));
    }
    @Test public void expandedGridHasFiveRowsAndPagesCommitOriginalIndex() throws Exception {
        type("94226"); render();
        assertTrue(((List<?>)get(service, "candidates")).contains("一版"));
        tap((RectF)get(keyboard, "expandRect")); render();
        assertEquals(true, get(keyboard, "expanded"));
        java.util.Set<Float> rows = new java.util.HashSet<>();
        for (Object r : (List<?>)get(keyboard, "candidateRects")) {
            if (!((RectF)r).isEmpty()) rows.add(((RectF)r).top);
        }
        assertEquals(5, rows.size());
        int next = (Integer)get(keyboard, "pageEnd");
        assertTrue(next < ((List<?>) get(service, "candidates")).size());
        tap((RectF)get(keyboard, "nextRect")); render();
        assertEquals(next, get(keyboard, "pageStart"));
        tap((RectF)get(keyboard, "previousRect")); render();
        assertEquals(0, get(keyboard, "pageStart"));
        tap((RectF)get(keyboard, "nextRect")); render();
        String expected = (String)((List<?>)get(service, "candidates")).get(next);
        PinyinEngine.Prefix partial = (PinyinEngine.Prefix)
                ((java.util.Map<?, ?>)get(service, "partialCandidates")).get(expected);
        String raw = get(service, "composing").toString();
        tap((RectF)((List<?>)get(keyboard, "candidateRects")).get(next));
        if (partial == null) assertEquals(expected, editor.getText().toString());
        else {
            assertTrue(editor.getText().toString().startsWith(expected));
            assertEquals(raw.substring(partial.consumed), get(service, "composing").toString());
        }
        assertEquals(false, get(keyboard, "expanded"));
    }
    @Test public void expandedGridSwipeDoesNotSelect() throws Exception {
        type("94226"); render(); tap((RectF)get(keyboard, "expandRect")); render();
        RectF r = (RectF)((List<?>)get(keyboard, "candidateRects")).get(0);
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_MOVE, r.centerX(), r.centerY() + 30);
        touch(MotionEvent.ACTION_UP, r.centerX(), r.centerY() + 30);
        assertEquals("94226", get(service, "composing").toString());
    }
    @Test public void settingsPreservesInputAndThemePersists() throws Exception {
        type("9426"); render(); service.onSettings();
        View panel = (View)get(service, "activePanel");
        assertNotNull(panel);
        button(panel, "薄荷").performClick(); button(panel, "液态玻璃").performClick();
        KeyboardTheme theme = KeyboardTheme.load(service);
        assertEquals(0xFF163A32, theme.background); assertTrue(theme.glass);
        button(panel, "‹ 返回键盘").performClick();
        assertNull(get(service, "activePanel"));
        assertEquals("9426", get(service, "composing").toString());
        KeyboardView recreated = new KeyboardView(service);
        assertTrue(((KeyboardTheme)get(recreated, "theme")).glass);
        assertTrue(keyboard.getVisibility() == View.VISIBLE);
    }
    @Test public void manualLocksSurviveAppendAndResetOnDeleteAndNewEditor() throws Exception {
        type("9426"); service.selectSegmentation(Arrays.asList("xi", "an"));
        type("74");
        assertEquals(Arrays.asList("xi", "an"), get(service, "lockedSyllables"));
        for (int i = 0; i < 3; i++) service.onBackspace();
        assertEquals(Arrays.asList("xi"), get(service, "lockedSyllables"));
        service.onStartInput(new EditorInfo(), false);
        assertTrue(((List<?>)get(service, "lockedSyllables")).isEmpty());
    }
    @Test public void enlargedSpaceAndNoPrimaryClearDictionary() throws Exception {
        render();
        List<?> keys = (List<?>)get(keyboard, "keys");
        for (Object key : keys) assertNotEquals("清词库", get(key, "label"));
        assertTrue(keyLabel("空格").width() > 360 * .35);
        assertTrue(keyLabel("符").right < keyLabel("123").left);
        assertTrue(keyLabel("123").right < keyLabel("空格").left);
        assertTrue(keyLabel("空格").right < keyLabel("中/英").left);
        assertTrue(((RectF)get(keyboard, "clearRect")).isEmpty());
    }
    @Test public void idleToolsNeverShowClipboardAndKeyboardChoicesAreExplicit() throws Exception {
        copyExternal("不应自动出现的剪贴板文本"); render();
        assertTrue(((List<?>)get(keyboard, "candidates")).isEmpty());
        assertEquals("", get(keyboard, "editText"));
        assertNull(get(service, "activePanel"));
        tap((RectF)get(keyboard, "clipboardRect"));
        View panel = (View)get(service, "activePanel");
        assertNotNull(button(panel, "全选"));
        assertNotNull(button(panel, "↑"));
        assertNotNull(button(panel, "逐字删除"));
        assertNull(button(panel, "不应自动出现"));
        button(panel, "‹ 返回键盘").performClick(); render();
        tap((RectF)get(keyboard, "keyboardRect"));
        button((View)get(service, "activePanel"), "26键全拼").performClick(); render();
        assertFalse(keyboard.isNineKey());
        type("nihao");
        service.onKeyboardPicker(); button((View)get(service, "activePanel"), "英文").performClick();
        assertEquals("你好", editor.getText().toString());
        assertEquals(false, get(service, "chinese"));
        service.onKeyboardPicker(); button((View)get(service, "activePanel"), "九键拼音").performClick();
        assertTrue(keyboard.isNineKey()); assertEquals(true, get(service, "chinese"));
        for (int page : new int[]{0, 1, 2}) {
            service.onPage(page); render();
            tap(page != KeyboardView.PAGE_LETTERS
                    ? (RectF)get(keyboard, "clipboardRect") : keyLabel("剪贴板"));
            assertNotNull(get(service, "activePanel"));
            button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
            assertEquals(page, get(service, "page"));
        }
    }
    @Test public void pinyinAboveOneCandidateRowAndCollapseRestoresIt() throws Exception {
        type("94226"); render();
        RectF adjust = (RectF)get(keyboard, "segmentRect");
        List<RectF> rects = (List<RectF>)get(keyboard, "candidateRects");
        assertTrue(rects.size() > 6);
        for (RectF r : rects) {
            assertEquals(adjust.bottom, r.top, .01);
            assertEquals((Float)get(keyboard, "barHeight"), r.height(), .01);
        }
        int height = keyboard.getHeight();
        tap((RectF)get(keyboard, "expandRect")); render();
        tap((RectF)get(keyboard, "expandRect")); render();
        assertEquals(false, get(keyboard, "expanded"));
        assertEquals(height, keyboard.getHeight());
        assertEquals("94226", get(service, "composing").toString());
    }
    @Test public void nativeSegmentationSplitsAndMergesWithoutReplacingRawKeys() throws Exception {
        type("9426"); service.showSegmentationOptions();
        exactButton((View)get(service, "activePanel"), "xi").performClick();
        assertEquals(Arrays.asList("xi", "an"), get(keyboard, "syllables"));
        assertNull(get(service, "activePanel")); render();
        // Tap the first floating syllable, then merge it with the following one.
        touch(MotionEvent.ACTION_DOWN, 22, 13);
        touch(MotionEvent.ACTION_UP, 22, 13);
        service.onSideReading("xian");
        assertEquals(Arrays.asList("xian"), get(keyboard, "syllables"));
        assertEquals("9426", get(service, "composing").toString());
    }
    @Test public void expandedTouchToleranceAcceptsGapAndSmallDriftButNotLargeMovement() throws Exception {
        service.chooseKeyboard(false, false); render();
        float d = (Float)get(keyboard, "density");
        RectF a = keyLabel("a");
        touch(MotionEvent.ACTION_DOWN, a.right + .5f * d, a.centerY());
        touch(MotionEvent.ACTION_UP, a.right + .5f * d, a.centerY());
        assertEquals("a", editor.getText().toString());
        touch(MotionEvent.ACTION_DOWN, a.right - d, a.centerY());
        touch(MotionEvent.ACTION_MOVE, a.right + 4 * d, a.centerY());
        touch(MotionEvent.ACTION_UP, a.right + 4 * d, a.centerY());
        assertEquals("aa", editor.getText().toString());
        touch(MotionEvent.ACTION_DOWN, a.centerX(), a.centerY());
        touch(MotionEvent.ACTION_MOVE, a.right + 14 * d, a.centerY());
        touch(MotionEvent.ACTION_UP, a.right + 14 * d, a.centerY());
        assertEquals("aa", editor.getText().toString());
    }
    @Test public void editingVerticalSelectionAndUnicodeDelete() throws Exception {
        editor.setText("甲乙丙\n丁😀己\n庚辛壬"); editor.setSelection(2);
        service.onCursorVertical(1); assertEquals(7, editor.getSelectionEnd());
        service.onCursorVertical(-1); assertEquals(2, editor.getSelectionEnd());
        service.onEditing();
        button((View)get(service, "activePanel"), "开始选择").performClick();
        service.onCursorVertical(1);
        assertEquals(2, editor.getSelectionStart()); assertEquals(7, editor.getSelectionEnd());
        service.deleteEditingCharacter(); assertEquals("甲乙己\n庚辛壬", editor.getText().toString());
        editor.setText("甲😀"); editor.setSelection(3); service.deleteEditingCharacter();
        assertEquals("甲", editor.getText().toString());
    }
    @Test public void editingAndKeyboardChoicePreserveUnresolvedNineKeyInput() throws Exception {
        put(service, "engine", new PinyinEngine(new Dict())); put(service, "dictReady", false);
        type("7777777777");
        assertTrue(((List<?>)get(service, "candidates")).isEmpty());
        service.chooseKeyboard(false, false);
        service.onCursorMove(-1); service.onCursorVertical(1); service.deleteEditingCharacter();
        service.editAction(android.R.id.paste);
        assertEquals("7777777777", get(service, "composing").toString());
        assertEquals(true, get(service, "chinese")); assertTrue(keyboard.isNineKey());
    }
    private RectF keyLabel(String label) throws Exception {
        for (Object key : (List<?>)get(keyboard, "keys"))
            if (label.equals(get(key, "label"))) return (RectF)get(key, "rect");
        fail("Missing key: " + label); return null;
    }
    @Test public void englishShiftOnceAndCapsLock() throws Exception {
        service.onModeToggle(); render();
        tap(keyLabel("⇧")); render(); tap(keyLabel("A")); render();
        tap(keyLabel("b")); render();
        tap(keyLabel("⇧")); render(); tap(keyLabel("⇧")); render();
        tap(keyLabel("C")); render(); tap(keyLabel("D")); render();
        tap(keyLabel("⇪")); render(); tap(keyLabel("e"));
        assertEquals("AbCDe", editor.getText().toString());
        service.onModeToggle(); render();
        assertNotNull(keyLabel("abc"));
    }
    @Test public void numericFieldsUseLiteralPageWithoutChangingChinesePreference() throws Exception {
        for (int cls : new int[]{android.text.InputType.TYPE_CLASS_NUMBER,
                android.text.InputType.TYPE_CLASS_PHONE, android.text.InputType.TYPE_CLASS_DATETIME}) {
            editor.setText("");
            EditorInfo info = new EditorInfo(); info.inputType = cls;
            service.onStartInput(info, false); service.onStartInputView(info, false); render();
            tap(keyLabel("1")); tap(keyLabel("0")); tap(keyLabel("2"));
            assertEquals("102", editor.getText().toString());
        }
        service.onStartInput(new EditorInfo(), false); render();
        assertNotNull(keyLabel("abc")); assertEquals(true, get(service, "nineKey"));
    }
    @Test public void beidaIsWholeWordFirstAndSidebarCanReturnToWholeWords() throws Exception {
        type("23432");
        assertEquals("北大", ((List<?>)get(service, "candidates")).get(0));
        service.onSideReading("bei"); render();
        assertEquals("北大", ((List<?>)get(service, "candidates")).get(0));
        tap((RectF)get(keyboard, "segmentRect")); render();
        assertEquals("23432", get(service, "composing").toString());
        assertEquals("北大", ((List<?>)get(service, "candidates")).get(0));
        service.onSyllableTap(0); render();
        tap((RectF)get(keyboard, "segmentRect"));
        assertEquals("北大", ((List<?>)get(service, "candidates")).get(0));
        service.onCandidate(0); assertEquals("北大", editor.getText().toString());
        service.chooseKeyboard(true, false); type("beida");
        assertEquals("北大", ((List<?>)get(service, "candidates")).get(0));
        service.onCandidate(0); assertEquals("北大北大", editor.getText().toString());
    }
    @Test public void universityNamesAreSelectableWithoutChoosingSeparateCharacters() throws Exception {
        String[][] words = {{"清华", "qinghua"}, {"复旦", "fudan"}, {"浙大", "zheda"},
                {"人大", "renda"}, {"北师大", "beishida"}, {"中科大", "zhongkeda"},
                {"南大", "nanda"}, {"武大", "wuda"}, {"交大", "jiaoda"}};
        for (boolean t9 : new boolean[]{true, false}) {
            service.chooseKeyboard(true, t9);
            for (String[] word : words) {
                editor.setText("");
                type(t9 ? Dict.digitsOf(word[1]) : word[1]);
                List<?> candidates = (List<?>)get(service, "candidates");
                assertTrue(word[0] + " in first 16: " + candidates,
                        candidates.indexOf(word[0]) >= 0 && candidates.indexOf(word[0]) < 16);
                service.onCandidate(candidates.indexOf(word[0]));
                assertEquals(word[0], editor.getText().toString());
            }
        }
    }
    @Test public void numbersSwitchDirectlyToEnglishFromEitherLanguage() throws Exception {
        type("23432"); service.onPage(KeyboardView.PAGE_NUMBERS); render();
        tap(keyLabel("1")); tap(keyLabel("2")); tap(keyLabel("英文")); render();
        assertEquals(false, get(service, "chinese")); assertEquals(0, get(service, "page"));
        tap(keyLabel("a")); tap(keyLabel("b")); service.onSpace();
        assertEquals("北大12ab ", editor.getText().toString());
        service.onPage(KeyboardView.PAGE_NUMBERS); render();
        tap(keyLabel("英文")); assertEquals(false, get(service, "chinese"));
        service.onPage(KeyboardView.PAGE_NUMBERS); render();
        tap(keyLabel("中文")); render();
        assertEquals(true, get(service, "chinese")); assertNotNull(keyLabel("abc"));
    }
    @Test public void numericGridUsesEqualZeroAndScrollableLiteralSidebar() throws Exception {
        service.onPage(KeyboardView.PAGE_NUMBERS);
        for (int width : new int[]{320, 360, 412, 480}) {
            keyboard.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
            keyboard.layout(0, 0, width, keyboard.getMeasuredHeight());
            RectF digit = keyLabel("1");
            RectF zero = keyLabel("0");
            assertEquals(digit.width(), zero.width(), .1f);
            assertEquals(digit.height(), zero.height(), .1f);
            assertEquals(keyLabel("8").centerX(), zero.centerX(), .1f);
            RectF side = (RectF)get(keyboard, "sideRect");
            assertTrue(side.width() < digit.width()); assertTrue(side.right < digit.left);
            List<?> keys = (List<?>)get(keyboard, "keys");
            for (int i = 0; i < keys.size(); i++) {
                Object key = keys.get(i);
                RectF r = (RectF)get(key, "rect");
                assertTrue(r.left >= 0 && r.right <= width && r.bottom <= keyboard.getHeight());
                for (int j = i + 1; j < keys.size(); j++)
                    assertFalse(RectF.intersects(r, (RectF)get(keys.get(j), "rect")));
            }
        }
        render();
        for (int index : new int[]{0, 1, 2, 3, 4, 5}) tapSidebarItem(index);
        tap(keyLabel("0"));
        tap(keyLabel("符号")); render(); tap(keyLabel("#")); tap(keyLabel("."));
        assertEquals(".@+-*/0#.", editor.getText().toString());
    }
    @Test public void numericReturnPreservesLanguageAndEnterUsesBottomActionRow() throws Exception {
        for (boolean zh : new boolean[]{true, false}) {
            service.chooseKeyboard(zh, true); service.onPage(KeyboardView.PAGE_NUMBERS);
            for (int width : new int[]{320, 360, 412, 480}) {
                drawAtWidth(width);
                RectF zero = keyLabel("0"), enter = keyLabel("↵"), back = keyLabel("返回");
                RectF space = keyLabel("空格"), symbols = keyLabel("符号");
                RectF delete = keyLabel("⌫");
                assertEquals(zero.centerY(), delete.centerY(), .1f);
                assertEquals(zero.centerY(), back.centerY(), .1f);
                assertTrue(back.right < zero.left && zero.right < delete.left);
                assertEquals(64, enter.width(), .1f);
                assertEquals(48, enter.height(), .1f);
                assertTrue(zero.bottom < enter.top);
                assertEquals(space.centerY(), enter.centerY(), .1f);
                assertTrue(space.width() < width * .42f);
                assertEquals(space.centerY(), symbols.centerY(), .1f);
            }
            render(); editor.setText(""); editor.setSelection(0);
            tap(keyLabel("2")); tap(keyLabel("0")); tap(keyLabel("返回")); render();
            assertEquals("20", editor.getText().toString());
            assertEquals(zh, get(service, "chinese"));
            assertEquals(KeyboardView.PAGE_LETTERS, get(service, "page"));
            assertNotNull(keyLabel(zh ? "abc" : "a"));
        }
        int[] enterEvents = {0};
        ConnectionShadow.connection = new BaseInputConnection(editor, true) {
            @Override public android.text.Editable getEditable() { return editor.getText(); }
            @Override public boolean sendKeyEvent(android.view.KeyEvent event) {
                if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER) enterEvents[0]++;
                return true;
            }
        };
        service.onPage(KeyboardView.PAGE_NUMBERS); render();
        tap(keyLabel("↵")); assertEquals(2, enterEvents[0]);
        tap(keyLabel("符号")); assertEquals(KeyboardView.PAGE_SYMBOLS, get(service, "page"));
    }
    @Test public void serviceDestructionPersistsLatestQueuedLearning() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("ime-final-save");
        UserLexicon store = new UserLexicon(dir.toFile());
        put(service, "userLexicon", store);
        store.learn("你好", "nihao");
        service.onFinishInput();
        store.learn("再见", "zaijian");
        service.onDestroy();
        UserLexicon reloaded = new UserLexicon(dir.toFile()); reloaded.load();
        assertEquals(1, reloaded.count("你好"));
        assertEquals(1, reloaded.count("再见"));
    }
    private void tapSidebarItem(int index) throws Exception {
        render();
        for (int i = 0; i < 16; i++) {
            RectF side = (RectF)get(keyboard, "sideRect");
            RectF target = (RectF)((List<?>)get(keyboard, "sideRects")).get(index);
            if (side.contains(target.centerX(), target.centerY())) {
                tap(target); render(); return;
            }
            boolean up = target.centerY() > side.bottom;
            float from = up ? side.bottom - 8 : side.top + 8;
            float to = up ? side.top + 8 : side.bottom - 8;
            touch(MotionEvent.ACTION_DOWN, side.centerX(), from);
            touch(MotionEvent.ACTION_MOVE, side.centerX(), to);
            touch(MotionEvent.ACTION_UP, side.centerX(), to);
            render();
        }
        fail("Sidebar item unreachable " + index);
    }
    @Test public void numericSidebarSwipesAndCancelledTouchesNeverInsert() throws Exception {
        service.onPage(KeyboardView.PAGE_NUMBERS); render();
        RectF side = new RectF((RectF)get(keyboard, "sideRect"));
        touch(MotionEvent.ACTION_DOWN, side.centerX(), side.bottom - 10);
        touch(MotionEvent.ACTION_MOVE, side.centerX(), side.top + 10);
        touch(MotionEvent.ACTION_UP, side.centerX(), side.top + 10);
        render();
        assertEquals("", editor.getText().toString());
        assertTrue((Float)get(keyboard, "sideScroll") > 0);
        float scroll = (Float)get(keyboard, "sideScroll");
        touch(MotionEvent.ACTION_DOWN, side.centerX(), side.centerY());
        touch(MotionEvent.ACTION_CANCEL, side.centerX(), side.centerY());
        touch(MotionEvent.ACTION_DOWN, side.centerX(), side.centerY());
        touch(MotionEvent.ACTION_UP, side.right + 20, side.centerY());
        assertEquals("", editor.getText().toString());
        tapSidebarItem(5);
        assertEquals("/", editor.getText().toString());
        assertEquals(scroll, (Float)get(keyboard, "sideScroll"), .1f);
    }
    @Test public void emojiToolbarTabsInsertWholeSequencesAndKeepPanelOpen() throws Exception {
        render(); tap((RectF)get(keyboard, "emojiRect"));
        View panel = (View)get(service, "activePanel");
        assertNotNull(panel);
        for (int i = 0; i < EmojiCatalog.CATEGORIES.length; i++) {
            exactButton(panel, EmojiCatalog.CATEGORIES[i]).performClick();
            assertTrue(exactButton(panel, EmojiCatalog.CATEGORIES[i]).isSelected());
            exactButton(panel, EmojiCatalog.ITEMS[i][0]).performClick();
            assertSame(panel, get(service, "activePanel"));
        }
        exactButton(panel, "手势").performClick();
        exactButton(panel, "👍🏽").performClick();
        exactButton(panel, "👨‍👩‍👧‍👦").performClick();
        assertTrue(editor.getText().toString().endsWith("👍🏽👨‍👩‍👧‍👦"));
        exactButton(panel, "⌫").performClick();
        assertTrue(editor.getText().toString().endsWith("👍🏽"));
        exactButton(panel, "⌫").performClick();
        assertTrue(editor.getText().toString().endsWith("❤️"));
        exactButton(panel, "‹ 返回键盘").performClick();
        assertEquals(View.VISIBLE, keyboard.getVisibility()); assertNull(get(service, "activePanel"));
        service.onEmoji(); assertTrue(exactButton((View)get(service, "activePanel"), "手势").isSelected());
    }
    @Test public void emojiPreservesPendingWordsAndReplacesSelectionExactly() throws Exception {
        type("23432"); service.onEmoji(); service.insertEmoji("😀");
        assertEquals("北大😀", editor.getText().toString());
        editor.setSelection(2, 4); service.insertEmoji("❤️");
        assertEquals("北大❤️", editor.getText().toString());
        service.chooseKeyboard(false, false); type("hello"); service.insertEmoji("🎂");
        assertEquals("北大❤️hello🎂", editor.getText().toString());
        assertTrue(((List<?>)get(service, "candidates")).isEmpty());
    }
    @Test public void emojiCancelAndUnresolvedInputDoNotLoseKeys() throws Exception {
        RectF r = (RectF)get(keyboard, "emojiRect");
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY());
        assertNull(get(service, "activePanel"));
        put(service, "dictReady", false); put(service, "engine", new PinyinEngine(new Dict()));
        type("7777777777"); service.onEmoji(); service.insertEmoji("😀");
        assertEquals("7777777777", get(service, "composing").toString());
        assertEquals("", editor.getText().toString());
    }
    @Test public void literalPageConfirmsPendingAndSupportsSymbols() throws Exception {
        type("38492"); service.onPage(KeyboardView.PAGE_NUMBERS); render();
        tap(keyLabel("1")); tap(keyLabel("0"));
        service.onPage(KeyboardView.PAGE_SYMBOLS); render();
        tapSidebarItem(1); // Chinese punctuation now has its own category.
        tap(keyLabel("？")); tap(keyLabel("！")); tap(keyLabel("【"));
        assertEquals("对呀10？！【", editor.getText().toString());
        service.onPage(KeyboardView.PAGE_LETTERS); type("64426"); service.onSpace();
        assertEquals("对呀10？！【你好", editor.getText().toString());
    }
    @Test public void spaceSwipeMovesCursorWithoutTypingSpace() throws Exception {
        editor.setText("你😀好"); editor.setSelection(4); render();
        RectF r = keyLabel("空格");
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_MOVE, r.centerX() - 32, r.centerY());
        touch(MotionEvent.ACTION_UP, r.centerX() - 32, r.centerY());
        assertEquals("你😀好", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());
    }
    @Test public void spaceSwipeConfirmsPendingBeforeMoving() throws Exception {
        type("38492"); render(); RectF r = keyLabel("空格");
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_MOVE, r.centerX() - 16, r.centerY());
        touch(MotionEvent.ACTION_UP, r.centerX() - 16, r.centerY());
        assertEquals("对呀", editor.getText().toString());
        assertEquals(1, editor.getSelectionStart());
        assertEquals("", get(service, "composing").toString());
    }
    @Test public void editingSelectionCopyCutPasteUsesEditorClipboard() throws Exception {
        // TextView's native cut action uses the entire text for an unfocused
        // view. An IME's active target is focused in production.
        assertTrue(editor.requestFocus());
        editor.setText("你好世界"); editor.setSelection(4);
        service.onEditing();
        View panel = (View)get(service, "activePanel");
        button(panel, "开始选择").performClick();
        button(panel, "←").performClick(); button(panel, "←").performClick();
        assertEquals(4, editor.getSelectionStart()); assertEquals(2, editor.getSelectionEnd());
        button(panel, "复制").performClick();
        android.content.ClipboardManager cb = (android.content.ClipboardManager)service.getSystemService("clipboard");
        assertEquals("世界", cb.getPrimaryClip().getItemAt(0).getText().toString());
        // Android may collapse the selection after copying. Cutting without
        // a selection must never invoke the editor's "whole field" fallback.
        editor.setSelection(2);
        button(panel, "剪切").performClick(); assertEquals("你好世界", editor.getText().toString());
        editor.setSelection(2, 4);
        button(panel, "剪切").performClick(); assertEquals("你好", editor.getText().toString());
        button(panel, "粘贴").performClick(); assertEquals("你好世界", editor.getText().toString());
        button(panel, "全选").performClick();
        assertEquals(0, editor.getSelectionStart()); assertEquals(4, editor.getSelectionEnd());
    }

    private android.content.ClipboardManager clipboard() {
        return (android.content.ClipboardManager)service.getSystemService("clipboard");
    }
    private void copyExternal(String text) {
        clipboard().setPrimaryClip(android.content.ClipData.newPlainText("test", text));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private ClipboardHistory history() throws Exception {
        return (ClipboardHistory)get(service, "clipboardHistory");
    }

    @Test public void commonSymbolsReachableFromNineKeyAndDoNotLoseComposition() throws Exception {
        type("64426"); render(); tap(keyLabel("符")); render();
        assertEquals("你好", editor.getText().toString());
        for (int width : new int[]{320, 360, 412}) {
            keyboard.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
            keyboard.layout(0, 0, width, keyboard.getMeasuredHeight());
            for (char c : "@#_￥$%&*+-=/\\~".toCharArray()) {
                RectF r = keyLabel(String.valueOf(c));
                assertTrue(r.width() >= 44 && r.height() >= 40);
                assertTrue(r.left >= 0 && r.right <= width && r.bottom <= keyboard.getHeight());
            }
        }
        render();
        for (char c : "@#_-".toCharArray()) tap(keyLabel(String.valueOf(c)));
        assertEquals("你好@#_-", editor.getText().toString());
        tap(keyLabel("中文")); assertEquals(true, get(service, "nineKey"));
        service.onModeToggle(); service.onPage(KeyboardView.PAGE_SYMBOLS); render();
        for (char c : "@#_￥$%".toCharArray()) assertNotNull(keyLabel(String.valueOf(c)));
    }
    @Test public void everySymbolCategoryInsertsAndSwitchesToEitherLanguage() throws Exception {
        service.onPage(KeyboardView.PAGE_SYMBOLS);
        String[] groups = (String[])get(keyboard, "SYMBOL_GROUPS");
        java.util.Set<Character> unique = new java.util.HashSet<>();
        for (int width : new int[]{320, 360, 412}) {
            drawAtWidth(width);
            for (int i = 0; i < groups.length; i++) {
                tapSidebarItem(i);
                drawAtWidth(width);
                assertEquals(i, get(keyboard, "symbolCategory"));
                assertEquals(25, groups[i].length());
                editor.setText(""); editor.setSelection(0);
                for (char c : groups[i].toCharArray()) {
                    RectF r = keyLabel(String.valueOf(c));
                    assertTrue(r.width() >= 44 && r.height() >= 40);
                    assertTrue(r.top >= ((RectF)get(keyboard, "sideRect")).top);
                    assertTrue(r.bottom <= keyLabel("空格").top);
                    tap(r); unique.add(c);
                }
                assertEquals(groups[i], editor.getText().toString());
            }
        }
        assertTrue(unique.size() >= 150);
        for (boolean startChinese : new boolean[]{true, false}) {
            for (boolean endChinese : new boolean[]{true, false}) {
                service.chooseKeyboard(startChinese, true);
                service.onPage(KeyboardView.PAGE_SYMBOLS); render();
                tap(keyLabel(endChinese ? "中文" : "英文")); render();
                assertEquals(endChinese, get(service, "chinese"));
                assertEquals(KeyboardView.PAGE_LETTERS, get(service, "page"));
                assertNotNull(keyLabel(endChinese ? "abc" : "a"));
            }
        }
    }

    @Test public void editCopyAndCutAppearInHistoryAndOlderEntryReplacesSelection() throws Exception {
        assertTrue(editor.requestFocus());
        editor.setText("第一段第二段"); editor.setSelection(0, 3);
        service.onEditing();
        button((View)get(service, "activePanel"), "复制").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        editor.setSelection(3, 6);
        button((View)get(service, "activePanel"), "剪切").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals("第一段", editor.getText().toString());
        assertEquals(Arrays.asList("第二段", "第一段"), history().entries());
        button((View)get(service, "activePanel"), "剪贴板 · 最近记录").performClick();
        editor.setSelection(0, 3);
        button((View)get(service, "activePanel"), "第二段").performClick();
        assertEquals("第二段", editor.getText().toString());
        // Choose an older entry without overwriting the current system clipboard.
        service.onClipboard(); editor.setSelection(0, 3);
        button((View)get(service, "activePanel"), "第一段").performClick();
        assertEquals("第一段", editor.getText().toString());
        assertEquals("第二段", clipboard().getPrimaryClip().getItemAt(0).getText().toString());
        assertNull(get(service, "activePanel"));
    }

    @Test public void historyUpdatesWhileOpenAndPastesExactTextAfterPendingChinese() throws Exception {
        copyExternal("旧内容"); service.onClipboard();
        String text = "新内容😀\n第二行 ";
        copyExternal(text);
        assertNotNull(button((View)get(service, "activePanel"), text));
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        type("64426"); service.onClipboard();
        button((View)get(service, "activePanel"), text).performClick();
        assertEquals("你好" + text, editor.getText().toString());
        assertEquals("", get(service, "composing").toString());
    }

    @Test public void historyClearStaysEmptyOnReopenButExplicitRecopyReturns() throws Exception {
        copyExternal("复制记录"); service.onClipboard();
        button((View)get(service, "activePanel"), "清空记录").performClick();
        service.onClipboard();
        assertTrue(history().entries().isEmpty());
        assertFalse(button((View)get(service, "activePanel"), "清空记录").isEnabled());
        copyExternal("复制记录");
        assertEquals(Arrays.asList("复制记录"), history().entries());
        button((View)get(service, "activePanel"), "×").performClick();
        service.onClipboard(); assertTrue(history().entries().isEmpty());
    }

    @Test public void passwordsSensitiveClipsAndImagesNeverEnterHistory() throws Exception {
        copyExternal("普通文本");
        EditorInfo info = new EditorInfo();
        info.inputType = android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;
        service.onStartInput(info, false);
        service.onEditing();
        assertFalse(button((View)get(service, "activePanel"), "剪贴板 · 最近记录").isEnabled());
        copyExternal("密码内容");
        service.onStartInput(new EditorInfo(), false);
        android.content.ClipData secret = android.content.ClipData.newPlainText("secret", "敏感内容");
        android.os.PersistableBundle extras = new android.os.PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
        secret.getDescription().setExtras(extras);
        clipboard().setPrimaryClip(secret);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        service.onClipboard();
        clipboard().setPrimaryClip(android.content.ClipData.newRawUri("image", android.net.Uri.parse("content://test/image")));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(Arrays.asList("普通文本"), history().entries());
    }

    @Test public void destroyedServiceStopsCollectingClipboard() throws Exception {
        copyExternal("销毁前");
        ClipboardHistory history = history();
        service.onDestroy(); copyExternal("销毁后");
        assertEquals(Arrays.asList("销毁前"), history.entries());
    }
    private PinyinEngine.Prefix prefix(String word) throws Exception {
        PinyinEngine engine = (PinyinEngine)get(service, "engine");
        for (PinyinEngine.Prefix p : engine.prefixCandidates(get(service, "composing").toString(),
                (Boolean)get(service, "nineKey") ? Dict.MODE_T9 : Dict.MODE_FULL,
                (List<String>)get(service, "lockedSyllables"))) if (p.word.equals(word)) return p;
        fail("Missing prefix " + word); return null;
    }
    @Test public void partialCommitRetainsRemainderAndCanRestore() throws Exception {
        type("64426"); service.selectSegmentation(Arrays.asList("ni", "hao"));
        service.commitPrefix(prefix("你"));
        assertEquals("426", get(service, "composing").toString());
        assertEquals(Arrays.asList("hao"), get(service, "lockedSyllables"));
        assertTrue(editor.getText().toString().startsWith("你"));
        assertTrue(service.restoreSelection());
        assertEquals("64426", get(service, "composing").toString());
        assertEquals(Arrays.asList("ni", "hao"), get(service, "lockedSyllables"));
        assertEquals("你好", editor.getText().toString());
        service.commitPrefix(prefix("你")); service.onSpace();
        assertEquals("你好", editor.getText().toString());
    }
    @Test public void fullPinyinPartialCommitAndUndoWholeCandidate() throws Exception {
        service.onLayoutToggle(); type("nihao");
        service.commitPrefix(prefix("你"));
        assertEquals("你hao", editor.getText().toString());
        service.onSpace(); assertEquals("你好", editor.getText().toString());
        assertTrue(service.restoreSelection());
        assertEquals("你hao", editor.getText().toString());
        assertEquals("hao", get(service, "composing").toString());
    }
    @Test public void undoRejectsExternalEditsAndNewInput() throws Exception {
        type("38492"); service.onSpace();
        editor.getText().replace(0, 2, "别字");
        assertFalse(service.restoreSelection()); assertEquals("别字", editor.getText().toString());
        type("64426"); service.onSpace(); service.onChar('，');
        assertFalse(service.restoreSelection()); assertTrue(editor.getText().toString().endsWith("你好，"));
    }
    @Test public void undoViaEditingRestoresSelectedWordPinyin() throws Exception {
        type("94226");
        List<?> choices = (List<?>)get(service, "candidates");
        service.onCandidate(choices.indexOf("一版")); assertEquals("一版", editor.getText().toString());
        service.onEditing();
        button((View)get(service, "activePanel"), "恢复上次").performClick();
        assertEquals("94226", get(service, "composing").toString());
        assertNull(get(service, "activePanel"));
    }
    @Test public void passwordDisablesCopyAndRecovery() throws Exception {
        EditorInfo info = new EditorInfo(); info.inputType = android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD;
        service.onStartInput(info, false);
        type("38492"); service.onSpace(); assertFalse(service.restoreSelection());
        service.onEditing(); View panel = (View)get(service, "activePanel");
        assertFalse(button(panel, "复制").isEnabled()); assertFalse(button(panel, "剪切").isEnabled());
    }
    private void choose(String word) throws Exception {
        List<?> choices = (List<?>)get(service, "candidates");
        assertTrue("Missing " + word + " in " + choices, choices.contains(word));
        service.onCandidate(choices.indexOf(word));
    }
    private void useSmallDictionary() throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        out.writeBytes("MIME1"); out.writeInt(Integer.reverseBytes(5));
        String[][] rows = {{"jiujian","九键"},{"liu","流"},{"liu","溜"},{"jian","间"},{"jian","肩"}};
        for (int i = 0; i < rows.length; i++) {
            byte[] key = rows[i][0].getBytes("US-ASCII"), word = rows[i][1].getBytes("UTF-8");
            out.writeByte(key.length); out.write(key); out.writeByte(word.length); out.write(word);
            out.writeInt(Integer.reverseBytes(i == 2 || i == 4 ? 1 : 100000));
        }
        Dict fixture = new Dict(); fixture.load(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        UserLexicon lexicon = new UserLexicon(java.nio.file.Files.createTempDirectory("minime-chain").toFile());
        PinyinEngine engine = new PinyinEngine(fixture); engine.setUserLexicon(lexicon);
        put(service, "engine", engine); put(service, "userLexicon", lexicon);
    }
    @Test public void absentPhraseComposesFromOneInputAndLearnsWithUndo() throws Exception {
        useSmallDictionary();
        type("5485426");
        assertEquals("九键", editor.getText().toString());
        service.onSyllableTap(0);
        assertTrue(((List<?>)get(keyboard, "readings")).containsAll(Arrays.asList("jiu", "liu")));
        service.onReading("liu");
        assertEquals(Arrays.asList("liu", "jian"), get(keyboard, "syllables"));
        choose("溜");
        assertEquals("5426", get(service, "composing").toString());
        assertEquals(0, get(service, "focusedSyllable"));
        service.onReading("jian"); choose("肩");
        assertEquals("溜肩", editor.getText().toString());
        assertEquals("", get(service, "composing").toString());
        assertEquals(1, ((UserLexicon)get(service, "userLexicon")).count("溜肩"));
        assertTrue(service.restoreSelection());
        assertEquals("5426", get(service, "composing").toString());
        assertEquals("溜", get(service, "phraseText"));
        service.onSyllableTap(0); choose("肩");
        assertEquals("溜肩", editor.getText().toString());
        type("5485426");
        assertTrue(((List<?>)get(service, "candidates")).contains("溜肩"));
    }
    @Test public void readingChangesPreserveRawAndLaterSameLengthLocks() throws Exception {
        type("5485426");
        service.selectSegmentation(Arrays.asList("jiu", "jian"));
        service.onSyllableTap(0); service.onReading("liu");
        assertEquals(Arrays.asList("liu", "jian"), get(service, "lockedSyllables"));
        assertEquals("5485426", get(service, "composing").toString());
        service.onReadingToggle();
        assertEquals(-1, get(service, "focusedSyllable"));
        assertFalse(((List<?>)get(service, "candidates")).contains("九键"));
        service.onClearInput(); type("9426");
        service.selectSegmentation(Arrays.asList("xi", "an"));
        service.onSyllableTap(0); service.onReading("xian");
        assertEquals(Arrays.asList("xian"), get(service, "lockedSyllables"));
        assertEquals(Arrays.asList("xian"), get(keyboard, "syllables"));
        service.onReading("xi");
        assertEquals("9426", get(service, "composing").toString());
        assertEquals("xi", ((List<?>)get(keyboard, "syllables")).get(0));
    }
    @Test public void readingPickerWorksWithoutDictionaryAndKeepsUnfinishedTail() throws Exception {
        put(service, "engine", new PinyinEngine(new Dict()));
        put(service, "dictReady", false);
        type("54854267"); service.onSyllableTap(0); service.onReading("liu");
        assertTrue(((List<?>)get(keyboard, "readings")).contains("jiu"));
        assertEquals("54854267", get(service, "composing").toString());
        assertEquals("liu", ((List<?>)get(keyboard, "syllables")).get(0));
        assertEquals("", editor.getText().toString());
        service.onBackspace();
        assertEquals("5485426", get(service, "composing").toString());
    }
    @Test public void focusedPunctuationConfirmsWholeAndExternalEditDoesNotLearnChain() throws Exception {
        useSmallDictionary(); type("5485426"); service.onSyllableTap(0);
        service.onChar('，');
        assertEquals("九键，", editor.getText().toString());
        type("5485426"); service.onSyllableTap(0); service.onReading("liu"); choose("溜");
        editor.getText().replace(3, 4, "别");
        service.onReading("jian"); choose("肩");
        assertEquals(0, ((UserLexicon)get(service, "userLexicon")).count("溜肩"));
    }
    @Test public void splitTouchCancelAndDragDoNotChangeBoundaries() throws Exception {
        type("9426"); service.onComposingCursor(2); render();
        RectF r = (RectF)get(keyboard, "segmentRect");
        List<?> locks = new java.util.ArrayList<>((List<?>)get(service, "lockedSyllables"));
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY());
        assertEquals(locks, get(service, "lockedSyllables"));
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY());
        touch(MotionEvent.ACTION_MOVE, r.centerX() + 24, r.centerY());
        touch(MotionEvent.ACTION_UP, r.centerX() + 24, r.centerY());
        assertEquals(locks, get(service, "lockedSyllables"));
        assertTrue(((List<?>)get(service, "compositionBreaks")).isEmpty());
        assertNull(get(service, "activePanel"));
        render(); tap(r);
        assertNull(get(service, "activePanel"));
        assertEquals(Arrays.asList(2), get(service, "compositionBreaks"));
        assertTrue(((List<?>)get(service, "candidates")).contains("西安"));
    }
    @Test public void t9LeftPunctuationAndLargeDeleteFitPhoneWidths() throws Exception {
        for (int width : new int[]{320, 360, 412, 480}) {
            keyboard.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
            keyboard.layout(0, 0, width, keyboard.getMeasuredHeight());
            assertTrue(keyLabel("，").right < keyLabel("abc").left);
            assertTrue(keyLabel("。").left == keyLabel("，").left);
            assertTrue(keyLabel("⌫").width() >= 54);
            assertTrue(keyLabel("⌫").height() >= 80);
            assertTrue(keyLabel("wxyz").height() >= 52);
            List<?> keys = (List<?>)get(keyboard, "keys");
            for (int i = 0; i < keys.size(); i++) {
                RectF a = (RectF)get(keys.get(i), "rect");
                assertTrue(a.left >= 0 && a.right <= width && a.bottom <= keyboard.getHeight());
                for (int j = i + 1; j < keys.size(); j++)
                    assertFalse(RectF.intersects(a, (RectF)get(keys.get(j), "rect")));
            }
        }
    }
    @Test public void automaticButtonReleasesLocksWithoutChangingDigits() throws Exception {
        type("5485426"); service.onSyllableTap(0); service.onReading("liu");
        service.showSegmentationOptions();
        button((View)get(service, "activePanel"), "自动分词").performClick();
        assertEquals("5485426", get(service, "composing").toString());
        assertTrue(((List<?>)get(service, "lockedSyllables")).isEmpty());
        assertEquals(-1, get(service, "focusedSyllable"));
        assertEquals("九键", editor.getText().toString());
    }

    private void useDeletionFixture() throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        java.util.List<String[]> rows = new java.util.ArrayList<>();
        rows.add(new String[]{"shanchu", "删除", "8000"});
        rows.add(new String[]{"shan", "删", "8000"});
        rows.add(new String[]{"chu", "除", "8000"});
        for (int i = 0; i < 35; i++)
            rows.add(new String[]{"jian", String.valueOf((char)(0x4e00 + i)), "9000"});
        rows.add(new String[]{"jian", "键", "1"});
        out.writeBytes("MIME1"); out.writeInt(Integer.reverseBytes(rows.size()));
        for (String[] row : rows) {
            byte[] k = row[0].getBytes("US-ASCII"), w = row[1].getBytes("UTF-8");
            out.writeByte(k.length); out.write(k); out.writeByte(w.length); out.write(w);
            out.writeInt(Integer.reverseBytes(Integer.parseInt(row[2])));
        }
        Dict fixture = new Dict(); fixture.load(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        UserLexicon lexicon = new UserLexicon(java.nio.file.Files.createTempDirectory("minime-deletion").toFile());
        PinyinEngine engine = new PinyinEngine(fixture); engine.setUserLexicon(lexicon);
        put(service, "engine", engine); put(service, "userLexicon", lexicon);
    }
    @Test public void missingWholeWordOffersDeletionPrefixWithoutOpeningPicker() throws Exception {
        for (boolean t9 : new boolean[]{true, false}) {
            useDeletionFixture();
            if ((Boolean)get(service, "nineKey") != t9) service.onLayoutToggle();
            editor.setText("");
            type(t9 ? Dict.digitsOf("shanchujian") : "shanchujian");
            List<?> words = (List<?>)get(service, "candidates");
            assertFalse(words.contains("删除键"));
            assertTrue(words.indexOf("删除") >= 0 && words.indexOf("删除") <= 3);
            assertTrue(words.indexOf("删") >= 0 && words.indexOf("删") <= 4);
            choose("删除");
            assertEquals(t9 ? "5426" : "jian", get(service, "composing").toString());
            if (t9) assertEquals(Arrays.asList("jian"), get(keyboard, "syllables"));
            choose("键");
            assertEquals("删除键", editor.getText().toString());
            assertEquals(1, ((UserLexicon)get(service, "userLexicon")).count("删除键"));
            assertTrue(service.restoreSelection());
            assertEquals(t9 ? "5426" : "jian", get(service, "composing").toString());
            choose("键");
        }
    }
    @Test public void leftSidebarEnumeratesExampleAndAdvancesWithoutCommitting() throws Exception {
        type("74243"); render();
        assertEquals(Arrays.asList("shai", "qia", "sha", "pi", "qi", "ri", "si", "sh", "p", "q", "r", "s", "7"),
                get(keyboard, "sideReadings"));
        tap((RectF)((List<?>)get(keyboard, "sideRects")).get(0));
        assertEquals(Arrays.asList("shai"), get(service, "lockedSyllables"));
        assertEquals(1, get(service, "sequentialIndex"));
        assertEquals("74243", get(service, "composing").toString());
        List<?> filtered = (List<?>)get(service, "candidates");
        assertEquals(editor.getText().toString(), filtered.get(0));
        assertTrue(((List<?>)get(keyboard, "sideReadings")).contains("e"));
        assertTrue(filtered.contains("晒"));
        choose("晒");
        assertEquals("3", get(service, "composing").toString());
        assertEquals(Syllables.leadingReadings("3"), get(keyboard, "sideReadings"));
        service.onSideReading("e"); choose("饿");
        assertEquals("晒饿", editor.getText().toString());
        assertTrue(((List<?>)get(keyboard, "sideReadings")).isEmpty());
        render(); tap(keyLabel("，"));
        assertEquals("晒饿，", editor.getText().toString());
    }
    @Test public void initialSelectionConsumesOnlyTypedInitialAndCanRestore() throws Exception {
        type("74243"); service.onSideReading("sh");
        choose("是");
        assertEquals("243", get(service, "composing").toString());
        assertTrue(editor.getText().toString().startsWith("是"));
        assertTrue(service.restoreSelection());
        assertEquals("74243", get(service, "composing").toString());
        service.onSideReading("p"); choose("怕");
        assertEquals("4243", get(service, "composing").toString());
    }
    @Test public void literalSidebarDigitPreservesSuffixAndNeverLearnsMixedText() throws Exception {
        useSmallDictionary();
        type("7548"); service.onSideReading("7");
        assertEquals("548", get(service, "composing").toString());
        assertTrue(editor.getText().toString().startsWith("7"));
        assertEquals("", get(service, "phraseText"));
        service.onSideReading("liu"); choose("溜");
        assertEquals("7溜", editor.getText().toString());
        assertEquals(0, ((UserLexicon)get(service, "userLexicon")).count("7溜"));
    }
    @Test public void sidebarScrollCancelAndReleaseOutsideNeverTypeHiddenPunctuation() throws Exception {
        type("74243"); render();
        RectF r = (RectF)get(keyboard, "sideRect");
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.top + 20);
        touch(MotionEvent.ACTION_CANCEL, r.centerX(), r.top + 20);
        assertNull(get(service, "sideReading"));
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.top + 20);
        touch(MotionEvent.ACTION_UP, r.right + 30, r.top + 20);
        assertNull(get(service, "sideReading"));
        for (int i = 0; i < 4; i++) {
            touch(MotionEvent.ACTION_DOWN, r.centerX(), r.bottom - 10);
            touch(MotionEvent.ACTION_MOVE, r.centerX(), r.top + 10);
            touch(MotionEvent.ACTION_UP, r.centerX(), r.top + 10);
            render();
        }
        assertEquals("74243", get(service, "composing").toString());
        assertNull(get(service, "sideReading"));
        assertTrue((Float)get(keyboard, "sideScroll") > 0);
        RectF digit = (RectF)((List<?>)get(keyboard, "sideRects")).get(12);
        assertTrue(r.contains(digit.centerX(), digit.centerY()));
        tap(digit);
        assertEquals("4243", get(service, "composing").toString());
        assertTrue(editor.getText().toString().startsWith("7"));
    }
    @Test public void sidebarResetsOnDeleteClearFieldAndModeChanges() throws Exception {
        type("74243"); service.onSideReading("sha"); service.onBackspace();
        assertEquals(Syllables.leadingReadings("7424"), get(keyboard, "sideReadings"));
        service.onModeToggle(); render();
        assertTrue(((List<?>)get(keyboard, "sideReadings")).isEmpty());
        service.onModeToggle(); type("74243"); service.onClearInput();
        assertTrue(((List<?>)get(keyboard, "sideReadings")).isEmpty());
        type("74243"); service.onStartInput(new EditorInfo(), false);
        assertTrue(((List<?>)get(keyboard, "sideReadings")).isEmpty());
    }
    @Test public void diedaiPreviewStaysFirstAndTappableInEveryPicker() throws Exception {
        for (int picker = 0; picker < 4; picker++) {
            service.chooseKeyboard(true, picker != 3);
            editor.setText("");
            type(picker == 3 ? "diedai" : Dict.digitsOf("diedai"));
            if (picker == 1) service.onSideReading("die");
            if (picker == 2) service.onSyllableTap(0);
            render();
            assertEquals("迭代", ((List<?>)get(service, "candidates")).get(0));
            if (picker != 3) assertEquals("迭代", editor.getText().toString());
            RectF first = (RectF)((List<?>)get(keyboard, "candidateRects")).get(0);
            assertTrue(first.left >= 0 && first.right < keyboard.getWidth());
            tap(first);
            assertEquals("迭代", editor.getText().toString());
            assertEquals("", get(service, "composing").toString());
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
        }
    }
    private UserLexicon useLiHistory() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("minime-li-history").toFile();
        UserLexicon personal = new UserLexicon(dir);
        java.util.ArrayList<Dict.Entry> entries = new java.util.ArrayList<>(loaded.exact("li", Dict.MODE_FULL));
        entries.sort((a, b) -> Integer.compare(b.freq, a.freq));
        int count = 0;
        for (Dict.Entry e : entries) {
            if (e.word.length() != 1 || e.word.equals("里") || e.word.equals("理")) continue;
            personal.learn(e.word, "li");
            if (++count == 40) break;
        }
        assertEquals(40, count);
        personal.learn("理", "li"); personal.flush();
        UserLexicon persisted = new UserLexicon(dir); persisted.load();
        put(service, "userLexicon", persisted);
        ((PinyinEngine)get(service, "engine")).setUserLexicon(persisted);
        return persisted;
    }
    @Test public void liRemainsFirstVisibleAndCommitsWithPersistedHistory() throws Exception {
        UserLexicon history = useLiHistory();
        for (int picker = 0; picker < 4; picker++) {
            for (int width : new int[]{320, 360, 412}) {
                for (boolean expand : new boolean[]{false, true}) {
                    // Reload the same unmodified history for every scenario.
                    history.load();
                    service.chooseKeyboard(true, picker != 3);
                    editor.setText("");
                    type(picker == 3 ? "li" : "54");
                    if (picker == 1) service.onSideReading("li");
                    if (picker == 2) { service.onSyllableTap(0); service.onReading("li"); }
                    drawAtWidth(width);
                    assertEquals("里", ((List<?>)get(service, "candidates")).get(0));
                    if (picker != 3) assertEquals("里", editor.getText().toString());
                    if (expand) {
                        tap((RectF)get(keyboard, "expandRect")); drawAtWidth(width);
                        assertEquals(true, get(keyboard, "expanded"));
                        assertEquals(0, get(keyboard, "pageStart"));
                    }
                    RectF first = (RectF)((List<?>)get(keyboard, "candidateRects")).get(0);
                    assertFalse(first.isEmpty());
                    assertTrue(first.left >= 0 && first.right < width - 42);
                    tap(first);
                    assertEquals("里", editor.getText().toString());
                    assertEquals("", get(service, "composing").toString());
                    assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
                    assertEquals(1, history.count("理"));
                }
            }
        }
    }
    @Test public void shortPinyinKeepsChineseBeforeIncompleteMixedWords() throws Exception {
        UserLexicon history = useLiHistory();
        for (boolean t9 : new boolean[]{true, false}) {
            service.chooseKeyboard(true, t9); editor.setText("");
            type(t9 ? "54" : "li"); render();
            PinyinEngine reference = new PinyinEngine(loaded); reference.setUserLexicon(history);
            List<String> expected = reference.candidates(t9 ? "54" : "li", 160,
                    t9 ? Dict.MODE_T9 : Dict.MODE_FULL);
            List<?> actual = (List<?>)get(service, "candidates");
            assertEquals(expected.subList(0, 3), actual.subList(0, 3));
            assertTrue(actual.contains("李sir"));
            assertTrue(actual.indexOf("李sir") > actual.indexOf("理"));
            tap((RectF)get(keyboard, "expandRect")); render();
            int pageEnd = (Integer)get(keyboard, "pageEnd");
            java.util.Map<?, ?> mixed = (java.util.Map<?, ?>)get(service, "mixedCandidates");
            for (int i = 0; i < pageEnd; i++) assertFalse(mixed.containsKey(actual.get(i)));
            tap((RectF)get(keyboard, "expandRect"));
            service.onClearInput();
            type(t9 ? Dict.digitsOf("lisir") : "lisir");
            actual = (List<?>)get(service, "candidates");
            assertTrue(actual.indexOf("李sir") >= 0 && actual.indexOf("李sir") < 3);
            choose("李sir");
            assertEquals("李sir", editor.getText().toString());
        }
    }
    private void drawAtWidth(int width) {
        keyboard.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
        keyboard.layout(0, 0, width, keyboard.getMeasuredHeight());
        keyboard.draw(new Canvas(Bitmap.createBitmap(width, keyboard.getHeight(), Bitmap.Config.ARGB_8888)));
    }
    @Test public void kuailaiIsFirstVisibleAndCommitsAcrossLayoutsAndWidths() throws Exception {
        for (boolean t9 : new boolean[]{true, false}) {
            service.chooseKeyboard(true, t9);
            for (int width : new int[]{320, 360, 412}) {
                editor.setText("");
                type(t9 ? "5824524" : "kuailai");
                keyboard.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
                keyboard.layout(0, 0, width, keyboard.getMeasuredHeight());
                keyboard.draw(new Canvas(Bitmap.createBitmap(width, keyboard.getHeight(), Bitmap.Config.ARGB_8888)));
                List<?> words = (List<?>)get(service, "candidates");
                assertEquals("快来", words.get(0));
                RectF first = (RectF)((List<?>)get(keyboard, "candidateRects")).get(0);
                assertTrue(first.left >= 0 && first.right < width - 42);
                tap(first);
                assertEquals("快来", editor.getText().toString());
                assertEquals("", get(service, "composing").toString());
            }
        }
    }
    @Test public void firstThreeWholeCandidatesPrecedePartialWords() throws Exception {
        type("5824524");
        PinyinEngine independent = new PinyinEngine(loaded);
        List<String> whole = independent.candidatesT9("5824524", 160);
        List<?> shown = (List<?>)get(service, "candidates");
        assertEquals(whole.subList(0, 3), shown.subList(0, 3));
        assertTrue(shown.indexOf("卢比") >= 5);
        assertTrue(shown.contains("快"));
        choose("快");
        assertEquals("524", get(service, "composing").toString());
        choose("来");
        assertEquals("快来", editor.getText().toString());
    }
    @Test public void commonConversationPhrasesConfirmWithSpace() throws Exception {
        String[][] phrases = {{"快来", "kuailai"}, {"快走", "kuaizou"}, {"快看", "kuaikan"},
                {"来吧", "laiba"}, {"走吧", "zouba"}, {"等下", "dengxia"}};
        for (String[] phrase : phrases) {
            editor.setText("");
            type(Dict.digitsOf(phrase[1]));
            assertEquals(phrase[0], ((List<?>)get(service, "candidates")).get(0));
            service.onSpace();
            assertEquals(phrase[0], editor.getText().toString());
        }
    }
    @Test public void diedaiSpaceAndPartialSelectionKeepTheirCommitBoundaries() throws Exception {
        type(Dict.digitsOf("diedai")); service.onSideReading("die");
        service.onSpace();
        assertEquals("迭代", editor.getText().toString());
        assertEquals("", get(service, "composing").toString());
        editor.setText("");
        type(Dict.digitsOf("diedai")); service.onSideReading("die"); choose("迭");
        assertEquals(Dict.digitsOf("dai"), get(service, "composing").toString());
        assertTrue(editor.getText().toString().startsWith("迭"));
        assertTrue(service.restoreSelection());
        assertEquals(Dict.digitsOf("diedai"), get(service, "composing").toString());
        assertEquals("迭代", ((List<?>)get(service, "candidates")).get(0));
    }
    @Test public void changedPinyinResetsScrollEvenWhenCandidatesAreIdentical() throws Exception {
        type(Dict.digitsOf("diedai")); render();
        List<String> same = new java.util.ArrayList<>((List<String>)get(keyboard, "candidates"));
        put(keyboard, "candidateScroll", 100f);
        keyboard.setCandidates(same);
        keyboard.setCompositionEditor("dieda", 5);
        assertEquals(0f, (Float)get(keyboard, "candidateScroll"), 0f);
        put(keyboard, "candidateScroll", 50f);
        keyboard.setCompositionEditor("dieda", 2);
        assertEquals(50f, (Float)get(keyboard, "candidateScroll"), 0f);
        put(keyboard, "expanded", true);
        keyboard.setCompositionEditor("diedai", 6);
        assertEquals(false, get(keyboard, "expanded"));
    }
    @Test public void compactHeaderMeasuresIdleTypingAndDeleteTransitions() throws Exception {
        float density = (Float)get(keyboard, "density");
        for (boolean t9 : new boolean[]{true, false}) {
            service.chooseKeyboard(true, t9); render();
            int height = keyboard.getMeasuredHeight();
            RectF key = new RectF(keyLabel(t9 ? "wxyz" : "m"));
            assertEquals((t9 ? 334 : 374) * density, height, 1f);
            type(t9 ? "3" : "d"); render();
            assertEquals(height, keyboard.getMeasuredHeight());
            assertEquals(key, keyLabel(t9 ? "wxyz" : "m"));
            assertEquals(44 * density, ((RectF)((List<?>)get(keyboard, "candidateRects")).get(0)).height(), 1f);
            service.onBackspace(); render();
            assertEquals(height, keyboard.getMeasuredHeight());
            for (String tab : Arrays.asList("settingsRect", "clipboardRect", "keyboardRect", "emojiRect")) {
                RectF rect = (RectF)get(keyboard, tab);
                assertEquals(44 * density, rect.height(), 1f);
                tap(rect);
                assertNotNull(tab, get(service, "activePanel"));
                button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
                render();
            }
        }
    }
    @Test public void rolloverSurvivesHeaderRemeasureWhileSecondFingerIsDown() throws Exception {
        RectF a = new RectF(keyLabel("ghi")), b = new RectF(keyLabel("mno"));
        pointers(MotionEvent.ACTION_DOWN, 0, new int[]{7}, new float[]{a.centerX()}, new float[]{a.centerY()});
        twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, a, b);
        render();
        twoPointers(MotionEvent.ACTION_POINTER_UP, 0, a, b);
        pointers(MotionEvent.ACTION_UP, 0, new int[]{19}, new float[]{b.centerX()}, new float[]{b.centerY()});
        assertEquals("46", get(service, "composing").toString());
    }
    @Test public void sequentialReadingsUpdateWholePhraseWithoutCommittingCharacters() throws Exception {
        String raw = Dict.digitsOf("wodezuhe");
        type(raw);
        for (String reading : Arrays.asList("wo", "de", "zu")) {
            service.onSideReading(reading); render();
            assertEquals(raw, get(service, "composing").toString());
            assertEquals(0, BaseInputConnection.getComposingSpanStart(editor.getText()));
        }
        assertEquals(Arrays.asList("wo", "de", "zu"), get(service, "lockedSyllables"));
        assertEquals(3, get(keyboard, "confirmedCount"));
        assertTrue((Boolean)get(keyboard, "sequentialReading"));
        assertEquals("我的组合", ((List<?>)get(service, "candidates")).get(0));
        assertTrue(((List<?>)get(keyboard, "sideReadings")).contains("he"));
        assertEquals(Arrays.asList("wo", "de", "zu", "he"), get(keyboard, "syllables"));
        service.onSpace();
        assertEquals("我的组合", editor.getText().toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
    }
    @Test public void segmentationPanelContinuesToNextReadingAndSupportsRevision() throws Exception {
        String raw = Dict.digitsOf("tianjiexiaoyu");
        type(raw); service.showSegmentationOptions();
        button((View)get(service, "activePanel"), "tian").performClick();
        assertNull(get(service, "activePanel"));
        assertEquals(Arrays.asList("tian"), get(service, "lockedSyllables"));
        assertTrue(((List<?>)get(keyboard, "sideReadings")).contains("jie"));
        service.onSideReading("jie"); service.onSideReading("xiao"); service.onSideReading("yu");
        assertEquals(raw, get(service, "composing").toString());
        assertEquals(Arrays.asList("tian", "jie", "xiao", "yu"), get(service, "lockedSyllables"));
        assertEquals("tianjiexiaoyu", ((PinyinEngine)get(service, "engine")).lastTopKey());
        // Revising an earlier chip removes only the formerly confirmed suffix.
        service.onCompositionSyllable(0); service.onSideReading("tiao");
        assertEquals(Arrays.asList("tiao"), get(service, "lockedSyllables"));
        assertEquals(1, get(keyboard, "confirmedCount"));
        assertEquals(raw, get(service, "composing").toString());
        service.onReadingReset();
        assertEquals(0, get(keyboard, "confirmedCount"));
    }
    private void clockTap(float x, float y) {
        touch(MotionEvent.ACTION_DOWN, x, y);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(45));
        touch(MotionEvent.ACTION_UP, x, y);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(90));
    }
    @Test public void clockTripleTapTogglesBothWaysAndPersistsWithoutOpeningPanel() throws Exception {
        render(); RectF clock = new RectF((RectF)get(keyboard, "clockRect"));
        for (boolean initial : new boolean[]{true, false}) {
            keyboard.setClockVisible(initial);
            for (int i = 0; i < 2; i++) {
                clockTap(clock.centerX(), clock.centerY());
                assertEquals(initial, get(keyboard, "clockVisible"));
            }
            clockTap(clock.centerX(), clock.centerY());
            assertEquals(!initial, get(keyboard, "clockVisible"));
            assertEquals(!initial, get(new KeyboardView(service), "clockVisible"));
            assertNull(get(service, "activePanel"));
        }
        assertEquals("", editor.getText().toString());
    }
    @Test public void homeIconStaysInImeAndBothReturnsPreserveComposition() throws Exception {
        type("9426");
        render(); tap((RectF)get(keyboard, "homeRect"));
        assertNull(Shadows.shadowOf(service).getNextStartedActivity());
        View panel = (View)get(service, "activePanel");
        assertNotNull(button(panel, "选择输入法"));
        button(panel, "‹ 返回键盘").performClick();
        assertNull(get(service, "activePanel"));
        assertEquals("9426", get(service, "composing").toString());
        service.onHome();
        assertTrue(service.onKeyDown(android.view.KeyEvent.KEYCODE_BACK,
                new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK)));
        assertTrue(service.onKeyUp(android.view.KeyEvent.KEYCODE_BACK,
                new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK)));
        assertNull(get(service, "activePanel")); assertEquals(View.VISIBLE, keyboard.getVisibility());
        assertEquals("9426", get(service, "composing").toString());
    }
    @Test public void hideButtonRequestsSystemHideAndReopeningAcceptsInput() throws Exception {
        type(Dict.digitsOf("zhonghangkegong")); render();
        int height = keyboard.getHeight();
        tap((RectF)get(keyboard, "hideRect"));
        assertEquals(1, ConnectionShadow.hideRequests); assertEquals(0, ConnectionShadow.hideFlags);
        assertEquals("中航科工", editor.getText().toString());
        assertEquals("", get(service, "composing").toString());
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.getText()));
        service.onFinishInputView(false);
        service.onStartInputView(new EditorInfo(), false); render();
        assertEquals(height, keyboard.getHeight());
        type(Dict.digitsOf("nihao")); service.onSpace();
        assertEquals("中航科工你好", editor.getText().toString());
        assertEquals(1, ConnectionShadow.hideRequests);
    }
    @Test public void hideWorksIdleExpandedAndFromSettingsWithoutHidingByVisibility() throws Exception {
        render(); tap((RectF)get(keyboard, "hideRect"));
        assertEquals(1, ConnectionShadow.hideRequests);
        assertEquals(View.VISIBLE, keyboard.getVisibility());
        type("94664"); render(); tap((RectF)get(keyboard, "expandRect")); render();
        assertTrue((Boolean)get(keyboard, "expanded"));
        tap((RectF)get(keyboard, "hideRect"));
        assertEquals(2, ConnectionShadow.hideRequests);
        assertEquals("中", editor.getText().toString());
        service.onSettings();
        button((View)get(service, "activePanel"), "↓").performClick();
        assertEquals(3, ConnectionShadow.hideRequests); assertNull(get(service, "activePanel"));
    }
    @Test public void hideButtonCancelAndDragDoNotCommitOrHide() throws Exception {
        type("94664"); render(); RectF hide = new RectF((RectF)get(keyboard, "hideRect"));
        touch(MotionEvent.ACTION_DOWN, hide.centerX(), hide.centerY());
        touch(MotionEvent.ACTION_CANCEL, hide.centerX(), hide.centerY());
        touch(MotionEvent.ACTION_UP, hide.centerX(), hide.centerY());
        touch(MotionEvent.ACTION_DOWN, hide.centerX(), hide.centerY());
        touch(MotionEvent.ACTION_MOVE, hide.centerX() - 25, hide.centerY());
        touch(MotionEvent.ACTION_UP, hide.centerX(), hide.centerY());
        assertEquals(0, ConnectionShadow.hideRequests);
        assertEquals("94664", get(service, "composing").toString());
    }
    @Test public void hideButtonBoundsDoNotOverlapToolbarOrCandidatesAcrossLayouts() throws Exception {
        for (boolean nine : new boolean[]{true, false}) {
            service.chooseKeyboard(true, nine);
            for (int width : new int[]{320, 360, 412}) {
                service.onClearInput(); drawAtWidth(width); int height = keyboard.getHeight();
                RectF hide = new RectF((RectF)get(keyboard, "hideRect"));
                assertEquals(44, hide.width(), .1f); assertEquals(44, hide.height(), .1f);
                for (String name : Arrays.asList("settingsRect", "clipboardRect", "keyboardRect", "emojiRect"))
                    assertFalse(RectF.intersects(hide, (RectF)get(keyboard, name)));
                type(nine ? "94664" : "zhong"); drawAtWidth(width);
                assertEquals(hide, get(keyboard, "hideRect")); assertEquals(height, keyboard.getHeight());
                assertEquals(hide.left, ((RectF)get(keyboard, "expandRect")).right, .1f);
            }
        }
    }
    @Test public void hideKeepsUnresolvedNineKeyForSameEditorAndDropsItForNewEditor() throws Exception {
        put(service, "dictReady", false);
        type("94664"); render(); tap((RectF)get(keyboard, "hideRect"));
        assertEquals(1, ConnectionShadow.hideRequests); assertEquals("", editor.getText().toString());
        service.onFinishInputView(false);
        put(service, "dictReady", true);
        java.lang.reflect.Method refresh = ImeService.class.getDeclaredMethod("refreshCandidates");
        refresh.setAccessible(true); refresh.invoke(service);
        assertEquals("", editor.getText().toString());
        service.onStartInputView(new EditorInfo(), false);
        assertEquals("94664", get(service, "composing").toString());
        assertEquals("中", ((List<?>)get(service, "candidates")).get(0));
        service.onClearInput(); put(service, "dictReady", false);
        type("94664"); service.onHideKeyboard();
        service.onFinishInput(); service.onStartInput(new EditorInfo(), false);
        service.onStartInputView(new EditorInfo(), false);
        assertEquals("", get(service, "composing").toString());
        assertEquals("", editor.getText().toString());
    }
    @Test public void hideConfirmsFullPinyinAndEnglishOnlyOnce() throws Exception {
        service.chooseKeyboard(true, false); type("zhong"); service.onHideKeyboard();
        assertEquals("中", editor.getText().toString());
        service.onStartInputView(new EditorInfo(), false);
        service.chooseKeyboard(false, false); type("hello"); service.onHideKeyboard();
        service.onStartInputView(new EditorInfo(), false);
        assertEquals("中hello", editor.getText().toString());
        assertEquals(2, ConnectionShadow.hideRequests);
    }
    @Test public void clockTripleTapSurvivesVisibleLifecycleCallbacks() throws Exception {
        for (boolean window : new boolean[]{true, false}) {
            keyboard.setClockVisible(false); render();
            RectF clock = (RectF)get(keyboard, "clockRect");
            clockTap(clock.centerX(), clock.centerY());
            if (window) keyboard.dispatchWindowVisibilityChanged(View.VISIBLE);
            else {
                java.lang.reflect.Method method = KeyboardView.class.getDeclaredMethod(
                        "onVisibilityChanged", View.class, int.class);
                method.setAccessible(true); method.invoke(keyboard, keyboard, View.VISIBLE);
            }
            clockTap(clock.centerX(), clock.centerY());
            clockTap(clock.centerX(), clock.centerY());
            assertTrue("Visible callback must not cancel triple tap", (Boolean)get(keyboard, "clockVisible"));
        }
    }
    @Test public void clockTripleTapWorksAcrossBlankFooterAndWithSmallDrift() throws Exception {
        for (int width : new int[]{320, 360, 412}) for (int area : new int[]{0, 1, 2}) {
            keyboard.setClockVisible(false); drawAtWidth(width);
            RectF clock = (RectF)get(keyboard, "clockRect");
            float d = (Float)get(keyboard, "density");
            float x = area == 0 ? keyboard.getWidth() - d : area == 1 ? keyboard.getWidth() / 2f : 60 * d;
            float y = area == 0 ? keyboard.getHeight() - d : clock.centerY();
            for (int i = 0; i < 3; i++) {
                touch(MotionEvent.ACTION_DOWN, x, y);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(45));
                float upX = area == 0 ? x : x + 12 * d;
                touch(MotionEvent.ACTION_MOVE, upX, y);
                touch(MotionEvent.ACTION_UP, upX, y);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(90));
            }
            assertTrue("Restore at footer area " + area, (Boolean)get(keyboard, "clockVisible"));
            assertEquals("", editor.getText().toString());
        }
    }
    @Test public void clockTripleTapRejectsSlowClicksAndLongPress() throws Exception {
        for (long gap : new long[]{400, 401}) {
            keyboard.setClockVisible(false); render();
            RectF clock = (RectF)get(keyboard, "clockRect");
            for (int i = 0; i < 3; i++) {
                touch(MotionEvent.ACTION_DOWN, clock.centerX(), clock.centerY());
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(45));
                touch(MotionEvent.ACTION_UP, clock.centerX(), clock.centerY());
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(gap));
            }
            assertEquals(gap <= 400, get(keyboard, "clockVisible"));
        }
        for (boolean visible : new boolean[]{false, true}) {
            keyboard.setClockVisible(visible);
            RectF clock = (RectF)get(keyboard, "clockRect");
            touch(MotionEvent.ACTION_DOWN, clock.centerX(), clock.centerY());
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3500));
            touch(MotionEvent.ACTION_UP, clock.centerX(), clock.centerY());
            clockTap(clock.centerX(), clock.centerY()); clockTap(clock.centerX(), clock.centerY());
            assertEquals(visible, get(keyboard, "clockVisible"));
            assertNull(get(service, "activePanel"));
        }
    }
    @Test public void clockTripleTapWorksThroughAttachedParentTouchDispatch() throws Exception {
        org.robolectric.android.controller.ActivityController<android.app.Activity> controller =
                Robolectric.buildActivity(android.app.Activity.class).setup().visible();
        View root = (View)get(service, "inputRoot");
        controller.get().setContentView(root);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        // Deliver the window-manager visibility event as well as attaching
        // the Activity; a test Activity can otherwise retain a GONE window.
        root.getViewRootImpl().dispatchAppVisibility(true);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        try {
            assertTrue(keyboard.isAttachedToWindow());
            keyboard.setClockVisible(false);
            root.setVisibility(View.INVISIBLE); root.setVisibility(View.VISIBLE);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(root.getWidth() > 0);
            drawAtWidth(root.getWidth());
            assertEquals(View.VISIBLE, keyboard.getWindowVisibility());
            RectF clock = (RectF)get(keyboard, "clockRect");
            float x = root.getWidth() - 1;
            for (int i = 0; i < 3; i++) {
                long start = android.os.SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, x, clock.centerY(), 0);
                assertTrue(root.dispatchTouchEvent(down)); down.recycle();
                root.dispatchWindowVisibilityChanged(View.VISIBLE);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(45));
                MotionEvent up = MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_UP, x, clock.centerY(), 0);
                assertTrue(root.dispatchTouchEvent(up)); up.recycle();
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(90));
            }
            assertTrue((Boolean)get(keyboard, "clockVisible"));
            assertEquals("", editor.getText().toString());
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void clockTripleTapCancelsOnDragHideCancelOrMultipleFingers() throws Exception {
        for (int cancellation = 0; cancellation < 5; cancellation++) {
            keyboard.setClockVisible(false); render();
            RectF clock = (RectF)get(keyboard, "clockRect");
            clockTap(clock.centerX(), clock.centerY());
            touch(MotionEvent.ACTION_DOWN, clock.centerX(), clock.centerY());
            if (cancellation == 0) touch(MotionEvent.ACTION_MOVE, clock.centerX(), clock.top - 10);
            if (cancellation == 1) keyboard.dispatchWindowVisibilityChanged(View.INVISIBLE);
            if (cancellation == 2) keyboard.setVisibility(View.INVISIBLE);
            if (cancellation == 3) {
                twoPointers(MotionEvent.ACTION_POINTER_DOWN, 1, clock, keyLabel("abc"));
            }
            if (cancellation == 4) touch(MotionEvent.ACTION_CANCEL, clock.centerX(), clock.centerY());
            touch(MotionEvent.ACTION_UP, clock.centerX(), clock.centerY());
            keyboard.setVisibility(View.VISIBLE);
            keyboard.dispatchWindowVisibilityChanged(View.VISIBLE);
            clockTap(clock.centerX(), clock.centerY()); clockTap(clock.centerX(), clock.centerY());
            assertFalse("cancellation scenario " + cancellation, (Boolean)get(keyboard, "clockVisible"));
            assertEquals("", editor.getText().toString());
        }
    }
    @Test public void clockTripleTapDoesNotBridgeTypingOrHomeAndSixTapsToggleTwice() throws Exception {
        keyboard.setClockVisible(false); render();
        RectF clock = (RectF)get(keyboard, "clockRect");
        clockTap(clock.centerX(), clock.centerY()); clockTap(clock.centerX(), clock.centerY());
        tap(keyLabel("abc"));
        clockTap(clock.centerX(), clock.centerY());
        assertFalse((Boolean)get(keyboard, "clockVisible"));
        String raw = get(service, "composing").toString();
        tap((RectF)get(keyboard, "homeRect"));
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        for (int i = 1; i <= 6; i++) {
            clockTap(clock.centerX(), clock.centerY());
            assertEquals(i >= 3 && i < 6, get(keyboard, "clockVisible"));
        }
        assertEquals(raw, get(service, "composing").toString());
    }
    @Test public void hapticDefaultsOffAndNightThemeAdaptsAllPanels() throws Exception {
        assertFalse(service.getSharedPreferences("minime", 0).getBoolean("haptic", false));
        int before = Shadows.shadowOf(keyboard).lastHapticFeedbackPerformed();
        tap(keyLabel("abc"));
        assertEquals(before, Shadows.shadowOf(keyboard).lastHapticFeedbackPerformed());
        service.onSettings();
        View settings = (View)get(service, "activePanel");
        button(settings, "体验").performClick();
        button(settings, "触感 · 已关闭").performClick();
        assertTrue(service.getSharedPreferences("minime", 0).getBoolean("haptic", false));
        button(settings, "夜间模式 · 已关闭").performClick();
        KeyboardTheme night = KeyboardTheme.load(service);
        assertTrue(night.night);
        assertEquals(night.background, ((KeyboardTheme)get(keyboard, "theme")).background);
        assertEquals(night.text(), button(settings, "触感 · 已开启").getCurrentTextColor());
        button(settings, "‹ 返回键盘").performClick(); render();
        tap(keyLabel("abc"));
        assertEquals(android.view.HapticFeedbackConstants.KEYBOARD_TAP,
                Shadows.shadowOf(keyboard).lastHapticFeedbackPerformed());
        service.onEditing();
        assertEquals(night.text(), button((View)get(service, "activePanel"), "‹ 返回键盘").getCurrentTextColor());
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        service.onSettings(); settings = (View)get(service, "activePanel");
        button(settings, "体验").performClick();
        button(settings, "夜间模式 · 已开启").performClick();
        assertFalse(KeyboardTheme.load(service).night);
        assertEquals(new KeyboardTheme().background, KeyboardTheme.load(service).background);
    }
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void floatingPinyinDoesNotChangeApplicationInsets() throws Exception {
        render();
        android.inputmethodservice.InputMethodService.Insets empty =
                new android.inputmethodservice.InputMethodService.Insets();
        service.onComputeInsets(empty);
        type("54"); render();
        android.inputmethodservice.InputMethodService.Insets typing =
                new android.inputmethodservice.InputMethodService.Insets();
        service.onComputeInsets(typing);
        assertEquals(empty.contentTopInsets, typing.contentTopInsets);
        assertEquals(empty.visibleTopInsets, typing.visibleTopInsets);
        assertEquals(26, empty.contentTopInsets);
        assertFalse(empty.touchableRegion.contains(10, 10));
        assertTrue(typing.touchableRegion.contains(10, 10));
        assertEquals(44, ((RectF)get(keyboard, "clockRect")).height(), .1f);
    }
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void nativeLayoutPreviews() throws Exception {
        // Use a local CJK font only in the test renderer when available.
        java.io.File fontFile = new java.io.File("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc");
        android.graphics.Typeface font = fontFile.exists()
                ? android.graphics.Typeface.createFromFile(fontFile) : android.graphics.Typeface.DEFAULT;
        for (String name : Arrays.asList("textPaint", "hintPaint", "subPaint", "chipPaint")) {
            ((android.graphics.Paint)get(keyboard, name)).setTypeface(font);
        }
        UserLexicon previewLexicon = new UserLexicon(
                java.nio.file.Files.createTempDirectory("minime-preview-memory").toFile());
        put(service, "userLexicon", previewLexicon);
        service.onStartInput(new EditorInfo(), false);
        type("3294"); snapshot("dazi-corpus", font);
        service.onSyllableTap(0); service.onReading("fa"); snapshot("fazi-selection", font);
        service.onReading("da"); service.onReadingToggle(); snapshot("dazi-selection", font);
        choose("打字"); type("3294"); snapshot("dazi-learned", font);
        assertEquals("打字", ((List<?>)get(service, "candidates")).get(0));
        service.onClearInput(); previewLexicon.clear();
        type(Dict.digitsOf("shanchujian"));
        snapshot("keyboard", font);
        choose("删除");
        assertEquals(Arrays.asList("jian"), get(keyboard, "syllables"));
        snapshot("deletion-remainder", font);
        service.onSideReading("jian"); snapshot("jian-characters", font);
        choose("键"); snapshot("punctuation-restored", font);
        type("74243"); snapshot("leading-readings", font);
        service.onSideReading("shai"); snapshot("shai-characters", font);
        for (int width : new int[]{320, 412}) snapshot("sidebar-" + width, font, width);
        service.onClearInput(); type("94226"); snapshot("mixed-candidates", font);
        tap((RectF)get(keyboard, "expandRect"));
        snapshot("candidates", font);
        assertEquals(true, get(keyboard, "expanded"));
        tap((RectF)get(keyboard, "expandRect"));
        service.onClearInput(); type("5485426"); service.onSyllableTap(0); service.onReading("liu");
        snapshot("segmentation", font);
        choose("溜"); service.onReading("jian"); snapshot("remaining", font);
        for (int width : new int[]{320, 412}) snapshot("picker-" + width, font, width);
        service.onSettings();
        snapshot("settings", font);
        for (int width : new int[]{320, 412}) snapshot("settings-" + width, font, width);
        View panel = (View)get(service, "activePanel");
        button(panel, "背景").performClick(); snapshot("settings-background", font);
        button(panel, "体验").performClick(); snapshot("settings-experience", font);
        button(panel, "外观").performClick();
        assertTrue(panel.getHeight() > 200);
        assertEquals(keyboard.getHeight() - keyboard.floatingHeight(), panel.getHeight());
        button(panel, "薄荷").performClick(); button(panel, "液态玻璃").performClick();
        button(panel, "‹ 返回键盘").performClick();
        snapshot("glass", font);
        service.onModeToggle(); snapshot("english", font);
        service.onPage(KeyboardView.PAGE_NUMBERS); snapshot("numbers", font);
        service.onPage(KeyboardView.PAGE_SYMBOLS); snapshot("symbols", font);
        service.onPage(KeyboardView.PAGE_LETTERS); service.onModeToggle();
        type("64426"); service.onPrefixPanel(); snapshot("prefixes", font);
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        service.onSpace(); service.onEditing(); snapshot("editing", font);
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        service.onModeToggle(); service.onModeToggle();
        service.onClearInput(); useScreenshotCorrectionDictionary();
        type("748"); snapshot("pinyin-748-fixed", font);
        put(service, "engine", new PinyinEngine(loaded));
        service.onClearInput(); type("777"); snapshot("pinyin-letter-groups", font);
        service.onClearInput(); type("244326"); service.onComposingCursor(3);
        snapshot("pinyin-insert-t9", font);
        type("926"); snapshot("pinyin-insert-t9-dinner", font);
        service.onClearInput(); service.onLayoutToggle(); type("chifan"); service.onComposingCursor(3);
        snapshot("pinyin-insert-full", font);
        type("wan"); snapshot("pinyin-insert-full-dinner", font);
        service.onClearInput(); service.onLayoutToggle();
        service.onPage(KeyboardView.PAGE_SYMBOLS); snapshot("common-symbols", font);
        service.onPage(KeyboardView.PAGE_LETTERS);
        copyExternal("会议改到明天下午三点，收到请回复。");
        copyExternal("邮箱：hello@example.com");
        copyExternal("上海市徐汇区漕溪北路 18 号");
        snapshot("idle-no-clipboard", font);
        service.onKeyboardPicker(); snapshot("keyboard-chooser", font);
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        type("9426"); service.showSegmentationOptions(); snapshot("segment-adjustment", font);
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        service.onClearInput();
        KeyboardTheme light = new KeyboardTheme();
        keyboard.setTheme(light);
        type("244326"); snapshot("single-row-pinyin", font);
        tap((RectF)get(keyboard, "expandRect")); snapshot("expanded-candidates", font);
        tap((RectF)get(keyboard, "expandRect")); service.onClearInput();
        snapshot("idle-light", font);
        service.onEditing(); snapshot("editing-clipboard-entry", font);
        button((View)get(service, "activePanel"), "剪贴板 · 最近记录").performClick();
        snapshot("clipboard-history", font);
        for (int width : new int[]{320, 412}) snapshot("clipboard-" + width, font, width);
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        light.save(service); keyboard.setTheme(light);
        snapshot("idle-four-tabs", font);
        snapshot("fixed-idle", font);
        type(Dict.digitsOf("wodezuhe"));
        service.onSideReading("wo"); service.onSideReading("de"); service.onSideReading("zu");
        snapshot("confirmed-wo-de-zu", font);
        service.onClearInput(); type(Dict.digitsOf("tianjiexiaoyu"));
        service.onSideReading("tian");
        snapshot("confirmed-tian-next", font);
        service.onClearInput(); type("54"); snapshot("fixed-typing", font);
        service.onClearInput();
        KeyboardTheme night = KeyboardTheme.load(service); night.setNight(true); night.save(service);
        keyboard.setTheme(night);
        snapshot("night-idle", font);
        type(Dict.digitsOf("wodezuhe"));
        service.onSideReading("wo"); service.onSideReading("de"); service.onSideReading("zu");
        snapshot("night-confirmed", font);
        service.onSettings(); snapshot("night-settings", font);
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        service.onClearInput();
        light.save(service); keyboard.setTheme(light);
        useLiHistory();
        type("54"); snapshot("li-history-t9", font);
        assertEquals("里", ((List<?>)get(service, "candidates")).get(0));
        tap((RectF)get(keyboard, "expandRect")); snapshot("li-history-expanded", font);
        tap((RectF)get(keyboard, "expandRect"));
        service.onSideReading("li"); snapshot("li-history-sidebar", font);
        service.onClearInput(); service.chooseKeyboard(true, false);
        type("li"); snapshot("li-history-full", font);
        service.onClearInput(); service.chooseKeyboard(true, true);
        type("5824524"); snapshot("kuailai-ranked", font);
        for (int width : new int[]{320, 412}) snapshot("kuailai-" + width, font, width);
        service.onClearInput(); type(Dict.digitsOf("kuaikan")); snapshot("kuaikan-ranked", font);
        service.onClearInput(); type(Dict.digitsOf("laiba")); snapshot("laiba-ranked", font);
        service.onClearInput();
        type(Dict.digitsOf("diedai")); snapshot("diedai", font);
        service.onSideReading("die"); snapshot("diedai-filtered", font);
        service.onClearInput();
        service.chooseKeyboard(true, false); type("diedai"); snapshot("diedai-full", font);
        service.onClearInput(); service.chooseKeyboard(true, true);
        service.onPage(KeyboardView.PAGE_NUMBERS); snapshot("numbers-redesigned", font);
        for (int width : new int[]{320, 412}) snapshot("numbers-redesigned-" + width, font, width);
        render();
        RectF numericSide = new RectF((RectF)get(keyboard, "sideRect"));
        touch(MotionEvent.ACTION_DOWN, numericSide.centerX(), numericSide.bottom - 10);
        touch(MotionEvent.ACTION_MOVE, numericSide.centerX(), numericSide.top + 10);
        touch(MotionEvent.ACTION_UP, numericSide.centerX(), numericSide.top + 10);
        snapshot("numbers-scrolled", font);
        service.onPage(KeyboardView.PAGE_SYMBOLS); tapSidebarItem(0);
        snapshot("symbols-categories", font);
        for (int width : new int[]{320, 412}) snapshot("symbols-categories-" + width, font, width);
        tapSidebarItem(3); snapshot("symbols-math", font);
        service.onChineseKeyboard(); type(Dict.digitsOf("zhipu")); service.onSideReading("zhi");
        snapshot("zhipu-characters", font);
        render(); tap((RectF)get(keyboard, "expandRect"));
        snapshot("zhipu-characters-expanded", font);
        service.onClearInput();
        service.onEnglishKeyboard(); snapshot("numbers-to-english", font);
        service.onChineseKeyboard(); type("23432"); snapshot("beida-whole-word", font);
        service.onSideReading("bei"); snapshot("beida-whole-word-entry", font);
        service.onClearInput(); service.onEmoji(); snapshot("emoji-faces", font);
        exactButton((View)get(service, "activePanel"), "美食").performClick();
        snapshot("emoji-food", font);
        for (int width : new int[]{320, 412}) snapshot("emoji-" + width, font, width);
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        service.onHome(); snapshot("home", font);
        button((View)get(service, "activePanel"), "‹ 返回键盘").performClick();
        Bitmap image = Bitmap.createBitmap(720, 608, Bitmap.Config.ARGB_8888);
        Canvas sample = new Canvas(image);
        android.graphics.Paint paint = new android.graphics.Paint();
        paint.setShader(new android.graphics.LinearGradient(0, 0, 720, 608,
                new int[]{0xFF87CCD4, 0xFF24675C, 0xFF183C56}, null, android.graphics.Shader.TileMode.CLAMP));
        sample.drawRect(0, 0, 720, 608, paint);
        paint.setShader(null); paint.setColor(0xFFE2DDBA); sample.drawCircle(520, 130, 74, paint);
        KeyboardBackground.save(service, image); keyboard.reloadBackground();
        snapshot("background-keyboard", font);
        KeyboardTheme photoNight = KeyboardTheme.load(service); photoNight.setNight(true);
        photoNight.save(service); keyboard.setTheme(photoNight);
        snapshot("background-night", font);
        new android.util.AtomicFile(KeyboardBackground.file(service)).delete(); keyboard.reloadBackground();
    }
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void release123NativePreviews() throws Exception {
        android.graphics.Typeface font = android.graphics.Typeface.createFromFile(
                "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc");
        KeyboardTheme light = new KeyboardTheme(); light.save(service); keyboard.setTheme(light);
        for (String name : new String[]{"textPaint", "hintPaint", "subPaint", "chipPaint", "editPaint"})
            ((android.graphics.Paint)get(keyboard, name)).setTypeface(font);
        snapshot("release-nine", font);
        type("9426"); service.onComposingCursor(2); service.onSegment();
        snapshot("release-nine-split", font);
        service.onClearInput(); type(Dict.digitsOf("shixiaolv"));
        snapshot("release-financial", font);
        assertTrue(((List<?>)get(service, "candidates")).contains("市销率"));
        service.onClearInput(); type("33"); snapshot("release-nine-de", font);
        service.onEnter(); assertEquals("de", editor.getText().toString());
        service.chooseKeyboard(true, false); type("xian"); service.onComposingCursor(2); service.onSegment();
        snapshot("release-full-split", font);
        service.onClearInput(); type("de"); snapshot("release-full-de", font);
        service.onEnter(); assertEquals("dede", editor.getText().toString());
        service.chooseKeyboard(false, false); snapshot("release-english", font);
        service.onPage(KeyboardView.PAGE_NUMBERS); snapshot("release-numbers", font);
        service.onPage(KeyboardView.PAGE_SYMBOLS); snapshot("release-symbols", font);
    }

    @Test public void manualPrefixNeverSwallowsRemainderAndSplitPanelKeepsBoundaries() throws Exception {
        // 1. 74243 -> lock shai -> pick 晒 -> raw remainder MUST be "3" -> pick 饿 -> "晒饿"
        type("74243");
        service.onSideReading("shai");
        choose("晒");
        assertEquals("3", get(service, "composing").toString());
        choose("饿");
        assertEquals("晒饿", editor.getText().toString());
        assertEquals("", get(service, "composing").toString());

        // 2. 242 -> c -> 差 consumes 1 key leaving "42"; ch -> 差 consumes 2 keys leaving "2"
        editor.setText("");
        type("242");
        service.onSideReading("c");
        choose("差");
        assertEquals("42", get(service, "composing").toString());
        service.onClearInput();
        editor.setText("");
        type("242");
        service.onSideReading("ch");
        choose("差");
        assertEquals("2", get(service, "composing").toString());

        // 3. Punctuation exits manual picker and commits whole composition once
        service.onClearInput();
        editor.setText("");
        type("242");
        service.onSideReading("c");
        service.onChar('，');
        assertEquals("差，", editor.getText().toString());
        assertEquals("", get(service, "composing").toString());

        // 4. Ordinary whole-word commit ("nihao" -> "你好") still commits all keys once
        editor.setText("");
        type("64426");
        choose("你好");
        assertEquals("你好", editor.getText().toString());
        assertEquals("", get(service, "composing").toString());

        // 5. Full pinyin "gongchaia": split panel exposes both gongcha(ia) and gongchai(a),
        //    while normal candidate bar never duplicates "公差".
        service.chooseKeyboard(true, false);
        editor.setText("");
        type("gongchaia");
        List<?> bar = (List<?>)get(service, "candidates");
        int barGongchaCount = 0;
        for (Object item : bar) if ("公差".equals(item)) barGongchaCount++;
        assertTrue(barGongchaCount <= 1);

        service.onPrefixPanel();
        View panel = (View)get(service, "activePanel");
        assertNotNull(panel);
        android.widget.Button bCha = button(panel, "gongcha  → 剩余 ia");
        android.widget.Button bChai = button(panel, "gongchai  → 剩余 a");
        assertNotNull(bCha);
        assertNotNull(bChai);
        bCha.performClick();
        assertEquals("ia", get(service, "composing").toString());

        service.onClearInput();
        editor.setText("");
        type("gongchaia");
        service.onPrefixPanel();
        button((View)get(service, "activePanel"), "gongchai  → 剩余 a").performClick();
        assertEquals("a", get(service, "composing").toString());
    }

    private void snapshot(String name, android.graphics.Typeface font) throws Exception {
        snapshot(name, font, 360);
    }
    private void snapshot(String name, android.graphics.Typeface font, int width) throws Exception {
        android.widget.FrameLayout root = (android.widget.FrameLayout)get(service, "inputRoot");
        setFont(root, font);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
        root.layout(0, 0, width, root.getMeasuredHeight());
        assertEquals(keyboard.getMeasuredHeight(), root.getHeight());
        Bitmap bitmap = Bitmap.createBitmap(width, root.getHeight(), Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bitmap));
        java.io.File dir = new java.io.File(System.getProperty("minime.preview.dir", "/tmp/minime-previews-1.23.0")); dir.mkdirs();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, name + ".png"))) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        }
    }
    private void setFont(View v, android.graphics.Typeface font) {
        if (v instanceof android.widget.TextView && !"emoji".equals(v.getTag()))
            ((android.widget.TextView)v).setTypeface(font);
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup)v;
            for (int i = 0; i < g.getChildCount(); i++) setFont(g.getChildAt(i), font);
        }
    }
}
