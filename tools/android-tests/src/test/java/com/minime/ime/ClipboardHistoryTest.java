package com.minime.ime;

import android.content.SharedPreferences;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class ClipboardHistoryTest {
    private SharedPreferences preferences;
    private ClipboardHistory history;

    @Before public void setup() {
        preferences = RuntimeEnvironment.getApplication().getSharedPreferences("history-test", 0);
        preferences.edit().clear().commit();
        history = new ClipboardHistory(preferences);
    }

    @Test public void newestTwentyDeduplicateAndSurviveReload() {
        for (int i = 0; i < 25; i++) history.observe("内容 " + i, true, true);
        assertEquals(20, history.entries().size());
        assertEquals("内容 24", history.entries().get(0));
        assertFalse(history.entries().contains("内容 4"));
        history.observe("内容 7", true, true);
        assertEquals("内容 7", history.entries().get(0));
        assertEquals(20, history.entries().size());
        assertEquals(history.entries(), new ClipboardHistory(preferences).entries());
    }

    @Test public void clearAndDeleteDoNotResurrectUnchangedSystemClip() {
        history.observe("第一条", true, true);
        history.observe("第二条", true, true);
        history.remove("第二条");
        history.observe("第二条", false, true);
        assertEquals(java.util.Arrays.asList("第一条"), history.entries());
        history.clear();
        history = new ClipboardHistory(preferences);
        history.observe("第二条", false, true);
        assertTrue(history.entries().isEmpty());
        assertFalse(preferences.getAll().toString().contains("第二条"));
        history.observe("第二条", true, true);
        assertEquals(java.util.Arrays.asList("第二条"), history.entries());
    }

    @Test public void suppressedClipIsNotCapturedWhenNormalFieldResumes() {
        history.observe("私人内容", true, false);
        history = new ClipboardHistory(preferences);
        history.observe("私人内容", false, true);
        assertTrue(history.entries().isEmpty());
        assertFalse(preferences.getAll().toString().contains("私人内容"));
    }

    @Test public void whitespaceNewlinesAndEmojiArePreservedWithoutTruncation() {
        String text = "  第一行😀\n第二行\t ";
        history.observe(text, true, true);
        assertEquals(text, new ClipboardHistory(preferences).entries().get(0));
        history.observe("", true, true);
        history.observe(new String(new char[ClipboardHistory.MAX_TEXT + 1]).replace('\0', '长'), true, true);
        assertEquals(1, history.entries().size());
    }

    @Test public void damagedSavedDataDoesNotCrash() {
        preferences.edit().putString("entries", "broken").commit();
        assertTrue(new ClipboardHistory(preferences).entries().isEmpty());
        preferences.edit().putString("entries", "[17,\"\",\"可用\",\"可用\"]").commit();
        assertEquals(java.util.Arrays.asList("可用"), new ClipboardHistory(preferences).entries());
    }
}
