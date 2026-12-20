package com.minime.ime;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;

/**
 * Local-only user word store.
 *
 * Kept in the app's private files directory as word/count/pinyin/selection-order,
 * with backward-compatible loading of the old two/three-column formats,
 * never uploaded anywhere. Learning is disabled for password fields by the IME
 * service, and can be cleared from the keyboard itself.
 */
public final class UserLexicon {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_ENTRIES = 5000;
    private static final int MAX_BIGRAMS = 2000;
    private static final int MAX_REJECTIONS = 500;
    private static final int MAX_DELETED = 2000;
    private static final float TOUCH_EMA = 0.05f;
    private static final float TOUCH_CLAMP = 0.35f;
    public static final double DEFAULT_HALF_LIFE_DAYS = 45.0;
    private static final double MS_PER_DAY = 86_400_000.0;

    private final File file;
    private final File profileFile;
    private final Map<String, Integer> counts = new HashMap<>();
    private final Map<Character, Integer> charFromWords = new HashMap<>();
    private final Map<String, String> readings = new HashMap<>();
    private final Map<String, Long> selections = new HashMap<>();
    private final Map<String, Long> lastUsed = new HashMap<>();
    private long clockOverrideMs = -1L;
    private final Map<String, java.util.Set<String>> fullIndex = new HashMap<>();
    private final Map<String, java.util.Set<String>> digitIndex = new HashMap<>();
    private final Map<String, java.util.Set<String>> fuzzyIndex = new HashMap<>();
    private final Map<String, java.util.Set<String>> initIndex = new HashMap<>();
    // P2: Personal language model (user 2-gram counts: "prev\tcurr" -> count)
    private final Map<String, Integer> userBigrams = new HashMap<>();
    // P2: Personal touch offset model [orientation: 0=portrait,1=landscape][digit 0..9]
    private final float[][] touchMeanX = new float[2][10];
    private final float[][] touchMeanY = new float[2][10];
    private final int[][] touchSamples = new int[2][10];
    // P2: Personal error model: confusion counts [typed 0..9][target 0..9] & rejected corrections
    private final int[][] errorConfusion = new int[10][10];
    private final Map<String, Integer> rejectedCorrections = new HashMap<>();
    // User-deleted multi-char words/composed phrases suppressed from candidates until re-learned or cleared.
    private final java.util.LinkedHashSet<String> deletedWords = new java.util.LinkedHashSet<>();
    private final Object ioLock = new Object();
    private long dictRevision, profileRevision, writeRequest;
    private boolean writeQueued;
    private static final java.util.concurrent.ExecutorService WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "user-dictionary-writer");
                thread.setDaemon(true);
                return thread;
            });
    private long sequence;
    private boolean dirty;
    private boolean profileDirty;

    public UserLexicon(File dir) {
        this.file = new File(dir, "userdict.tsv");
        this.profileFile = new File(dir, "userprofile.tsv");
    }

    /** Optional deterministic clock override for host unit tests ({@code < 0} restores live wall clock). */
    public synchronized void setClockForTest(long epochMs) {
        this.clockOverrideMs = epochMs;
    }

    private long nowMs() {
        return clockOverrideMs >= 0L ? clockOverrideMs : System.currentTimeMillis();
    }

    public void load() {
        synchronized (ioLock) {
            synchronized (this) { loadMemory(); }
        }
    }

    private void loadMemory() {
        counts.clear();
        charFromWords.clear();
        readings.clear();
        selections.clear();
        lastUsed.clear();
        fullIndex.clear(); digitIndex.clear(); fuzzyIndex.clear(); initIndex.clear();
        dictRevision++;
        sequence = 0;
        dirty = false;
        loadProfileMemory();
        if (!file.exists()) {
            return;
        }
        long loadNow = nowMs();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), UTF8))) {
            String line;
            while ((line = r.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0 || tab >= line.length() - 1) {
                    continue;
                }
                try {
                    String[] fields = line.split("\t", -1);
                    int count = Integer.parseInt(fields[1]);
                    if (count <= 0 || !validWord(fields[0])) continue;
                    int clamped = Math.min(count, 9999);
                    counts.put(fields[0], clamped);
                    adjustWordChars(fields[0], clamped);
                    if (fields.length >= 3 && validKey(fields[2])) readings.put(fields[0], fields[2]);
                    if (fields.length >= 4 && !fields[3].isEmpty()) {
                        long order = Long.parseLong(fields[3]);
                        if (order > 0 && order < Long.MAX_VALUE) {
                            selections.put(fields[0], order);
                            sequence = Math.max(sequence, order);
                        }
                    }
                    long ts = loadNow;
                    if (fields.length >= 5 && !fields[4].isEmpty()) {
                        long parsedTs = Long.parseLong(fields[4]);
                        if (parsedTs > 0L && parsedTs < Long.MAX_VALUE) ts = parsedTs;
                    }
                    lastUsed.put(fields[0], ts);
                    if (counts.size() >= MAX_ENTRIES) break;
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        for (Map.Entry<String, String> e : readings.entrySet()) index(e.getKey(), e.getValue(), true);
    }

    private void clearProfileMemory() {
        userBigrams.clear();
        rejectedCorrections.clear();
        deletedWords.clear();
        for (int o = 0; o < 2; o++) {
            java.util.Arrays.fill(touchMeanX[o], 0f);
            java.util.Arrays.fill(touchMeanY[o], 0f);
            java.util.Arrays.fill(touchSamples[o], 0);
        }
        for (int i = 0; i < 10; i++) java.util.Arrays.fill(errorConfusion[i], 0);
    }

    private void loadProfileMemory() {
        clearProfileMemory();
        profileRevision++;
        profileDirty = false;
        if (!profileFile.exists()) return;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(profileFile), UTF8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t", -1);
                if (f.length < 2) continue;
                try {
                    if ("BG".equals(f[0]) && f.length >= 4 && userBigrams.size() < MAX_BIGRAMS) {
                        int c = Integer.parseInt(f[3]);
                        if (c > 0 && validWord(f[1]) && validWord(f[2])) {
                            userBigrams.put(f[1] + "\t" + f[2], Math.min(c, 9999));
                        }
                    } else if ("TO".equals(f[0]) && f.length >= 6) {
                        int o = Integer.parseInt(f[1]);
                        int d = Integer.parseInt(f[2]);
                        float mx = Float.parseFloat(f[3]);
                        float my = Float.parseFloat(f[4]);
                        int s = Integer.parseInt(f[5]);
                        if ((o == 0 || o == 1) && d >= 2 && d <= 9 && s > 0
                                && !Float.isNaN(mx) && !Float.isNaN(my)) {
                            touchMeanX[o][d] = clamp(mx, -TOUCH_CLAMP, TOUCH_CLAMP);
                            touchMeanY[o][d] = clamp(my, -TOUCH_CLAMP, TOUCH_CLAMP);
                            touchSamples[o][d] = Math.min(s, 100000);
                        }
                    } else if ("ER".equals(f[0]) && f.length >= 4) {
                        int a = Integer.parseInt(f[1]);
                        int b = Integer.parseInt(f[2]);
                        int c = Integer.parseInt(f[3]);
                        if (a >= 2 && a <= 9 && b >= 2 && b <= 9 && a != b && c > 0) {
                            errorConfusion[a][b] = Math.min(c, 9999);
                        }
                    } else if ("RJ".equals(f[0]) && f.length >= 4 && rejectedCorrections.size() < MAX_REJECTIONS) {
                        int c = Integer.parseInt(f[3]);
                        if (c > 0 && f[1].matches("[2-9]{3,40}") && validWord(f[2])) {
                            rejectedCorrections.put(f[1] + "\t" + f[2], Math.min(c, 999));
                        }
                    } else if ("DL".equals(f[0]) && f.length >= 2 && deletedWords.size() < MAX_DELETED) {
                        if (validDeletableWord(f[1])) {
                            deletedWords.add(f[1]);
                        }
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** Reversible snapshot of one commit's personalization updates for undo rollback. */
    public static final class LearnReceipt {
        String word, prevWordReading;
        int prevWordCount;
        long prevWordSelection;
        long prevWordLastUsed;
        String compound, prevCompoundReading;
        int prevCompoundCount;
        long prevCompoundSelection;
        long prevCompoundLastUsed;
        String bigramKey;
        int prevBigramCount;
        char errTyped, errTarget;
        int prevErrCount;
        boolean touchSaved;
        int touchOrientation;
        float[] prevTouchX, prevTouchY;
        int[] prevTouchSamples;
    }

    /**
     * Atomically applies one committed candidate's personalization updates and
     * returns a {@link LearnReceipt} that {@link #rollback(LearnReceipt)} can
     * undo bit-for-bit if the user immediately reverts the selection.
     */
    public synchronized LearnReceipt learnCommit(
            String word, String reading,
            String previousText, String previousKey,
            String prevCommittedWord,
            boolean explicitPick, boolean nineKey, boolean landscape,
            String rawDigits, java.util.List<T9Corrector.Tap> taps) {
        LearnReceipt r = new LearnReceipt();
        if (validWord(word)) {
            r.word = word;
            r.prevWordCount = count(word);
            r.prevWordReading = readings.get(word);
            r.prevWordSelection = selection(word);
            r.prevWordLastUsed = lastUsedAt(word);
            learn(word, reading);
        }
        if (explicitPick && previousText != null && !previousText.isEmpty() && reading != null) {
            String comp = previousText + word;
            if (validWord(comp)) {
                r.compound = comp;
                r.prevCompoundCount = count(comp);
                r.prevCompoundReading = readings.get(comp);
                r.prevCompoundSelection = selection(comp);
                r.prevCompoundLastUsed = lastUsedAt(comp);
                learn(comp, previousKey + reading);
            }
        }
        if (explicitPick && prevCommittedWord != null && !prevCommittedWord.isEmpty()
                && validWord(prevCommittedWord) && validWord(word)) {
            String bgKey = prevCommittedWord + "\t" + word;
            Integer oldBg = userBigrams.get(bgKey);
            r.bigramKey = bgKey;
            r.prevBigramCount = oldBg == null ? 0 : oldBg;
            learnBigram(prevCommittedWord, word);
        }
        if (explicitPick && nineKey && reading != null && rawDigits != null
                && taps != null && taps.size() == rawDigits.length()) {
            String targetDigits = Dict.digitsOf(reading);
            if (targetDigits.length() == rawDigits.length()) {
                int diffs = 0, diffPos = -1;
                for (int i = 0; i < rawDigits.length(); i++) {
                    if (rawDigits.charAt(i) != targetDigits.charAt(i)) {
                        diffs++;
                        diffPos = i;
                    }
                }
                if (diffs == 0) {
                    int o = landscape ? 1 : 0;
                    r.touchSaved = true;
                    r.touchOrientation = o;
                    r.prevTouchX = java.util.Arrays.copyOf(touchMeanX[o], touchMeanX[o].length);
                    r.prevTouchY = java.util.Arrays.copyOf(touchMeanY[o], touchMeanY[o].length);
                    r.prevTouchSamples = java.util.Arrays.copyOf(touchSamples[o], touchSamples[o].length);
                    for (int i = 0; i < taps.size(); i++) {
                        T9Corrector.Tap tap = taps.get(i);
                        if (tap != null && tap.hasCoords()) {
                            learnTouchOffset(landscape, targetDigits.charAt(i), tap.nx, tap.ny);
                        }
                    }
                } else if (diffs == 1) {
                    char a = rawDigits.charAt(diffPos);
                    char b = targetDigits.charAt(diffPos);
                    if (a >= '2' && a <= '9' && b >= '2' && b <= '9' && a != b) {
                        r.errTyped = a;
                        r.errTarget = b;
                        r.prevErrCount = errorConfusion[a - '0'][b - '0'];
                        learnErrorPair(a, b);
                    }
                }
            }
        }
        return r;
    }

    /** Rolls back all personalization updates captured in {@code r}. */
    public synchronized void rollback(LearnReceipt r) {
        if (r == null) return;
        restoreWord(r.word, r.prevWordCount, r.prevWordReading, r.prevWordSelection, r.prevWordLastUsed);
        restoreWord(r.compound, r.prevCompoundCount, r.prevCompoundReading, r.prevCompoundSelection, r.prevCompoundLastUsed);
        if (r.bigramKey != null) {
            if (r.prevBigramCount <= 0) userBigrams.remove(r.bigramKey);
            else userBigrams.put(r.bigramKey, r.prevBigramCount);
            profileDirty = true;
            profileRevision++;
        }
        if (r.errTyped >= '2' && r.errTyped <= '9' && r.errTarget >= '2' && r.errTarget <= '9') {
            errorConfusion[r.errTyped - '0'][r.errTarget - '0'] = r.prevErrCount;
            profileDirty = true;
            profileRevision++;
        }
        if (r.touchSaved && r.prevTouchX != null && r.prevTouchY != null && r.prevTouchSamples != null) {
            int o = r.touchOrientation;
            System.arraycopy(r.prevTouchX, 0, touchMeanX[o], 0, touchMeanX[o].length);
            System.arraycopy(r.prevTouchY, 0, touchMeanY[o], 0, touchMeanY[o].length);
            System.arraycopy(r.prevTouchSamples, 0, touchSamples[o], 0, touchSamples[o].length);
            profileDirty = true;
            profileRevision++;
        }
    }

    private void restoreWord(String word, int prevCount, String prevReading, long prevSelection, long prevLastUsed) {
        if (word == null) return;
        int curCount = count(word);
        String currentReading = readings.get(word);
        if (prevCount <= 0) {
            counts.remove(word);
            if (curCount > 0) adjustWordChars(word, -curCount);
            selections.remove(word);
            lastUsed.remove(word);
            if (currentReading != null) {
                readings.remove(word);
                index(word, currentReading, false);
            }
        } else {
            counts.put(word, prevCount);
            if (prevCount != curCount) adjustWordChars(word, prevCount - curCount);
            if (prevSelection > 0) selections.put(word, prevSelection);
            else selections.remove(word);
            if (prevLastUsed > 0L) lastUsed.put(word, prevLastUsed);
            else lastUsed.remove(word);
            if (currentReading != null && !currentReading.equals(prevReading)) {
                index(word, currentReading, false);
                if (prevReading != null) {
                    readings.put(word, prevReading);
                    index(word, prevReading, true);
                } else {
                    readings.remove(word);
                }
            }
        }
        dirty = true;
        dictRevision++;
    }

    /** Learn an explicit user-confirmed word transition (prevWord -> currWord). */
    public synchronized void learnBigram(String prevWord, String currWord) {
        if (!validWord(prevWord) || !validWord(currWord)) return;
        String key = prevWord + "\t" + currWord;
        Integer old = userBigrams.get(key);
        userBigrams.put(key, old == null ? 1 : Math.min(old + 1, 9999));
        if (userBigrams.size() > MAX_BIGRAMS) trimMap(userBigrams);
        profileDirty = true;
        profileRevision++;
    }

    public synchronized double userBigramBonus(String prevWord, String currWord) {
        if (prevWord == null || currWord == null || userBigrams.isEmpty()) return 0.0;
        Integer c = userBigrams.get(prevWord + "\t" + currWord);
        if (c == null || c <= 0) return 0.0;
        return Math.min(2.8, Math.log1p(c) * 0.9);
    }

    /** Returns user's top learned next words following {@code prevWord}, newest/most-frequent first. */
    public synchronized java.util.List<String> topNextWords(String prevWord, int limit) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (prevWord == null || prevWord.isEmpty() || limit <= 0 || userBigrams.isEmpty()) return out;
        String prefix = prevWord + "\t";
        java.util.List<Map.Entry<String, Integer>> hits = new java.util.ArrayList<>();
        for (Map.Entry<String, Integer> e : userBigrams.entrySet()) {
            if (e.getKey().startsWith(prefix) && e.getValue() > 0) hits.add(e);
        }
        if (hits.isEmpty()) return out;
        java.util.Collections.sort(hits, (a, b) -> {
            int d = Integer.compare(b.getValue(), a.getValue());
            return d != 0 ? d : a.getKey().compareTo(b.getKey());
        });
        for (int i = 0; i < Math.min(limit, hits.size()); i++) {
            out.add(hits.get(i).getKey().substring(prefix.length()));
        }
        return out;
    }

    /** Learn per-key touch-center offset from a confirmed, length-aligned keystroke. */
    public synchronized void learnTouchOffset(boolean landscape, char targetDigit, float nx, float ny) {
        if (targetDigit < '2' || targetDigit > '9' || Float.isNaN(nx) || Float.isNaN(ny)) return;
        if (Math.abs(nx) > 0.75f || Math.abs(ny) > 0.75f) return;
        int o = landscape ? 1 : 0;
        int d = targetDigit - '0';
        int n = touchSamples[o][d];
        float alpha = n < 10 ? 1.0f / (n + 1) : TOUCH_EMA;
        touchMeanX[o][d] = clamp(touchMeanX[o][d] * (1f - alpha) + nx * alpha, -TOUCH_CLAMP, TOUCH_CLAMP);
        touchMeanY[o][d] = clamp(touchMeanY[o][d] * (1f - alpha) + ny * alpha, -TOUCH_CLAMP, TOUCH_CLAMP);
        touchSamples[o][d] = Math.min(n + 1, 100000);
        profileDirty = true;
        profileRevision++;
    }

    /** Returns learned touch-center X offset (shrunk toward 0 under low sample count). */
    public synchronized float touchOffsetX(boolean landscape, char digit) {
        if (digit < '2' || digit > '9') return 0f;
        int o = landscape ? 1 : 0;
        int d = digit - '0';
        int n = touchSamples[o][d];
        if (n < 5) return 0f;
        float shrink = n < 20 ? (n / 20f) : 1f;
        return touchMeanX[o][d] * shrink;
    }

    public synchronized float touchOffsetY(boolean landscape, char digit) {
        if (digit < '2' || digit > '9') return 0f;
        int o = landscape ? 1 : 0;
        int d = digit - '0';
        int n = touchSamples[o][d];
        if (n < 5) return 0f;
        float shrink = n < 20 ? (n / 20f) : 1f;
        return touchMeanY[o][d] * shrink;
    }

    /** Record a confirmed personal key-confusion event (typedDigit -> intendedDigit). */
    public synchronized void learnErrorPair(char typedDigit, char targetDigit) {
        if (typedDigit < '2' || typedDigit > '9' || targetDigit < '2' || targetDigit > '9'
                || typedDigit == targetDigit) return;
        int a = typedDigit - '0', b = targetDigit - '0';
        errorConfusion[a][b] = Math.min(errorConfusion[a][b] + 1, 9999);
        profileDirty = true;
        profileRevision++;
    }

    /** Small cost discount (up to 0.9 nats) for a user's recurring substitution pattern. */
    public synchronized double personalSubDiscount(char typedDigit, char targetDigit) {
        if (typedDigit < '2' || typedDigit > '9' || targetDigit < '2' || targetDigit > '9'
                || typedDigit == targetDigit) return 0.0;
        int c = errorConfusion[typedDigit - '0'][targetDigit - '0'];
        if (c < 3) return 0.0;
        return Math.min(0.9, Math.log1p(c - 2) * 0.35);
    }

    /** Record negative feedback when user immediately undoes an auto-corrected commit. */
    public synchronized void rejectCorrection(String rawDigits, String word) {
        if (rawDigits == null || !rawDigits.matches("[2-9]{3,40}") || !validWord(word)) return;
        String key = rawDigits + "\t" + word;
        Integer old = rejectedCorrections.get(key);
        rejectedCorrections.put(key, old == null ? 1 : Math.min(old + 1, 999));
        if (rejectedCorrections.size() > MAX_REJECTIONS) trimMap(rejectedCorrections);
        profileDirty = true;
        profileRevision++;
    }

    public synchronized double rejectionPenalty(String rawDigits, String word) {
        if (rawDigits == null || word == null || rejectedCorrections.isEmpty()) return 0.0;
        Integer c = rejectedCorrections.get(rawDigits + "\t" + word);
        if (c == null || c <= 0) return 0.0;
        return Math.min(6.0, c * 2.5);
    }

    private static void trimMap(Map<String, Integer> map) {
        String weakest = null;
        int min = Integer.MAX_VALUE;
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            if (e.getValue() < min) {
                min = e.getValue();
                weakest = e.getKey();
            }
        }
        if (weakest != null) map.remove(weakest);
    }

    public synchronized int count(String word) {
        Integer c = counts.get(word);
        return c == null ? 0 : c;
    }

    /**
     * Time-decayed effective selection count using a 45-day half-life
     * ({@code count * 0.5^(ageDays / 45)}). Always evaluated against the live
     * wall clock (never frozen at startup).
     */
    public synchronized double effectiveCount(String word) {
        int raw = count(word);
        if (raw <= 0) return 0.0;
        Long ts = lastUsed.get(word);
        if (ts == null || ts <= 0L) return raw;
        double ageDays = Math.max(0.0, (nowMs() - ts) / MS_PER_DAY);
        if (ageDays <= 0.0) return raw;
        return raw * Math.pow(0.5, ageDays / DEFAULT_HALF_LIFE_DAYS);
    }

    /**
     * Smoothed personal log-domain boost for multi-character words combining
     * 45-day half-life decay with Bayesian confidence shrinkage
     * ({@code eff / (eff + 1.2)}) so a single accidental tap cannot hijack
     * common words forever, while repeated personal words converge rapidly.
     */
    public synchronized double personalWordBoost(String word) {
        double eff = effectiveCount(word);
        if (eff <= 0.0) return 0.0;
        double confidence = eff / (eff + 1.2);
        return confidence * Math.log1p(eff) * 1.5;
    }

    private long lastUsedAt(String word) {
        Long ts = lastUsed.get(word);
        return ts == null ? 0L : ts;
    }

    /** Returns how many times {@code singleChar} occurred inside user-committed multi-char words. */
    public synchronized int charFromWordCount(String singleChar) {
        if (singleChar == null || singleChar.length() != 1 || charFromWords.isEmpty()) return 0;
        Integer c = charFromWords.get(singleChar.charAt(0));
        return c == null ? 0 : c;
    }

    /**
     * Returns a positive personal-frequency priority score (> 0) when {@code word}
     * qualifies for the return-page breathing-light reminder, or 0 otherwise:
     *   - any directly selected single Han char (count >= 1)
     *   - any single Han char occurring >= 2 times across user-committed words
     *   - any multi-char word selected >= 2 times
     */
    public synchronized int personalFrequentScore(String word) {
        if (word == null || word.isEmpty()) return 0;
        int direct = count(word);
        if (word.length() == 1) {
            int fromW = charFromWordCount(word);
            if (direct >= 1) return direct * 10 + fromW;
            if (fromW >= 2) return fromW;
            return 0;
        }
        return direct >= 2 ? direct * 10 : 0;
    }

    public synchronized boolean isPersonalFrequent(String word) {
        return personalFrequentScore(word) > 0;
    }

    private void adjustWordChars(String word, int delta) {
        if (word == null || word.length() < 2 || delta == 0) return;
        for (int i = 0; i < word.length(); i++) {
            char ch = word.charAt(i);
            Integer old = charFromWords.get(ch);
            int next = (old == null ? 0 : old) + delta;
            if (next <= 0) charFromWords.remove(ch);
            else charFromWords.put(ch, Math.min(next, 99999));
        }
    }

    private long selection(String word) {
        Long order = selections.get(word);
        return order == null ? 0 : order;
    }

    public synchronized void learn(String word) {
        learn(word, null);
    }

    private static boolean validWord(String word) {
        if (word == null || word.isEmpty() || word.length() > 16) return false;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (!((c >= 0x3400 && c <= 0x9FFF) || (c >= 0xF900 && c <= 0xFAFF))) {
                return false;
            }
        }
        return true;
    }

    private static boolean validKey(String key) {
        return key != null && !key.isEmpty() && key.length() <= 60 && key.matches("[a-z]+");
    }

    /**
     * Deletes a user-selected or composed candidate:
     *   1. Removes any learned user frequency, reading index, and user bigram entries for {@code word}.
     *   2. For multi-character words (length >= 2), records {@code word} in the persistent suppression
     *      set so engine-composed phrases, dictionary entries, and predictions stop surfacing it until
     *      the user clears the user dictionary or explicitly re-assembles/re-learns it.
     *   3. For single Han characters, only clears personal frequency/bigrams (never bans a single char).
     */
    public synchronized boolean deleteCandidate(String word) {
        if (!validDeletableWord(word)) return false;
        boolean changed = false;
        Integer oldCount = counts.remove(word);
        if (oldCount != null && oldCount > 0) {
            adjustWordChars(word, -oldCount);
            changed = true;
        }
        String oldReading = readings.remove(word);
        if (oldReading != null) {
            index(word, oldReading, false);
            changed = true;
        }
        if (selections.remove(word) != null) changed = true;
        if (lastUsed.remove(word) != null) changed = true;
        if (changed) {
            dirty = true;
            dictRevision++;
        }

        boolean profileChanged = false;
        if (!userBigrams.isEmpty()) {
            java.util.Iterator<Map.Entry<String, Integer>> it = userBigrams.entrySet().iterator();
            while (it.hasNext()) {
                String k = it.next().getKey();
                int tab = k.indexOf('\t');
                if (tab > 0) {
                    String a = k.substring(0, tab);
                    String b = k.substring(tab + 1);
                    if (word.equals(a) || word.equals(b)) {
                        it.remove();
                        profileChanged = true;
                    }
                }
            }
        }
        if (!rejectedCorrections.isEmpty()) {
            String suffix = "\t" + word;
            java.util.Iterator<String> it = rejectedCorrections.keySet().iterator();
            while (it.hasNext()) {
                if (it.next().endsWith(suffix)) {
                    it.remove();
                    profileChanged = true;
                }
            }
        }
        int cpLen = word.codePointCount(0, word.length());
        if (cpLen >= 2) {
            deletedWords.remove(word);
            deletedWords.add(word);
            while (deletedWords.size() > MAX_DELETED) {
                java.util.Iterator<String> it = deletedWords.iterator();
                if (it.hasNext()) { it.next(); it.remove(); } else break;
            }
            profileChanged = true;
        }
        if (profileChanged) {
            profileDirty = true;
            profileRevision++;
        }
        return changed || profileChanged;
    }

    public synchronized boolean hasDeletedWords() {
        return !deletedWords.isEmpty();
    }

    public synchronized boolean isDeleted(String word) {
        return word != null && !deletedWords.isEmpty() && deletedWords.contains(word);
    }

    public synchronized int deletedCount() {
        return deletedWords.size();
    }

    private static boolean validDeletableWord(String word) {
        if (word == null || word.isEmpty() || word.length() > 24) return false;
        boolean hasHan = false;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c == '\t' || c == '\n' || c == '\r') return false;
            if ((c >= 0x3400 && c <= 0x9FFF) || (c >= 0xF900 && c <= 0xFAFF)) hasHan = true;
        }
        return hasHan;
    }

    public synchronized void learn(String word, String key) {
        if (!validWord(word)) return;
        if (deletedWords.remove(word)) {
            profileDirty = true;
            profileRevision++;
        }
        Integer old = counts.get(word);
        int oldVal = old == null ? 0 : old;
        int nextVal = Math.min(oldVal + 1, 9999);
        counts.put(word, nextVal);
        if (nextVal > oldVal) adjustWordChars(word, nextVal - oldVal);
        if (validKey(key) && !key.equals(readings.get(word))) {
            String previous = readings.put(word, key);
            if (previous != null) index(word, previous, false);
            index(word, key, true);
        }
        selections.put(word, ++sequence);
        lastUsed.put(word, nowMs());
        dirty = true;
        dictRevision++;
        if (counts.size() > MAX_ENTRIES) {
            trim();
        }
    }

    /** Recall learned phrases as well as boosting existing dictionary words. */
    public synchronized java.util.List<Dict.Entry> exact(String input, int mode) {
        java.util.List<Dict.Entry> result = new java.util.ArrayList<>();
        Map<String, java.util.Set<String>> lookup = mode == Dict.MODE_T9 ? digitIndex
                : mode == Dict.MODE_FUZZY ? fuzzyIndex
                : mode == Dict.MODE_INITIALS ? initIndex : fullIndex;
        java.util.Set<String> matches = lookup.get(input);
        if (matches == null) return result;
        for (String word : matches) result.add(new Dict.Entry(word, readings.get(word), 64));
        // Exact reading/code only: a learned correction must not acquire
        // unconditional priority for unrelated input or a conflicting lock.
        java.util.Collections.sort(result, (a, b) -> {
            int d = Long.compare(selection(b.word), selection(a.word));
            if (d == 0) d = Integer.compare(count(b.word), count(a.word));
            return d == 0 ? a.word.compareTo(b.word) : d;
        });
        return result;
    }

    /** Recall learned phrases whose code/pinyin starts with {@code prefix} (length strictly greater). */
    public synchronized java.util.List<Dict.Entry> prefix(String prefix, int limit, int mode) {
        java.util.List<Dict.Entry> result = new java.util.ArrayList<>();
        if (prefix == null || prefix.isEmpty() || limit <= 0 || readings.isEmpty()) return result;
        for (Map.Entry<String, String> e : readings.entrySet()) {
            String key = e.getValue();
            if (key == null || key.length() <= prefix.length()) continue;
            String code = mode == Dict.MODE_T9 ? Dict.digitsOf(key)
                    : mode == Dict.MODE_FUZZY ? Dict.fuzzyKey(key) : key;
            if (code.length() > prefix.length() && code.startsWith(prefix)) {
                result.add(new Dict.Entry(e.getKey(), key, 64));
            }
        }
        java.util.Collections.sort(result, (a, b) -> {
            int d = Long.compare(selection(b.word), selection(a.word));
            if (d == 0) d = Integer.compare(count(b.word), count(a.word));
            return d == 0 ? a.word.compareTo(b.word) : d;
        });
        return result.size() > limit ? new java.util.ArrayList<>(result.subList(0, limit)) : result;
    }

    /** Recall learned words matching a mixed full+initial token sequence (e.g. ["z","m","ban"]). */
    public synchronized java.util.List<Dict.Entry> matchMixed(java.util.List<String> tokens) {
        java.util.List<Dict.Entry> result = new java.util.ArrayList<>();
        if (tokens == null || tokens.isEmpty()) return result;
        StringBuilder sb = new StringBuilder(tokens.size());
        for (String t : tokens) {
            if (t == null || t.isEmpty()) return result;
            sb.append(t.charAt(0));
        }
        java.util.Set<String> matches = initIndex.get(sb.toString());
        if (matches == null) return result;
        for (String word : matches) {
            String key = readings.get(word);
            if (key == null) continue;
            byte[] kb = key.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            if (Syllables.matchesTokens(kb, 0, kb.length, tokens)) {
                result.add(new Dict.Entry(word, key, 64));
            }
        }
        java.util.Collections.sort(result, (a, b) -> {
            int d = Long.compare(selection(b.word), selection(a.word));
            if (d == 0) d = Integer.compare(count(b.word), count(a.word));
            return d == 0 ? a.word.compareTo(b.word) : d;
        });
        return result;
    }

    /** Recall learned phrases whose initials match T9 {@code digits} and optional leading initial locks. */
    public synchronized java.util.List<Dict.Entry> matchT9Initials(String digits, java.util.List<String> locks) {
        java.util.List<Dict.Entry> result = new java.util.ArrayList<>();
        if (digits == null || digits.length() < 2) return result;
        int lockCount = locks == null ? 0 : locks.size();
        for (Map.Entry<String, java.util.Set<String>> bucket : initIndex.entrySet()) {
            String init = bucket.getKey();
            if (init.length() != digits.length()) continue;
            if (!Dict.digitsOf(init).equals(digits)) continue;
            boolean ok = true;
            for (int k = 0; k < lockCount; k++) {
                String tok = locks.get(k);
                if (tok == null || tok.isEmpty() || init.charAt(k) != tok.charAt(0)) {
                    ok = false;
                    break;
                }
            }
            if (!ok) continue;
            for (String word : bucket.getValue()) {
                String key = readings.get(word);
                if (key != null) result.add(new Dict.Entry(word, key, 64));
            }
        }
        java.util.Collections.sort(result, (a, b) -> {
            int d = Long.compare(selection(b.word), selection(a.word));
            if (d == 0) d = Integer.compare(count(b.word), count(a.word));
            return d == 0 ? a.word.compareTo(b.word) : d;
        });
        return result;
    }

    private void index(String word, String key, boolean add) {
        changeIndex(fullIndex, key, word, add);
        changeIndex(digitIndex, Dict.digitsOf(key), word, add);
        changeIndex(fuzzyIndex, Dict.fuzzyKey(key), word, add);
        String init = Syllables.initialsOf(key, word.codePointCount(0, word.length()));
        if (!init.isEmpty()) changeIndex(initIndex, init, word, add);
    }

    private static void changeIndex(Map<String, java.util.Set<String>> map,
            String key, String word, boolean add) {
        java.util.Set<String> bucket = map.get(key);
        if (add) {
            if (bucket == null) { bucket = new java.util.HashSet<>(); map.put(key, bucket); }
            bucket.add(word);
        } else if (bucket != null) {
            bucket.remove(word);
            if (bucket.isEmpty()) map.remove(key);
        }
    }

    private void trim() {
        String weakest = null;
        double minEff = Double.POSITIVE_INFINITY;
        long oldestSel = Long.MAX_VALUE;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            double eff = effectiveCount(e.getKey());
            long sel = selection(e.getKey());
            if (eff < minEff - 1e-9 || (Math.abs(eff - minEff) <= 1e-9 && sel < oldestSel)) {
                minEff = eff;
                oldestSel = sel;
                weakest = e.getKey();
            }
        }
        if (weakest != null) {
            Integer removed = counts.remove(weakest);
            if (removed != null && removed > 0) adjustWordChars(weakest, -removed);
            String key = readings.remove(weakest);
            if (key != null) index(weakest, key, false);
            selections.remove(weakest);
            lastUsed.remove(weakest);
        }
    }

    public void clear() {
        synchronized (this) {
            counts.clear();
            charFromWords.clear();
            readings.clear();
            selections.clear();
            lastUsed.clear();
            fullIndex.clear(); digitIndex.clear(); fuzzyIndex.clear(); initIndex.clear();
            clearProfileMemory();
            sequence = 0;
            dirty = true;
            profileDirty = true;
            dictRevision++;
            profileRevision++;
        }
        flush();
    }

    /** Coalesce finish-input requests; disk IO never owns the query monitor. */
    public void flushAsync() {
        synchronized (this) {
            writeRequest++;
            if (writeQueued) return;
            writeQueued = true;
        }
        WRITER.execute(() -> {
            try {
                while (true) {
                    long request;
                    synchronized (this) { request = writeRequest; }
                    flush();
                    synchronized (this) {
                        if (writeRequest == request) { writeQueued = false; return; }
                    }
                }
            } catch (RuntimeException e) {
                synchronized (this) { writeQueued = false; }
            }
        });
    }

    /** Synchronous barrier for explicit clear/export/tests; lifecycle uses async. */
    public void flush() {
        synchronized (ioLock) {
            final String text;
            final String profileText;
            final long savedDictRevision;
            final long savedProfileRevision;
            final boolean writeDict;
            final boolean writeProfile;
            synchronized (this) {
                writeDict = dirty;
                writeProfile = profileDirty;
                if (!writeDict && !writeProfile) return;
                savedDictRevision = dictRevision;
                savedProfileRevision = profileRevision;
                if (writeDict) {
                    StringBuilder snapshot = new StringBuilder();
                    for (Map.Entry<String, Integer> e : counts.entrySet()) {
                        snapshot.append(e.getKey()).append('\t').append(e.getValue()).append('\t')
                                .append(readings.containsKey(e.getKey()) ? readings.get(e.getKey()) : "")
                                .append('\t').append(selection(e.getKey()))
                                .append('\t').append(lastUsedAt(e.getKey())).append('\n');
                    }
                    text = snapshot.toString();
                } else {
                    text = null;
                }
                if (writeProfile) {
                    StringBuilder ps = new StringBuilder();
                    for (Map.Entry<String, Integer> e : userBigrams.entrySet()) {
                        ps.append("BG\t").append(e.getKey()).append('\t').append(e.getValue()).append('\n');
                    }
                    for (int o = 0; o < 2; o++) {
                        for (int d = 2; d <= 9; d++) {
                            if (touchSamples[o][d] > 0) {
                                ps.append("TO\t").append(o).append('\t').append(d).append('\t')
                                        .append(touchMeanX[o][d]).append('\t').append(touchMeanY[o][d])
                                        .append('\t').append(touchSamples[o][d]).append('\n');
                            }
                        }
                    }
                    for (int a = 2; a <= 9; a++) {
                        for (int b = 2; b <= 9; b++) {
                            if (errorConfusion[a][b] > 0) {
                                ps.append("ER\t").append(a).append('\t').append(b)
                                        .append('\t').append(errorConfusion[a][b]).append('\n');
                            }
                        }
                    }
                    for (Map.Entry<String, Integer> e : rejectedCorrections.entrySet()) {
                        ps.append("RJ\t").append(e.getKey()).append('\t').append(e.getValue()).append('\n');
                    }
                    for (String dw : deletedWords) {
                        ps.append("DL\t").append(dw).append('\n');
                    }
                    profileText = ps.toString();
                } else {
                    profileText = null;
                }
            }
            boolean dictOk = writeDict && writeAtomic(file, text);
            boolean profileOk = writeProfile && writeAtomic(profileFile, profileText);
            synchronized (this) {
                if (dictOk && dictRevision == savedDictRevision) dirty = false;
                if (profileOk && profileRevision == savedProfileRevision) profileDirty = false;
            }
        }
    }

    private static boolean writeAtomic(File target, String content) {
        File parent = target.getParentFile();
        if (parent == null || !parent.isDirectory() || target.isDirectory()) return false;
        File temporary = new File(parent, target.getName() + ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temporary);
                 OutputStreamWriter w = new OutputStreamWriter(out, UTF8)) {
                w.write(content);
                w.flush();
                try {
                    out.getFD().sync();
                } catch (Exception ignored) {
                }
            }
            if (!temporary.renameTo(target)) {
                if (target.exists() && target.delete() && temporary.renameTo(target)) {
                    return true;
                }
                temporary.delete();
                return false;
            }
            return true;
        } catch (Exception e) {
            temporary.delete();
            return false;
        }
    }
}
