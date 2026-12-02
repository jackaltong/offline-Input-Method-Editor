package com.minime.ime;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class UserLexiconIndexTest {
    private List<String> words(UserLexicon store, String key, int mode) {
        List<String> out = new ArrayList<>();
        for (Dict.Entry e : store.exact(key, mode)) out.add(e.word);
        return out;
    }
    @Test public void updatedReadingRemovesEveryOldIndexAndKeepsSelectionOrder() throws Exception {
        UserLexicon s = new UserLexicon(Files.createTempDirectory("index-reading").toFile());
        s.learn("理", "li"); s.learn("里", "li");
        assertEquals(Arrays.asList("里", "理"), words(s, "li", Dict.MODE_FULL));
        s.learn("理", null);
        assertEquals(Arrays.asList("理", "里"), words(s, "54", Dict.MODE_T9));
        s.learn("音乐", "yinle"); s.learn("音乐", "yinyue");
        for (int mode : new int[]{Dict.MODE_FULL, Dict.MODE_T9, Dict.MODE_FUZZY}) {
            String old = mode == Dict.MODE_T9 ? Dict.digitsOf("yinle")
                    : mode == Dict.MODE_FUZZY ? Dict.fuzzyKey("yinle") : "yinle";
            String key = mode == Dict.MODE_T9 ? Dict.digitsOf("yinyue")
                    : mode == Dict.MODE_FUZZY ? Dict.fuzzyKey("yinyue") : "yinyue";
            assertTrue(s.exact(old, mode).isEmpty());
            assertEquals(Arrays.asList("音乐"), words(s, key, mode));
        }
        s.learn("你", "ni"); s.learn("米", "mi");
        assertEquals(Arrays.asList("米", "你"), words(s, "64", Dict.MODE_T9));
        s.exact("64", Dict.MODE_T9).clear();
        assertEquals(2, s.exact("64", Dict.MODE_T9).size());
    }
    @Test public void capacityTrimReloadAndClearKeepAllIndexesConsistent() throws Exception {
        Path dir = Files.createTempDirectory("index-limit");
        UserLexicon s = new UserLexicon(dir.toFile());
        for (int i = 0; i < 5010; i++) s.learn("测试" + (char)(0x4e00 + i), "ceshi");
        assertEquals(5000, s.exact("ceshi", Dict.MODE_FULL).size());
        assertEquals(5000, s.exact(Dict.digitsOf("ceshi"), Dict.MODE_T9).size());
        s.flush();
        UserLexicon loaded = new UserLexicon(dir.toFile()); loaded.load();
        assertEquals(words(s, "ceshi", 0), words(loaded, "ceshi", 0));
        for (Dict.Entry e : loaded.exact("cesi", Dict.MODE_FUZZY))
            assertTrue(loaded.count(e.word) > 0);
        s.clear(); s.load();
        assertTrue(s.exact("ceshi", 0).isEmpty());
        assertTrue(s.exact("23744", 1).isEmpty());
        assertTrue(s.exact("cesi", 2).isEmpty());
    }
    @Test public void pendingSaveDoesNotBlockQueriesOrResurrectClearedHistory() throws Exception {
        Path dir = Files.createTempDirectory("index-async");
        UserLexicon s = new UserLexicon(dir.toFile());
        java.lang.reflect.Field f = UserLexicon.class.getDeclaredField("ioLock");
        f.setAccessible(true);
        ExecutorService queries = Executors.newSingleThreadExecutor();
        try {
            synchronized (f.get(s)) {
                s.learn("你好", "nihao"); s.flushAsync();
                // Simulate occupied storage while typing continues on another thread.
                Future<Integer> result = queries.submit(() -> {
                    s.learn("您好", "ninhao");
                    return s.exact("nihao", Dict.MODE_FULL).size();
                });
                assertEquals(1, (int)result.get(2, TimeUnit.SECONDS));
                s.flushAsync(); s.clear();
            }
            s.flush();
            UserLexicon loaded = new UserLexicon(dir.toFile()); loaded.load();
            assertEquals(0, loaded.count("你好")); assertEquals(0, loaded.count("您好"));
            s.learn("再见", "zaijian"); s.flushAsync(); s.flush();
            loaded.load();
            assertEquals(Arrays.asList("再见"), words(loaded, "zaijian", 0));
        } finally { queries.shutdownNow(); }
    }
    @Test public void legacyRecordsAndFailedWritesRemainRecoverable() throws Exception {
        Path dir = Files.createTempDirectory("index-legacy");
        Files.write(dir.resolve("userdict.tsv"), Arrays.asList(
                "你\t2\tni\t1", "你好\t3\tnihao\t2", "坏记录\t0\thuaijilu\t3"),
                StandardCharsets.UTF_8);
        UserLexicon s = new UserLexicon(dir.toFile()); s.load();
        assertEquals(Arrays.asList("你好"), words(s, "64426", 1));
        assertEquals(0, s.count("坏记录"));
        Path missing = dir.resolve("later");
        UserLexicon retry = new UserLexicon(missing.toFile());
        retry.learn("保存", "baocun"); retry.flush();
        Files.createDirectory(missing); retry.flush();
        UserLexicon loaded = new UserLexicon(missing.toFile()); loaded.load();
        assertEquals(1, loaded.count("保存"));
    }
    @Test public void repeatedLearningDoesNotAccumulateObsoleteIndexBuckets() throws Exception {
        UserLexicon s = new UserLexicon(Files.createTempDirectory("index-churn").toFile());
        String latest = "";
        for (int i = 0; i < 12000; i++) {
            int value = i; StringBuilder key = new StringBuilder("ceshi");
            for (int n = 0; n < 3; n++) { key.append((char)('a' + value % 26)); value /= 26; }
            latest = key.toString(); s.learn("测试", latest);
        }
        assertEquals(Arrays.asList("测试"), words(s, latest, 0));
        for (String name : Arrays.asList("fullIndex", "digitIndex", "fuzzyIndex")) {
            java.lang.reflect.Field f = UserLexicon.class.getDeclaredField(name);
            f.setAccessible(true);
            assertEquals(name, 1, ((Map<?, ?>)f.get(s)).size());
        }
    }
}
