package com.minime.ime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Offline next-word / next-phrase predictor triggered after a Chinese commit (or comma).
 *
 * Combines three 100% commercial-safe local sources:
 *   1. Personal UserLexicon bigrams (user's own habits, highest priority)
 *   2. Curated offline continuation table (assets/next_phrases.tsv: CC0 1.0 v1 + project anchors,
 *      supporting 1–8 char triggers and comma-aware clause continuations without duplicate commas)
 *   3. Zero-SA 500k BigramLm outgoing transitions (FineWeb-2 ODC-By 1.0 + OpenSubtitles CC BY 4.0)
 *
 * When the local 4M Apache-2.0 causal LM (NeuralReranker) is active, the merged pool
 * is context-reranked in ~2–4 ms using the full preceding sentence (up to 24 chars)
 * with unconditioned PMI so context-specific continuations naturally rise on longer sentences.
 */
public final class NextWordPredictor {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int RERANK_POOL = 20;
    private static final int RERANK_POOL_PRO = 14;
    private static final long RERANK_BUDGET_MS = 12L;
    private static final long RERANK_BUDGET_MS_PRO = 22L;
    private static final int MAX_TRIGGER_CAP = 10;

    /** Negation / meta-speech cues immediately preceding a phrase trigger that invert its intent. */
    private static final String[] NEGATION_PREFIXES = {
        "别说", "不要说", "别再说", "别老说", "别总说",
        "别跟我说", "别跟他说", "别跟她说", "不是说", "不要总说", "别管"
    };

    private final Map<String, List<String>> phraseMap = new HashMap<String, List<String>>();
    private int maxPatternLen = 4;
    private BigramLm bigramLm;
    private UserLexicon userLexicon;
    private NeuralReranker neuralReranker;
    private volatile boolean loaded;

    public void setBigramLm(BigramLm lm) { this.bigramLm = lm; }
    public void setUserLexicon(UserLexicon ul) { this.userLexicon = ul; }
    public void setNeuralReranker(NeuralReranker rr) { this.neuralReranker = rr; }
    public int patternCount() { return phraseMap.size(); }
    public boolean isLoaded() { return loaded || (bigramLm != null && bigramLm.isLoaded()); }

    public synchronized void load(InputStream in) throws IOException {
        phraseMap.clear();
        int maxLen = 4;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, UTF8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int tab = line.indexOf('\t');
                if (tab <= 0 || tab >= line.length() - 1) continue;
                String trigger = line.substring(0, tab).trim();
                String[] items = line.substring(tab + 1).split("\\|");
                List<String> list = new ArrayList<String>(items.length);
                for (String item : items) {
                    String w = item.trim();
                    if (!w.isEmpty() && !list.contains(w)) list.add(w);
                }
                if (!trigger.isEmpty() && !list.isEmpty()) {
                    phraseMap.put(trigger, list);
                    if (trigger.length() > maxLen) {
                        maxLen = Math.min(MAX_TRIGGER_CAP, trigger.length());
                    }
                }
            }
        }
        maxPatternLen = maxLen;
        loaded = true;
    }

    /**
     * Predicts likely next words/phrases given committed editor text before cursor
     * and the most recently committed word. Returns empty list for non-Han/empty
     * or terminal-punctuation-ended context. Handles trailing Chinese/ASCII commas
     * cleanly by matching the preceding Han clause and stripping leading commas.
     */
    public List<String> predict(String contextText, String lastCommittedWord, int max, boolean useNeural) {
        if (max <= 0) return Collections.emptyList();
        boolean afterComma = endsWithComma(contextText);
        String ctx = afterComma
                ? extractTrailingHanBeforeComma(contextText)
                : extractTrailingHanContext(contextText);
        String last = extractTrailingHanContext(lastCommittedWord);
        if (ctx.isEmpty() && !afterComma) ctx = last;
        if (ctx.isEmpty()) return Collections.emptyList();

        // Candidate -> base prior score (higher = stronger prior)
        final LinkedHashMap<String, Double> priors = new LinkedHashMap<String, Double>();

        // 1. Personal UserLexicon bigrams (highest priority for user's own phrasing; skip after comma)
        if (!afterComma && userLexicon != null) {
            String key = !last.isEmpty() ? last : tailOf(ctx, Math.min(2, ctx.length()));
            List<String> ub = userLexicon.topNextWords(key, 4);
            for (int i = 0; i < ub.size(); i++) {
                putMax(priors, ub.get(i), 3.1 - i * 0.18);
            }
            if (!last.isEmpty() && last.length() > 2) {
                String tail2 = tailOf(ctx, 2);
                if (!tail2.equals(last)) {
                    List<String> ub2 = userLexicon.topNextWords(tail2, 2);
                    for (int i = 0; i < ub2.size(); i++) {
                        putMax(priors, ub2.get(i), 2.3 - i * 0.18);
                    }
                }
            }
        }

        // 2. Curated offline continuation table (longest suffix first, up to 8–10 chars)
        int maxTriggerLen = Math.min(maxPatternLen, ctx.length());
        int specificMatches = 0;
        int matchedTriggerLen = 0;
        boolean suppressedPhrase = false;
        for (int len = maxTriggerLen; len >= 1; len--) {
            String suffix = ctx.substring(ctx.length() - len);
            List<String> hits = phraseMap.get(suffix);
            if (hits == null || hits.isEmpty()) continue;
            if (isSuppressedPhraseTrigger(ctx, suffix)) {
                suppressedPhrase = true;
                break;
            }
            // Specific multi-char triggers (e.g. "回家的时候", "我真的", "早上好") outrank generic suffixes.
            double base = len >= 5 ? 2.90 : (len >= 3 ? 2.55 : (len == 2 ? 1.65 : 0.95));
            // If we already matched a rich multi-char trigger, avoid flooding with 1-char fallbacks
            if (len == 1 && (specificMatches >= 4 || afterComma)) break;
            int addedHere = 0;
            for (int i = 0; i < hits.size(); i++) {
                String cand = adaptCandidate(hits.get(i), afterComma);
                if (cand == null) continue;
                double sc = base - i * 0.04;
                if (putMax(priors, cand, sc)) {
                    addedHere++;
                    if (len >= 2) specificMatches++;
                }
            }
            if (addedHere > 0 && matchedTriggerLen == 0) matchedTriggerLen = len;
            // Longest specific 3+ char match defines the intended continuation; don't dilute with shorter suffixes.
            if (len >= 3 && addedHere > 0) break;
            if (len >= 2 && specificMatches >= 8) break;
        }

        // 3. Zero-SA 500k BigramLm outgoing transitions (broad 63k-word coverage; skip after comma)
        if (!afterComma && !suppressedPhrase && bigramLm != null && bigramLm.isLoaded()) {
            List<String> bgKeys = new ArrayList<String>(4);
            if (!last.isEmpty()) bgKeys.add(last);
            for (int len = Math.min(4, ctx.length()); len >= 1; len--) {
                String s = ctx.substring(ctx.length() - len);
                if (!bgKeys.contains(s)) bgKeys.add(s);
            }
            int bgAdded = 0;
            for (String key : bgKeys) {
                List<String> succs = bigramLm.topSuccessors(key, 16);
                if (succs.isEmpty()) continue;
                double base = key.length() >= 2 ? 1.15 : 0.70;
                for (int i = 0; i < succs.size(); i++) {
                    String w = succs.get(i);
                    if (ctx.endsWith(w)) continue;
                    // When a rich multi-char conversational trigger already matched,
                    // avoid crowding out oral phrases with 1-char generic Bigram fillers.
                    if (specificMatches >= 4 && w.length() == 1) continue;
                    if (putMax(priors, w, base - i * 0.05)) bgAdded++;
                }
                if (key.length() >= 2 && bgAdded >= 10) break;
                if (bgAdded >= 16) break;
            }
        }

        if (userLexicon != null && userLexicon.hasDeletedWords() && !priors.isEmpty()) {
            java.util.Iterator<String> it = priors.keySet().iterator();
            while (it.hasNext()) {
                String cand = it.next();
                String clean = stripLeadingPunct(cand);
                if (userLexicon.isDeleted(cand) || (!clean.isEmpty() && userLexicon.isDeleted(clean))) {
                    it.remove();
                }
            }
        }
        if (priors.isEmpty()) return Collections.emptyList();

        // Sort pool by base prior descending
        List<String> pool = new ArrayList<String>(priors.keySet());
        Collections.sort(pool, new Comparator<String>() {
            @Override public int compare(String a, String b) {
                return Double.compare(priors.get(b), priors.get(a));
            }
        });

        // 4. Context-aware 4M neural LM reranking on top-K candidates (~2-4 ms on ARM NEON)
        String nnCtx = afterComma ? ctx + "，" : ctx;
        if (useNeural && neuralReranker != null && neuralReranker.isLoaded() && pool.size() > 1) {
            boolean largeModel = neuralReranker.isLargeModel();
            int k = Math.min(largeModel ? RERANK_POOL_PRO : RERANK_POOL, pool.size());
            long budgetMs = largeModel ? RERANK_BUDGET_MS_PRO : RERANK_BUDGET_MS;
            List<String> top = pool.subList(0, k);
            long tStart = System.nanoTime();
            double[] nn = neuralReranker.scoreBatch(nnCtx, top, budgetMs);
            if (nn != null) {
                // When earlier sentence context precedes the matched trigger (e.g. "一天没吃饭了我真的"
                // or "对不起我真的"), compute Conditional PMI = log P(w | fullCtx) - log P(w | trigger)
                // against the matched trigger itself (instead of empty "") so trigger-local clichés
                // (e.g. "我真的" -> "很喜欢/很开心") cancel out and only the earlier sentence semantics
                // lift context-specific continuations ("饿了", "错了", "不是故意的").
                double[] nnPrior = null;
                boolean hasExtraPrefix = ctx.length() >= 5 && ctx.length() >= matchedTriggerLen + 2;
                if (hasExtraPrefix && !afterComma) {
                    long elapsedMs = (System.nanoTime() - tStart) / 1_000_000L;
                    long remMs = Math.max(largeModel ? 8L : 4L, budgetMs - elapsedMs);
                    String priorCtx = (matchedTriggerLen > 0 && matchedTriggerLen < ctx.length())
                            ? ctx.substring(ctx.length() - matchedTriggerLen)
                            : "";
                    nnPrior = neuralReranker.scoreBatch(priorCtx, top, remMs);
                }

                double[] norm = new double[k];
                double mean = 0.0;
                int valid = 0;
                for (int i = 0; i < k; i++) {
                    if (!Double.isNaN(nn[i])) {
                        // Length-normalized log-likelihood so 2-6 char oral phrases
                        // compete fairly with 1-char words.
                        norm[i] = nn[i] / Math.pow(Math.max(1, top.get(i).length()), 0.72);
                        mean += norm[i];
                        valid++;
                    } else {
                        norm[i] = Double.NaN;
                    }
                }
                if (valid > 0) {
                    mean /= valid;
                    final double[] fused = new double[k];
                    Integer[] order = new Integer[k];
                    double deltaWeight = 0.16;
                    for (int i = 0; i < k; i++) {
                        order[i] = i;
                        double delta = Double.isNaN(norm[i]) ? -1.5
                                : Math.max(-2.5, Math.min(2.5, norm[i] - mean));
                        double pmiBoost = 0.0;
                        if (nnPrior != null && !Double.isNaN(nn[i]) && !Double.isNaN(nnPrior[i])) {
                            double pmi = (nn[i] - nnPrior[i]) / Math.pow(Math.max(1, top.get(i).length()), 0.55);
                            pmiBoost = 0.90 * Math.max(-5.0, Math.min(5.0, pmi));
                        }
                        fused[i] = priors.get(top.get(i)) + deltaWeight * delta + pmiBoost;
                    }
                    Arrays.sort(order, new Comparator<Integer>() {
                        @Override public int compare(Integer a, Integer b) {
                            int d = Double.compare(fused[b], fused[a]);
                            return d != 0 ? d : Integer.compare(a, b);
                        }
                    });
                    List<String> reranked = new ArrayList<String>(Math.min(max, pool.size()));
                    for (int i = 0; i < k && reranked.size() < max; i++) {
                        reranked.add(top.get(order[i]));
                    }
                    for (int i = k; i < pool.size() && reranked.size() < max; i++) {
                        reranked.add(pool.get(i));
                    }
                    return reranked;
                }
            }
        }

        return pool.size() > max ? new ArrayList<String>(pool.subList(0, max)) : pool;
    }

    /** Adapts a candidate for trailing-comma contexts (strips leading comma, skips bare modal suffixes). */
    private static String adaptCandidate(String cand, boolean afterComma) {
        if (cand == null || cand.isEmpty()) return null;
        if (!afterComma) return cand;
        if (cand.charAt(0) == '，' || cand.charAt(0) == ',') {
            String stripped = cand.substring(1).trim();
            return stripped.isEmpty() ? null : stripped;
        }
        // After a comma (e.g. "早上好，"), bare modal suffixes like "呀/啦/吗/了/吧" are ungrammatical.
        if (cand.length() == 1 && isModalParticle(cand.charAt(0))) return null;
        return cand;
    }

    private static boolean isModalParticle(char c) {
        return c == '呀' || c == '啦' || c == '吗' || c == '了' || c == '吧'
                || c == '啊' || c == '呢' || c == '的' || c == '哦' || c == '嘛';
    }

    /** Suppresses false phrase-table matches under negation/meta-speech or suffix collisions. */
    private static boolean isSuppressedPhraseTrigger(String ctx, String suffix) {
        int prefixLen = ctx.length() - suffix.length();
        if (prefixLen <= 0) return false;
        String prefix = ctx.substring(0, prefixLen);
        for (String neg : NEGATION_PREFIXES) {
            if (prefix.endsWith(neg)) return true;
        }
        // Avoid "这份报告是真的" matching "真的 -> 吗/很好/不错"
        if ("真的".equals(suffix) && prefix.endsWith("是")) return true;
        return false;
    }

    /** Strips leading Chinese/ASCII comma when storing a committed prediction in UserLexicon. */
    static String stripLeadingPunct(String word) {
        if (word == null) return "";
        int i = 0;
        while (i < word.length() && (word.charAt(i) == '，' || word.charAt(i) == ',' || word.charAt(i) == ' ')) {
            i++;
        }
        return word.substring(i);
    }

    private static boolean endsWithComma(String text) {
        if (text == null || text.isEmpty()) return false;
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == ' ') end--;
        if (end == 0) return false;
        char c = text.charAt(end - 1);
        return c == '，' || c == ',';
    }

    private static String extractTrailingHanBeforeComma(String text) {
        if (text == null || text.isEmpty()) return "";
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == ' ') end--;
        if (end == 0) return "";
        char c = text.charAt(end - 1);
        if (c != '，' && c != ',') return "";
        return extractTrailingHanContext(text.substring(0, end - 1));
    }

    private static boolean putMax(Map<String, Double> map, String word, double score) {
        if (word == null || word.isEmpty()) return false;
        Double old = map.get(word);
        if (old == null) {
            map.put(word, score);
            return true;
        }
        if (score > old) map.put(word, score);
        return false;
    }

    private static String tailOf(String s, int len) {
        return s.length() <= len ? s : s.substring(s.length() - len);
    }

    /** Extracts the contiguous trailing Han clause (up to 24 chars), stopping at punctuation/whitespace. */
    static String extractTrailingHanContext(String text) {
        if (text == null || text.isEmpty()) return "";
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == ' ') end--;
        if (end == 0) return "";
        char last = text.charAt(end - 1);
        if (last < 0x4E00 || last > 0x9FFF) return "";
        int start = end - 1;
        while (start > 0 && end - start < 24) {
            char c = text.charAt(start - 1);
            if (c < 0x4E00 || c > 0x9FFF) break;
            start--;
        }
        return text.substring(start, end);
    }
}
