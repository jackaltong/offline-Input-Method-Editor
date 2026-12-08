package com.minime.ime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Offline decoder. Exact words and complete word paths share a score scale. */
public final class PinyinEngine {
    private static final int MAX_INPUT = 60;
    private static final int BEAM = 64;
    private static final int WORD_CHOICES = 16;
    // Corpus weights are frequency * 1e8. Each additional word needs the
    // corresponding log normalization to keep concatenated paths comparable.
    static final double WORD_PENALTY = Math.log(100000000.0);
    private static final double FUZZY_PENALTY = 3.0;
    private static final double FUZZY_RARE_EXTRA = 8.5;
    private static final double FUZZY_SENTENCE_PENALTY = 5.5;
    private static final double TYPO_PENALTY = 5.0;
    private static final String TRAILING_CLAUSE_FUNC = "与于之以而则亦但其虽若因且即乃遂仍尚既并或及将把被使令属非";
    private static final String LEADING_BOUND_PARTICLE = "们呢吧吗嘛呀哇呐";
    private static final String NOMINAL_HEAD_SUFFIXES = "证部室馆店厂局院站器单卡费书表群率壳员官师券票";
    private static final double INIT_CONSONANT_PENALTY = 2.2;
    private static final double INIT_DIGRAPH_PENALTY = 1.6;
    private static final double INIT_VOWEL_PENALTY = 4.2;
    private static final double SINGLE_INIT_EXTRA = 2.2;
    private static final int MIXED_MAX_SPAN = 20;
    private static final int MIXED_MAX_TOKENS = 6;
    private static final int MIXED_WORD_CHOICES = 20;
    private static final double UE_ALIAS_PENALTY = 0.15;
    private static final double QWERTY_TRANSPOSE_PENALTY = 2.8;
    private static final double QWERTY_DUP_DEL_PENALTY = 3.0;
    private static final double QWERTY_SUB_PENALTY = 3.8;
    private static final double QWERTY_EXTRA_DEL_PENALTY = 4.4;
    private static final double QWERTY_OMIT_INS_PENALTY = 4.6;
    private static final String[] QWERTY_NEIGHBOURS = {
            "qwsz", "vghn", "xdfv", "wersfx", "wrsd", "ertdgc", "rtyfhv",
            "tyugjb", "uojk", "yuikhbn", "uiojlm", "iopk", "njk", "bhjm",
            "ipkl", "ol", "wa", "etdf", "qweadz", "ryfg", "yihj",
            "cfgb", "qesa", "zsdc", "tugh", "asx"
    };
    private static final char[] QWERTY_OMIT_CHARS = {'a', 'e', 'i', 'o', 'u', 'n', 'g', 'h'};
    // Confidence measured on the same log-frequency scale, without word-length
    // bonus. Editorial fallback-8 collisions alone do not count as strong.
    private static final double GOOD_RESULT_SCORE = Math.log1p(32);
    private static final int EDIT_MIN_INPUT = 4, EDIT_MAX_INPUT = 40;
    private static final int RERANK_TOP_K = 16;
    private static final int RERANK_CTX_TOP_K = 20;
    private static final long RERANK_BUDGET_MS = 16L;
    private static final double RERANK_NN_WEIGHT = 0.65;
    private static final double RERANK_PMI_WEIGHT = 0.85;
    private static final double RERANK_CTX_DELTA_WEIGHT = 0.25;
    private final Dict dict;
    private UserLexicon userLexicon;
    private BigramLm bigramLm;
    private NeuralReranker neuralReranker;
    private String contextWord;
    private String contextText;
    private boolean landscape;
    private boolean correctionEnabled = true;
    private String lastTopKey;
    private boolean lastCleanFullMatch;
    private boolean lastTopSingleWord;
    private List<String> lastTopSyllables = Collections.emptyList();
    private final Map<String, String> lastKeys = new HashMap<>();
    private final java.util.Set<String> lastEdited = new java.util.HashSet<>();

    public PinyinEngine(Dict dict) { this.dict = dict; }
    public void setUserLexicon(UserLexicon lexicon) { userLexicon = lexicon; }
    public void setBigramLm(BigramLm lm) { bigramLm = lm; }
    public void setNeuralReranker(NeuralReranker reranker) { neuralReranker = reranker; }
    public void setContextWord(String word) { contextWord = (word == null || word.isEmpty()) ? null : word; }
    public void setContextText(String text) { contextText = (text == null || text.isEmpty()) ? null : text; }
    public void setLandscape(boolean isLandscape) { landscape = isLandscape; }
    public void setCorrectionEnabled(boolean enabled) { correctionEnabled = enabled; }
    public boolean isEditedCandidate(String word) { return word != null && lastEdited.contains(word); }

    public static String sanitize(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder();
        for (char c : raw.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            if (c == 'ü') c = 'v';
            if (c >= 'a' && c <= 'z' && out.length() < MAX_INPUT) out.append(c);
        }
        return out.toString();
    }

    public static String sanitizeDigits(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder();
        for (char c : raw.toCharArray()) {
            if (c >= '2' && c <= '9' && out.length() < MAX_INPUT) out.append(c);
        }
        return out.toString();
    }

    private double score(String word, int freq) {
        double base = Math.log1p(Math.max(0, freq));
        if (userLexicon == null) return base;
        int learned = userLexicon.count(word);
        if (word.codePointCount(0, word.length()) == 1) {
            int fromWords = userLexicon.charFromWordCount(word);
            double eff = Math.max(0, learned) + 0.45 * Math.max(0, fromWords);
            if (eff <= 0.0) return base;
            // Bounded relative boost keeps ultra-common top anchors (#1 里/的/是/与) intact,
            // while softly lifting user-used rarer characters (e.g. "昱" in "yu", or chars
            // appearing in user-committed words) into the Page 1–2 common band.
            double boosted = base + Math.min(Math.log(2.0), Math.log1p(eff) * 0.65);
            if (base < 8.6) {
                double softFloor = Math.min(8.6, 5.25 + Math.log1p(eff) * 1.50);
                if (softFloor > boosted) boosted = softFloor;
            }
            return boosted;
        }
        return base + Math.log1p(Math.max(0, learned)) * 1.5;
    }

    private Cand word(Dict.Entry e, double penalty) {
        return makeWord(e, penalty, 0);
    }

    Cand makeWord(Dict.Entry e, double penalty, int events) {
        return new Cand(e.word, e.key, score(e.word, e.freq)
                + 1.2 * (e.word.codePointCount(0, e.word.length()) - 1) - penalty,
                null, e, events);
    }

    /**
     * N-best paths, with a cost for each extra dictionary word. Keeping several
     * paths is essential for T9: an early ambiguous digit must not discard all
     * alternatives for the rest of the sentence.
     */
    private List<Cand> sentences(String input, int mode) {
        return sentences(input, mode, Collections.<String>emptyList());
    }

    private List<Cand> sentences(String input, int mode, List<String> locks) {
        return sentences(input, mode, locks, Collections.<Integer>emptyList());
    }

    double contextBonus(String firstWord) {
        if (contextWord == null || firstWord == null || firstWord.isEmpty()) return 0.0;
        double bonus = 0.0;
        if (bigramLm != null && bigramLm.isLoaded()) {
            bonus += bigramLm.contextBonus(contextWord, firstWord);
        }
        if (userLexicon != null) {
            bonus += userLexicon.userBigramBonus(contextWord, firstWord);
        }
        return bonus;
    }

    boolean hasExplicitTransition(String prevWord, String currWord) {
        if (prevWord == null || prevWord.isEmpty() || currWord == null || currWord.isEmpty()) return false;
        if (bigramLm != null && bigramLm.isLoaded() && bigramLm.hasExplicit(prevWord, currWord)
                && bigramLm.transitionBonus(prevWord, currWord) > 0.0) return true;
        return userLexicon != null && userLexicon.userBigramBonus(prevWord, currWord) > 0.0;
    }

    double transitionBonus(String prevWord, String currWord, boolean atEnd, String currKey) {
        if (prevWord == null || prevWord.isEmpty() || currWord == null || currWord.isEmpty()) return 0.0;
        double bonus = 0.0;
        boolean explicitHit = false;
        boolean positiveExplicit = false;
        if (bigramLm != null && bigramLm.isLoaded()) {
            explicitHit = bigramLm.hasExplicit(prevWord, currWord);
            double bgb = bigramLm.transitionBonus(prevWord, currWord);
            bonus += bgb;
            if (explicitHit && bgb > 0.0) positiveExplicit = true;
        }
        if (userLexicon != null) {
            double ub = userLexicon.userBigramBonus(prevWord, currWord);
            if (ub > 0.0) {
                explicitHit = true;
                positiveExplicit = true;
                bonus += ub;
            }
        }
        // Suppress nonsense leading bound particles or unattested standalone 1+2
        // conjunction/preposition fragments (e.g. 们+竞争, 但+深圳, 而+即可, 与+应征)
        // that otherwise starve out genuine 2+1 compounds (门禁+证, 单身+证, 耳机+壳, 育婴+证).
        if (!positiveExplicit && prevWord.length() == 1) {
            char pCh = prevWord.charAt(0);
            if (LEADING_BOUND_PARTICLE.indexOf(pCh) >= 0) {
                bonus -= 3.5;
            } else if (atEnd && currWord.length() >= 2 && TRAILING_CLAUSE_FUNC.indexOf(pCh) >= 0) {
                bonus -= 3.2;
            }
        }
        // Suppress nonsense trailing isolated vowel-syllable splits (e.g. 高大+哦 / 好哒+额
        // when the user mistyped dao->dae) and unattested trailing classical/pre-verbal
        // function chars (e.g. 工商局+与, 保安+正, 测试+不, 保安+是, 退款+但, 扫码+其,
        // 耳机+可, 方案+属) unless positively attested in bigrams.
        if (atEnd && !positiveExplicit) {
            if (!explicitHit && currKey != null && currKey.length() == 1
                    && (currKey.equals("e") || currKey.equals("a") || currKey.equals("o"))) {
                bonus -= 2.8;
            } else if (currWord.length() == 1) {
                char ch = currWord.charAt(0);
                if (TRAILING_CLAUSE_FUNC.indexOf(ch) >= 0) {
                    bonus -= 3.2;
                } else if (prevWord.length() >= 2) {
                    if (ch == '是') bonus -= 3.2;
                    else if (ch == '不') bonus -= 2.8;
                    else if (ch == '正' || ch == '可') bonus -= 2.4;
                }
            }
        }
        // Productive (2+ char) + 1 nominal head suffix prior (e.g. 保安+证, 无人机+证,
        // 测试+部, 保安+室, 退款+单, 扫码+器, 耳机+壳, 方案+书) so everyday unseen compounds
        // outrank incidental high-frequency homophones in both 26-key and T9.
        if (atEnd && prevWord.length() >= 2 && currWord.length() == 1
                && NOMINAL_HEAD_SUFFIXES.indexOf(currWord.charAt(0)) >= 0) {
            bonus += 1.2;
        }
        return bonus;
    }

    private List<Cand> sentences(String input, int mode, List<String> locks, List<Integer> breaks) {
        return sentenceTable(input, mode, locks, breaks).get(input.length());
    }

    private List<List<Cand>> sentenceTable(String input, int mode, List<String> locks, List<Integer> breaks) {
        int n = input.length();
        List<List<Cand>> paths = new ArrayList<>(n + 1);
        for (int i = 0; i <= n; i++) paths.add(new ArrayList<Cand>());
        paths.get(0).add(new Cand("", "", 0, null, null));
        for (int end = 1; end <= n; end++) {
            List<Cand> choices = new ArrayList<>();
            int minStart = Math.max(0, end - 30);
            for (int start = minStart; start < end; start++) {
                if (paths.get(start).isEmpty()) continue;
                int spanLen = end - start;
                if (mode != Dict.MODE_FUZZY && !dict.hasKeyLength(spanLen)) continue;
                String sub = input.substring(start, end);
                int exactLimit = (mode == Dict.MODE_T9 && spanLen >= 4) ? 32 : 16;
                List<Dict.Entry> rawHits = (locks.isEmpty() && breaks.isEmpty())
                        ? dict.exactTop(sub, mode, exactLimit)
                        : dict.exact(sub, mode);
                if (rawHits.isEmpty()) continue;
                List<Cand> hits = new ArrayList<>(rawHits.size());
                for (Dict.Entry e : rawHits) {
                    if (allowed(e, start, locks, breaks)) hits.add(word(e, 0));
                }
                if (hits.isEmpty()) continue;
                Collections.sort(hits);
                int wordLimit = (mode == Dict.MODE_T9 && spanLen >= 4) ? 24 : WORD_CHOICES;
                for (int h = 0; h < Math.min(wordLimit, hits.size()); h++) {
                    Cand hit = hits.get(h);
                    for (Cand prev : paths.get(start)) {
                        double tb = start == 0
                                ? contextBonus(hit.word)
                                : transitionBonus(prev.lastWord, hit.word, end == n, hit.key);
                        int bg = prev.bigramHits + (start > 0 && hasExplicitTransition(prev.lastWord, hit.word) ? 1 : 0);
                        choices.add(new Cand(prev.word + hit.word, prev.key + hit.key,
                                prev.score + hit.score - (start == 0 ? 0 : WORD_PENALTY) + tb,
                                prev, hit.entry, 0, bg));
                    }
                }
            }
            int beamWidth = n <= 12 ? BEAM : (end == n ? 32 : 16);
            paths.set(end, ranked(choices, beamWidth));
        }
        return paths;
    }

    private void addTrailingPredictions(String input, int mode, List<String> locks, List<Integer> breaks,
                                        List<List<Cand>> basePaths, List<Cand> predictions) {
        int maxTail = (mode == Dict.MODE_FULL) ? Syllables.MAX_LEN * 2 : Syllables.MAX_LEN;
        String trailingInitial = trailingInitialLock(locks);
        int trailingInitStart = trailingInitial == null ? -1 : prefixLockLength(locks);
        for (int start = Math.max(0, input.length() - maxTail); start < input.length(); start++) {
            List<Cand> preceding = basePaths.get(start);
            if (preceding.isEmpty()) continue;
            String tail = input.substring(start);
            List<Dict.Entry> entries;
            if (mode == Dict.MODE_T9 && trailingInitial != null && start == trailingInitStart
                    && tail.equals(Syllables.code(trailingInitial))) {
                entries = new ArrayList<>();
                entries.addAll(dict.exactTop(trailingInitial, Dict.MODE_INITIALS, 16));
                entries.addAll(dict.prefix(trailingInitial, 16, Dict.MODE_FULL));
            } else {
                entries = dict.prefix(tail, !locks.isEmpty() ? 24 : 6, mode);
            }
            for (Dict.Entry e : entries) {
                if (!allowed(e, start, locks, breaks)) continue;
                String key = mode == Dict.MODE_T9 ? Dict.digitsOf(e.key)
                        : mode == Dict.MODE_FUZZY ? Dict.fuzzyKey(e.key) : e.key;
                int remaining = key.length() - tail.length();
                if (remaining <= 0) continue;
                Cand hit = word(e, remaining * 1.5);
                for (int i = 0; i < Math.min(3, preceding.size()); i++) {
                    Cand prev = preceding.get(i);
                    double tb = start == 0
                            ? contextBonus(hit.word)
                            : transitionBonus(prev.lastWord, hit.word, true, hit.key);
                    int bg = prev.bigramHits + (start > 0 && hasExplicitTransition(prev.lastWord, hit.word) ? 1 : 0);
                    predictions.add(new Cand(prev.word + hit.word, prev.key + hit.key,
                            prev.score + hit.score - (start == 0 ? 0 : WORD_PENALTY) + tb,
                            prev, e, 0, bg));
                }
            }
        }
    }

    private static String trailingInitialLock(List<String> locks) {
        if (locks == null || locks.isEmpty()) return null;
        String last = locks.get(locks.size() - 1);
        return (!Syllables.isSyllable(last) && Syllables.isInitial(last)) ? last : null;
    }

    private static int prefixLockLength(List<String> locks) {
        int sum = 0;
        for (int i = 0; i < locks.size() - 1; i++) sum += locks.get(i).length();
        return sum;
    }

    /**
     * 26-key mixed full-pinyin + initial-letter (jianpin) sentence DP table.
     * Supports pure jianpin ("sm" -> 什么, "bjdx" -> 北京大学), digraph initials
     * ("shf" -> 收费/是否/生活费, "zhg" -> 中国/这个), intra-word mixed ("zmban" -> 怎么办,
     * "jtian" -> 今天, "nih" -> 你好), and cross-word mixed sentences ("zmshoufei" -> 怎么收费).
     */
    private List<List<Cand>> mixedSentenceTable(String input, List<Integer> breaks) {
        int n = input.length();
        List<List<Cand>> paths = new ArrayList<>(n + 1);
        for (int i = 0; i <= n; i++) paths.add(new ArrayList<Cand>());
        paths.get(0).add(new Cand("", "", 0, null, null));
        List<String> noLocks = Collections.emptyList();
        for (int end = 1; end <= n; end++) {
            List<Cand> choices = new ArrayList<>();
            int minStart = Math.max(0, end - MIXED_MAX_SPAN);
            for (int start = minStart; start < end; start++) {
                if (paths.get(start).isEmpty()) continue;
                int spanLen = end - start;
                String sub = input.substring(start, end);
                List<Cand> hits = new ArrayList<>();
                boolean hasFullHits = false;
                if (dict.hasKeyLength(spanLen)) {
                    List<Dict.Entry> rawFull = breaks.isEmpty()
                            ? dict.exactTop(sub, Dict.MODE_FULL, 16)
                            : dict.exact(sub, Dict.MODE_FULL);
                    for (Dict.Entry e : rawFull) {
                        if (allowed(e, start, noLocks, breaks)) {
                            hits.add(word(e, 0));
                            hasFullHits = true;
                        }
                    }
                }
                if (userLexicon != null) {
                    for (Dict.Entry e : userLexicon.exact(sub, Dict.MODE_FULL)) {
                        if (allowed(e, start, noLocks, breaks)) {
                            hits.add(word(e, 0));
                            hasFullHits = true;
                        }
                    }
                }
                if (!hasFullHits || spanLen == 1) {
                    int spanLimit = spanLen == 1 ? 12 : (spanLen == 2 ? 24 : 16);
                    addMixedSpanHits(sub, start, breaks, spanLimit, hits);
                }
                if (hits.isEmpty()) continue;
                List<Cand> topHits = ranked(hits, MIXED_WORD_CHOICES);
                for (int h = 0; h < topHits.size(); h++) {
                    Cand hit = topHits.get(h);
                    for (Cand prev : paths.get(start)) {
                        double tb = start == 0
                                ? contextBonus(hit.word)
                                : transitionBonus(prev.lastWord, hit.word, end == n, hit.key);
                        int bg = prev.bigramHits + (start > 0 && hasExplicitTransition(prev.lastWord, hit.word) ? 1 : 0);
                        choices.add(new Cand(prev.word + hit.word, prev.key + hit.key,
                                prev.score + hit.score - (start == 0 ? 0 : WORD_PENALTY) + tb,
                                prev, hit.entry, 0, bg));
                    }
                }
            }
            int beamWidth = n <= 12 ? 48 : (end == n ? 32 : 16);
            paths.set(end, ranked(choices, beamWidth));
        }
        return paths;
    }

    private void addMixedSpanHits(String sub, int start, List<Integer> breaks, int limit, List<Cand> out) {
        int len = sub.length();
        if (len == 1) {
            char c = sub.charAt(0);
            if (!Syllables.isInitialChar(c)) return;
            double pen = (isVowelInitial(c) ? INIT_VOWEL_PENALTY : INIT_CONSONANT_PENALTY) + SINGLE_INIT_EXTRA;
            for (Dict.Entry e : dict.exactTop(sub, Dict.MODE_INITIALS, limit)) {
                out.add(word(e, pen));
            }
            if (userLexicon != null) {
                for (Dict.Entry e : userLexicon.exact(sub, Dict.MODE_INITIALS)) {
                    out.add(word(e, pen));
                }
            }
            return;
        }
        if (len > 18) return;
        List<MixedTokens> tokList = mixedTokenizations(sub, start, breaks, MIXED_MAX_TOKENS, 6);
        for (MixedTokens mt : tokList) {
            if (mt.abbrevCount == 0) continue;
            int tokLimit = mt.tokens.size() == 1 ? Math.min(limit, 10) : limit;
            double pen = mt.penalty + (mt.tokens.size() == 1 ? SINGLE_INIT_EXTRA : 0.0);
            for (Dict.Entry e : dict.matchMixed(mt.tokens, tokLimit)) {
                out.add(word(e, pen));
            }
            if (userLexicon != null) {
                for (Dict.Entry e : userLexicon.matchMixed(mt.tokens)) {
                    out.add(word(e, pen));
                }
            }
        }
    }

    private static boolean isVowelInitial(char c) {
        return c == 'a' || c == 'e' || c == 'o';
    }

    private static final class MixedTokens implements Comparable<MixedTokens> {
        final List<String> tokens;
        final double penalty;
        final int abbrevCount;
        MixedTokens(List<String> tokens, double penalty, int abbrevCount) {
            this.tokens = tokens;
            this.penalty = penalty;
            this.abbrevCount = abbrevCount;
        }
        @Override public int compareTo(MixedTokens o) {
            int d = Double.compare(penalty, o.penalty);
            return d != 0 ? d : Integer.compare(tokens.size(), o.tokens.size());
        }
    }

    private static List<MixedTokens> mixedTokenizations(String sub, int start, List<Integer> breaks,
                                                        int maxTokens, int limit) {
        List<MixedTokens> out = new ArrayList<>();
        double[] bestPen = {Double.POSITIVE_INFINITY};
        collectMixedTokens(sub, start, breaks, 0, maxTokens, 0.0, 0, new ArrayList<String>(), out, bestPen);
        if (out.size() <= 1) return out;
        Collections.sort(out);
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    private static void collectMixedTokens(String sub, int start, List<Integer> breaks, int pos,
                                           int maxTokens, double pen, int abbrev, List<String> path,
                                           List<MixedTokens> out, double[] bestPen) {
        int n = sub.length();
        if (out.size() >= 24 || pen > bestPen[0] + 5.0) return;
        if (pos == n) {
            if (pen < bestPen[0]) bestPen[0] = pen;
            out.add(new MixedTokens(new ArrayList<>(path), pen, abbrev));
            return;
        }
        int remTokens = maxTokens - path.size();
        int remChars = n - pos;
        if (remTokens <= 0 || remChars > remTokens * Syllables.MAX_LEN) return;
        // 1. Prefer complete pinyin syllables (len 6..2, zero abbreviation penalty)
        int maxLen = Math.min(Syllables.MAX_LEN, remChars);
        for (int l = maxLen; l >= 2; l--) {
            if (crossesBreak(start + pos, start + pos + l, breaks)) continue;
            String tok = sub.substring(pos, pos + l);
            if (Syllables.isSyllable(tok)) {
                path.add(tok);
                collectMixedTokens(sub, start, breaks, pos + l, maxTokens, pen, abbrev, path, out, bestPen);
                path.remove(path.size() - 1);
            }
        }
        // 2. Two-letter Mandarin digraph initials zh/ch/sh
        if (remChars >= 2 && !crossesBreak(start + pos, start + pos + 2, breaks)) {
            String dg = sub.substring(pos, pos + 2);
            if (Syllables.isDigraphInitial(dg)) {
                path.add(dg);
                collectMixedTokens(sub, start, breaks, pos + 2, maxTokens,
                        pen + INIT_DIGRAPH_PENALTY, abbrev + 1, path, out, bestPen);
                path.remove(path.size() - 1);
            }
        }
        // 3. Single-letter initial (a..z except i, u, v)
        char c = sub.charAt(pos);
        if (Syllables.isInitialChar(c)) {
            double p = isVowelInitial(c) ? INIT_VOWEL_PENALTY : INIT_CONSONANT_PENALTY;
            path.add(sub.substring(pos, pos + 1));
            collectMixedTokens(sub, start, breaks, pos + 1, maxTokens, pen + p, abbrev + 1, path, out, bestPen);
            path.remove(path.size() - 1);
        }
    }

    private static boolean crossesBreak(int segStart, int segEnd, List<Integer> breaks) {
        if (breaks == null || breaks.isEmpty()) return false;
        for (int b : breaks) {
            if (b > segStart && b < segEnd) return true;
        }
        return false;
    }

    public String bestSentence(String input, int mode) {
        if (input == null || input.isEmpty() || !dict.isLoaded()) return null;
        input = mode == Dict.MODE_T9 ? sanitizeDigits(input) : sanitize(input);
        List<Cand> paths = sentences(input, mode);
        return paths.isEmpty() ? null : paths.get(0).word;
    }

    public List<String> candidates(String input, int max) {
        return candidates(input, max, Dict.MODE_FULL);
    }

    public List<String> candidates(String input, int max, int mode) {
        return candidates(input, max, mode, Collections.<String>emptyList());
    }

    /** Locked syllables cover a prefix; each is a user-selected reading/boundary. */
    public List<String> candidates(String input, int max, int mode, List<String> locks) {
        return candidates(input, max, mode, locks, Collections.<Integer>emptyList());
    }

    public List<String> candidates(String input, int max, int mode, List<String> locks, List<Integer> breaks) {
        return candidates(input, max, mode, locks, breaks, null);
    }

    public List<String> candidates(String input, int max, int mode, List<String> locks,
                                   List<Integer> breaks, List<T9Corrector.Tap> taps) {
        lastTopKey = null;
        lastCleanFullMatch = false;
        lastTopSingleWord = false;
        lastKeys.clear();
        lastEdited.clear();
        lastTopSyllables = Collections.emptyList();
        List<String> out = new ArrayList<>();
        if (max <= 0 || !dict.isLoaded()) return out;
        max = Math.min(max, 200);
        input = mode == Dict.MODE_T9 ? sanitizeDigits(input) : sanitize(input);
        if (input.isEmpty()) return out;
        if (taps != null && taps.size() != input.length()) taps = null;

        List<Cand> clean = new ArrayList<>();
        List<Dict.Entry> exactEntries = dict.exact(input, mode);
        List<Dict.Entry> allowedExact = locks.isEmpty() && breaks.isEmpty() ? exactEntries : new ArrayList<Dict.Entry>();
        for (Dict.Entry e : exactEntries) {
            if (allowed(e, 0, locks, breaks)) {
                clean.add(word(e, -contextBonus(e.word)));
                if (allowedExact != exactEntries) allowedExact.add(e);
            }
        }
        if (userLexicon != null) {
            for (Dict.Entry e : userLexicon.exact(input, mode)) {
                if (allowed(e, 0, locks, breaks)) clean.add(word(e, -contextBonus(e.word)));
            }
        }
        List<List<Cand>> sentPaths = sentenceTable(input, mode, locks, breaks);
        clean.addAll(sentPaths.get(input.length()));
        // Compatibility alias: users commonly type "lue"/"nue" for "lve"/"nve" (略/虐/忽略/战略/虐待).
        if (mode == Dict.MODE_FULL && (input.indexOf("lue") >= 0 || input.indexOf("nue") >= 0)) {
            String ueAlt = input.replace("lue", "lve").replace("nue", "nve");
            for (Dict.Entry e : dict.exact(ueAlt, Dict.MODE_FULL)) {
                if (allowed(e, 0, locks, breaks)) {
                    clean.add(word(e, UE_ALIAS_PENALTY - contextBonus(e.word)));
                    if (allowedExact != exactEntries) allowedExact.add(e);
                }
            }
            if (userLexicon != null) {
                for (Dict.Entry e : userLexicon.exact(ueAlt, Dict.MODE_FULL)) {
                    if (allowed(e, 0, locks, breaks)) {
                        clean.add(word(e, UE_ALIAS_PENALTY - contextBonus(e.word)));
                    }
                }
            }
            for (Cand c : sentences(ueAlt, Dict.MODE_FULL, locks, breaks)) {
                clean.add(new Cand(c.word, c.key, c.score - UE_ALIAS_PENALTY, c, null));
            }
        }
        boolean nonSyllableOnly = onlyNonSyllableSingleClean(clean, exactEntries);
        boolean cleanFullValid = !clean.isEmpty() && !nonSyllableOnly;
        lastCleanFullMatch = cleanFullValid;
        List<Cand> pool = new ArrayList<>(clean);
        List<Cand> t9Corrections = new ArrayList<>();
        if (correctionEnabled && locks.isEmpty() && breaks.isEmpty() && mode == Dict.MODE_FULL && input.length() >= 2) {
            String fuzzy = Dict.fuzzyKey(input);
            for (Dict.Entry e : dict.exact(fuzzy, Dict.MODE_FUZZY)) {
                if (input.equals(e.key)) continue;
                // Rare fuzzy atomic entries (e.g. 保安镇 freq=4 on "baoanzheng", 伊世珍 freq=2
                // on "yishizheng") must not hijack valid literal parses just by avoiding WORD_PENALTY.
                double fPen = FUZZY_PENALTY + (cleanFullValid && e.freq < 32 ? FUZZY_RARE_EXTRA : 0.0);
                pool.add(makeWord(e, fPen, 1));
            }
            double sentFuzzyPen = cleanFullValid ? FUZZY_SENTENCE_PENALTY : FUZZY_PENALTY;
            for (Cand c : sentences(fuzzy, Dict.MODE_FUZZY)) {
                if (c.segCount <= 1 || input.equals(c.key)) continue;
                pool.add(new Cand(c.word, c.key, c.score - sentFuzzyPen, c, null, 1, c.bigramHits));
            }
        }
        List<Cand> predictions = new ArrayList<>();
        String trailingInitial = mode == Dict.MODE_T9 ? trailingInitialLock(locks) : null;
        boolean exactTrailingInitial = trailingInitial != null
                && prefixLockLength(locks) + trailingInitial.length() == input.length();
        if (exactTrailingInitial) {
            // When the user explicitly locked a trailing initial (e.g. "22646" + ["bang","m"]
            // or "22642" + ["bang","b"]), discard non-syllable 1-letter interjection noise
            // (e.g. "m"->姆/呣, "n"->嗯) and directly surface matching dictionary compounds
            // (帮忙, 棒棒, 帮帮, 帮办, 棒冰) via the initials index.
            if (nonSyllableOnly) {
                clean.clear();
                pool.clear();
            }
            if (breaks.isEmpty()) {
                for (Dict.Entry e : dict.matchMixed(locks, 60)) {
                    pool.add(word(e, -contextBonus(e.word)));
                }
                if (userLexicon != null) {
                    for (Dict.Entry e : userLexicon.matchMixed(locks)) {
                        pool.add(word(e, -contextBonus(e.word)));
                    }
                }
            }
        }
        boolean usedMixedJianpin = false;
        boolean hasMixedComplete = false;
        boolean allowMixedFull = mode == Dict.MODE_FULL && locks.isEmpty() && input.length() >= 2
                && !cleanFullValid;
        if (clean.isEmpty() || allowMixedFull) {
            if (clean.isEmpty()) {
                // Reuse already-computed prefix paths from sentPaths instead of re-running
                // sentences() up to 6 times on every partial-syllable keystroke.
                addTrailingPredictions(input, mode, locks, breaks, sentPaths, predictions);
            }
            if (allowMixedFull) {
                List<List<Cand>> mixedPaths = mixedSentenceTable(input, breaks);
                List<Cand> mixedComplete = mixedPaths.get(input.length());
                int beforePreds = predictions.size();
                addTrailingPredictions(input, mode, locks, breaks, mixedPaths, predictions);
                if (!mixedComplete.isEmpty()) {
                    usedMixedJianpin = true;
                    hasMixedComplete = true;
                    pool.addAll(mixedComplete);
                    // Let direct prefix completions (e.g. "so" -> 送/搜, "beij" -> 北京,
                    // "zmshoufe" -> 怎么收费) compete directly by score alongside jianpin words.
                    if (!predictions.isEmpty()) pool.addAll(predictions);
                } else if (predictions.size() > beforePreds) {
                    usedMixedJianpin = true;
                }
                if (correctionEnabled && breaks.isEmpty() && input.length() >= 4 && input.length() <= 24) {
                    addQwertyCorrections(input, false, pool);
                }
            }
        }
        // Also recover fast-typing transpositions / accidental doubled letters when the
        // input happened to split into an incoherent 3+ segment full-pinyin salad
        // (e.g. "xinazai" -> 希腊在 instead of 现在, "nihaao" -> 你哈奥 instead of 你好).
        if (correctionEnabled && mode == Dict.MODE_FULL && locks.isEmpty() && breaks.isEmpty()
                && cleanFullValid && !hasStrongExactWord(allowedExact)
                && input.length() >= 5 && input.length() <= 16) {
            addQwertyCorrections(input, true, pool);
        }
        if (correctionEnabled && breaks.isEmpty() && mode == Dict.MODE_T9 && !exactTrailingInitial
                && input.length() >= 3 && input.length() <= EDIT_MAX_INPUT) {
            boolean userExact = userLexicon != null && !userLexicon.exact(input, mode).isEmpty();
            if (!userExact) {
                boolean allowIndel = input.length() >= EDIT_MIN_INPUT && !hasStrongExactWord(allowedExact);
                long corrBudgetMs = (clean.isEmpty() && predictions.isEmpty()) ? 24L : 14L;
                // 1. Lock-prefix-aware syllable-lattice + word-beam decoder.
                //    For very long streams (> 28 keys) that already parse cleanly or are simply
                //    mid-syllable (predictions non-empty), skip full-prefix typo DFS so long
                //    continuous typing stays responsive.
                if (input.length() <= 28 || (clean.isEmpty() && predictions.isEmpty())) {
                    t9Corrections.addAll(T9Corrector.decode(input, dict, this, taps, allowIndel,
                            userLexicon, landscape, locks, corrBudgetMs));
                }
                // 2. Fast O(n) single-edit whole-entry fallback (only edits unlocked positions >= lockLen).
                addSingleEditT9(input, taps, allowIndel, locks, t9Corrections);
                if (userLexicon != null && !t9Corrections.isEmpty()) {
                    List<Cand> adjusted = new ArrayList<>(t9Corrections.size());
                    for (Cand c : t9Corrections) {
                        double rj = userLexicon.rejectionPenalty(input, c.word);
                        if (rj > 0.0) {
                            adjusted.add(new Cand(c.word, c.key, c.score - rj, c.previous, c.entry, c.events));
                        } else {
                            adjusted.add(c);
                        }
                    }
                    t9Corrections = adjusted;
                }
                pool.addAll(t9Corrections);
            }
        }
        List<Cand> result = new ArrayList<>();
        // Explicit phrase choices retain immediate recall, including phrases
        // committed character by character. Single characters instead compete
        // by corpus frequency with a bounded learning boost; prepending every
        // previously selected character can bury common ones several pages deep.
        boolean userPhrasePinned = false;
        if (userLexicon != null) {
            for (Dict.Entry e : userLexicon.exact(input, mode)) {
                if (e.word.codePointCount(0, e.word.length()) > 1
                        && allowed(e, 0, locks, breaks) && !contains(result, e.word)) {
                    result.add(word(e, 0));
                    userPhrasePinned = true;
                }
                if (result.size() >= max) break;
            }
            if (result.isEmpty() && mode == Dict.MODE_FULL && locks.isEmpty()
                    && clean.isEmpty() && input.length() >= 2 && !Syllables.isSyllablePrefix(input)) {
                for (Dict.Entry e : userLexicon.exact(input, Dict.MODE_INITIALS)) {
                    if (e.word.codePointCount(0, e.word.length()) > 1 && !contains(result, e.word)) {
                        result.add(word(e, 0));
                        userPhrasePinned = true;
                    }
                    if (result.size() >= max) break;
                }
            }
        }
        if (mode == Dict.MODE_T9 && !t9Corrections.isEmpty() && result.isEmpty()) {
            // Confidence-gated T9 assembly: literal parses and active prefix
            // completions hold #1 unless a correction clears the margin.
            List<Cand> cleanRanked = ranked(clean, max);
            List<Cand> corrRanked = ranked(t9Corrections, max);
            List<Cand> predRanked = ranked(predictions, max);
            double margin = T9Corrector.margin(input.length());
            if (!cleanRanked.isEmpty()) {
                Cand topC = cleanRanked.get(0);
                Cand topE = corrRanked.isEmpty() ? null : corrRanked.get(0);
                if (topE != null && topE.score > topC.score + margin) {
                    result.add(topE);
                    if (max > 1 && !contains(result, topC.word)) result.add(topC);
                } else {
                    result.add(topC);
                    if (max > 1 && topE != null && topE.score > topC.score && !contains(result, topE.word)) result.add(topE);
                }
                // When strong literal matches exist, only high-confidence corrections
                // (at most 2, within 3.2 nats of top literal) may occupy the first page.
                // When the user explicitly locked a sidebar pinyin prefix (!locks.isEmpty())
                // and strong exact words exist, reserve the first page for literal matches
                // so typo guesses (e.g. 香港/相当) never displace exact words (e.g. 襄樊/肠镜).
                boolean strongExact = hasStrongExactWord(allowedExact);
                int corrCap = (!locks.isEmpty() && strongExact) ? 0 : (strongExact ? 2 : 6);
                double corrFloor = strongExact ? topC.score - 3.2 : Double.NEGATIVE_INFINITY;
                int corrAdded = 0;
                for (Cand r : result) if (r.events > 0) corrAdded++;
                for (Cand c : ranked(pool, max * 2)) {
                    if (result.size() >= max) break;
                    if (c.events > 0 && result.size() < 12 && (corrAdded >= corrCap || c.score < corrFloor)) continue;
                    if (!contains(result, c.word)) {
                        result.add(c);
                        if (c.events > 0) corrAdded++;
                    }
                }
                if (result.size() < max) {
                    for (Cand c : corrRanked) {
                        if (result.size() >= max) break;
                        if (!contains(result, c.word)) result.add(c);
                    }
                }
            } else if (!predRanked.isEmpty()) {
                Cand topP = predRanked.get(0);
                Cand topE = corrRanked.isEmpty() ? null : corrRanked.get(0);
                if (topE != null && topE.score > topP.score + 1.0) {
                    result.add(topE);
                    if (max > 1 && !contains(result, topP.word)) result.add(topP);
                } else {
                    result.add(topP);
                    if (max > 1 && topE != null && !contains(result, topE.word)) result.add(topE);
                }
                List<Cand> merged = new ArrayList<>(corrRanked.size() + predRanked.size());
                merged.addAll(corrRanked);
                merged.addAll(predRanked);
                for (Cand c : ranked(merged, max * 2)) {
                    if (result.size() >= max) break;
                    if (!contains(result, c.word)) result.add(c);
                }
            } else {
                for (Cand c : corrRanked) {
                    if (result.size() >= max) break;
                    if (!contains(result, c.word)) result.add(c);
                }
            }
        } else {
            for (Cand c : ranked(pool, max)) {
                if (result.size() >= max) break;
                if (!contains(result, c.word)) result.add(c);
            }
            // Preserve at least the best literal interpretation even under a
            // heavily learned correction. Users must always be able to select it.
            List<Cand> cleanBest = ranked(clean, 1);
            if (max > 1 && !cleanBest.isEmpty() && !contains(result, cleanBest.get(0).word)) {
                if (result.size() == max) result.remove(result.size() - 1);
                result.add(cleanBest.get(0));
            }
            for (Cand c : ranked(predictions, max)) {
                if (result.size() >= max) break;
                if (!contains(result, c.word)) result.add(c);
            }
        }
        if (result.size() < max) {
            int prefLim = locks.isEmpty() ? max * 2 : Math.max(max * 2, 160);
            for (Dict.Entry e : dict.prefix(input, prefLim, mode)) {
                if (!allowed(e, 0, locks, breaks)) continue;
                if (!contains(result, e.word)) result.add(word(e, 0));
                if (result.size() >= max) break;
            }
        }
        // Second-pass synchronous neural LM reranking (msime 4M, C/ARM-NEON <= 16ms):
        // Strictly gated to multi-word/long sentences or active chat context (>= 2 chars,
        // e.g. 降准 -> 降息) so standalone exact 2-3 char words and user-learned phrases never regress.
        double[] nnAfter = null;
        if (neuralReranker != null && neuralReranker.isLoaded() && correctionEnabled
                && !userPhrasePinned && breaks.isEmpty()
                && result.size() > 1 && (input.length() >= 4 || (hasMixedComplete && input.length() >= 3))) {
            boolean hasCtx = contextText != null && contextText.length() >= 2;
            boolean hasExactWord = !exactEntries.isEmpty();
            boolean longSentence = !result.isEmpty() && result.get(0).word.length() >= 4 && input.length() >= 10;
            boolean lockedLongSentence = !locks.isEmpty() && !hasExactWord && input.length() >= 8;
            boolean mixedJianpin = hasMixedComplete && (input.length() >= 3 || hasCtx);
            if (hasCtx || lockedLongSentence || mixedJianpin
                    || (locks.isEmpty() && ((!hasExactWord && input.length() >= 6) || longSentence))) {
                nnAfter = rerankTop(result, hasCtx, hasExactWord, input.length());
            }
        }
        boolean hasStrongExact = hasStrongExactWord(allowedExact);
        pruneIncoherentComposed(result, input.length(), nnAfter, hasStrongExact);
        if (!result.isEmpty()) {
            Cand top = result.get(0);
            lastTopKey = top.key;
            lastTopSingleWord = top.segCount <= 1;
            lastTopSyllables = top.syllables();
        }
        for (Cand c : result) {
            out.add(c.word);
            lastKeys.put(c.word, c.key);
            if (c.events > 0) lastEdited.add(c.word);
        }
        return out;
    }

    /**
     * Removes incoherent multi-word beam salads and mechanical single-character substitution
     * floods (e.g. 傻/沙/纱/砂/鲨/掐 + 情况, 麦/埋/脉 + 东西, 沙+儿+倪匡, 准备+爱+和+测)
     * across 3+ char composed candidates while preserving exact dictionary words, bigram-attested
     * collocations, neural-LM-fluent spoken sentences, and clean 2-word literal compounds
     * (e.g. 红烧+鳜鱼, 红烧+桂鱼).
     */
    private static void pruneIncoherentComposed(List<Cand> result, int inputLen, double[] nnScores,
                                                boolean hasStrongExact) {
        if (inputLen < 6 || result.size() <= 2) return;
        Cand best = result.get(0);
        // Compare composed (segCount >= 2, len >= 3) candidates ONLY against the best composed
        // candidate — never against a segCount == 1 atomic entry that avoids WORD_PENALTY
        // (-18.42), otherwise an obscure exact entry could distort composed score margins.
        double bestComposedScore = Double.NEGATIVE_INFINITY;
        int bestComposedSegs = Integer.MAX_VALUE;
        int bestComposedMaxSingle = Integer.MAX_VALUE;
        boolean hasBigramComposed = false;
        for (Cand c : result) {
            if (c.segCount >= 2 && c.word.length() >= 3) {
                if (c.score > bestComposedScore) bestComposedScore = c.score;
                if (c.segCount < bestComposedSegs) bestComposedSegs = c.segCount;
                if (c.maxSingleRun < bestComposedMaxSingle) bestComposedMaxSingle = c.maxSingleRun;
                if (c.bigramHits >= c.segCount - 1) hasBigramComposed = true;
            }
        }
        double bestNn = Double.NEGATIVE_INFINITY;
        if (nnScores != null) {
            int checkLim = Math.min(3, nnScores.length);
            for (int i = 0; i < checkLim; i++) {
                if (!Double.isNaN(nnScores[i]) && nnScores[i] > bestNn) bestNn = nnScores[i];
            }
        }
        int maxComposed = hasStrongExact ? 3 : (inputLen >= 10 ? 10 : 6);
        int maxUnattested = hasStrongExact ? 1 : (inputLen >= 10 ? 6 : 3);
        List<Cand> kept = new ArrayList<Cand>(Math.min(result.size(), maxComposed + 6));
        Map<String, Integer> unattestedAnchorCount = new HashMap<String, Integer>();
        Map<String, Integer> unattestedLead1Count = new HashMap<String, Integer>();
        kept.add(best);
        int keptComposed = (best.segCount >= 2 && best.word.length() >= 3) ? 1 : 0;
        int keptUnattested = (keptComposed == 1 && best.bigramHits < best.segCount - 1) ? 1 : 0;
        if (keptUnattested == 1 && best.word.length() == 3) {
            String anchor = anchorTwoChar(best);
            if (anchor != null) unattestedAnchorCount.put(anchor, 1);
            String lead1 = leadOneChar(best);
            if (lead1 != null) unattestedLead1Count.put(lead1, 1);
        }
        for (int i = 1; i < result.size(); i++) {
            Cand c = result.get(i);
            // Never prune exact dictionary words (segCount <= 1) or short 1-2 char candidates.
            if (c.segCount < 2 || c.word.length() < 3) {
                kept.add(c);
                continue;
            }
            // Require every internal word boundary to be bigram-attested so a 3-segment salad
            // with one incidental pair (e.g. 死->啊 + 情况, 吃->过 + 或) never counts as attested.
            boolean attested = c.bigramHits >= c.segCount - 1;
            boolean hasNn = nnScores != null && i < nnScores.length
                    && !Double.isNaN(nnScores[i]) && bestNn > Double.NEGATIVE_INFINITY;
            // Never over-prune a candidate that the neural LM judges fluent (within 5.0 nats of top),
            // since natural spoken Chinese sentences often chain 2-3 single-char function words
            // (e.g. 你+又+不+知道, 我+再+想想吧, 这+不+挺好的吗).
            boolean nnFluent = hasNn && nnScores[i] >= bestNn - 5.0;
            boolean cleanTwoWordLiteral = (c.segCount == 2 && c.maxSingleRun == 0 && c.events == 0);

            int effectiveMax = (attested || nnFluent) ? Math.max(maxComposed, 10) : maxComposed;
            if (keptComposed >= effectiveMax) continue;

            // 0. Strong exact dictionary word already covers the full input (e.g. 吃火锅, 买东西, 啥意思):
            //    suppress mechanical composed salads and edited composed guesses behind it.
            if (hasStrongExact) {
                if (c.events > 0 && !(attested && nnFluent)) continue;
                if (!attested && !nnFluent) {
                    if (!cleanTwoWordLiteral) continue;
                    if (keptUnattested >= 1) continue;
                    if (hasNn && nnScores[i] < bestNn - 9.5) continue;
                    if (bestComposedScore > Double.NEGATIVE_INFINITY && c.score < bestComposedScore - 4.0) continue;
                }
            }

            // 1. 3-char mechanical single-char substitution flood (e.g. 傻/沙/纱/砂/鲨/掐 + 情况,
            //    麦/埋/脉 + 东西, 杀/傻/沙 + 意思, 出 + 市政/施政/时政/实证/史政): suppress unattested
            //    1+2 template spam tightly, while preserving literal P: (2+1) productive compounds
            //    (e.g. 保安+证, 护士+证, 厨师+证, 测试+部, 停车+证, 门禁+证, 单身+证, 耳机+壳).
            if (c.word.length() == 3 && !attested) {
                String anchor = anchorTwoChar(c);
                String lead1 = leadOneChar(c);
                boolean literalPrefixCompound = (anchor != null && anchor.startsWith("P:")
                        && c.events == 0 && !hasStrongExact);
                boolean nominalSuffixCompound = literalPrefixCompound && c.entry != null
                        && c.entry.word.length() == 1
                        && NOMINAL_HEAD_SUFFIXES.indexOf(c.entry.word.charAt(0)) >= 0;
                if (c.events > 0 && !hasNn && keptComposed >= 2) continue;
                if (hasNn) {
                    double cutoff3 = c.events > 0 ? 3.2
                            : (nominalSuffixCompound ? 9.0 : (literalPrefixCompound ? 6.5 : 4.2));
                    if (nnScores[i] < bestNn - cutoff3) continue;
                }
                if (hasBigramComposed && bestComposedScore > Double.NEGATIVE_INFINITY) {
                    double bgCliff = nominalSuffixCompound ? 6.5 : (literalPrefixCompound ? 5.5 : 3.5);
                    if (c.score < bestComposedScore - bgCliff) continue;
                }
                if (lead1 != null) {
                    int seenLead = unattestedLead1Count.containsKey(lead1) ? unattestedLead1Count.get(lead1) : 0;
                    if (seenLead >= 2) continue;
                }
                if (anchor != null) {
                    int seen = unattestedAnchorCount.containsKey(anchor) ? unattestedAnchorCount.get(anchor) : 0;
                    int anchorCap;
                    if (literalPrefixCompound) {
                        anchorCap = 4;
                    } else {
                        anchorCap = (hasNn && nnScores[i] >= bestNn - 2.5) ? 2 : 1;
                    }
                    if (seen >= anchorCap) continue;
                }
            }

            // 2. Severe single-char fragmentation salad (e.g. 准备+爱+和+测, 死+啊+情况, 沙+儿+倪匡)
            if (!nnFluent && c.maxSingleRun >= 3 && bestComposedMaxSingle <= 1
                    && c.segCount >= bestComposedSegs + 2 && c.score < bestComposedScore - 4.5) {
                continue;
            }
            if (!nnFluent && c.maxSingleRun >= 2 && bestComposedMaxSingle == 0
                    && c.segCount >= bestComposedSegs + 1 && c.score < bestComposedScore - 4.5) {
                continue;
            }
            if (!nnFluent && !attested && c.maxSingleRun >= 2 && c.segCount >= 3
                    && bestComposedScore > Double.NEGATIVE_INFINITY && c.score < bestComposedScore - 3.0) {
                continue;
            }

            // 3. Neural LM fluency outlier: strict for fragmented/3+-word/edited/unattested salads,
            //    conservative (-15.5 nats, i >= 2) for clean 2-word literal compounds so valid
            //    domain/brand nouns (e.g. 红烧+鳜鱼, 飞书+文档) are never falsely dropped.
                if (hasNn && (cleanTwoWordLiteral ? i >= 2 : i >= 1)) {
                boolean nominalSuffixLiteral = (!hasStrongExact && c.events == 0 && c.segCount == 2
                        && c.word.length() == 3 && c.previous != null && c.previous.entry != null
                        && c.previous.entry.word.length() == 2 && c.entry != null
                        && c.entry.word.length() == 1
                        && NOMINAL_HEAD_SUFFIXES.indexOf(c.entry.word.charAt(0)) >= 0);
                double nnCutoff;
                if (cleanTwoWordLiteral) {
                    nnCutoff = 15.5;
                } else {
                    nnCutoff = (attested || nominalSuffixLiteral) ? 9.5 : 7.5;
                }
                if (nnScores[i] < bestNn - nnCutoff) continue;
            }

            // 4. Cap unattested composed candidates (when neither bigram-attested nor NN-fluent).
            //    Allow slightly more room for literal (events == 0) 6..9 letter inputs without a
            //    strong exact match so productive 2+1 compounds (耳机壳/叫号器/测试部) survive.
            int effectiveMaxUnattested = (!hasStrongExact && c.events == 0 && inputLen < 10)
                    ? Math.max(maxUnattested, 5) : maxUnattested;
            if (!attested && !nnFluent && keptUnattested >= effectiveMaxUnattested) {
                continue;
            }

            // 5. Engine score cliff against the best composed path
            double scoreCutoff = cleanTwoWordLiteral ? 11.5 : ((attested || c.word.length() >= 4) ? 8.5 : 6.0);
            int cliffStart = (attested || c.word.length() >= 4) ? 3 : 2;
            if (keptComposed >= cliffStart && bestComposedScore > Double.NEGATIVE_INFINITY
                    && c.score < bestComposedScore - scoreCutoff) {
                continue;
            }

            kept.add(c);
            keptComposed++;
            if (!attested) {
                keptUnattested++;
                if (c.word.length() == 3) {
                    String anchor = anchorTwoChar(c);
                    if (anchor != null) {
                        int seen = unattestedAnchorCount.containsKey(anchor) ? unattestedAnchorCount.get(anchor) : 0;
                        unattestedAnchorCount.put(anchor, seen + 1);
                    }
                    String lead1 = leadOneChar(c);
                    if (lead1 != null) {
                        int seenLead = unattestedLead1Count.containsKey(lead1) ? unattestedLead1Count.get(lead1) : 0;
                        unattestedLead1Count.put(lead1, seenLead + 1);
                    }
                }
            }
        }
        result.clear();
        result.addAll(kept);
    }

    /** Returns the 2-char anchor segment of a 3-char 2-segment composed candidate (1+2 or 2+1), or null. */
    private static String anchorTwoChar(Cand c) {
        if (c.segCount != 2 || c.entry == null || c.previous == null || c.previous.entry == null) return null;
        String first = c.previous.entry.word;
        String second = c.entry.word;
        if (first.length() == 1 && second.length() == 2) return "S:" + second;
        if (first.length() == 2 && second.length() == 1) return "P:" + first;
        return null;
    }

    /** Returns the 1-char leading prefix of a 3-char 1+2 composed candidate (e.g. 出+市政/施政/时政), or null. */
    private static String leadOneChar(Cand c) {
        if (c.segCount != 2 || c.entry == null || c.previous == null || c.previous.entry == null) return null;
        String first = c.previous.entry.word;
        String second = c.entry.word;
        if (first.length() == 1 && second.length() == 2) return first;
        return null;
    }

    /**
     * True when {@code clean} has no atomic whole-word hit and every composed path
     * relies on a non-syllable 1-letter interjection key in dict.bin (e.g. "m" -> 姆/呣
     * on "nihaom" / "zaim" / "wom"), which must not block 26-key jianpin/mixed decoding.
     */
    private static boolean onlyNonSyllableSingleClean(List<Cand> clean, List<Dict.Entry> exactEntries) {
        if (clean.isEmpty() || !exactEntries.isEmpty()) return false;
        for (Cand c : clean) {
            boolean hasNonSyllable = false;
            for (Cand cur = c; cur != null; cur = cur.previous) {
                if (cur.entry != null && cur.entry.key.length() == 1
                        && !Syllables.isSyllable(cur.entry.key)) {
                    hasNonSyllable = true;
                    break;
                }
            }
            if (!hasNonSyllable) return false;
        }
        return true;
    }

    private double[] rerankTop(List<Cand> result, boolean hasCtx, boolean hasExactWord, int inputLen) {
        int topK = (hasCtx && inputLen <= 10) ? RERANK_CTX_TOP_K : RERANK_TOP_K;
        int k = Math.min(topK, result.size());
        List<String> words = new ArrayList<String>(k);
        for (int i = 0; i < k; i++) words.add(result.get(i).word);
        String ctx = hasCtx ? contextText : "";
        long t0 = System.nanoTime();
        double[] nn = neuralReranker.scoreBatch(ctx, words, RERANK_BUDGET_MS);
        if (nn == null) return null; // timed out -> keep 1.26.0 order seamlessly

        // In context mode, also evaluate prior P(w) within the remaining frame budget so
        // PMI = log P(w|ctx) - log P(w) measures genuine contextual fit without double-
        // penalizing rarer domain words (e.g. 红烧->鳜鱼/桂鱼, 爆炒->鸡丁, 降准->降息).
        double[] nnPrior = null;
        if (hasCtx) {
            long spentMs = (System.nanoTime() - t0) / 1_000_000L;
            long remMs = RERANK_BUDGET_MS - spentMs;
            if (remMs >= 4L) {
                nnPrior = neuralReranker.scoreBatch("", words, remMs);
            }
        }

        double mean = 0.0;
        int valid = 0;
        for (int i = 0; i < k; i++) {
            if (!Double.isNaN(nn[i])) { mean += nn[i]; valid++; }
        }
        if (valid == 0) return null;
        mean /= valid;

        final double[] fused = new double[k];
        Integer[] order = new Integer[k];
        double topExactFused = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < k; i++) {
            order[i] = i;
            Cand c = result.get(i);
            double s;
            if (hasCtx && nnPrior != null && !Double.isNaN(nn[i]) && !Double.isNaN(nnPrior[i])) {
                double pmi = Math.max(-8.0, Math.min(8.0, nn[i] - nnPrior[i]));
                double delta = Math.max(-10.0, Math.min(10.0, nn[i] - mean));
                s = c.score + RERANK_PMI_WEIGHT * pmi + RERANK_CTX_DELTA_WEIGHT * delta;
            } else {
                double delta = Double.isNaN(nn[i]) ? -6.0 : Math.max(-12.0, Math.min(12.0, nn[i] - mean));
                double nnWeight = (!hasExactWord && inputLen >= 10) ? 1.05 : RERANK_NN_WEIGHT;
                s = c.score + nnWeight * delta;
            }
            fused[i] = s;
            if (hasExactWord && c.events == 0 && s > topExactFused) topExactFused = s;
        }
        // Protect exact single words: when #1 before reranking is an exact match,
        // neural reranking may reorder among exact candidates (e.g. 修理 > 助理 under context)
        // but must never let an edited typo candidate hijack #1.
        if (hasExactWord && result.get(0).events == 0 && topExactFused > Double.NEGATIVE_INFINITY) {
            for (int i = 0; i < k; i++) {
                if (result.get(i).events > 0 && fused[i] >= topExactFused) {
                    fused[i] = topExactFused - 0.01 - i * 1e-4;
                }
            }
        }
        Arrays.sort(order, new java.util.Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) {
                int d = Double.compare(fused[b], fused[a]);
                return d != 0 ? d : Integer.compare(a, b);
            }
        });
        List<Cand> reordered = new ArrayList<Cand>(k);
        double[] nnReordered = new double[k];
        for (int i = 0; i < k; i++) {
            reordered.add(result.get(order[i]));
            nnReordered[i] = nn[order[i]];
        }
        for (int i = 0; i < k; i++) result.set(i, reordered.get(i));
        return nnReordered;
    }

    private boolean hasStrongExactWord(List<Dict.Entry> exactEntries) {
        for (Dict.Entry e : exactEntries) {
            if (score(e.word, e.freq) >= GOOD_RESULT_SCORE) return true;
        }
        return false;
    }

    /**
     * Lightweight 26-key QWERTY typo recovery when exact full-pinyin parsing fails:
     * adjacent transpositions (nihoa->你好, beijign->北京, womne->我们, zenem->怎么),
     * accidental doubled/extra letters (nihaao->你好), adjacent-key slips (zhegw->这个),
     * and single omitted letters in 5+ letter words (beijig->北京, zhonggo->中国).
     */
    private void addQwertyCorrections(String input, boolean lightOnly, List<Cand> out) {
        int n = input.length();
        java.util.Set<String> seen = new java.util.HashSet<>();
        boolean hasSameLen = dict.hasKeyLength(n);
        int strongHits = 0;

        // 1. Adjacent-character transpositions (most common fast-typing QWERTY slip)
        for (int i = 0; i + 1 < n; i++) {
            char a = input.charAt(i), b = input.charAt(i + 1);
            if (a == b) continue;
            String tr = input.substring(0, i) + b + a + input.substring(i + 2);
            if (!seen.add(tr)) continue;
            boolean matchedExact = false;
            if (hasSameLen) {
                for (Dict.Entry e : dict.exactTop(tr, Dict.MODE_FULL, 6)) {
                    out.add(makeWord(e, QWERTY_TRANSPOSE_PENALTY - contextBonus(e.word), 1));
                    matchedExact = true;
                    if (score(e.word, e.freq) >= GOOD_RESULT_SCORE) strongHits++;
                }
            }
            if (!lightOnly && !matchedExact && n >= 6) {
                List<Cand> sent = sentences(tr, Dict.MODE_FULL);
                for (int k = 0; k < Math.min(3, sent.size()); k++) {
                    Cand c = sent.get(k);
                    out.add(new Cand(c.word, c.key, c.score - QWERTY_TRANSPOSE_PENALTY, c, null, 1, c.bigramHits));
                    strongHits++;
                }
            }
        }

        // 2. Repeated-tap / single extra letter deletion
        if (dict.hasKeyLength(n - 1)) {
            for (int i = 0; i < n; i++) {
                boolean doubled = (i > 0 && input.charAt(i) == input.charAt(i - 1))
                        || (i + 1 < n && input.charAt(i) == input.charAt(i + 1));
                if (lightOnly && !doubled) continue;
                if (!doubled && n < 5) continue;
                String del = input.substring(0, i) + input.substring(i + 1);
                if (!seen.add(del)) continue;
                double pen = doubled ? QWERTY_DUP_DEL_PENALTY : QWERTY_EXTRA_DEL_PENALTY;
                for (Dict.Entry e : dict.exactTop(del, Dict.MODE_FULL, 6)) {
                    out.add(makeWord(e, pen - contextBonus(e.word), 1));
                    if (doubled && score(e.word, e.freq) >= GOOD_RESULT_SCORE) strongHits++;
                }
            }
        }
        if (lightOnly) return;

        // 3. QWERTY adjacent-key single substitution
        if (hasSameLen) {
            for (int i = 0; i < n; i++) {
                char c = input.charAt(i);
                if (c < 'a' || c > 'z') continue;
                String nb = QWERTY_NEIGHBOURS[c - 'a'];
                for (int j = 0; j < nb.length(); j++) {
                    char rep = nb.charAt(j);
                    String sub = input.substring(0, i) + rep + input.substring(i + 1);
                    if (!seen.add(sub)) continue;
                    for (Dict.Entry e : dict.exactTop(sub, Dict.MODE_FULL, 4)) {
                        out.add(makeWord(e, QWERTY_SUB_PENALTY - contextBonus(e.word), 1));
                        if (score(e.word, e.freq) >= GOOD_RESULT_SCORE) strongHits++;
                    }
                }
            }
        }

        // 4. Single omitted vowel/nasal in 5+ letter words when passes 1-3 found no strong hit
        if (strongHits == 0 && n >= 5 && n <= 16 && dict.hasKeyLength(n + 1)) {
            for (int i = 1; i <= n; i++) {
                for (char insCh : QWERTY_OMIT_CHARS) {
                    String ins = input.substring(0, i) + insCh + input.substring(i);
                    if (!seen.add(ins)) continue;
                    for (Dict.Entry e : dict.exactTop(ins, Dict.MODE_FULL, 4)) {
                        out.add(makeWord(e, QWERTY_OMIT_INS_PENALTY - contextBonus(e.word), 1));
                    }
                }
            }
        }
    }

    /** Fast single-edit whole-entry fallback with touch/timing/personal reweighting; respects locked prefixes. */
    private void addSingleEditT9(String input, List<T9Corrector.Tap> taps, boolean allowIndel,
                                 List<String> locks, List<Cand> out) {
        int n = input.length();
        boolean hasLocks = locks != null && !locks.isEmpty();
        int lockLen = 0;
        if (hasLocks) {
            for (String s : locks) {
                String code = Syllables.code(s);
                if (code == null || lockLen + code.length() > n
                        || !input.regionMatches(lockLen, code, 0, code.length())) return;
                if (!Syllables.isSyllable(s)) {
                    if (lockLen + code.length() >= n) return;
                    break;
                }
                lockLen += code.length();
            }
            if (lockLen >= n) return;
        }
        List<Integer> noBreaks = Collections.emptyList();
        boolean hasSameLen = dict.hasKeyLength(n);
        // 1. Neighbour substitutions on unlocked positions (always active for length >= 3)
        if (hasSameLen) {
            for (int i = lockLen; i < n; i++) {
                char ch = input.charAt(i);
                String neighbours = Syllables.neighbours(ch);
                T9Corrector.Tap tap = taps == null ? null : taps.get(i);
                for (int j = 0; j < neighbours.length(); j++) {
                    char replacement = neighbours.charAt(j);
                    if (replacement < '2' || replacement > '9') continue;
                    String variant = input.substring(0, i) + replacement + input.substring(i + 1);
                    double cost = T9Corrector.subCost(ch, replacement, tap, userLexicon, landscape);
                    for (Dict.Entry e : dict.exact(variant, Dict.MODE_T9)) {
                        if (!hasLocks || allowed(e, 0, locks, noBreaks)) {
                            out.add(makeWord(e, cost - contextBonus(e.word), 1));
                        }
                    }
                }
            }
        }
        if (!allowIndel) return;
        java.util.Set<String> seen = new java.util.HashSet<String>();
        boolean hasDelLen = dict.hasKeyLength(n - 1);
        // 2. Extra key (insertion) & adjacent transposition on unlocked positions
        if (hasDelLen || hasSameLen) {
            for (int i = lockLen; i < n; i++) {
                if (hasDelLen) {
                    String del = input.substring(0, i) + input.substring(i + 1);
                    if (seen.add(del)) {
                        double cost = T9Corrector.insCost(input, i, taps);
                        for (Dict.Entry e : dict.exact(del, Dict.MODE_T9)) {
                            if (!hasLocks || allowed(e, 0, locks, noBreaks)) {
                                out.add(makeWord(e, cost, 1));
                            }
                        }
                    }
                }
                if (hasSameLen && i + 1 < n && input.charAt(i) != input.charAt(i + 1)) {
                    String tr = input.substring(0, i) + input.charAt(i + 1) + input.charAt(i)
                            + input.substring(i + 2);
                    if (seen.add(tr)) {
                        for (Dict.Entry e : dict.exact(tr, Dict.MODE_T9)) {
                            if (!hasLocks || allowed(e, 0, locks, noBreaks)) {
                                out.add(makeWord(e, T9Corrector.TRANSPOSE_COST, 1));
                            }
                        }
                    }
                }
            }
        }
        // 3. Omitted key (deletion) on unlocked positions
        if (n < EDIT_MAX_INPUT && dict.hasKeyLength(n + 1)) {
            for (int i = lockLen; i <= n; i++) {
                for (char digit = '2'; digit <= '9'; digit++) {
                    String ins = input.substring(0, i) + digit + input.substring(i);
                    if (seen.add(ins)) {
                        for (Dict.Entry e : dict.exact(ins, Dict.MODE_T9)) {
                            if (!hasLocks || allowed(e, 0, locks, noBreaks)) {
                                out.add(makeWord(e, T9Corrector.DELETE_COST, 1));
                            }
                        }
                    }
                }
            }
        }
    }

    static boolean allowed(Dict.Entry e, int start, List<String> locks, List<Integer> breaks) {
        if (locks.isEmpty() && breaks.isEmpty()) return true;
        List<String> parts = Syllables.split(e.key, e.word.codePointCount(0, e.word.length()));
        for (int boundary : breaks) {
            if (boundary <= start || boundary >= start + e.key.length()) continue;
            int local = start;
            boolean matched = false;
            for (String part : parts) {
                local += part.length();
                if (local == boundary) matched = true;
            }
            if (!matched) return false;
        }
        int offset = 0;
        for (String lock : locks) {
            boolean isFull = Syllables.isSyllable(lock);
            int end = offset + lock.length();
            if (isFull) {
                if (end > start && offset < start + e.key.length()) {
                    int local = start;
                    boolean matched = false;
                    for (String part : parts) {
                        if (local == offset && part.equals(lock)) matched = true;
                        local += part.length();
                    }
                    if (!matched) return false;
                }
                offset = end;
            } else {
                // Trailing initial lock (e.g. "b" or "zh"): constrain the syllable starting at offset
                // to begin with lock (e.g. "bang" starts with "b", rejecting "a").
                if (start <= offset && offset < start + e.key.length()) {
                    int local = start;
                    boolean matched = false;
                    int matchedLen = lock.length();
                    for (String part : parts) {
                        if (local == offset && part.startsWith(lock)) {
                            matched = true;
                            matchedLen = part.length();
                            break;
                        }
                        local += part.length();
                    }
                    if (!matched) return false;
                    offset += matchedLen;
                } else {
                    offset = end;
                }
            }
        }
        return true;
    }

    public static final class Prefix {
        public final String word, key;
        public final int consumed;
        /** Explicit raw input for abbreviation/literal choices; null means full reading. */
        public final String typed;
        Prefix(String word, String key, int consumed) {
            this(word, key, consumed, null);
        }
        Prefix(String word, String key, int consumed, String typed) {
            this.word = word; this.key = key; this.consumed = consumed; this.typed = typed;
        }
    }

    /** Only single characters. Initial selection consumes the typed initial,
     * while learning retains the selected character's complete reading. */
    public List<Prefix> leadingCharacters(String raw, String reading) {
        List<Prefix> out = new ArrayList<>();
        if (!Syllables.leadingReadings(raw).contains(reading)) return out;
        if (reading.length() == 1 && Character.isDigit(reading.charAt(0))) {
            out.add(new Prefix(reading, null, 1, reading));
            return out;
        }
        List<String> syllables = Syllables.isSyllable(reading)
                ? Collections.singletonList(reading) : Syllables.startingWith(reading);
        List<Cand> pool = new ArrayList<>();
        for (String syllable : syllables) {
            List<Dict.Entry> entries = new ArrayList<>(dict.exact(syllable, Dict.MODE_FULL));
            if (userLexicon != null) entries.addAll(userLexicon.exact(syllable, Dict.MODE_FULL));
            for (Dict.Entry e : entries)
                if (e.word.codePointCount(0, e.word.length()) == 1) pool.add(word(e, 0));
        }
        for (Cand c : ranked(pool, 200))
            out.add(new Prefix(c.word, c.key, reading.length(), Syllables.code(reading)));
        return out;
    }

    /** Selected boundary: expose the whole character pool, preserving preview metadata. */
    public List<Prefix> prefixAt(String raw, int consumed, int mode, List<String> locks) {
        return prefixAt(raw, consumed, mode, locks, Collections.<Integer>emptyList());
    }

    public List<Prefix> prefixAt(String raw, int consumed, int mode, List<String> locks, List<Integer> breaks) {
        List<Prefix> out = new ArrayList<>();
        if (!dict.isLoaded() || consumed <= 0 || consumed > raw.length()) return out;
        String input = raw.substring(0, consumed);
        List<Cand> pool = new ArrayList<>();
        for (Dict.Entry e : dict.exact(input, mode))
            if (allowed(e, 0, locks, breaks)) pool.add(word(e, 0));
        if (userLexicon != null) for (Dict.Entry e : userLexicon.exact(input, mode))
            if (allowed(e, 0, locks, breaks)) pool.add(word(e, 0));
        pool.addAll(sentences(input, mode, locks, breaks));
        for (Cand c : ranked(pool, 200)) out.add(new Prefix(c.word, c.key, consumed));
        return out;
    }

    /** Exact prefix choices; never consume a predicted or corrected key length.
     * This query intentionally leaves the full candidate metadata untouched. */
    public List<Prefix> prefixCandidates(String raw, int mode, List<String> locks) {
        return prefixCandidates(raw, mode, locks, Collections.<Integer>emptyList());
    }

    public List<Prefix> prefixCandidates(String raw, int mode, List<String> locks, List<Integer> breaks) {
        String input = mode == Dict.MODE_T9 ? sanitizeDigits(raw) : sanitize(raw);
        List<Prefix> result = new ArrayList<>();
        List<Cand> pool = new ArrayList<>();
        boolean startsWithFullSyllable = false;
        if (mode == Dict.MODE_FULL && locks.isEmpty()) {
            int maxSy = Math.min(Syllables.MAX_LEN, input.length());
            for (int l = 2; l <= maxSy; l++) {
                if (Syllables.isSyllable(input.substring(0, l)) && !crossesBreak(0, l, breaks)) {
                    startsWithFullSyllable = true;
                    break;
                }
            }
        }
        for (int end = 1; end < input.length(); end++) {
            List<Cand> hits = new ArrayList<>();
            String prefix = input.substring(0, end);
            for (Dict.Entry e : dict.exact(prefix, mode))
                if (allowed(e, 0, locks, breaks)) hits.add(word(e, 0));
            if (userLexicon != null) for (Dict.Entry e : userLexicon.exact(prefix, mode))
                if (allowed(e, 0, locks, breaks)) hits.add(word(e, 0));
            if (hits.isEmpty() && mode == Dict.MODE_FULL && locks.isEmpty() && end <= 10
                    && Syllables.isInitialChar(input.charAt(end))
                    && (end >= 2 || !startsWithFullSyllable)) {
                List<Cand> mixedHits = new ArrayList<>();
                addMixedSpanHits(prefix, 0, breaks, end == 1 ? 12 : 8, mixedHits);
                for (Cand mc : ranked(mixedHits, end == 1 ? 12 : 8)) {
                    hits.add(mc.withTyped(prefix));
                }
            }
            pool.addAll(ranked(hits, 200));
        }
        // Preserve distinct (word, consumed-boundary) readings such as 公差/gongcha (7)
        // vs 公差/gongchai (8) for the split-segment panel while normal candidate bars
        // still deduplicate by visible word without an extra decode pass.
        for (Cand c : rankedByBoundary(pool, 200)) {
            int consumed = c.typed != null ? c.typed.length() : c.key.length();
            result.add(new Prefix(c.word, c.key, consumed, c.typed));
        }
        return result;
    }

    /** Options are complete parses, never a destructive edit of the raw keys. */
    public List<List<String>> segmentationOptions(String input, int mode) {
        List<List<String>> result = new ArrayList<>();
        List<String> words = candidates(input, 160, mode);
        for (String text : words) {
            String key = lastKeys.get(text);
            if (!(mode == Dict.MODE_T9 ? Dict.digitsOf(key) : key).equals(input)) continue;
            List<String> parts = Syllables.split(key, text.codePointCount(0, text.length()));
            if (!result.contains(parts)) result.add(parts);
        }
        for (List<String> parts : Syllables.options(input, mode == Dict.MODE_T9, 96)) {
            if (!result.contains(parts)) result.add(parts);
        }
        return result;
    }

    private static boolean contains(List<Cand> list, String word) {
        for (Cand c : list) if (c.word.equals(word)) return true;
        return false;
    }

    static List<Cand> ranked(List<Cand> candidates, int max) {
        Map<String, Cand> unique = new HashMap<>();
        for (Cand c : candidates) {
            Cand old = unique.get(c.word);
            if (old == null || c.compareTo(old) < 0) unique.put(c.word, c);
        }
        List<Cand> result = new ArrayList<>(unique.values());
        Collections.sort(result);
        if (result.size() > max) return new ArrayList<>(result.subList(0, max));
        return result;
    }

    private static List<Cand> rankedByBoundary(List<Cand> candidates, int max) {
        Map<String, Cand> unique = new HashMap<>();
        for (Cand c : candidates) {
            int consumed = c.typed != null ? c.typed.length() : c.key.length();
            String bucket = c.word + "\0" + consumed;
            Cand old = unique.get(bucket);
            if (old == null || c.compareTo(old) < 0) unique.put(bucket, c);
        }
        List<Cand> result = new ArrayList<>(unique.values());
        Collections.sort(result);
        if (result.size() > max) return new ArrayList<>(result.subList(0, max));
        return result;
    }

    public String lastTopKey() { return lastTopKey; }
    public boolean lastCleanFullMatch() { return lastCleanFullMatch; }
    public boolean lastTopSingleWord() { return lastTopSingleWord; }
    public String keyForCandidate(String word) { return lastKeys.get(word); }
    public List<String> lastTopSyllables() { return new ArrayList<>(lastTopSyllables); }

    public String pinyinForDigits(String digits) {
        candidatesT9(digits, 1);
        return lastTopKey == null ? "" : lastTopKey.substring(0,
                Math.min(lastTopKey.length(), sanitizeDigits(digits).length()));
    }

    public List<String> candidatesT9(String digits, int max) {
        return candidates(digits, max, Dict.MODE_T9);
    }

    public boolean hasContinuation(String input, int mode) {
        if (input == null || input.isEmpty() || !dict.isLoaded()) return false;
        input = mode == Dict.MODE_T9 ? sanitizeDigits(input) : sanitize(input);
        return dict.hasExact(input, mode) || !dict.prefix(input, 1, mode).isEmpty()
                || bestSentence(input, mode) != null;
    }

    static final class Cand implements Comparable<Cand> {
        final String word, key;
        final String lastWord;
        final double score;
        final Cand previous;
        final Dict.Entry entry;
        final int events;
        final int bigramHits;
        final int segCount;
        final int tailSingleRun;
        final int maxSingleRun;
        final String typed;
        Cand(String word, String key, double score, Cand previous, Dict.Entry entry) {
            this(word, key, score, previous, entry, 0, previous == null ? 0 : previous.bigramHits, null);
        }
        Cand(String word, String key, double score, Cand previous, Dict.Entry entry, int events) {
            this(word, key, score, previous, entry, events, previous == null ? 0 : previous.bigramHits, null);
        }
        Cand(String word, String key, double score, Cand previous, Dict.Entry entry, int events, int bigramHits) {
            this(word, key, score, previous, entry, events, bigramHits, null);
        }
        Cand(String word, String key, double score, Cand previous, Dict.Entry entry, int events, int bigramHits, String typed) {
            this.word = word;
            this.key = key;
            this.lastWord = entry != null ? entry.word : word;
            this.score = score;
            this.previous = previous;
            this.entry = entry;
            this.events = events;
            this.bigramHits = bigramHits;
            this.typed = typed;
            if (entry != null) {
                int prevSeg = previous == null ? 0 : previous.segCount;
                int prevTail = previous == null ? 0 : previous.tailSingleRun;
                int prevMax = previous == null ? 0 : previous.maxSingleRun;
                int chars = entry.word.codePointCount(0, entry.word.length());
                this.segCount = prevSeg + 1;
                this.tailSingleRun = chars == 1 ? prevTail + 1 : 0;
                this.maxSingleRun = Math.max(prevMax, this.tailSingleRun);
            } else if (previous != null) {
                this.segCount = previous.segCount;
                this.tailSingleRun = previous.tailSingleRun;
                this.maxSingleRun = previous.maxSingleRun;
            } else {
                this.segCount = 0;
                this.tailSingleRun = 0;
                this.maxSingleRun = 0;
            }
        }
        Cand withTyped(String rawTyped) {
            return new Cand(word, key, score, previous, entry, events, bigramHits, rawTyped);
        }
        List<String> syllables() {
            List<String> result = previous == null ? new ArrayList<String>() : previous.syllables();
            if (entry != null) result.addAll(Syllables.split(entry.key,
                    entry.word.codePointCount(0, entry.word.length())));
            return result;
        }
        @Override public int compareTo(Cand other) {
            int d = Double.compare(other.score, score);
            if (d == 0) d = word.compareTo(other.word);
            return d == 0 ? key.compareTo(other.key) : d;
        }
    }
}
