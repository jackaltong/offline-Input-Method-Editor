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
    private static final String LEADING_TWO_CHAR_STRUCT = "的地第了";
    private static final String LEADING_TWO_CHAR_FUNC = "与于之以而则亦但其虽若因且即乃遂仍尚既并或及属却";
    private static final String LEADING_TWO_CHAR_CLASH = "届皆";
    private static final String NOMINAL_HEAD_SUFFIXES = "证部室馆店厂局院站器单卡费书表群率壳员官师券票";
    private static final String LEADING_ACTION_VERBS =
            "接倒喝烧拿取收寄买卖点洗关开切充交查修擦热煮煎泡订抢拖扫写看听打找换贴挂送带装拆搬放背穿脱戴刷晒烤蒸炖炒拌拧拔插按锁抹拍录画读练考签报领退补办跑骑坐赶吃借还租约请叫问帮教学做改删发存转提付结扣封调";
    private static final String LEADING_DEGREE_ADVERBS = "真好太很超挺蛮怪贼巨";
    private static final String TRAILING_MODAL_PARTICLES = "吧吗嘛呢啊呀啦呐哪哇喔哦哟呦耶呗咯";
    private static final String TRAILING_DEDICATED_MODAL = "呐啦呀耶呗咯哟呦";
    private static final String NON_VERB_LEADING_CLASH = "届皆极几和那到道导";
    private static final double INIT_CONSONANT_PENALTY = 2.2;
    private static final double INIT_DIGRAPH_PENALTY = 1.6;
    private static final double INIT_VOWEL_PENALTY = 4.2;
    private static final double SINGLE_INIT_EXTRA = 2.2;
    private static final int MIXED_MAX_SPAN = 20;
    private static final int MIXED_MAX_TOKENS = 6;
    private static final int MIXED_WORD_CHOICES = 20;
    private static final double UE_ALIAS_PENALTY = 0.15;
    private static final double QWERTY_TRANSPOSE_PENALTY = 2.8;
    private static final double QWERTY_DUP_DEL_PENALTY = 2.6;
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
    // Only ultra-dominant exact literals (e.g. 你好/现在/消息) suppress O(8n) T9 indel recovery;
    // moderate homophone collisions still allow indels behind the page-1 confidence gate.
    private static final double INDEL_SUPPRESS_SCORE = Math.log1p(12000);
    private static final int EDIT_MIN_INPUT = 4, EDIT_MAX_INPUT = 40;
    private static final int RERANK_TOP_K = 16;
    private static final int RERANK_TOP_K_PRO = 10;
    private static final int RERANK_CTX_TOP_K = 20;
    private static final int RERANK_CTX_TOP_K_PRO = 20;
    private static final long RERANK_BUDGET_MS = 16L;
    private static final long RERANK_BUDGET_MS_PRO = 32L;
    private static final double RERANK_NN_WEIGHT = 0.55;
    private static final double RERANK_SHORT3_NN_WEIGHT = 0.36;
    private static final double RERANK_MIXED_CLM_NN_WEIGHT = 0.24;
    private static final double RERANK_PMI_WEIGHT = 0.90;
    private static final double MIXED_CLM_BASELINE = -4.2;
    private static final double MIXED_CLM_WEIGHT = 1.05;
    private static final double MIXED_CLM_LEN_BONUS = 0.60;
    private static final double MIXED_CLM_SINGLE_EXTRA = 0.50;
    private static final double MIXED_UNATTESTED_MULTI_STITCH_PEN = 0.85;
    private static final double MIXED_SEAM_PMI_FLOOR = -1.0;
    private static final double MIXED_SEAM_PMI_WEIGHT = 0.55;
    private final Dict dict;
    private UserLexicon userLexicon;
    private ImportedLexicon importedLexicon;
    private BigramLm bigramLm;
    private CharTrigramLm charTrigramLm;
    private int[] clmInitMask;
    private double charTrigramWeight = 1.15;
    private PosLm posLm;
    private double posLmWeight = 0.38;
    private NeuralReranker neuralReranker;
    private String contextWord;
    private String contextWordPinyin;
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
    public void setImportedLexicon(ImportedLexicon lexicon) { importedLexicon = lexicon; }
    public void setBigramLm(BigramLm lm) { bigramLm = lm; }
    public void setCharTrigramLm(CharTrigramLm lm) { charTrigramLm = lm; clmInitMask = null; }
    public void setCharTrigramWeight(double weight) { charTrigramWeight = weight; }
    public void setPosLm(PosLm lm) { posLm = lm; }
    public void setPosLmWeight(double weight) { posLmWeight = weight; }
    public void setNeuralReranker(NeuralReranker reranker) { neuralReranker = reranker; }
    public void setContextWord(String word) {
        contextWord = (word == null || word.isEmpty()) ? null : word;
        contextWordPinyin = (contextWord != null && dict.isLoaded())
                ? dict.primaryPinyinOf(contextWord) : null;
    }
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
        if (word.codePointCount(0, word.length()) == 1) {
            double learnedEff = userLexicon.effectiveCount(word);
            int fromWords = userLexicon.charFromWordCount(word);
            double eff = Math.max(0.0, learnedEff) + 0.45 * Math.max(0, fromWords);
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
        return base + userLexicon.personalWordBoost(word);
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
        return contextBonus(firstWord, null);
    }

    double contextBonus(String firstWord, String firstWordKey) {
        if (contextWord == null || firstWord == null || firstWord.isEmpty()) return 0.0;
        double bonus = 0.0;
        if (bigramLm != null && bigramLm.isLoaded()) {
            bonus += bigramLm.contextBonus(contextWord, firstWord);
        }
        if (userLexicon != null) {
            bonus += userLexicon.userBigramBonus(contextWord, firstWord);
        }
        // Split-input compound recall: if contextWord + firstWord (e.g. 红烧+鳜鱼 -> 红烧鳜鱼,
        // 爆炒+鸡丁 -> 爆炒鸡丁, 北京+大学 -> 北京大学) exists as a lexicalized entry in dict.bin,
        // grant a calibrated compound context boost in O(log N) (~1 us).
        if (contextWordPinyin != null && firstWordKey != null && !firstWordKey.isEmpty()
                && contextWord.length() + firstWord.length() <= 6) {
            int cf = dict.exactWordFreq(contextWord + firstWord, contextWordPinyin + firstWordKey);
            if (cf > 0) {
                bonus += Math.min(4.2, 0.55 * Math.log1p(cf));
            }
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
        return transitionBonus(prevWord, currWord, atEnd, currKey, true);
    }

    double transitionBonus(String prevWord, String currWord, boolean atEnd, String currKey, boolean prevIsFirstSeg) {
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
        // conjunction/preposition fragments (e.g. 们+竞争, 但+深圳, 而+即可, 与+应征,
        // 届+热水, 皆+热水, 到+热水, 和+热水, 那+快递, 极+快地) that otherwise starve out
        // genuine 2+1 nominal compounds or 1+2 verb-noun phrases (接热水, 倒热水, 拿快递).
        if (!positiveExplicit && prevWord.length() == 1) {
            char pCh = prevWord.charAt(0);
            if (LEADING_BOUND_PARTICLE.indexOf(pCh) >= 0) {
                bonus -= 3.5;
            } else if (atEnd && currWord.length() >= 2 && TRAILING_CLAUSE_FUNC.indexOf(pCh) >= 0) {
                bonus -= 3.2;
            } else if (atEnd && currWord.length() == 2 && NON_VERB_LEADING_CLASH.indexOf(pCh) >= 0) {
                bonus -= 1.8;
            } else if (atEnd && prevIsFirstSeg && currWord.length() == 1) {
                if (LEADING_TWO_CHAR_STRUCT.indexOf(pCh) >= 0) {
                    bonus -= 3.8;
                } else if (LEADING_TWO_CHAR_FUNC.indexOf(pCh) >= 0) {
                    bonus -= 3.2;
                } else if (LEADING_TWO_CHAR_CLASH.indexOf(pCh) >= 0) {
                    bonus -= 2.5;
                }
            }
        } else if (!positiveExplicit && prevWord.length() >= 2
                && TRAILING_MODAL_PARTICLES.indexOf(prevWord.charAt(prevWord.length() - 1)) >= 0) {
            // Utterance-final modal phrases (是啊/对呀/好吧) do not take unattested noun complements (是啊+情况).
            bonus -= 3.5;
        }
        // Productive 1 + 2 everyday verb+noun & degree-adverb+adjective prior (e.g. 接热水, 拿快递,
        // 真离谱, 好无语, 好烦人, 超可爱, 挺不错) symmetric to the 2 + 1 nominal suffix prior.
        // Strictly gated to standalone 1+2 phrases (prevIsFirstSeg) so mid-sentence single-char
        // verbs (e.g. 今晚+去+拿+出发) do not receive spurious unattested 1+2 boosts.
        if (atEnd && prevIsFirstSeg && prevWord.length() == 1 && currWord.length() == 2
                && (LEADING_ACTION_VERBS.indexOf(prevWord.charAt(0)) >= 0
                        || LEADING_DEGREE_ADVERBS.indexOf(prevWord.charAt(0)) >= 0)) {
            bonus += positiveExplicit ? 1.6 : 1.45;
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
                    bonus -= (prevWord.length() == 1 ? 4.2 : 3.2);
                } else if (prevWord.length() >= 2) {
                    if (ch == '是') bonus -= 3.2;
                    else if (ch == '不') bonus -= 2.8;
                    else if (ch == '正' || ch == '可') bonus -= 2.4;
                    else if (ch == '得') bonus -= 1.8;
                }
            }
        }
        // Productive (2+ char) + 1 nominal head suffix prior (e.g. 保安+证, 无人机+证,
        // 测试+部, 保安+室, 退款+单, 扫码+器, 耳机+壳, 方案+书) so everyday unseen compounds
        // outrank incidental high-frequency homophones in both 26-key and T9.
        if (atEnd && prevWord.length() >= 2 && currWord.length() == 1
                && NOMINAL_HEAD_SUFFIXES.indexOf(currWord.charAt(0)) >= 0) {
            bonus += 2.1;
        }
        // Sentence-final colloquial modal particle prior (e.g. 我的天+呐, 晚安+啦, 没事+呀,
        // 对的+呀, 我的妈+耶, 不能+吧, 应该+吧, 其实+吧) so dedicated oral particles are not
        // buried beneath formal/content homophones (那/拉/亚/也/把) at utterance end.
        if (atEnd && currWord.length() == 1) {
            char mCh = currWord.charAt(0);
            if (TRAILING_MODAL_PARTICLES.indexOf(mCh) >= 0) {
                if (prevWord.length() >= 2) {
                    bonus += (TRAILING_DEDICATED_MODAL.indexOf(mCh) >= 0) ? 2.2 : 1.5;
                } else if (prevWord.equals("天") || prevWord.equals("妈") || prevWord.equals("爹")
                        || prevWord.equals("爷") || prevWord.equals("哥") || prevWord.equals("姐")) {
                    bonus += (TRAILING_DEDICATED_MODAL.indexOf(mCh) >= 0) ? 2.4 : 1.5;
                }
            }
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
                boolean leadingFullSingle = (start == 0 && spanLen <= 5 && n >= 5 && mode == Dict.MODE_FULL);
                int exactLimit = (mode == Dict.MODE_T9 && spanLen >= 4) ? 32 : (leadingFullSingle ? 36 : 16);
                List<Dict.Entry> rawHits = (locks.isEmpty() && breaks.isEmpty())
                        ? dict.exactTop(sub, mode, exactLimit)
                        : dict.exact(sub, mode);
                if (rawHits.isEmpty()) continue;
                List<Cand> hits = new ArrayList<>(rawHits.size());
                for (Dict.Entry e : rawHits) {
                    // Non-syllable 1-letter interjection keys (儿=r, 姆/呒/呣=m, 噷=hm) must never
                    // compose into fake multi-segment parses (我姆, 酒儿, 不儿, 今天玩儿).
                    if (spanLen < n && e.word.length() == 1 && !Syllables.isSyllable(e.key)) continue;
                    if (allowed(e, start, locks, breaks)) hits.add(word(e, 0));
                }
                if (hits.isEmpty()) continue;
                Collections.sort(hits);
                int wordLimit = (mode == Dict.MODE_T9 && spanLen >= 4) ? 24 : WORD_CHOICES;
                int keptHits = Math.min(wordLimit, hits.size());
                // Rescue everyday monosyllabic action verbs ranked #17..#36 (e.g. 寄 in ji, 煎 in jian)
                // so productive 1+2 phrases (寄快递, 煎鸡蛋) are never starved before DP composition.
                List<Cand> selectedHits = new ArrayList<>(keptHits + 4);
                for (int h = 0; h < keptHits; h++) selectedHits.add(hits.get(h));
                if (leadingFullSingle && hits.size() > keptHits) {
                    for (int h = keptHits; h < hits.size(); h++) {
                        Cand cand = hits.get(h);
                        if (cand.entry != null && cand.entry.word.length() == 1
                                && LEADING_ACTION_VERBS.indexOf(cand.entry.word.charAt(0)) >= 0) {
                            selectedHits.add(cand);
                        }
                    }
                }
                for (int h = 0; h < selectedHits.size(); h++) {
                    Cand hit = selectedHits.get(h);
                    for (Cand prev : paths.get(start)) {
                        double tb = start == 0
                                ? contextBonus(hit.word, hit.key)
                                : transitionBonus(prev.lastWord, hit.word, end == n, hit.key, prev.segCount == 1);
                        int bg = prev.bigramHits + (start > 0 && hasExplicitTransition(prev.lastWord, hit.word) ? 1 : 0);
                        choices.add(new Cand(prev.word + hit.word, prev.key + hit.key,
                                prev.score + hit.score - (start == 0 ? 0 : WORD_PENALTY) + tb,
                                prev, hit.entry, 0, bg));
                    }
                }
            }
            int beamWidth = n <= 10 ? (end == n ? 160 : BEAM) : (n <= 12 ? BEAM : (end == n ? 32 : 16));
            paths.set(end, ranked(choices, beamWidth));
        }
        return paths;
    }

    private void addTrailingPredictions(String input, int mode, List<String> locks, List<Integer> breaks,
                                        List<List<Cand>> basePaths, List<Cand> predictions) {
        addTrailingPredictions(input, mode, locks, breaks, basePaths, predictions, false);
    }

    private void addTrailingPredictions(String input, int mode, List<String> locks, List<Integer> breaks,
                                        List<List<Cand>> basePaths, List<Cand> predictions,
                                        boolean beamClmActive) {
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
                int eChars = e.word.codePointCount(0, e.word.length());
                boolean inventsExtraSyl = beamClmActive && mode == Dict.MODE_FULL && tail.length() == 1 && eChars >= 2;
                Cand hit = beamClmActive
                        ? mixedWord(e, remaining * 1.5 + (inventsExtraSyl ? 2.0 : 0.0), true)
                        : word(e, remaining * 1.5);
                for (int i = 0; i < Math.min(3, preceding.size()); i++) {
                    Cand prev = preceding.get(i);
                    double tb = start == 0
                            ? contextBonus(hit.word, hit.key)
                            : transitionBonus(prev.lastWord, hit.word, true, hit.key, prev.segCount == 1);
                    boolean attestedBg = start > 0 && hasExplicitTransition(prev.lastWord, hit.word);
                    int bg = prev.bigramHits + (attestedBg ? 1 : 0);
                    double clmBonus = beamClmActive ? incrementalClmBonus(prev.word, hit.word, start > 0, attestedBg, true) : 0.0;
                    if (inventsExtraSyl && clmBonus > 0.0) clmBonus = 0.0;
                    predictions.add(new Cand(prev.word + hit.word, prev.key + hit.key,
                            prev.score + hit.score - (start == 0 ? 0 : WORD_PENALTY) + tb + clmBonus,
                            prev, e, 0, bg));
                }
            }
        }
    }

    private static boolean allSingleInitialLocks(List<String> locks) {
        if (locks == null || locks.isEmpty()) return true;
        for (String tok : locks) {
            if (tok == null || tok.length() != 1 || !Syllables.isInitialChar(tok.charAt(0))) {
                return false;
            }
        }
        return true;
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

    private Cand mixedWord(Dict.Entry e, double penalty, boolean softLenBonus) {
        double lenFactor = softLenBonus ? MIXED_CLM_LEN_BONUS : 1.2;
        return new Cand(e.word, e.key, score(e.word, e.freq)
                + lenFactor * (e.word.codePointCount(0, e.word.length()) - 1) - penalty,
                null, e, 0);
    }

    private int[] ensureClmInitMask() {
        if (charTrigramLm == null || !charTrigramLm.isLoaded() || !dict.isLoaded()) return null;
        int[] mask = clmInitMask;
        if (mask != null && mask.length == charTrigramLm.vocabSize()) return mask;
        int v = charTrigramLm.vocabSize();
        mask = new int[v];
        for (int id = 3; id < v; id++) {
            char ch = charTrigramLm.idToChar(id);
            if (ch != 0) mask[id] = dict.charInitialMask(ch);
        }
        clmInitMask = mask;
        return mask;
    }

    /**
     * Incremental length-neutral character-trigram fluency bonus for appending {@code word}
     * after {@code prevWord} inside 26-key mixed/jianpin DP. Exact sum across all segments
     * equals {@code MIXED_CLM_WEIGHT * (scoreTotal(sentence, true) - BASELINE * (L + 1))},
     * eliminating segment-count tyranny without penalizing longer words.
     */
    private double incrementalClmBonus(String prevWord, String word, boolean hasPrev,
                                       boolean attestedBigram, boolean atEnd) {
        if (charTrigramLm == null || !charTrigramLm.isLoaded() || word == null || word.isEmpty()) {
            return 0.0;
        }
        int prev2Id = CharTrigramLm.BOS;
        int prev1Id = CharTrigramLm.BOS;
        if (prevWord != null && !prevWord.isEmpty()) {
            int plen = prevWord.length();
            prev1Id = charTrigramLm.charId(prevWord.charAt(plen - 1));
            if (plen >= 2) prev2Id = charTrigramLm.charId(prevWord.charAt(plen - 2));
        }
        return incrementalClmBonusIds(prev2Id, prev1Id, word, hasPrev, attestedBigram, atEnd);
    }

    private double incrementalClmBonusIds(int prev2Id, int prev1Id, String word, boolean hasPrev,
                                          boolean attestedBigram, boolean atEnd) {
        double segLogP = charTrigramLm.scoreSegment(prev2Id, prev1Id, word, atEnd);
        int steps = word.length() + (atEnd ? 1 : 0);
        double gain = MIXED_CLM_WEIGHT * (segLogP - MIXED_CLM_BASELINE * steps);
        if (hasPrev && !attestedBigram) {
            double spmi = charTrigramLm.seamPmiAt(prev2Id, prev1Id, word.charAt(0));
            if (spmi < MIXED_SEAM_PMI_FLOOR) {
                gain += MIXED_SEAM_PMI_WEIGHT * (spmi - MIXED_SEAM_PMI_FLOOR);
            }
        }
        return gain;
    }

    /** Rescales a non-beam candidate (e.g. QWERTY typo or full-path prediction) onto the mixed beam-CLM scale. */
    private Cand rescaleForMixedBeamClm(Cand c) {
        if (c == null || charTrigramLm == null || !charTrigramLm.isLoaded()) return c;
        double clm = incrementalClmBonus("", c.word, false, true, true);
        int chars = c.word.codePointCount(0, c.word.length());
        int segs = Math.max(1, c.segCount);
        // Each segment originally received 1.2*(len_i - 1), summing to 1.2*(chars - segs);
        // rescale to MIXED_CLM_LEN_BONUS*(chars - segs) so single-word typos and multi-word
        // jianpin sentences share the exact same length-bonus scale.
        double lenAdj = (MIXED_CLM_LEN_BONUS - 1.2) * Math.max(0, chars - segs);
        return new Cand(c.word, c.key, c.score + lenAdj + clm, c.previous, c.entry, c.events, c.bigramHits, c.typed);
    }

    private static boolean allInitialChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (!Syllables.isInitialChar(s.charAt(i))) return false;
        }
        return true;
    }

    /**
     * 26-key mixed full-pinyin + initial-letter (jianpin) sentence DP table.
     * Supports pure jianpin ("sm" -> 什么, "bjdx" -> 北京大学, "jwqncf" -> 今晚请你吃饭),
     * digraph initials ("shf" -> 收费/是否/生活费, "zhg" -> 中国/这个), intra-word mixed
     * ("zmban" -> 怎么办, "jtian" -> 今天, "nih" -> 你好), and cross-word mixed sentences
     * ("zmshoufei" -> 怎么收费).
     *
     * When {@code useBeamClm} is true (input length >= 3 and {@link CharTrigramLm} loaded),
     * fuses incremental character-trigram fluency, weakest-seam PMI, and context-guided
     * Bigram/CharLM successor rescue directly inside the beam so multi-segment everyday
     * spoken sentences (e.g. 今晚+请+你+吃饭, 我+喜欢+你, 我+吃饭+了) outrank accidental
     * fewer-segment rare-word collisions (e.g. 焦文期+能充分, 唯成分论).
     */
    private List<List<Cand>> mixedSentenceTable(String input, List<Integer> breaks, boolean useBeamClm) {
        int n = input.length();
        List<List<Cand>> paths = new ArrayList<>(n + 1);
        for (int i = 0; i <= n; i++) paths.add(new ArrayList<Cand>());
        paths.get(0).add(new Cand("", "", 0, null, null));
        List<String> noLocks = Collections.emptyList();
        int[] initMask = useBeamClm ? ensureClmInitMask() : null;
        char[] rescuedChars = useBeamClm ? new char[6] : null;
        double[] rescuedScores = useBeamClm ? new double[6] : null;
        for (int end = 1; end <= n; end++) {
            List<Cand> choices = new ArrayList<>();
            int minStart = Math.max(0, end - MIXED_MAX_SPAN);
            for (int start = minStart; start < end; start++) {
                List<Cand> prevBeam = paths.get(start);
                if (prevBeam.isEmpty()) continue;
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
                            hits.add(mixedWord(e, 0, useBeamClm));
                            hasFullHits = true;
                        }
                    }
                }
                if (userLexicon != null) {
                    for (Dict.Entry e : userLexicon.exact(sub, Dict.MODE_FULL)) {
                        if (allowed(e, start, noLocks, breaks)) {
                            hits.add(mixedWord(e, 0, useBeamClm));
                            hasFullHits = true;
                        }
                    }
                }
                // Allow 2-char jianpin (e.g. se->十二, wa->晚安, fa->方案, la->恋爱) inside >=3-char
                // inputs even when the 2 letters also form a full syllable (色/哇/发/拉).
                if (!hasFullHits || spanLen == 1 || (spanLen == 2 && n >= 3)) {
                    int spanLimit = spanLen == 1 ? (n >= 3 ? 24 : 12) : (spanLen == 2 ? 24 : 16);
                    addMixedSpanHits(sub, start, breaks, spanLimit, hits, useBeamClm, useBeamClm && n >= 3);
                }
                // Bigram-guided multi-char initial successor rescue (e.g. 今晚+cf->吃饭, 明天+sb->上班)
                if (start > 0 && !hasFullHits && (spanLen == 2 || spanLen == 3)
                        && bigramLm != null && bigramLm.isLoaded()
                        && dict.hasInitLength(spanLen) && allInitialChars(sub)) {
                    List<String> bgTargets = new ArrayList<>();
                    java.util.Set<String> seenBg = new java.util.HashSet<>();
                    int bgPrevLim = Math.min(4, prevBeam.size());
                    for (int b = 0; b < bgPrevLim; b++) {
                        String lw = prevBeam.get(b).lastWord;
                        if (lw == null || lw.isEmpty()) continue;
                        for (String sw : bigramLm.topSuccessors(lw, 32)) {
                            if (sw.codePointCount(0, sw.length()) == spanLen && seenBg.add(sw)) {
                                bgTargets.add(sw);
                            }
                        }
                    }
                    if (!bgTargets.isEmpty()) {
                        double initPen = 0.0;
                        for (int k = 0; k < spanLen; k++) {
                            initPen += isVowelInitial(sub.charAt(k)) ? INIT_VOWEL_PENALTY : INIT_CONSONANT_PENALTY;
                        }
                        for (Dict.Entry re : dict.matchInitialsWords(sub, bgTargets)) {
                            hits.add(mixedWord(re, initPen, useBeamClm));
                        }
                    }
                }
                if (hits.isEmpty()) continue;
                int choiceCap = (spanLen == 1 && n >= 3) ? 24 : MIXED_WORD_CHOICES;
                List<Cand> topHits = ranked(hits, choiceCap);
                java.util.Set<Character> coveredSingleChars = null;
                if (useBeamClm && start > 0 && spanLen == 1) {
                    coveredSingleChars = new java.util.HashSet<>(topHits.size() * 2);
                    for (int h = 0; h < topHits.size(); h++) {
                        String w = topHits.get(h).word;
                        if (w.length() == 1) coveredSingleChars.add(w.charAt(0));
                    }
                }
                int prevLim = (spanLen == 1 && prevBeam.size() > 24) ? 24 : prevBeam.size();
                for (int pi = 0; pi < prevLim; pi++) {
                    Cand prev = prevBeam.get(pi);
                    int p2 = CharTrigramLm.BOS;
                    int p1 = CharTrigramLm.BOS;
                    if (useBeamClm && !prev.word.isEmpty()) {
                        int plen = prev.word.length();
                        p1 = charTrigramLm.charId(prev.word.charAt(plen - 1));
                        if (plen >= 2) p2 = charTrigramLm.charId(prev.word.charAt(plen - 2));
                    }
                    for (int h = 0; h < topHits.size(); h++) {
                        Cand hit = topHits.get(h);
                        double tb = start == 0
                                ? contextBonus(hit.word, hit.key)
                                : transitionBonus(prev.lastWord, hit.word, end == n, hit.key, prev.segCount == 1);
                        boolean attestedBg = start > 0 && tb > 0.0 && hasExplicitTransition(prev.lastWord, hit.word);
                        int bg = prev.bigramHits + (attestedBg ? 1 : 0);
                        double stitchPen = (useBeamClm && start > 0 && !attestedBg
                                && prev.lastWord.length() >= 2 && hit.word.length() >= 2)
                                ? MIXED_UNATTESTED_MULTI_STITCH_PEN : 0.0;
                        // Spoken 1+1 collocation cohesion (e.g. 去+哪, 请+你, 在+哪, 帮+我, 给+你, 找+你):
                        // high-PMI single-char pairs absent as 2-char entries in dict.bin should not be
                        // double-penalized relative to 2-char homophones (e.g. 去年/青年), while still
                        // preventing 3+ single-char fragmentation chains (e.g. 叫+我+请+你).
                        double pairCohesion = (useBeamClm && start > 0 && attestedBg
                                && prev.lastWord.length() == 1 && hit.word.length() == 1
                                && prev.tailSingleRun == 1 && tb >= 1.0)
                                ? (tb >= 1.6 ? Math.min(3.5, 1.55 * tb) : Math.min(2.0, 0.85 * tb)) : 0.0;
                        // Explicitly negative 1+1 bigrams (e.g. 去->你: -0.20) should not outscore
                        // positive 1+1 spoken pairs (e.g. 去->哪: +2.23) via pronoun unigram freq.
                        if (useBeamClm && start > 0 && !attestedBg && tb < 0.0 && tb > -1.0
                                && prev.lastWord.length() == 1 && hit.word.length() == 1) {
                            pairCohesion -= 0.90;
                        }
                        double clmBonus = useBeamClm
                                ? incrementalClmBonusIds(p2, p1, hit.word, start > 0, attestedBg, end == n)
                                : 0.0;
                        choices.add(new Cand(prev.word + hit.word, prev.key + hit.key,
                                prev.score + hit.score - (start == 0 ? 0 : WORD_PENALTY)
                                        + tb - stitchPen + pairCohesion + clmBonus,
                                prev, hit.entry, 0, bg));
                    }
                }
                // Context-guided single-character successor rescue via CharTrigramLm + BigramLm:
                // surfaces high-fluency everyday verbs/adjectives ranked #25..#100 in unigram frequency
                // (e.g. 今天好+l->冷/累, 我+z->找, 给我+d->打, 今晚+q->请/去) in microseconds.
                if (useBeamClm && start > 0 && spanLen == 1 && initMask != null) {
                    char initCh = sub.charAt(0);
                    int initBit = (initCh >= 'a' && initCh <= 'z') ? (1 << (initCh - 'a')) : 0;
                    if (initBit != 0) {
                        double singlePen = (isVowelInitial(initCh) ? INIT_VOWEL_PENALTY : INIT_CONSONANT_PENALTY)
                                + MIXED_CLM_SINGLE_EXTRA;
                        int rescuePrevLim = Math.min(8, prevBeam.size());
                        for (int pi = 0; pi < rescuePrevLim; pi++) {
                            Cand prev = prevBeam.get(pi);
                            String pw = prev.word;
                            if (pw.isEmpty()) continue;
                            int pLen = pw.length();
                            int p1 = charTrigramLm.charId(pw.charAt(pLen - 1));
                            int p2 = pLen >= 2 ? charTrigramLm.charId(pw.charAt(pLen - 2)) : CharTrigramLm.BOS;
                            int rc = charTrigramLm.topMatchingNextChars(p2, p1, initMask, initBit,
                                    rescuedChars, rescuedScores, 4);
                            for (int ri = 0; ri < rc; ri++) {
                                char ch = rescuedChars[ri];
                                if (coveredSingleChars != null && coveredSingleChars.contains(ch)) continue;
                                Dict.Entry re = dict.bestCharEntryWithInitial(ch, initCh);
                                if (re == null) continue;
                                Cand hit = mixedWord(re, singlePen, true);
                                double tb = transitionBonus(prev.lastWord, hit.word, end == n, hit.key, prev.segCount == 1);
                                boolean attestedBg = hasExplicitTransition(prev.lastWord, hit.word);
                                int bg = prev.bigramHits + (attestedBg ? 1 : 0);
                                double pairCohesion = (attestedBg && prev.lastWord.length() == 1
                                        && hit.word.length() == 1 && prev.tailSingleRun == 1 && tb >= 1.0)
                                        ? Math.min(1.5, 0.65 * tb) : 0.0;
                                double clmBonus = incrementalClmBonusIds(p2, p1, hit.word, true, attestedBg, end == n);
                                choices.add(new Cand(pw + hit.word, prev.key + hit.key,
                                        prev.score + hit.score - WORD_PENALTY + tb + pairCohesion + clmBonus,
                                        prev, re, 0, bg));
                            }
                        }
                    }
                }
            }
            int beamWidth = n <= 12 ? (end == n ? 60 : (n >= 5 ? 40 : 32)) : (end == n ? 32 : 16);
            if (useBeamClm && n == 4 && end == n && choices.size() > beamWidth) {
                Collections.sort(choices);
                List<Cand> diverse = new ArrayList<Cand>(beamWidth);
                Map<String, Integer> pre2Seen = new HashMap<String, Integer>(32);
                java.util.Set<String> seenW = new java.util.HashSet<String>(beamWidth * 2);
                for (int ci = 0; ci < choices.size() && diverse.size() < beamWidth; ci++) {
                    Cand cc = choices.get(ci);
                    if (!seenW.add(cc.word)) continue;
                    if (cc.segCount >= 2 && cc.word.length() == 4) {
                        String p2 = cc.word.substring(0, 2);
                        int packed = pre2Seen.containsKey(p2) ? pre2Seen.get(p2) : 0;
                        int multi = packed & 0xFFFF;
                        int ts = packed >>> 16;
                        boolean trailingSingle = cc.entry != null && cc.entry.word.length() == 1;
                        if (trailingSingle) {
                            if (ts >= 1 || multi + ts >= 2) continue;
                            ts++;
                        } else {
                            if (multi >= 2) continue;
                            multi++;
                        }
                        pre2Seen.put(p2, (ts << 16) | multi);
                    }
                    diverse.add(cc);
                }
                paths.set(end, diverse);
            } else {
                paths.set(end, ranked(choices, beamWidth));
            }
        }
        return paths;
    }

    private void addMixedSpanHits(String sub, int start, List<Integer> breaks, int limit, List<Cand> out) {
        addMixedSpanHits(sub, start, breaks, limit, out, false, false);
    }

    private void addMixedSpanHits(String sub, int start, List<Integer> breaks, int limit, List<Cand> out,
                                  boolean softLenBonus, boolean dropSingleExtra) {
        int len = sub.length();
        if (len == 1) {
            char c = sub.charAt(0);
            if (!Syllables.isInitialChar(c)) return;
            double pen = (isVowelInitial(c) ? INIT_VOWEL_PENALTY : INIT_CONSONANT_PENALTY)
                    + (dropSingleExtra ? MIXED_CLM_SINGLE_EXTRA : SINGLE_INIT_EXTRA);
            for (Dict.Entry e : dict.exactTopUniqueInitials(sub, limit)) {
                out.add(mixedWord(e, pen, softLenBonus));
            }
            if (userLexicon != null) {
                for (Dict.Entry e : userLexicon.exact(sub, Dict.MODE_INITIALS)) {
                    out.add(mixedWord(e, pen, softLenBonus));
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
                out.add(mixedWord(e, pen, softLenBonus));
            }
            if (userLexicon != null) {
                for (Dict.Entry e : userLexicon.matchMixed(mt.tokens)) {
                    out.add(mixedWord(e, pen, softLenBonus));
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
            // Only track bestPen among abbreviated tokenizations (abbrev > 0); full-syllable
            // paths (abbrev == 0) are skipped by addMixedSpanHits and must not prune consonant+vowel
            // 2-char jianpin (e.g. se->十二, wa->晚安, fa->方案, la->恋爱 with pen=6.4).
            if (abbrev > 0 && pen < bestPen[0]) bestPen[0] = pen;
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
                clean.add(word(e, -contextBonus(e.word, e.key)));
                if (allowedExact != exactEntries) allowedExact.add(e);
            }
        }
        if (userLexicon != null) {
            for (Dict.Entry e : userLexicon.exact(input, mode)) {
                if (allowed(e, 0, locks, breaks)) clean.add(word(e, -contextBonus(e.word, e.key)));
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
        boolean userExactT9 = mode == Dict.MODE_T9 && userLexicon != null
                && !userLexicon.exact(input, mode).isEmpty();
        boolean dominantExactT9 = mode == Dict.MODE_T9 && hasDominantExactWord(allowedExact);
        boolean strongExactT9 = mode == Dict.MODE_T9 && hasStrongExactWord(allowedExact);
        // Unified 9-key completion & mixed initial+full decoding:
        // In T9, 3..20 digit prefixes (e.g. "5468" jint->今天, "466498" gongzu->工作,
        // "5468426926" jintianwan->今天晚上, "58426" jtian->今天) almost always collide with
        // accidental full-syllable words (李慕/积木/公寓/今天万). Score syllable-aware completions
        // in the same pool instead of gating them behind clean.isEmpty().
        boolean ranUnifiedT9 = false;
        List<Cand> t9FrontCompletions = Collections.emptyList();
        if (mode == Dict.MODE_T9 && !exactTrailingInitial && trailingInitial == null
                && input.length() >= 3 && input.length() <= 20) {
            ranUnifiedT9 = true;
            List<Cand> t9Comp = new ArrayList<>();
            if (locks.isEmpty() && breaks.isEmpty() && input.length() <= 14) {
                addT9MixedAndPrefixWords(input, !userExactT9 && !strongExactT9, t9Comp);
            }
            addT9TrailingCompletions(input, locks, breaks, sentPaths, strongExactT9, cleanFullValid, t9Comp);
            if (locks.isEmpty() && breaks.isEmpty() && !userExactT9 && !strongExactT9
                    && input.length() >= 5 && input.length() <= 14) {
                addT9InitialPrefixCompounds(input, t9Comp);
            }
            if (!t9Comp.isEmpty()) {
                if (nonSyllableOnly) {
                    clean.clear();
                    pool.clear();
                }
                if (cleanFullValid) {
                    // Keep `clean` strictly exact-length so completions never drown out low-freq
                    // exact words (委比/外盘/尉犁) or fuzzy/typo recovery (sanhai->上海); inject
                    // bounded high-confidence completions cleanly during result assembly.
                    t9FrontCompletions = ranked(t9Comp, 24);
                } else {
                    predictions.addAll(t9Comp);
                }
            }
        }
        boolean allowMixedFull = mode == Dict.MODE_FULL && locks.isEmpty() && input.length() >= 2
                && !cleanFullValid;
        boolean mixedUsedBeamClm = false;
        if (!cleanFullValid || allowMixedFull) {
            if (!cleanFullValid && !ranUnifiedT9) {
                // Reuse already-computed prefix paths from sentPaths instead of re-running
                // sentences() up to 6 times on every partial-syllable keystroke.
                addTrailingPredictions(input, mode, locks, breaks, sentPaths, predictions);
            }
            if (allowMixedFull) {
                boolean useBeamClm = charTrigramLm != null && charTrigramLm.isLoaded()
                        && charTrigramWeight > 0.0 && input.length() >= 3;
                List<List<Cand>> mixedPaths = mixedSentenceTable(input, breaks, useBeamClm);
                List<Cand> mixedComplete = mixedPaths.get(input.length());
                int beforePreds = predictions.size();
                if (useBeamClm && beforePreds > 0) {
                    for (int pi = 0; pi < beforePreds; pi++) {
                        predictions.set(pi, rescaleForMixedBeamClm(predictions.get(pi)));
                    }
                }
                addTrailingPredictions(input, mode, locks, breaks, mixedPaths, predictions, useBeamClm);
                if (!mixedComplete.isEmpty()) {
                    usedMixedJianpin = true;
                    hasMixedComplete = true;
                    mixedUsedBeamClm = useBeamClm;
                    if (useBeamClm && !pool.isEmpty()) {
                        for (int pi = 0; pi < pool.size(); pi++) {
                            pool.set(pi, rescaleForMixedBeamClm(pool.get(pi)));
                        }
                    }
                    pool.addAll(mixedComplete);
                    // Let direct prefix completions (e.g. "so" -> 送/搜, "beij" -> 北京,
                    // "zmshoufe" -> 怎么收费) compete directly by score alongside jianpin words.
                    if (!predictions.isEmpty()) pool.addAll(predictions);
                } else if (predictions.size() > beforePreds) {
                    usedMixedJianpin = true;
                    mixedUsedBeamClm = useBeamClm;
                }
                if (correctionEnabled && breaks.isEmpty() && input.length() >= 4 && input.length() <= 24) {
                    if (mixedUsedBeamClm) {
                        List<Cand> qwerty = new ArrayList<>();
                        addQwertyCorrections(input, false, qwerty);
                        for (Cand qc : qwerty) pool.add(rescaleForMixedBeamClm(qc));
                    } else {
                        addQwertyCorrections(input, false, pool);
                    }
                }
            }
        }
        // 9-key T9 jianpin (initials-only) decoding:
        // Handles 2..8 digit T9 initial sequences (including 2..4 digit sequences where accidental
        // single-char composed parses like "962"->我啊 or "293"->阿泽 used to block 怎么办/不知道),
        // plus sidebar initial locks (e.g. "55"+["l"] or "55"+["l","l"]).
        boolean allowT9Jianpin = mode == Dict.MODE_T9 && breaks.isEmpty()
                && (!cleanFullValid || (locks.isEmpty() && (input.length() == 2
                        || (input.length() <= 4 && !userExactT9 && !dominantExactT9))))
                && !exactTrailingInitial && input.length() >= 2 && input.length() <= 8
                && dict.hasInitLength(input.length()) && allSingleInitialLocks(locks)
                && locks.size() <= input.length();
        if (allowT9Jianpin) {
            int limit = 64;
            List<Dict.Entry> t9InitHits = dict.matchT9Initials(input, locks, limit);
            List<Dict.Entry> userInitHits = userLexicon != null
                    ? userLexicon.matchT9Initials(input, locks) : Collections.<Dict.Entry>emptyList();
            if (!t9InitHits.isEmpty() || !userInitHits.isEmpty()) {
                if (nonSyllableOnly) {
                    clean.clear();
                    pool.clear();
                }
                double jPen;
                if (cleanFullValid) {
                    if (input.length() == 2) {
                        // Coexist politely behind top exact single-char syllables (e.g. 96->我 + 我们/怎么,
                        // 58->路/据 + 今天, 64->你 + 你好) while keeping common 2-char words on Page 1.
                        jPen = 3.2;
                    } else if (strongExactT9) {
                        jPen = 3.6;
                    } else {
                        // Only weak composed salad existed (e.g. 962->我啊, 293->阿泽, 7674->破气):
                        // let genuine high-frequency 3-4 char phrases (怎么办, 不知道, 什么时候) win #1.
                        jPen = 1.9 + (input.length() - 3) * 0.7;
                    }
                } else if (predictions.isEmpty()) {
                    if (input.length() == 2 || !locks.isEmpty()) jPen = 0.0;
                    else if (input.length() == 3) jPen = 2.0;
                    else jPen = 3.6 + (input.length() - 4) * 1.6;
                } else {
                    jPen = 1.6 + Math.max(0, input.length() - 3) * 0.8;
                }
                boolean addToClean = !cleanFullValid || (!strongExactT9 && input.length() >= 3);
                for (Dict.Entry e : userInitHits) {
                    Cand jc = word(e, jPen - contextBonus(e.word));
                    pool.add(jc);
                    if (addToClean) {
                        if (predictions.isEmpty()) clean.add(jc);
                        else predictions.add(jc);
                    }
                }
                for (Dict.Entry e : t9InitHits) {
                    Cand jc = word(e, jPen - contextBonus(e.word));
                    pool.add(jc);
                    if (addToClean) {
                        if (predictions.isEmpty()) clean.add(jc);
                        else predictions.add(jc);
                    }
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
                boolean allowIndel = input.length() >= EDIT_MIN_INPUT && !hasDominantExactWord(allowedExact);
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
        List<Cand> pinnedUser = new ArrayList<>();
        List<Dict.Entry> pinnedUserEntries = new ArrayList<>();
        if (userLexicon != null) {
            for (Dict.Entry e : userLexicon.exact(input, mode)) {
                if (e.word.codePointCount(0, e.word.length()) > 1
                        && userLexicon.effectiveCount(e.word) >= 0.5
                        && allowed(e, 0, locks, breaks) && !contains(pinnedUser, e.word)) {
                    pinnedUser.add(word(e, 0));
                    pinnedUserEntries.add(e);
                }
                if (pinnedUser.size() >= max) break;
            }
            if (pinnedUser.isEmpty() && mode == Dict.MODE_FULL && locks.isEmpty()
                    && clean.isEmpty() && input.length() >= 2 && !Syllables.isSyllablePrefix(input)) {
                for (Dict.Entry e : userLexicon.exact(input, Dict.MODE_INITIALS)) {
                    if (e.word.codePointCount(0, e.word.length()) > 1
                            && userLexicon.effectiveCount(e.word) >= 0.5
                            && !contains(pinnedUser, e.word)) {
                        pinnedUser.add(word(e, 0));
                        pinnedUserEntries.add(e);
                    }
                    if (pinnedUser.size() >= max) break;
                }
            }
        }
        boolean userPhrasePinned = !pinnedUser.isEmpty();
        if (mode == Dict.MODE_T9 && (!t9Corrections.isEmpty() || !t9FrontCompletions.isEmpty())) {
            // Confidence-gated T9 assembly: literal parses, learned user phrases,
            // and active prefix completions coexist cleanly. Learned T9 exact hits
            // never disable active-tail completions (e.g. a past accidental 李慕 or
            // single-use 积木 on 5468 must never bury 今天 off the first page).
            List<Cand> cleanRanked = ranked(clean, max);
            List<Cand> corrRanked = ranked(t9Corrections, max);
            List<Cand> predRanked = ranked(predictions, max);
            double margin = T9Corrector.margin(input.length());
            if (!cleanRanked.isEmpty()) {
                Cand topC = cleanRanked.get(0);
                Cand topE = corrRanked.isEmpty() ? null : corrRanked.get(0);
                Cand topComp = t9FrontCompletions.isEmpty() ? null : t9FrontCompletions.get(0);
                int bestExactFreq = maxExactFreq(allowedExact);
                boolean monoShrinkCorr = topE != null
                        && topE.word.codePointCount(0, topE.word.length()) == 1
                        && topComp != null && topComp.word.codePointCount(0, topComp.word.length()) >= 2;
                boolean shrinkEditCorr = locks.isEmpty() && topE != null && topComp != null
                        && input.length() <= 10 && topComp.segCount <= 2
                        && topComp.word.codePointCount(0, topComp.word.length()) >= 4
                        && topComp.word.codePointCount(0, topComp.word.length())
                            > topE.word.codePointCount(0, topE.word.length());
                boolean tailTruncCorr = topE != null && isTrailingKeyTruncation(topE, input, taps);
                boolean multiEditCorr = topE != null && topE.events >= 2;
                // Trailing-key truncations that throw away the user's latest keystroke (e.g. dajiah -> 大家,
                // nihaom -> 你好), multi-edit guesses (events >= 2), and shorter edited typos competing
                // against longer zero-edit T9 mixed parses (e.g. 怎么了 vs 怎么可能 on 9366356) must not
                // hijack a zero-edit completion using all typed digits; preserve normal score competition
                // against genuine same-length single-edit fuzzy/sub edits (e.g. sanhai -> 上海).
                double compCorrAdvantage = tailTruncCorr ? 4.2
                        : (multiEditCorr ? 3.0
                        : (monoShrinkCorr ? 0.6 : (shrinkEditCorr ? 2.2 : 0.0)));
                boolean compBeatsCorr = topComp != null
                        && (topE == null || topComp.score + compCorrAdvantage > topE.score);
                int tailDigits = activeTailDigits(topComp, input.length());
                boolean compTakesTop1 = false;
                if (userPhrasePinned) {
                    Dict.Entry topUE = pinnedUserEntries.get(0);
                    int uDictFreq = exactWordDictFreq(allowedExact, topUE.word);
                    double uCalibrated = score(topUE.word, uDictFreq);
                    // Custom OOV user words (uDictFreq == 0) always stay #1; for in-dict
                    // T9 collisions (e.g. 李慕 freq=26 or 1-tap 积木 on 5468), allow an
                    // overwhelming active-tail completion (今天) to take #1 and keep the
                    // learned word right at #2.
                    compTakesTop1 = topComp != null && uDictFreq > 0 && tailDigits > 0
                            && topComp.score > uCalibrated + 0.80;
                    if (compTakesTop1) {
                        result.add(topComp);
                        for (Cand u : pinnedUser) {
                            if (result.size() >= max) break;
                            if (!contains(result, u.word)) result.add(u);
                        }
                    } else {
                        for (Cand u : pinnedUser) {
                            if (result.size() >= max) break;
                            if (!contains(result, u.word)) result.add(u);
                        }
                        if (max > result.size() && topComp != null
                                && topComp.score >= Math.min(uCalibrated, topC.score) - 2.2
                                && !contains(result, topComp.word)) {
                            result.add(topComp);
                        }
                    }
                } else {
                    compTakesTop1 = compBeatsCorr && tailDigits > 0
                            && ((bestExactFreq < 500 && topComp.score > topC.score + 0.35)
                                    || (tailDigits == 1 && topComp.score > topC.score + 0.80));
                    if (compTakesTop1) {
                        result.add(topComp);
                        if (max > 1 && !contains(result, topC.word)) result.add(topC);
                    } else if (topE != null && topE.score > topC.score + margin
                            && (!tailTruncCorr || topComp == null || topE.score > topComp.score + 4.2)) {
                        if (shrinkEditCorr && topComp != null && topE.score <= topComp.score + 3.0) {
                            result.add(topComp);
                            if (max > 1 && !contains(result, topC.word)) result.add(topC);
                        } else {
                            result.add(topE);
                            if (max > 1 && !contains(result, topC.word)) result.add(topC);
                        }
                    } else {
                        result.add(topC);
                        if (max > 1 && topComp != null && topComp.score >= topC.score - 2.0
                                && (topE == null || topComp.score + (tailTruncCorr ? 4.2 : 0.0) >= topE.score)
                                && !contains(result, topComp.word)) {
                            result.add(topComp);
                        } else if (max > 1 && topE != null && topE.score > topC.score
                                && !contains(result, topE.word)) {
                            result.add(topE);
                        }
                    }
                }
                int compFrontLimit = (!locks.isEmpty() && topE != null && topE.score > topC.score + margin && !compTakesTop1)
                        ? 0 : (!locks.isEmpty() ? 1 : 2);
                if (max > 2 && compFrontLimit > 0 && !t9FrontCompletions.isEmpty()) {
                    int compFrontAdded = 0;
                    for (Cand r : result) if (r.key.length() > input.length()) compFrontAdded++;
                    for (Cand comp : t9FrontCompletions) {
                        if (compFrontAdded >= compFrontLimit || result.size() >= Math.min(max, 5)) break;
                        if (comp.score >= topC.score - 2.2 && !contains(result, comp.word)) {
                            result.add(comp);
                            compFrontAdded++;
                        }
                    }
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
                int compPageAdded = 0;
                for (Cand r : result) if (r.key.length() > input.length()) compPageAdded++;
                for (Cand c : ranked(pool, max * 2)) {
                    if (result.size() >= max) break;
                    if (c.events > 0 && result.size() < 48
                            && (corrAdded >= corrCap || c.score < corrFloor
                                    || (compTakesTop1 && isTrailingKeyTruncation(c, input, taps)))) continue;
                    if (!contains(result, c.word)) {
                        result.add(c);
                        if (c.events > 0) corrAdded++;
                    }
                    if (locks.isEmpty() && result.size() >= 6 && result.size() < 20 && compPageAdded < 6) {
                        for (Cand comp : t9FrontCompletions) {
                            if (compPageAdded >= 6 || result.size() >= max) break;
                            if (comp.score >= c.score && comp.score >= topC.score - 3.2 && !contains(result, comp.word)) {
                                result.add(comp);
                                compPageAdded++;
                            }
                        }
                    }
                }
                if (result.size() < max && !t9FrontCompletions.isEmpty()) {
                    for (Cand comp : t9FrontCompletions) {
                        if (!contains(result, comp.word)) result.add(comp);
                        if (result.size() >= max) break;
                    }
                }
                if (result.size() < max) {
                    for (Cand c : corrRanked) {
                        if (result.size() >= max) break;
                        if (!contains(result, c.word)) result.add(c);
                    }
                }
            } else if (!predRanked.isEmpty()) {
                for (Cand u : pinnedUser) {
                    if (result.size() >= max) break;
                    if (!contains(result, u.word)) result.add(u);
                }
                Cand topP = predRanked.get(0);
                Cand topE = corrRanked.isEmpty() ? null : corrRanked.get(0);
                boolean tailTrunc = topE != null && isTrailingKeyTruncation(topE, input, taps);
                boolean multiEdit = topE != null && topE.events >= 2;
                // When a zero-edit completion/mixed-jianpin candidate already uses all typed digits
                // (e.g. dajiah->大家好, shuijiaol->睡觉了, jintianws->今天晚上), a trailing-key
                // truncation or multi-edit guess must not steal #1, and single-edit guesses must
                // clear a confidence margin over strong zero-edit continuations.
                double predCorrMargin = tailTrunc ? 4.8
                        : (multiEdit ? 3.5
                        : (topP.score >= 5.5 && topP.word.codePointCount(0, topP.word.length()) >= 3 ? 2.2 : 1.0));
                boolean corrTakesTop1 = topE != null && topE.score > topP.score + predCorrMargin;
                if (result.isEmpty()) {
                    if (corrTakesTop1) {
                        result.add(topE);
                        if (max > 1 && !contains(result, topP.word)) result.add(topP);
                    } else {
                        result.add(topP);
                        if (max > 1 && topE != null && !tailTrunc && topE.score > topP.score - 2.0
                                && !contains(result, topE.word)) {
                            result.add(topE);
                        }
                    }
                }
                List<Cand> merged = new ArrayList<>(corrRanked.size() + predRanked.size());
                if (!corrTakesTop1) {
                    for (Cand c : corrRanked) {
                        double pen = isTrailingKeyTruncation(c, input, taps) ? 4.5 : 0.0;
                        merged.add(pen > 0.0
                                ? new Cand(c.word, c.key, c.score - pen, c.previous, c.entry, c.events, c.bigramHits)
                                : c);
                    }
                } else {
                    merged.addAll(corrRanked);
                }
                merged.addAll(predRanked);
                for (Cand c : ranked(merged, max * 2)) {
                    if (result.size() >= max) break;
                    if (!contains(result, c.word)) result.add(c);
                }
            } else {
                for (Cand u : pinnedUser) {
                    if (result.size() >= max) break;
                    if (!contains(result, u.word)) result.add(u);
                }
                for (Cand c : corrRanked) {
                    if (result.size() >= max) break;
                    if (!contains(result, c.word)) result.add(c);
                }
            }
        } else {
            for (Cand u : pinnedUser) {
                if (result.size() >= max) break;
                if (!contains(result, u.word)) result.add(u);
            }
            int poolCap = (hasMixedComplete && input.length() == 4) ? Math.max(max * 3, 60) : max;
            Map<String, Integer> pre2Cap = (hasMixedComplete && input.length() == 4)
                    ? new HashMap<String, Integer>() : null;
            for (Cand c : ranked(pool, poolCap)) {
                if (result.size() >= max) break;
                if (contains(result, c.word)) continue;
                if (pre2Cap != null && c.segCount >= 2 && c.word.length() == 4 && c.events == 0) {
                    String p2 = c.word.substring(0, 2);
                    int packed = pre2Cap.containsKey(p2) ? pre2Cap.get(p2) : 0;
                    int multi = packed & 0xFFFF;
                    int ts = packed >>> 16;
                    boolean attested = c.bigramHits >= c.segCount - 1;
                    boolean trailingSingle = c.entry != null && c.entry.word.length() == 1;
                    if (trailingSingle) {
                        if ((!attested || c.maxSingleRun >= 2) && (ts >= 1 || multi + ts >= 2)) continue;
                        ts++;
                    } else {
                        if (!attested && multi >= 2) continue;
                        multi++;
                    }
                    pre2Cap.put(p2, (ts << 16) | multi);
                }
                result.add(c);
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
        if (result.size() < max && !t9FrontCompletions.isEmpty()) {
            for (Cand comp : t9FrontCompletions) {
                if (!contains(result, comp.word)) result.add(comp);
                if (result.size() >= max) break;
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
        filterDeleted(result);
        boolean hasStrongExact = hasStrongExactWord(allowedExact);
        // Gate compact character 3-gram fluency strictly to genuine >=4-char multi-word
        // sentences so standalone exact idioms and 2-3 char compounds (e.g. 保安证/接热水/取快递)
        // never regress. Skipped when mixedSentenceTable already applied exact beam-level CLM.
        boolean useCharLm = charTrigramLm != null && charTrigramLm.isLoaded()
                && charTrigramWeight > 0.0 && !userPhrasePinned && breaks.isEmpty()
                && !hasStrongExact && !mixedUsedBeamClm && result.size() > 1
                && result.get(0).word.codePointCount(0, result.get(0).word.length()) >= 4
                && ((input.length() >= 8 && (result.get(0).segCount >= 2 || hasComposedTopCandidates(result)))
                    || hasMixedComplete);
        boolean usePosLm = posLm != null && posLm.isLoaded()
                && posLmWeight > 0.0 && !userPhrasePinned && breaks.isEmpty()
                && !hasStrongExact && result.size() > 1
                && result.get(0).word.codePointCount(0, result.get(0).word.length()) >= 4
                && (hasMixedComplete || input.length() >= 8);

        // Second-pass synchronous reranking (msime 4M C/ARM-NEON <= 16ms + CharTrigramLm + PosLm):
        // Strictly gated to multi-word/long sentences or active chat context (>= 2 chars,
        // e.g. 降准 -> 降息) so standalone exact 2-3 char words and user-learned phrases never regress.
        // Fused in a single pass with CharTrigramLm & PosLm so no model overwrites another.
        double[] nnAfter = null;
        if (neuralReranker != null && neuralReranker.isLoaded() && correctionEnabled
                && !userPhrasePinned && breaks.isEmpty()
                && result.size() > 1 && (input.length() >= 4 || (hasMixedComplete && input.length() >= 3))) {
            boolean hasCtx = contextText != null && contextText.length() >= 2;
            boolean hasExactWord = !exactEntries.isEmpty();
            int topChars = result.get(0).word.codePointCount(0, result.get(0).word.length());
            boolean longSentence = topChars >= 4 && input.length() >= 10;
            boolean lockedLongSentence = !locks.isEmpty() && !hasExactWord && input.length() >= 8 && topChars >= 3;
            boolean mixedJianpin = hasMixedComplete && (topChars >= 4 || hasCtx);
            // Without preceding chat context, 1-2 char exact words in dict.bin are already corpus-calibrated;
            // invoke context-free neural reranking on >=3-char compounds/sentences (with gentler calibrated
            // weight on 3-char compounds so the sharper 80k model rescues 从业证/扫码器 without flipping 保安证/关空调).
            boolean t9ComposedSentence = mode == Dict.MODE_T9 && locks.isEmpty() && input.length() >= 6
                    && !hasStrongExact
                    && (topChars >= 4 || (topChars >= 3 && (!hasExactWord || input.length() >= 8 || hasComposedTopCandidates(result))));
            boolean fullLongComposed = mode != Dict.MODE_T9 && locks.isEmpty()
                    && ((!hasExactWord && topChars >= 3 && input.length() >= 6) || longSentence);
            if (hasCtx || lockedLongSentence || mixedJianpin || t9ComposedSentence || fullLongComposed) {
                nnAfter = rerankTop(result, hasCtx, hasExactWord, input.length(), mode, useCharLm, usePosLm, mixedUsedBeamClm);
            }
        }
        // When full sentence reranking did not run (e.g. context-free 2-char inputs like dishui/xudai),
        // run a lightweight neural pass strictly over 1+1 composed 2-char slots drawn from clean so
        // real unlisted compounds (抵税/续贷/公摊/封窗/戒糖) rise above high-frequency particle gibberish
        // (地睡/地谁/第谁/低谁/但高) without disturbing any exact segCount==1 dict words or T9 completions.
        if (nnAfter == null && neuralReranker != null && neuralReranker.isLoaded() && correctionEnabled
                && !userPhrasePinned && breaks.isEmpty()
                && (contextText == null || contextText.length() < 2)
                && input.length() >= 4 && input.length() <= 12
                && !clean.isEmpty() && result.size() > 1) {
            rerankComposedTwoChar(result, clean, input.length(), max);
        }
        // When AI reranking is off or timed out, still apply fast (< 0.2ms) CharTrigramLm + PosLm
        // reranking on eligible >=4-char sentences without mutating Cand.score margins.
        if (nnAfter == null && (useCharLm || usePosLm)) {
            rerankWithCharAndPosLm(result, input.length(), useCharLm, usePosLm);
        }
        Map<String, Double> nnByWord = null;
        if (nnAfter != null && nnAfter.length > 0) {
            nnByWord = new HashMap<>(nnAfter.length * 2);
            int lim = Math.min(nnAfter.length, result.size());
            for (int i = 0; i < lim; i++) {
                if (!Double.isNaN(nnAfter[i])) nnByWord.put(result.get(i).word, nnAfter[i]);
            }
        }
        pruneIncoherentComposed(result, input.length(), nnAfter, hasStrongExact, hasMixedComplete);
        demoteAndPruneSeamOutliers(result, nnByWord, hasStrongExact, input.length(), hasMixedComplete);
        mergeImportedCandidates(result, input, mode, max, locks, breaks,
                allowedExact, userPhrasePinned, hasMixedComplete);
        filterDeleted(result);
        if (!result.isEmpty()) {
            Cand top = result.get(0);
            lastTopKey = top.key;
            lastTopSingleWord = top.segCount <= 1;
            lastTopSyllables = candSyllables(top);
        }
        for (Cand c : result) {
            out.add(c.word);
            lastKeys.put(c.word, c.key);
            if (c.events > 0) lastEdited.add(c.word);
        }
        return out;
    }

    /**
     * Post-ranking two-tier merge with dynamic slot adaptation for the isolated
     * user-imported dictionary layer.
     *
     * Runs strictly after base decoding, reranking, and pruning so main-dictionary
     * weights, T9 correction, and fuzzy matching are never altered:
     *   - Tier 1a (True OOV exact match): promotes top imported exact match to #1 when
     *     main dict has no atomic exact word, no user phrase is pinned, and #1 is not
     *     already a fluent bigram-attested phrase or atomic completion (in T9, requires
     *     >= 3 chars to avoid 2-char numeric collisions).
     *   - Tier 1b (26-key long jianpin >=4 chars): when main dict has no strong exact,
     *     bigram-attested, or common atomic match (only weak salad/rare/typo fallback),
     *     dynamically promotes top imported jianpin match to #1 (or #2 if #1 is moderate).
     *   - Tier 2 (Dynamic protected slots): preserves strong main #1/#2, while dynamically
     *     promoting exact imported hits to #2 (instead of #3) whenever main #2 is a rare
     *     (freq < 50), unattested composed, or typo-edited filler.
     */
    private void mergeImportedCandidates(List<Cand> result, String input, int mode, int max,
                                         List<String> locks, List<Integer> breaks,
                                         List<Dict.Entry> mainExactEntries,
                                         boolean userPhrasePinned, boolean hasMixedComplete) {
        if (importedLexicon == null || !importedLexicon.hasActiveEntries() || input.length() < 2) {
            return;
        }
        boolean constrained = !locks.isEmpty() || !breaks.isEmpty();
        List<ImportedLexicon.Hit> exactHits = importedLexicon.exact(input, mode, 10);
        List<ImportedLexicon.Hit> initHits = (!constrained && input.length() >= 2 && input.length() <= 6)
                ? importedLexicon.matchInitials(input, mode, 6)
                : Collections.<ImportedLexicon.Hit>emptyList();
        if (exactHits.isEmpty() && initHits.isEmpty()) return;

        List<ImportedLexicon.Hit> newExact = new ArrayList<>(exactHits.size());
        for (ImportedLexicon.Hit h : exactHits) {
            if (contains(result, h.word)) continue;
            if (constrained && !allowed(new Dict.Entry(h.word, h.key, 1), 0, locks, breaks)) continue;
            newExact.add(h);
        }
        List<ImportedLexicon.Hit> newInit = new ArrayList<>(initHits.size());
        for (ImportedLexicon.Hit h : initHits) {
            if (!contains(result, h.word) && !containsHit(newExact, h.word)) newInit.add(h);
        }
        if (newExact.isEmpty() && newInit.isEmpty()) return;

        int exactIdx = 0;
        int initIdx = 0;
        boolean promotedTop1 = false;
        Cand baseTop = result.isEmpty() ? null : result.get(0);
        boolean baseFluentFull = baseTop != null && baseTop.events == 0
                && baseTop.key.length() == input.length()
                && baseTop.segCount >= 2 && baseTop.bigramHits >= baseTop.segCount - 1;
        boolean baseActiveCompletion = baseTop != null && baseTop.events == 0
                && baseTop.key.length() > input.length() && baseTop.segCount <= 1;

        if (!newExact.isEmpty() && !userPhrasePinned && mainExactEntries.isEmpty()) {
            ImportedLexicon.Hit topImp = newExact.get(0);
            int impChars = topImp.word.codePointCount(0, topImp.word.length());
            boolean allowTop1 = (mode == Dict.MODE_FULL)
                    ? (!hasMixedComplete && input.length() >= 4 && !baseFluentFull)
                    : (impChars >= 3 && !baseFluentFull && !baseActiveCompletion);
            if (allowTop1) {
                result.add(0, makeImportedCand(topImp));
                exactIdx = 1;
                promotedTop1 = true;
            }
        }

        // Dynamic long-jianpin (>=4 chars) promotion when main dict only produced weak salad/rare/typo
        boolean promotedInitFront = false;
        if (!promotedTop1 && !newInit.isEmpty() && !userPhrasePinned
                && input.length() >= 4 && !hasStrongExactWord(mainExactEntries)) {
            if (mode == Dict.MODE_FULL) {
                boolean topWeak = isWeakBaseCandidate(baseTop, 50);
                boolean topModerate = !topWeak && isWeakBaseCandidate(baseTop, 200);
                if (topWeak) {
                    result.add(0, makeImportedCand(newInit.get(0)));
                    initIdx = 1;
                    promotedTop1 = true;
                    promotedInitFront = true;
                } else if (topModerate) {
                    int pos = Math.min(1, result.size());
                    result.add(pos, makeImportedCand(newInit.get(0)));
                    initIdx = 1;
                    promotedInitFront = true;
                }
            } else if (mode == Dict.MODE_T9 && !baseActiveCompletion && !baseFluentFull
                    && result.size() >= 2 && isWeakBaseCandidate(result.get(1), 50)) {
                result.add(1, makeImportedCand(newInit.get(0)));
                initIdx = 1;
                promotedInitFront = true;
            }
        }

        int insertedCount = (promotedTop1 || promotedInitFront) ? 1 : 0;
        // Tier 2a: dynamic slot for exact imported matches (#2 when main #2 is weak/rare, else #3)
        boolean secondWeak = !promotedTop1 && !promotedInitFront
                && result.size() >= 2 && isWeakBaseCandidate(result.get(1), 50);
        int exactSlot = Math.min(result.size(), secondWeak ? 1 : 2);
        int exactBudget = promotedTop1 ? 2 : 3;
        int exactAdded = 0;
        while (exactIdx < newExact.size() && exactAdded < exactBudget && insertedCount < 4) {
            int pos = Math.min(exactSlot + exactAdded, result.size());
            result.add(pos, makeImportedCand(newExact.get(exactIdx++)));
            exactAdded++;
            insertedCount++;
        }

        // Tier 2b: protected slots for remaining imported jianpin matches (starting at #4 or #3)
        int initSlot = Math.min(result.size(), Math.max(3, exactSlot + exactAdded));
        int initAdded = 0;
        while (initIdx < newInit.size() && initAdded < 2 && insertedCount < 4) {
            int pos = Math.min(initSlot + initAdded, result.size());
            result.add(pos, makeImportedCand(newInit.get(initIdx++)));
            initAdded++;
            insertedCount++;
        }

        while (result.size() > max) {
            result.remove(result.size() - 1);
        }
    }

    /**
     * True when {@code c} is absent, typo-edited, an unattested composed salad,
     * or a low-frequency single dictionary entry (freq < {@code freqFloor}) not
     * learned by the user — indicating imported matches may safely step ahead of it.
     */
    private boolean isWeakBaseCandidate(Cand c, int freqFloor) {
        if (c == null) return true;
        if (userLexicon != null && userLexicon.effectiveCount(c.word) >= 0.5) return false;
        if (c.events > 0) return true;
        if (c.segCount >= 2) return c.bigramHits < c.segCount - 1;
        return c.entry != null && c.entry.freq < freqFloor;
    }

    private static Cand makeImportedCand(ImportedLexicon.Hit h) {
        Dict.Entry synthetic = new Dict.Entry(h.word, h.key, 1);
        return new Cand(h.word, h.key, 0.0, null, synthetic, 0, 0);
    }

    private static boolean containsHit(List<ImportedLexicon.Hit> list, String word) {
        for (ImportedLexicon.Hit h : list) if (h.word.equals(word)) return true;
        return false;
    }

    /**
     * Removes incoherent multi-word beam salads and mechanical single-character substitution
     * floods (e.g. 傻/沙/纱/砂/鲨/掐 + 情况, 麦/埋/脉 + 东西, 沙+儿+倪匡, 准备+爱+和+测)
     * across 3+ char composed candidates while preserving exact dictionary words, bigram-attested
     * collocations, neural-LM-fluent spoken sentences, and clean 2-word literal compounds
     * (e.g. 红烧+鳜鱼, 红烧+桂鱼).
     */
    private void pruneIncoherentComposed(List<Cand> result, int inputLen, double[] nnScores,
                                         boolean hasStrongExact, boolean hasMixedComplete) {
        if (result.size() <= 2) return;
        Cand best = result.get(0);
        if (inputLen < 6 && best.word.length() < 4) return;
        boolean hasClm = hasMixedComplete && charTrigramLm != null && charTrigramLm.isLoaded();
        double bestClm = hasClm ? charTrigramLm.scorePerChar(best.word) : Double.NEGATIVE_INFINITY;
        if (hasClm) {
            int refLim = Math.min(3, result.size());
            for (int r = 1; r < refLim; r++) {
                double rc = charTrigramLm.scorePerChar(result.get(r).word);
                if (rc > bestClm) bestClm = rc;
            }
        }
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
        Map<String, Integer> unattestedMixedPre2Count = new HashMap<String, Integer>();
        kept.add(best);
        int keptComposed = (best.segCount >= 2 && best.word.length() >= 3) ? 1 : 0;
        int keptUnattested = (keptComposed == 1 && best.bigramHits < best.segCount - 1) ? 1 : 0;
        if (keptUnattested == 1 && best.word.length() == 3) {
            String anchor = anchorTwoChar(best);
            if (anchor != null) unattestedAnchorCount.put(anchor, 1);
            String lead1 = leadOneChar(best);
            if (lead1 != null) unattestedLead1Count.put(lead1, 1);
        }
        if (keptUnattested == 1 && hasMixedComplete && inputLen == 4
                && best.segCount == 2 && best.maxSingleRun == 0 && best.events == 0
                && best.previous != null && best.previous.word.length() == 2) {
            unattestedMixedPre2Count.put(best.previous.word, 1);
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
            boolean clmFluent = hasClm && bestClm > -5.5 && c.events == 0 && c.word.length() >= 4
                    && charTrigramLm.scorePerChar(c.word) >= bestClm - 1.15
                    && worstSeamPmi(c) > -1.0;
            boolean fluent = nnFluent || clmFluent;
            boolean cleanTwoWordLiteral = (c.segCount == 2 && c.maxSingleRun == 0 && c.events == 0
                    && (!hasMixedComplete || c.key.length() == inputLen));
            boolean productiveThreeCompound = (c.events == 0 && c.segCount == 2 && c.word.length() == 3
                    && c.previous != null && c.previous.entry != null && c.entry != null
                    && ((c.previous.entry.word.length() == 2 && c.entry.word.length() == 1
                            && NOMINAL_HEAD_SUFFIXES.indexOf(c.entry.word.charAt(0)) >= 0)
                        || (c.previous.entry.word.length() == 1 && c.entry.word.length() == 2
                            && (LEADING_DEGREE_ADVERBS.indexOf(c.previous.entry.word.charAt(0)) >= 0
                                || LEADING_ACTION_VERBS.indexOf(c.previous.entry.word.charAt(0)) >= 0))));

            boolean cleanMixedTwoWord = hasMixedComplete && c.events == 0
                    && c.segCount == 2 && c.maxSingleRun == 0 && c.word.length() == 4;
            int effectiveMax = cleanMixedTwoWord
                    ? Math.max(maxComposed, 24)
                    : ((attested || fluent) ? Math.max(maxComposed, hasMixedComplete ? 16 : 10) : maxComposed);
            if (keptComposed >= effectiveMax) continue;

            // 0. Strong exact dictionary word already covers the full input (e.g. 吃火锅, 买东西, 啥意思):
            //    suppress mechanical composed salads and edited composed guesses behind it, while
            //    preserving clean literal spoken modal-particle / degree-adverb compounds (e.g. 其实+吧, 好+烦人).
            boolean spokenColloqLiteral = (c.events == 0 && c.segCount == 2 && c.word.length() == 3
                    && c.previous != null && c.previous.entry != null && c.entry != null
                    && ((c.previous.entry.word.length() == 2 && c.entry.word.length() == 1
                            && TRAILING_MODAL_PARTICLES.indexOf(c.entry.word.charAt(0)) >= 0)
                        || (c.previous.entry.word.length() == 1 && c.entry.word.length() == 2
                            && LEADING_DEGREE_ADVERBS.indexOf(c.previous.entry.word.charAt(0)) >= 0)));
            if (hasStrongExact) {
                if (c.events > 0 && !(attested && nnFluent)) continue;
                if (!attested && !nnFluent && !spokenColloqLiteral) {
                    if (!cleanTwoWordLiteral) continue;
                    if (keptUnattested >= 1) continue;
                    if (hasNn && nnScores[i] < bestNn - 9.5) continue;
                    if (bestComposedScore > Double.NEGATIVE_INFINITY && c.score < bestComposedScore - 4.0) continue;
                }
            }

            // 1. 3-char mechanical single-char substitution flood (e.g. 傻/沙/纱/砂/鲨/掐 + 情况,
            //    麦/埋/脉 + 东西, 杀/傻/沙 + 意思, 出 + 市政/施政/时政/实证/史政): suppress unattested
            //    1+2 template spam tightly, while preserving literal P: (2+1) productive compounds
            //    (e.g. 保安+证, 测试+部, 不能+吧, 晚安+啦) and spoken 1+2 verb/degree compounds
            //    (e.g. 接+热水, 真+离谱, 好+无语, 好+烦人).
            boolean modalSuffixCompound = false;
            boolean degreeLeadCompound = false;
            if (c.word.length() == 3 && !attested) {
                String anchor = anchorTwoChar(c);
                String lead1 = leadOneChar(c);
                boolean literalPrefixCompound = (anchor != null && anchor.startsWith("P:")
                        && c.events == 0 && !hasStrongExact);
                boolean nominalSuffixCompound = literalPrefixCompound && c.entry != null
                        && c.entry.word.length() == 1
                        && NOMINAL_HEAD_SUFFIXES.indexOf(c.entry.word.charAt(0)) >= 0;
                modalSuffixCompound = (anchor != null && anchor.startsWith("P:") && c.events == 0)
                        && c.entry != null && c.entry.word.length() == 1
                        && TRAILING_MODAL_PARTICLES.indexOf(c.entry.word.charAt(0)) >= 0;
                boolean literalSuffixCompound = (anchor != null && anchor.startsWith("S:")
                        && c.events == 0 && !hasStrongExact);
                boolean verbLeadCompound = literalSuffixCompound && c.previous != null
                        && c.previous.entry != null && c.previous.entry.word.length() == 1
                        && LEADING_ACTION_VERBS.indexOf(c.previous.entry.word.charAt(0)) >= 0;
                degreeLeadCompound = (anchor != null && anchor.startsWith("S:") && c.events == 0)
                        && c.previous != null && c.previous.entry != null
                        && c.previous.entry.word.length() == 1
                        && LEADING_DEGREE_ADVERBS.indexOf(c.previous.entry.word.charAt(0)) >= 0;
                if (c.events > 0 && !hasNn && keptComposed >= 2) continue;
                if (hasNn) {
                    double cutoff3 = c.events > 0 ? 3.2
                            : ((modalSuffixCompound || degreeLeadCompound) ? 13.0
                            : (nominalSuffixCompound ? 12.5
                            : (verbLeadCompound ? 10.5
                            : (literalPrefixCompound ? 7.5 : 4.2))));
                    if (nnScores[i] < bestNn - cutoff3) continue;
                }
                if (hasBigramComposed && bestComposedScore > Double.NEGATIVE_INFINITY) {
                    double bgCliff = (nominalSuffixCompound || modalSuffixCompound || degreeLeadCompound) ? 6.5
                            : ((literalPrefixCompound || verbLeadCompound) ? 5.5 : 3.5);
                    if (c.score < bestComposedScore - bgCliff) continue;
                }
                if (lead1 != null) {
                    int seenLead = unattestedLead1Count.containsKey(lead1) ? unattestedLead1Count.get(lead1) : 0;
                    if (seenLead >= 2) continue;
                }
                if (anchor != null) {
                    int seen = unattestedAnchorCount.containsKey(anchor) ? unattestedAnchorCount.get(anchor) : 0;
                    int anchorCap;
                    if (literalPrefixCompound || verbLeadCompound || modalSuffixCompound || degreeLeadCompound) {
                        anchorCap = 4;
                    } else if (literalSuffixCompound) {
                        anchorCap = 2;
                    } else {
                        anchorCap = (hasNn && nnScores[i] >= bestNn - 2.5) ? 2 : 1;
                    }
                    if (seen >= anchorCap) continue;
                }
            }

            // 1b. Prevent unattested or trailing-single same-prefix flooding in 4-letter jianpin
            //     (e.g. 开发电话/开发的话/开发的好/开发的和 or 今天我啊/今天我爱 crowding out diverse
            //     2+2 compounds like 客服电话 and 今天晚安, while preserving 1+1+2 pairs like 我想出发/我想吃饭).
            if (hasMixedComplete && inputLen == 4
                    && c.segCount >= 2 && c.word.length() == 4 && c.events == 0) {
                String p2 = c.word.substring(0, 2);
                int packed = unattestedMixedPre2Count.containsKey(p2) ? unattestedMixedPre2Count.get(p2) : 0;
                int multi = packed & 0xFFFF;
                int ts = packed >>> 16;
                boolean trailingSingle = c.entry != null && c.entry.word.length() == 1;
                if (trailingSingle) {
                    if ((!attested || c.maxSingleRun >= 2) && (ts >= 1 || multi + ts >= 2)) continue;
                    ts++;
                } else {
                    if (!attested && multi >= 2) continue;
                    multi++;
                }
                unattestedMixedPre2Count.put(p2, (ts << 16) | multi);
            }

            // 2. Severe single-char fragmentation salad (e.g. 准备+爱+和+测, 死+啊+情况, 沙+儿+倪匡)
            if (!fluent && c.maxSingleRun >= 3 && bestComposedMaxSingle <= 1
                    && c.segCount >= bestComposedSegs + 2 && c.score < bestComposedScore - 4.5) {
                continue;
            }
            if (!fluent && c.maxSingleRun >= 2 && bestComposedMaxSingle == 0
                    && c.segCount >= bestComposedSegs + 1 && c.score < bestComposedScore - 4.5) {
                continue;
            }
            if (!fluent && !attested && c.maxSingleRun >= 2 && c.segCount >= 3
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
                } else if (modalSuffixCompound || degreeLeadCompound) {
                    nnCutoff = 11.5;
                } else {
                    nnCutoff = (attested || nominalSuffixLiteral) ? 9.5 : 7.5;
                }
                if (nnScores[i] < bestNn - nnCutoff) continue;
            }

            // 4. Cap unattested composed candidates (when neither bigram-attested nor NN-fluent).
            //    Allow slightly more room for literal (events == 0) 6..9 letter inputs without a
            //    strong exact match so productive 2+1 compounds (耳机壳/叫号器/测试部) survive.
            int effectiveMaxUnattested = hasMixedComplete && c.events == 0 && c.maxSingleRun == 0
                    ? Math.max(maxUnattested, 24)
                    : ((!hasStrongExact && c.events == 0 && inputLen < 10)
                            ? Math.max(maxUnattested, 5) : maxUnattested);
            if (!attested && !fluent && keptUnattested >= effectiveMaxUnattested) {
                continue;
            }

            // 5. Engine score cliff against the best composed path (wider range when beam-CLM is
            //    included in Cand.score; never cliff-drop a CharLM-fluent spoken candidate or productive 2+1/1+2).
            double scoreCutoff = (cleanTwoWordLiteral || productiveThreeCompound) ? 11.5
                    : (hasClm && c.word.length() >= 4 ? 13.5 : ((attested || c.word.length() >= 4) ? 8.5 : 6.0));
            int cliffStart = (attested || c.word.length() >= 4) ? 3 : 2;
            if (!clmFluent && keptComposed >= cliffStart && bestComposedScore > Double.NEGATIVE_INFINITY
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

    /**
     * General seam-PMI + dual-consensus (4M Neural LM + CharTrigramLm) filter and demoter
     * for illogical composed candidates across ALL input lengths (including 2-3 char & short
     * inputs previously outside {@link #pruneIncoherentComposed}, as well as AI-off fallback).
     *
     * Protects:
     *   - #1 candidate (never dropped or demoted)
     *   - Exact single-word dictionary entries (segCount <= 1)
     *   - User-learned words (userLexicon.count > 0)
     *   - Fully bigram-attested multi-word phrases (bigramHits >= segCount - 1)
     *   - Valid domain/brand 2-word compounds (only dropped under strong dual-model consensus)
     */
    private double eosLogP(String word) {
        if (charTrigramLm == null || !charTrigramLm.isLoaded() || word == null || word.isEmpty()) {
            return 0.0;
        }
        int n = word.length();
        int p1 = charTrigramLm.charId(word.charAt(n - 1));
        int p2 = n >= 2 ? charTrigramLm.charId(word.charAt(n - 2)) : CharTrigramLm.BOS;
        return charTrigramLm.stepLogP(p2, p1, CharTrigramLm.EOS);
    }

    private void demoteAndPruneSeamOutliers(List<Cand> result, Map<String, Double> nnByWord,
                                            boolean hasStrongExact, int inputLen, boolean hasMixedComplete) {
        if (result.size() <= 2 || charTrigramLm == null || !charTrigramLm.isLoaded()) return;
        Cand top = result.get(0);
        if (!hasMixedComplete && top.word.codePointCount(0, top.word.length()) <= 3) return;
        double bestClm = charTrigramLm.scorePerChar(top.word);
        double bestEos = eosLogP(top.word);
        // Check top-3 for the cleanest reference CharLM score & EOS completion score
        int clmRefLim = Math.min(3, result.size());
        for (int i = 1; i < clmRefLim; i++) {
            String rw = result.get(i).word;
            if (rw.length() >= 2) {
                double ci = charTrigramLm.scorePerChar(rw);
                if (ci > bestClm) bestClm = ci;
                double ei = eosLogP(rw);
                if (ei > bestEos) bestEos = ei;
            }
        }
        double bestNn = Double.NEGATIVE_INFINITY;
        if (nnByWord != null && !nnByWord.isEmpty()) {
            int lim = Math.min(3, result.size());
            for (int i = 0; i < lim; i++) {
                Double v = nnByWord.get(result.get(i).word);
                if (v != null && v > bestNn) bestNn = v;
            }
        }

        List<Cand> kept = new ArrayList<>(result.size());
        List<Cand> demoted = null;
        kept.add(top);

        for (int i = 1; i < result.size(); i++) {
            Cand c = result.get(i);
            // Protect user-learned phrases and short 1-char entries.
            if (c.word.length() < 2 || (userLexicon != null && userLexicon.count(c.word) > 0)) {
                kept.add(c);
                continue;
            }
            // Protect exact single-word entries; for 26-key jianpin collisions, allow demoting
            // obscure rare >=4-char idioms (e.g. 据图刎首, 唯成分论) behind fluent everyday phrases.
            if (c.segCount < 2) {
                if (hasMixedComplete && c.events == 0 && c.key.length() > inputLen
                        && c.word.length() >= 4 && c.entry != null && c.entry.freq < 200) {
                    double clm1 = charTrigramLm.scorePerChar(c.word);
                    if (clm1 < bestClm - 2.5 && clm1 < -5.5) {
                        if (demoted == null) demoted = new ArrayList<>(4);
                        demoted.add(c);
                        continue;
                    }
                }
                kept.add(c);
                continue;
            }

            boolean attested = c.bigramHits >= c.segCount - 1;
            double clm = charTrigramLm.scorePerChar(c.word);
            double worstPmi = worstSeamPmi(c);
            Double nnObj = nnByWord == null ? null : nnByWord.get(c.word);
            boolean hasNn = nnObj != null && bestNn > Double.NEGATIVE_INFINITY;
            double nnGap = hasNn ? (bestNn - nnObj) : 0.0;
            boolean cleanTwoWord = (c.segCount == 2 && c.maxSingleRun == 0 && c.events == 0
                    && c.key.length() == inputLen);

            // Pairwise bigram hits (A->B and B->C) can still form a broken multi-word phrase
            // (Markov-1 trap, e.g. 吃饭+了+那, 迟到+了+那, 卧室+是). Because the 4M neural LM has no
            // explicit <EOS> token, also check CharTrigramLm's <EOS> log-probability to catch
            // truncated dangling clauses (e.g. 迟到了那: eosLogP=-4.80 vs 吃饭了吗: eosLogP=0.00).
            if (attested) {
                double cEos = eosLogP(c.word);
                boolean eosTruncated = c.segCount >= 3 && clm < bestClm - 1.0 && clm < -4.0
                        && cEos < -3.3 && (bestEos - cEos) > 3.2;
                boolean markovBroken = eosTruncated
                        || (hasNn && nnGap > 6.2 && clm < bestClm - 1.0 && clm < -4.0)
                        || (!hasNn && bestClm >= -3.2 && clm < bestClm - 2.4 && clm < -5.1);
                if (!markovBroken) {
                    kept.add(c);
                    continue;
                }
                // Drop extreme Markov-1 broken or EOS-truncated phrases; demote moderate ones
                if (eosTruncated || (hasNn && nnGap > 7.5 && clm < bestClm - 1.0 && clm < -4.0)) {
                    continue;
                }
                if (demoted == null) demoted = new ArrayList<>(4);
                demoted.add(c);
                continue;
            }

            // Preserve productive spoken 2+1 modal / 1+2 degree / nominal suffix compounds unless severely broken
            boolean productive3 = (c.events == 0 && c.segCount == 2 && c.word.length() == 3
                    && c.previous != null && c.previous.entry != null && c.entry != null
                    && ((c.previous.entry.word.length() == 2 && c.entry.word.length() == 1
                            && (TRAILING_MODAL_PARTICLES.indexOf(c.entry.word.charAt(0)) >= 0
                                || NOMINAL_HEAD_SUFFIXES.indexOf(c.entry.word.charAt(0)) >= 0))
                        || (c.previous.entry.word.length() == 1 && c.entry.word.length() == 2
                            && (LEADING_DEGREE_ADVERBS.indexOf(c.previous.entry.word.charAt(0)) >= 0
                                || LEADING_ACTION_VERBS.indexOf(c.previous.entry.word.charAt(0)) >= 0))));

            // Tier 1: DROP severe illogical composed salads under dual-model or severe seam consensus
            boolean drop = false;
            if (cleanTwoWord) {
                // Conservative dual-consensus gate for 2-word literal compounds (protects 红烧桂鱼/飞书文档,
                // drops 锦田晚上/津田晚上/今天腕上/今天玩赏/折合怎么样)
                if (hasNn && nnGap > 8.5 && clm < bestClm - 2.2 && clm < -4.8) {
                    drop = true;
                } else if (!hasNn && bestClm >= -3.6 && clm < bestClm - 3.0 && clm < -5.8 && worstPmi < -0.9) {
                    drop = true;
                }
            } else if (!productive3) {
                if (hasNn && nnGap > 5.5 && clm < bestClm - 1.6 && (clm < -4.0 || worstPmi < -0.35)) {
                    drop = true;
                } else if (hasNn && nnGap > 7.5 && clm < bestClm - 1.1 && clm < -4.2) {
                    drop = true;
                } else if (!hasNn && bestClm >= -3.8 && clm < bestClm - 2.4 && clm < -5.0 && worstPmi < -0.6) {
                    drop = true;
                }
            } else {
                // Even for 3-char productive patterns, drop extreme gibberish (e.g. 浩繁人 behind 好烦人)
                if (clm < bestClm - 2.6 && clm < -6.8 && (!hasNn || nnGap > 2.5)) {
                    drop = true;
                }
            }
            if (drop) {
                continue;
            }

            // Tier 2: DEMOTE moderately incoherent unattested composed candidates behind coherent ones
            boolean demote = false;
            if (!productive3) {
                if (hasNn && nnGap > 3.6 && clm < bestClm - 1.2 && worstPmi < 0.25) {
                    demote = true;
                } else if (!hasNn && bestClm >= -3.6 && clm < bestClm - 1.7 && worstPmi < -0.35) {
                    demote = true;
                } else if (cleanTwoWord && hasNn && nnGap > 5.5 && clm < bestClm - 1.6 && worstPmi < 0.0) {
                    demote = true;
                }
            }
            if (demote) {
                if (demoted == null) demoted = new ArrayList<>(4);
                demoted.add(c);
            } else {
                kept.add(c);
            }
        }

        if (demoted != null && !demoted.isEmpty()) {
            kept.addAll(demoted);
        }
        result.clear();
        result.addAll(kept);
    }

    /** Returns the weakest CharTrigramLm seam PMI across all internal segment boundaries of {@code c}. */
    private double worstSeamPmi(Cand c) {
        if (c == null || c.segCount < 2 || charTrigramLm == null || !charTrigramLm.isLoaded()) return 0.0;
        String w = c.word;
        double worst = Double.POSITIVE_INFINITY;
        Cand cur = c;
        int end = w.length();
        while (cur != null && cur.previous != null && cur.entry != null) {
            int segLen = cur.entry.word.length();
            int boundary = end - segLen;
            if (boundary > 0 && boundary < w.length()) {
                double pmi = charTrigramLm.seamPmi(w, boundary);
                if (pmi < worst) worst = pmi;
            }
            end = boundary;
            cur = cur.previous;
        }
        return worst == Double.POSITIVE_INFINITY ? 0.0 : worst;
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

    private double[] computeCharLmDeltas(List<Cand> result, int k, int inputLen) {
        double[] raw = new double[k];
        boolean[] active = new boolean[k];
        double sum = 0.0;
        double lenSum = 0.0;
        int valid = 0;
        for (int i = 0; i < k; i++) {
            Cand c = result.get(i);
            int cLen = c.word.codePointCount(0, c.word.length());
            if (cLen >= 4 && c.key.length() >= inputLen && c.events == 0) {
                raw[i] = charTrigramLm.scorePerChar(c.word);
                active[i] = true;
                sum += raw[i];
                lenSum += cLen;
                valid++;
            }
        }
        double[] deltas = new double[k];
        if (valid <= 1) return deltas;
        double mean = sum / valid;
        double refLen = Math.min(6.0, Math.max(4.0, lenSum / valid));
        for (int i = 0; i < k; i++) {
            if (active[i]) {
                double d = (raw[i] - mean) * refLen;
                if (d < -10.0) d = -10.0;
                else if (d > 10.0) d = 10.0;
                deltas[i] = d;
            }
        }
        return deltas;
    }

    private double[] computePosLmDeltas(List<Cand> result, int k, int inputLen) {
        double[] raw = new double[k];
        double[] clash = new double[k];
        boolean[] active = new boolean[k];
        double sum = 0.0;
        double segSum = 0.0;
        int valid = 0;
        String[] segWords = new String[16];
        int[] segTags = new int[16];
        for (int i = 0; i < k; i++) {
            Cand c = result.get(i);
            int cLen = c.word.codePointCount(0, c.word.length());
            if (c.segCount >= 2 && c.segCount <= 16 && cLen >= 4 && c.key.length() >= inputLen && c.events == 0) {
                int sCount = 0;
                Cand cur = c;
                while (cur != null && cur.entry != null && sCount < 16) {
                    segWords[sCount++] = cur.entry.word;
                    cur = cur.previous;
                }
                if (sCount < 2) continue;
                // Reverse into left-to-right order
                for (int a = 0, b = sCount - 1; a < b; a++, b--) {
                    String tmp = segWords[a]; segWords[a] = segWords[b]; segWords[b] = tmp;
                }
                for (int j = 0; j < sCount; j++) {
                    segTags[j] = posLm.tagOf(segWords[j]);
                }
                raw[i] = posLm.scoreTagsPerStep(segTags, sCount);
                // Detect unattested T+T time clashes (e.g. 今晚+去年, 明天+去年) while protecting
                // bigram-attested day+part-of-day pairs (今天+晚上, 明天+早上).
                double cPen = 0.0;
                for (int j = 1; j < sCount; j++) {
                    if (segTags[j - 1] == 5 && segTags[j] == 5
                            && !hasExplicitTransition(segWords[j - 1], segWords[j])) {
                        cPen -= 3.50;
                    }
                }
                clash[i] = cPen;
                active[i] = true;
                sum += raw[i];
                segSum += sCount;
                valid++;
            }
        }
        double[] deltas = new double[k];
        if (valid <= 1) return deltas;
        double mean = sum / valid;
        double refSegs = Math.min(4.0, Math.max(2.0, segSum / valid));
        for (int i = 0; i < k; i++) {
            if (active[i]) {
                double d = (raw[i] - mean) * refSegs;
                if (d > 0.0) d *= 0.25; // Asymmetric grammar filter: penalize bad syntax without overriding valid lexical choices
                if (d < -2.5) d = -2.5;
                else if (d > 0.6) d = 0.6;
                deltas[i] = d + clash[i];
            }
        }
        return deltas;
    }

    private void rerankWithCharAndPosLm(List<Cand> result, int inputLen, boolean useCharLm, boolean usePosLm) {
        int k = Math.min(24, result.size());
        if (k <= 1) return;
        double[] clmDelta = useCharLm ? computeCharLmDeltas(result, k, inputLen) : null;
        double[] posDelta = usePosLm ? computePosLmDeltas(result, k, inputLen) : null;
        final double[] fused = new double[k];
        Integer[] order = new Integer[k];
        for (int i = 0; i < k; i++) {
            order[i] = i;
            double s = result.get(i).score;
            if (clmDelta != null) s += charTrigramWeight * clmDelta[i];
            if (posDelta != null) s += posLmWeight * posDelta[i];
            fused[i] = s;
        }
        Arrays.sort(order, new java.util.Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) {
                int d = Double.compare(fused[b], fused[a]);
                return d != 0 ? d : Integer.compare(a, b);
            }
        });
        List<Cand> reordered = new ArrayList<Cand>(k);
        for (int i = 0; i < k; i++) reordered.add(result.get(order[i]));
        for (int i = 0; i < k; i++) result.set(i, reordered.get(i));
    }

    private double[] rerankTop(List<Cand> result, boolean hasCtx, boolean hasExactWord,
                               int inputLen, int mode, boolean useCharLm, boolean usePosLm, boolean mixedUsedBeamClm) {
        boolean largeModel = neuralReranker.isLargeModel();
        int topK = largeModel
                ? ((!hasExactWord && inputLen <= 12) ? 24
                        : ((hasCtx && inputLen <= 10) ? RERANK_CTX_TOP_K_PRO : RERANK_TOP_K_PRO))
                : ((!hasExactWord && inputLen <= 12) ? 24
                        : ((hasCtx && inputLen <= 10) ? RERANK_CTX_TOP_K : RERANK_TOP_K));
        long budgetMs = largeModel ? RERANK_BUDGET_MS_PRO : RERANK_BUDGET_MS;
        int k = Math.min(topK, result.size());
        List<String> words = new ArrayList<String>(k);
        for (int i = 0; i < k; i++) words.add(result.get(i).word);
        String ctx = hasCtx ? contextText : "";
        long t0 = System.nanoTime();
        double[] nn = neuralReranker.scoreBatch(ctx, words, budgetMs);
        if (nn == null) return null; // timed out -> caller falls back to CharTrigramLm/PosLm or base order

        double[] clmDelta = useCharLm ? computeCharLmDeltas(result, k, inputLen) : null;
        double[] posDelta = usePosLm ? computePosLmDeltas(result, k, inputLen) : null;

        // In context mode, also evaluate prior P(w) within the remaining frame budget so
        // PMI = log P(w|ctx) - log P(w) measures genuine contextual fit without double-
        // penalizing rarer domain words (e.g. 红烧->鳜鱼/桂鱼, 爆炒->鸡丁, 降准->降息).
        double[] nnPrior = null;
        if (hasCtx) {
            long spentMs = (System.nanoTime() - t0) / 1_000_000L;
            long remMs = budgetMs - spentMs;
            if (largeModel && remMs < 10L) remMs = 10L;
            if (remMs >= 4L) {
                nnPrior = neuralReranker.scoreBatch("", words, remMs);
            }
        }

        double meanPerChar = 0.0;
        double lenSum = 0.0;
        int valid = 0;
        int[] charLens = new int[k];
        for (int i = 0; i < k; i++) {
            String w = words.get(i);
            charLens[i] = Math.max(1, w.codePointCount(0, w.length()));
            if (!Double.isNaN(nn[i])) {
                meanPerChar += nn[i] / charLens[i];
                lenSum += charLens[i];
                valid++;
            }
        }
        if (valid == 0) return null;
        meanPerChar /= valid;
        double refLen = Math.min(6.0, Math.max(2.0, lenSum / valid));
        double priorMeanPerChar = 0.0;
        if (nnPrior != null) {
            int pValid = 0;
            for (int i = 0; i < k; i++) {
                if (!Double.isNaN(nnPrior[i])) {
                    priorMeanPerChar += nnPrior[i] / charLens[i];
                    pValid++;
                }
            }
            if (pValid > 0) priorMeanPerChar /= pValid;
        }

        boolean t9CompletionMix = !hasCtx && mode == Dict.MODE_T9
                && result.get(0).events == 0 && result.get(0).key.length() > inputLen;
        double[] eosVals = null;
        double meanEos = 0.0;
        // Compensate for 4M NeuralReranker having no <EOS> token: on context-free T9/long-sentence
        // reranking (including T9 mixed completions where a truncated typo like 周末我 can otherwise
        // get a spurious +4 nats prefix boost over 周末愉快), gently prefer complete phrases over
        // dangling incomplete prefixes.
        if (!hasCtx && !mixedUsedBeamClm && charTrigramLm != null && charTrigramLm.isLoaded()
                && (t9CompletionMix || (!useCharLm && (mode == Dict.MODE_T9 || charLens[0] >= 4)))) {
            eosVals = new double[k];
            for (int i = 0; i < k; i++) {
                eosVals[i] = eosLogP(words.get(i));
                meanEos += eosVals[i];
            }
            meanEos /= k;
        }

        double bestNnPerChar = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < k; i++) {
            if (!Double.isNaN(nn[i])) {
                double pc = nn[i] / charLens[i];
                if (pc > bestNnPerChar) bestNnPerChar = pc;
            }
        }
        boolean hasExactLenCand = false;
        for (int i = 0; i < k; i++) {
            Cand ci = result.get(i);
            if (ci.events == 0 && ci.key.length() == inputLen) {
                hasExactLenCand = true;
                break;
            }
        }
        final double[] fused = new double[k];
        Integer[] order = new Integer[k];
        double topExactFused = Double.NEGATIVE_INFINITY;
        double topFullFused = Double.NEGATIVE_INFINITY;
        double topCleanFused = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < k; i++) {
            order[i] = i;
            Cand c = result.get(i);
            double s;
            if (hasCtx && nnPrior != null && !Double.isNaN(nn[i]) && !Double.isNaN(nnPrior[i])) {
                double priorDelta = Math.max(-12.0, Math.min(12.0,
                        (nnPrior[i] / charLens[i] - priorMeanPerChar) * refLen));
                if (c.segCount >= 2) {
                    // Preserve full intrinsic fluency on composed phrases (e.g. 接热水 > 皆热水/街热水)
                    // while still adding contextual PMI lift, preventing PMI subtraction from boosting
                    // incoherent composed homophones whenever chat context is present.
                    double pmi = Math.max(-6.0, Math.min(6.0, nn[i] - nnPrior[i]));
                    double nnWeight = (!hasExactWord && charLens[0] >= 5) ? 0.85
                            : (charLens[0] <= 3 ? 0.25 : RERANK_NN_WEIGHT);
                    s = c.score + nnWeight * priorDelta + 0.55 * pmi;
                } else {
                    // Bayes' rule for single-word candidates: c.score already carries calibrated
                    // dict.bin log-frequency, so apply pure contextual PMI without double-penalizing
                    // rarer domain nouns (e.g. 红烧->桂鱼/鳜鱼, 降准->降息). Cap negative PMI at -2.5
                    // so rare-character sparsity in the 4M model does not crush valid domain words.
                    double pmi = Math.max(-2.5, Math.min(8.0, nn[i] - nnPrior[i]));
                    if (largeModel) {
                        double ctxDelta = Math.max(-12.0, Math.min(12.0,
                                (nn[i] / charLens[i] - meanPerChar) * refLen));
                        s = c.score + 0.72 * pmi + 0.22 * ctxDelta;
                    } else {
                        s = c.score + RERANK_PMI_WEIGHT * pmi;
                    }
                }
            } else {
                // Length-normalized per-character fluency eliminates the ~-4.2 nats/char sum bias
                // against longer completions/phrases while remaining bit-identical when all
                // candidates share the same character length.
                int topLen = charLens[0];
                double deltaCap = mixedUsedBeamClm ? 6.0 : (topLen <= 3 ? 10.0 : 12.0);
                double delta = Double.isNaN(nn[i]) ? -6.0
                        : Math.max(-deltaCap, Math.min(deltaCap, (nn[i] / charLens[i] - meanPerChar) * refLen));
                // When exact full-length parses exist on long T9 compounds (e.g. 公安证/会计证, >=10 digits),
                // cap positive NN lift on longer unfinished trailing completions (e.g. 公安政务/会计政策)
                // so untyped-key completions cannot erase their penalty and crowd out exact parses.
                if (hasExactLenCand && inputLen >= 10 && !mixedUsedBeamClm && c.key.length() > inputLen && delta > 1.5) {
                    delta = 1.5;
                }
                double nnWeight = mixedUsedBeamClm
                        ? (topLen <= 3 ? 0.18 : RERANK_MIXED_CLM_NN_WEIGHT)
                        : ((t9CompletionMix && useCharLm) ? RERANK_MIXED_CLM_NN_WEIGHT
                                : (hasExactWord ? 0.18
                                        : (topLen <= 3 ? RERANK_SHORT3_NN_WEIGHT
                                                : (topLen >= 5 ? 0.90 : RERANK_NN_WEIGHT))));
                s = c.score + nnWeight * delta;
                if (mixedUsedBeamClm && !Double.isNaN(nn[i]) && bestNnPerChar > Double.NEGATIVE_INFINITY) {
                    double gapFromBest = (bestNnPerChar - nn[i] / charLens[i]) * refLen;
                    if (gapFromBest > 2.8) {
                        // Asymmetric neural outlier penalty: demotes beam-CLM false positives
                        // strongly rejected by the 80k neural LM (e.g. 克服的话/克服对话 vs 客服电话)
                        // without disturbing close pairs (e.g. 怎么收费 vs 这么舒服, gap=1.56).
                        s -= 0.70 * (gapFromBest - 2.8);
                    }
                }
                if (t9CompletionMix && c.events > 0) {
                    // When a zero-edit T9 completion already leads #1 (user is mid-phrase, e.g.
                    // dajiah->大家伙/大家好, zhoumoyk->周末研究/周末愉快), keep typo guesses behind
                    // fluent zero-edit completions instead of crowding top-3.
                    s -= 1.8;
                }
                if (eosVals != null) {
                    double eosScale = (t9CompletionMix && useCharLm) ? 0.55
                            : ((mode == Dict.MODE_T9) ? 0.85 : 0.50);
                    double eosCap = (mode == Dict.MODE_T9) ? 2.6 : 2.0;
                    double eosAdj = Math.max(-eosCap, Math.min(eosCap, eosScale * (eosVals[i] - meanEos)));
                    if (c.events == 0 || eosAdj < 0.0) {
                        s += eosAdj;
                    }
                }
            }
            if (clmDelta != null) {
                s += charTrigramWeight * clmDelta[i];
            }
            if (posDelta != null) {
                s += posLmWeight * posDelta[i];
            }
            fused[i] = s;
            if (c.events == 0 && s > topCleanFused) topCleanFused = s;
            if (hasExactWord && c.events == 0 && s > topExactFused) topExactFused = s;
            if (c.events == 0 && c.key.length() == inputLen && s > topFullFused) topFullFused = s;
        }
        // Protect zero-edit #1 candidates (exact words, valid completions, and mixed-jianpin):
        // neural reranking may reorder among zero-edit candidates (e.g. 修理 > 助理 under context)
        // but must never let a typo-edited guess (events > 0) hijack #1 and trigger false underlines.
        double cleanCeiling = hasExactWord ? topExactFused : topCleanFused;
        if (result.get(0).events == 0 && cleanCeiling > Double.NEGATIVE_INFINITY) {
            for (int i = 0; i < k; i++) {
                if (result.get(i).events > 0 && fused[i] >= cleanCeiling) {
                    fused[i] = cleanCeiling - 0.01 - i * 1e-4;
                }
            }
        }
        // Likewise, when #1 before reranking is already a complete full-length parse (e.g. 产品部),
        // never let an unfinished longer-key completion (e.g. 产品不仅) hijack #1 during reranking.
        if (result.get(0).events == 0 && result.get(0).key.length() == inputLen
                && topFullFused > Double.NEGATIVE_INFINITY) {
            for (int i = 0; i < k; i++) {
                if (result.get(i).key.length() > inputLen && fused[i] >= topFullFused) {
                    fused[i] = topFullFused - 0.01 - i * 1e-4;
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
            int orig = order[i];
            reordered.add(result.get(orig));
            nnReordered[i] = Double.isNaN(nn[orig]) ? Double.NaN : (nn[orig] / charLens[orig]) * refLen;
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

    private boolean hasDominantExactWord(List<Dict.Entry> exactEntries) {
        for (Dict.Entry e : exactEntries) {
            if (score(e.word, e.freq) >= INDEL_SUPPRESS_SCORE) return true;
        }
        return false;
    }

    private static boolean hasComposedTopCandidates(List<Cand> result) {
        int lim = Math.min(6, result.size());
        for (int i = 0; i < lim; i++) {
            Cand c = result.get(i);
            if (c.segCount >= 2 && c.word.codePointCount(0, c.word.length()) >= 4) return true;
        }
        return false;
    }

    private static final class T9TokenPlan {
        final List<String> tokens;
        final boolean[] prefixMode;
        final int nonFinalAbbrevs;
        final boolean has1DigitFull;
        T9TokenPlan(List<String> tokens, boolean[] prefixMode, int nonFinalAbbrevs, boolean has1DigitFull) {
            this.tokens = tokens;
            this.prefixMode = prefixMode;
            this.nonFinalAbbrevs = nonFinalAbbrevs;
            this.has1DigitFull = has1DigitFull;
        }
    }

    private void addT9MixedAndPrefixWords(String input, boolean allowLeadingAbbrev, List<Cand> out) {
        List<T9TokenPlan> plans = new ArrayList<>();
        collectT9Plans(input, 0, allowLeadingAbbrev, new ArrayList<String>(5), new boolean[6],
                0, 0, false, plans);
        if (plans.size() > 1) {
            Collections.sort(plans, new java.util.Comparator<T9TokenPlan>() {
                @Override public int compare(T9TokenPlan a, T9TokenPlan b) {
                    boolean at = isTrailingInitialsOnly(a);
                    boolean bt = isTrailingInitialsOnly(b);
                    if (at != bt) return at ? -1 : 1;
                    int d = Integer.compare(a.nonFinalAbbrevs, b.nonFinalAbbrevs);
                    if (d != 0) return d;
                    if (a.has1DigitFull != b.has1DigitFull) return a.has1DigitFull ? 1 : -1;
                    return Integer.compare(a.tokens.size(), b.tokens.size());
                }
            });
        }
        int maxPlans = Math.min(plans.size(), 32);
        java.util.Set<String> seenPlan = new java.util.HashSet<>(maxPlans * 2);
        for (int idx = 0; idx < maxPlans; idx++) {
            T9TokenPlan p = plans.get(idx);
            StringBuilder sig = new StringBuilder();
            for (int i = 0; i < p.tokens.size(); i++) {
                sig.append(p.tokens.get(i)).append(p.prefixMode[i] ? '*' : '.');
            }
            if (!seenPlan.add(sig.toString())) continue;
            int limit = (p.nonFinalAbbrevs == 0 || isTrailingInitialsOnly(p)) ? 18 : 10;
            for (Dict.Entry e : dict.matchT9Mixed(p.tokens, p.prefixMode, limit)) {
                double pen = t9PlanPenalty(p, input.length(), e.key.length());
                out.add(word(e, pen - contextBonus(e.word)));
            }
        }
    }

    /** True when all abbreviated tokens form a contiguous suffix at the end (e.g. zen'me'h's -> 怎么回事). */
    private static boolean isTrailingInitialsOnly(T9TokenPlan p) {
        boolean seenPref = false;
        for (int i = 0; i < p.prefixMode.length; i++) {
            if (p.prefixMode[i]) seenPref = true;
            else if (seenPref) return false;
        }
        return seenPref;
    }

    private static double t9PlanPenalty(T9TokenPlan p, int typedLen, int keyLen) {
        double vowelPen = p.has1DigitFull ? 0.85 : 0.0;
        int k = p.tokens.size();
        if (p.nonFinalAbbrevs == 0) {
            int missing = Math.max(1, keyLen - typedLen);
            return 1.55 + 0.40 * missing + vowelPen;
        }
        boolean finalPref = p.prefixMode[k - 1];
        int estFinalMissing = finalPref ? Math.max(1, keyLen - typedLen - p.nonFinalAbbrevs * 2) : 0;
        if (isTrailingInitialsOnly(p)) {
            int trailAbbrevs = p.nonFinalAbbrevs + (finalPref ? 1 : 0);
            return 2.25 + 0.55 * Math.max(0, trailAbbrevs - 1) + 0.15 * estFinalMissing + vowelPen;
        }
        return 2.45 * p.nonFinalAbbrevs + (finalPref ? (1.55 + 0.30 * estFinalMissing) : 0.0) + vowelPen;
    }

    private static void collectT9Plans(String input, int pos, boolean allowLeadingAbbrev,
                                       List<String> path, boolean[] prefBuf,
                                       int fullCount, int nonFinalAbbrevs, boolean has1DigitFull,
                                       List<T9TokenPlan> out) {
        int n = input.length();
        int depth = path.size();
        if (out.size() >= 96) return;
        if (pos == n) {
            if (depth >= 2 && depth <= 5 && fullCount >= 1
                    && (nonFinalAbbrevs > 0 || prefBuf[depth - 1])) {
                boolean[] pm = Arrays.copyOf(prefBuf, depth);
                out.add(new T9TokenPlan(new ArrayList<>(path), pm, nonFinalAbbrevs, has1DigitFull));
            }
            return;
        }
        if (depth >= 5) return;
        int rem = n - pos;
        // Enforce monotonic mixed plans (either trailing jianpin [F..F, T..T] like zen'me'h's
        // or leading jianpin [T..T, F..F] like z'm'ban / j'tian), rejecting sandwiched
        // internal abbreviations ([F, T, F] like pu'l'ta'ge -> 普罗塔哥).
        boolean inTrailingAbbrev = fullCount > 0 && nonFinalAbbrevs > 0 && !prefBuf[0];
        // 1. Multi-digit complete T9 syllable tokens (len 6..2) first so clean splits aren't starved
        //    by spurious 1-digit vowel splits (2=a, 3=e, 6=o).
        if (!inTrailingAbbrev) {
            int maxFull = Math.min(Syllables.MAX_LEN, rem);
            for (int l = maxFull; l >= 2; l--) {
                String tok = input.substring(pos, pos + l);
                if (Syllables.isT9SyllableCode(tok)) {
                    prefBuf[depth] = false;
                    path.add(tok);
                    collectT9Plans(input, pos + l, allowLeadingAbbrev, path, prefBuf,
                            fullCount + 1, nonFinalAbbrevs, has1DigitFull, out);
                    path.remove(depth);
                }
            }
        }
        // 2. Final unfinished syllable proper prefix (len 1..4, consumes all remaining digits)
        if (fullCount >= 1 && rem >= 1 && rem <= 4 && (!inTrailingAbbrev || rem == 1)) {
            String tail = input.substring(pos);
            if (Syllables.isT9ProperPrefix(tail)) {
                prefBuf[depth] = true;
                path.add(tail);
                collectT9Plans(input, n, allowLeadingAbbrev, path, prefBuf,
                        fullCount, nonFinalAbbrevs, has1DigitFull, out);
                path.remove(depth);
            }
        }
        // 3. Non-final 1-digit syllable initial abbreviation (intra-word mixed like zen'me'h's, j'tian, z'm'ban)
        boolean canAbbrevHere = allowLeadingAbbrev && pos + 1 < n && nonFinalAbbrevs < 2
                && (fullCount == 0 || !prefBuf[0]);
        if (canAbbrevHere) {
            String initDigit = input.substring(pos, pos + 1);
            if (Syllables.isT9ProperPrefix(initDigit)) {
                prefBuf[depth] = true;
                path.add(initDigit);
                collectT9Plans(input, pos + 1, allowLeadingAbbrev, path, prefBuf,
                        fullCount, nonFinalAbbrevs + 1, has1DigitFull, out);
                path.remove(depth);
            }
        }
        // 4. 1-digit standalone vowel syllable (2=a, 3=e, 6=o) explored last
        if (!inTrailingAbbrev && rem >= 1) {
            String tok1 = input.substring(pos, pos + 1);
            if (Syllables.isT9SyllableCode(tok1)) {
                prefBuf[depth] = false;
                path.add(tok1);
                collectT9Plans(input, pos + 1, allowLeadingAbbrev, path, prefBuf,
                        fullCount + 1, nonFinalAbbrevs, true, out);
                path.remove(depth);
            }
        }
    }

    /**
     * True when {@code corr} is a trailing-key truncation edit that simply dropped the user's
     * very last typed digit (e.g. dajiah -> 大家, nihaom -> 你好, shuijiaol -> 睡觉), excluding
     * genuine <100ms duplicate key bounces measured from touch timestamps.
     */
    private static boolean isTrailingKeyTruncation(Cand corr, String input, List<T9Corrector.Tap> taps) {
        if (corr == null || corr.events <= 0 || corr.key == null || input == null || input.length() < 4) {
            return false;
        }
        int n = input.length();
        if (corr.key.length() != n - 1) return false;
        for (int i = 0; i < n - 1; i++) {
            if (Syllables.digitOf(corr.key.charAt(i)) != input.charAt(i)) return false;
        }
        if (taps != null && taps.size() == n && input.charAt(n - 1) == input.charAt(n - 2)) {
            long t1 = taps.get(n - 1).timeMs;
            long t0 = taps.get(n - 2).timeMs;
            if (t1 > 0 && t0 > 0 && (t1 - t0) >= 0 && (t1 - t0) < 100L) {
                return false;
            }
        }
        return true;
    }

    /**
     * Cross-word T9 jianpin-prefix + full-word-suffix decoder (e.g. zm+huishi -> 怎么回事,
     * sm+shihou -> 什么时候, jt+wanshang -> 今天晚上, my+banfa -> 没有办法).
     */
    private void addT9InitialPrefixCompounds(String input, List<Cand> out) {
        int n = input.length();
        int maxHead = Math.min(3, n - 3);
        for (int split = 2; split <= maxHead; split++) {
            String head = input.substring(0, split);
            String rest = input.substring(split);
            if (!dict.hasInitLength(split) || !dict.hasKeyLength(rest.length())) continue;
            List<Dict.Entry> restHits = dict.exactTop(rest, Dict.MODE_T9, 8);
            if (restHits.isEmpty()) continue;
            List<Dict.Entry> headHits = dict.matchT9Initials(head, Collections.<String>emptyList(), 24);
            if (headHits.isEmpty()) continue;
            int hLim = Math.min(20, headHits.size());
            int rLim = Math.min(6, restHits.size());
            for (int hi = 0; hi < hLim; hi++) {
                Dict.Entry he = headHits.get(hi);
                if (he.freq < 80) break;
                for (int ri = 0; ri < rLim; ri++) {
                    Dict.Entry re = restHits.get(ri);
                    if (re.word.codePointCount(0, re.word.length()) < 2 && split > 2) continue;
                    boolean attestedBg = hasExplicitTransition(he.word, re.word);
                    if (!attestedBg && (he.freq < 4000 || re.freq < 800)) continue;
                    double headPen = (attestedBg ? 1.45 : 2.35) * split;
                    Cand hc = word(he, headPen - contextBonus(he.word));
                    Cand rc = word(re, 0.0);
                    double tb = transitionBonus(he.word, re.word, true, re.key);
                    out.add(new Cand(hc.word + rc.word, hc.key + rc.key,
                            hc.score + rc.score - WORD_PENALTY + tb,
                            hc, re, 0, attestedBg ? 1 : 0));
                }
            }
        }
    }

    private static int maxExactFreq(List<Dict.Entry> exactEntries) {
        int best = 0;
        if (exactEntries != null) {
            for (Dict.Entry e : exactEntries) {
                if (e.freq > best) best = e.freq;
            }
        }
        return best;
    }

    private static int exactWordDictFreq(List<Dict.Entry> exactEntries, String word) {
        int best = 0;
        if (exactEntries != null && word != null) {
            for (Dict.Entry e : exactEntries) {
                if (word.equals(e.word) && e.freq > best) best = e.freq;
            }
        }
        return best;
    }

    /** Number of typed digits falling inside the final unfinished syllable of {@code comp}. */
    private static int activeTailDigits(Cand comp, int typedLen) {
        if (comp == null || comp.key == null || comp.key.length() <= typedLen) return 0;
        List<String> syls = comp.syllables();
        int sum = 0;
        for (String s : syls) {
            if (sum + s.length() <= typedLen) {
                sum += s.length();
            } else {
                return typedLen - sum;
            }
        }
        return 0;
    }

    private void addT9TrailingCompletions(String input, List<String> locks, List<Integer> breaks,
                                          List<List<Cand>> basePaths, boolean strongExact,
                                          boolean cleanFullValid, List<Cand> out) {
        int n = input.length();
        int minStart = Math.max(0, n - 8);
        for (int start = minStart; start < n; start++) {
            if (start > 0 && strongExact && n >= 8) continue;
            List<Cand> preceding = basePaths.get(start);
            if (preceding.isEmpty()) continue;
            String tail = input.substring(start);
            int tailLen = tail.length();
            List<Dict.Entry> entries = new ArrayList<>(
                    dict.prefix(tail, start == 0 ? 36 : 72, Dict.MODE_T9, true));
            if (userLexicon != null) {
                for (Dict.Entry ue : userLexicon.prefix(tail, 12, Dict.MODE_T9)) {
                    entries.add(ue);
                }
            }
            if (start > 0 && locks.isEmpty() && breaks.isEmpty() && tailLen >= 2 && tailLen <= 7) {
                List<T9TokenPlan> tailPlans = new ArrayList<>();
                collectT9Plans(tail, 0, false, new ArrayList<String>(4), new boolean[5],
                        0, 0, false, tailPlans);
                for (T9TokenPlan tp : tailPlans) {
                    entries.addAll(dict.matchT9Mixed(tp.tokens, tp.prefixMode, 12));
                }
            }
            // Bigram successor-guided tail completion: when typing the first 1..4 T9 digits
            // of the next word (e.g. 54684269 jintianw -> 今天晚上/今天下午, 646484269 -> 明天晚上),
            // rescue high-PMI bigram successors that would otherwise fall outside top-72 prefix scan.
            if (start > 0 && tailLen <= 4 && bigramLm != null && bigramLm.isLoaded()) {
                List<String> succTargets = new ArrayList<>();
                java.util.Set<String> seenSucc = new java.util.HashSet<>();
                int bgLim = Math.min(2, preceding.size());
                for (int b = 0; b < bgLim; b++) {
                    String lw = preceding.get(b).lastWord;
                    if (lw == null || lw.isEmpty()) continue;
                    for (String sw : bigramLm.topSuccessors(lw, 24)) {
                        if (seenSucc.add(sw)) succTargets.add(sw);
                    }
                }
                if (!succTargets.isEmpty()) {
                    entries.addAll(dict.prefixMatchingWords(tail, Dict.MODE_T9, succTargets));
                }
            }
            // Cross-word [Full-Prefix] + [T9-Initials Tail] decoding (e.g. zenme+hs -> 怎么+回事,
            // jintian+ws -> 今天+晚上, meiyou+bf -> 没有+办法, zaodian+sj -> 早点+睡觉, wo+bzd -> 我+不知道):
            // combines top-24 frequency-ordered T9-initial tail words with Bigram-guided rescue so
            // everyday collocations always surface even in crowded 2-digit initial buckets like "47"/"97".
            if (start > 0 && !strongExact && locks.isEmpty() && breaks.isEmpty()
                    && tailLen >= 2 && tailLen <= 4 && dict.hasInitLength(tailLen)) {
                List<Dict.Entry> initEntries = new ArrayList<>(
                        dict.matchT9Initials(tail, Collections.<String>emptyList(), 48));
                if (userLexicon != null) {
                    initEntries.addAll(userLexicon.matchT9Initials(tail, Collections.<String>emptyList()));
                }
                if (bigramLm != null && bigramLm.isLoaded()) {
                    List<String> bgTargets = new ArrayList<>();
                    java.util.Set<String> seenBg = new java.util.HashSet<>();
                    int bgLim = Math.min(4, preceding.size());
                    for (int b = 0; b < bgLim; b++) {
                        String lw = preceding.get(b).lastWord;
                        if (lw == null || lw.isEmpty()) continue;
                        for (String sw : bigramLm.topSuccessors(lw, 80)) {
                            if (sw.codePointCount(0, sw.length()) == tailLen && seenBg.add(sw)) {
                                bgTargets.add(sw);
                            }
                        }
                    }
                    if (!bgTargets.isEmpty()) {
                        initEntries.addAll(dict.matchT9InitialsWords(tail, bgTargets));
                    }
                }
                int initScanLim = Math.min(start <= 3 ? 8 : 4, preceding.size());
                java.util.Set<String> seenInitWord = new java.util.HashSet<>(initEntries.size() * 2);
                for (Dict.Entry ie : initEntries) {
                    if (ie.key.length() <= tailLen || !seenInitWord.add(ie.word)) continue;
                    for (int i = 0; i < initScanLim; i++) {
                        Cand prev = preceding.get(i);
                        boolean attestedBg = hasExplicitTransition(prev.lastWord, ie.word);
                        if (!attestedBg) {
                            if (i >= 2) continue;
                            if (tailLen == 2 && ie.freq < 500) continue;
                            if (tailLen == 3 && ie.freq < 2000) continue;
                            if (tailLen >= 4) continue;
                        }
                        double initPen = attestedBg
                                ? (1.75 + 0.55 * (tailLen - 1))
                                : (2.75 + 0.85 * (tailLen - 1));
                        Cand hit = word(ie, initPen);
                        double tb = transitionBonus(prev.lastWord, hit.word, true, hit.key);
                        int bg = prev.bigramHits + (attestedBg ? 1 : 0);
                        out.add(new Cand(prev.word + hit.word, prev.key + hit.key,
                                prev.score + hit.score - WORD_PENALTY + tb,
                                prev, ie, 0, bg));
                    }
                }
            }
            // Include top-4 preceding paths plus any everyday leading monosyllabic action verb
            // (e.g. 发 in 32->发微信, 取 in 78->取快递, 打 in 32->打电话) or attested bigram head.
            int scanLim = Math.min(start <= 3 ? 16 : 5, preceding.size());
            for (Dict.Entry e : entries) {
                if (e.key.length() <= tailLen || !allowed(e, start, locks, breaks)) continue;
                int chars = e.word.codePointCount(0, e.word.length());
                List<String> syls = dict.splitWordSyllables(e.word, e.key);
                int consumed = 0, activeMissing = 0, untypedSyls = 0, untypedLetters = 0;
                for (String s : syls) {
                    int sl = s.length();
                    if (consumed + sl <= tailLen) {
                        consumed += sl;
                    } else if (consumed < tailLen) {
                        activeMissing = consumed + sl - tailLen;
                        consumed += sl;
                    } else {
                        untypedSyls++;
                        untypedLetters += sl;
                        consumed += sl;
                    }
                }
                // When the typed digits already form a valid complete parse (e.g. "943" xie,
                // "242674628" 产品部), never invent whole untyped extra syllables ("这个", "产品不仅")
                // unless completing a bigram-attested 2-char phrase after an earlier word ("今天+晚上").
                if (cleanFullValid && untypedSyls > 0 && !(start > 0 && untypedSyls == 1)) continue;
                double activePen = activeMissing > 0 ? (1.55 + 0.40 * activeMissing) : 0.0;
                for (int i = 0; i < scanLim; i++) {
                    Cand prev = preceding.get(i);
                    boolean attestedBg = start > 0 && hasExplicitTransition(prev.lastWord, e.word);
                    if (cleanFullValid && untypedSyls > 0 && !attestedBg) continue;
                    if (i >= 4 && !attestedBg) {
                        if (!(prev.word.length() == 1 && chars >= 2
                                && (LEADING_ACTION_VERBS.indexOf(prev.word.charAt(0)) >= 0
                                        || LEADING_DEGREE_ADVERBS.indexOf(prev.word.charAt(0)) >= 0))) {
                            continue;
                        }
                    }
                    double untypedPen = untypedSyls * (attestedBg ? 1.55 : 2.65) + 0.14 * untypedLetters;
                    Cand hit = word(e, activePen + untypedPen);
                    double tb = start == 0
                            ? contextBonus(hit.word)
                            : transitionBonus(prev.lastWord, hit.word, true, hit.key);
                    int bg = prev.bigramHits + (attestedBg ? 1 : 0);
                    out.add(new Cand(prev.word + hit.word, prev.key + hit.key,
                            prev.score + hit.score - (start == 0 ? 0 : WORD_PENALTY) + tb,
                            prev, e, 0, bg));
                }
            }
        }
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
        java.util.Set<String> seen = new java.util.HashSet<String>();
        // 2. Adjacent transposition on unlocked positions (same length — not an indel!)
        if (hasSameLen) {
            for (int i = lockLen; i + 1 < n; i++) {
                if (input.charAt(i) != input.charAt(i + 1)) {
                    String tr = input.substring(0, i) + input.charAt(i + 1) + input.charAt(i)
                            + input.substring(i + 2);
                    if (seen.add(tr)) {
                        for (Dict.Entry e : dict.exact(tr, Dict.MODE_T9)) {
                            if (!hasLocks || allowed(e, 0, locks, noBreaks)) {
                                out.add(makeWord(e, T9Corrector.TRANSPOSE_COST - contextBonus(e.word), 1));
                            }
                        }
                    }
                }
            }
        }
        if (!allowIndel) return;
        boolean hasDelLen = dict.hasKeyLength(n - 1);
        // 3. Extra key (insertion) on unlocked positions
        if (hasDelLen) {
            for (int i = lockLen; i < n; i++) {
                boolean dup = (i > 0 && input.charAt(i) == input.charAt(i - 1))
                        || (i + 1 < n && input.charAt(i) == input.charAt(i + 1));
                String del = input.substring(0, i) + input.substring(i + 1);
                if (seen.add(del)) {
                    double cost = T9Corrector.insCost(input, i, taps);
                    for (Dict.Entry e : dict.exact(del, Dict.MODE_T9)) {
                        if (!hasLocks || allowed(e, 0, locks, noBreaks)) {
                            // Prevent non-duplicate 4-5 key multi-syllable inputs (e.g. 5468, 74826)
                            // from shrinking into high-unigram 1-char words (就, 后, 说) ahead of 2-char words.
                            double monoShrink = (!dup && e.word.codePointCount(0, e.word.length()) == 1) ? 2.4 : 0.0;
                            out.add(makeWord(e, cost + monoShrink, 1));
                        }
                    }
                }
            }
        }
        // 4. Omitted key (deletion) on unlocked positions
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

    boolean allowed(Dict.Entry e, int start, List<String> locks, List<Integer> breaks) {
        if (locks.isEmpty() && breaks.isEmpty()) return true;
        List<String> parts = dict.splitWordSyllables(e.word, e.key);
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
        filterDeleted(pool);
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
        filterDeleted(pool);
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
            List<String> parts = dict.splitWordSyllables(text, key);
            if (!result.contains(parts)) result.add(parts);
        }
        for (List<String> parts : Syllables.options(input, mode == Dict.MODE_T9, 96)) {
            if (!result.contains(parts)) result.add(parts);
        }
        return result;
    }

    private boolean isComposedTwoChar(Cand c, int inputLen) {
        if (c == null || c.segCount != 2 || c.events != 0 || c.key.length() != inputLen) return false;
        if (c.word.length() != 2 || c.word.codePointCount(0, c.word.length()) != 2) return false;
        if (userLexicon != null && userLexicon.count(c.word) > 0) return false;
        return true;
    }

    private boolean isRarePolyphonicReading(Dict.Entry e) {
        if (e == null || e.word.length() != 1 || e.freq >= 800) return false;
        String primary = dict.primaryPinyinOf(e.word);
        return primary != null && !primary.equals(e.key);
    }

    private boolean isCommonTwoCharChars(Cand c) {
        if (c == null || c.entry == null || c.previous == null || c.previous.entry == null) return false;
        Dict.Entry e1 = c.previous.entry;
        Dict.Entry e2 = c.entry;
        if (e1.freq < 30 || e2.freq < 30) return false;
        if (isRarePolyphonicReading(e1) || isRarePolyphonicReading(e2)) return false;
        return neuralReranker.hasAllChars(c.word);
    }

    /**
     * Lightweight neural fluency reranking strictly for 2-char 1+1 composed slots.
     * Draws up to 32 vocab-safe, per-character-diversity-capped 1+1 candidates from the
     * wider {@code clean} beam (so unlisted real compounds like 抵税/续贷/公摊/封窗/戒糖 buried
     * beneath repeated X+谁 / X+带 unigram noise enter the neural pool without UNK distortion),
     * scores them in a single fast NEON pass (~1.5-2.5ms for 2-char strings), refills ONLY the
     * 1+1 slots (preserving all exact segCount==1 dict words, user phrases, and T9 completions
     * in their exact positions), and prunes/demotes severe 1+1 gibberish (地睡/低谁/第税).
     */
    private void rerankComposedTwoChar(List<Cand> result, List<Cand> clean, int inputLen, int max) {
        List<Integer> slotIndices = new ArrayList<>();
        java.util.Set<String> fixedWords = new java.util.HashSet<>();
        boolean hasExactSeg1 = false;
        for (int i = 0; i < result.size(); i++) {
            Cand c = result.get(i);
            if (isComposedTwoChar(c, inputLen)) {
                slotIndices.add(i);
            } else {
                fixedWords.add(c.word);
                if (c.segCount <= 1 && c.events == 0 && c.key.length() == inputLen) {
                    hasExactSeg1 = true;
                }
            }
        }
        if (slotIndices.isEmpty()) return;

        boolean largeModel = neuralReranker.isLargeModel();
        int poolCap = 144;
        List<Cand> pool = new ArrayList<>(poolCap);
        java.util.Set<String> seen = new java.util.HashSet<>(192);
        List<Cand> cleanSorted = ranked(clean, clean.size());
        // Because NeuralReranker.scoreBatch uses a prefix trie, scoring up to 144 2-char pairs
        // sharing <= 16 distinct first characters requires only ~17 transformer steps (~1-2ms NEON)
        // while guaranteeing unlisted compounds like 抵税/续贷/公摊/戒糖 are never starved out.
        for (int i = 0; i < cleanSorted.size() && pool.size() < poolCap; i++) {
            Cand c = cleanSorted.get(i);
            if (!isComposedTwoChar(c, inputLen) || !isCommonTwoCharChars(c)) continue;
            if (fixedWords.contains(c.word)) continue;
            if (userLexicon != null && userLexicon.isDeleted(c.word)) continue;
            if (seen.add(c.word)) {
                pool.add(c);
            }
        }
        if (pool.size() <= 1) return;

        List<String> words = new ArrayList<>(pool.size());
        for (Cand c : pool) words.add(c.word);
        double[] nnScores = neuralReranker.scoreBatch("", words, largeModel ? 24L : 14L);
        if (nnScores == null || nnScores.length != pool.size()) return;

        // For the larger 12.5M Pro model (sharper <BOS>->c1 sentence-start prior), separate
        // log P(c1|<BOS>) from conditional cohesion log P(c2|<BOS>,c1) via a single <BOS> pass
        // (~0.2 ms) so high-frequency sentence starters (需/所/共) do not double-count over true
        // unlisted compounds (续贷/锁单/戒糖).
        Map<Character, Double> firstCharLp = null;
        if (largeModel) {
            List<String> firstChars = new ArrayList<>(24);
            java.util.Set<Character> fcSeen = new java.util.HashSet<>(32);
            for (Cand c : pool) {
                char c1 = c.word.charAt(0);
                if (fcSeen.add(c1)) firstChars.add(String.valueOf(c1));
            }
            double[] fcScores = neuralReranker.scoreBatch("", firstChars, 8L);
            if (fcScores != null && fcScores.length == firstChars.size()) {
                firstCharLp = new HashMap<>(firstChars.size() * 2);
                for (int i = 0; i < firstChars.size(); i++) {
                    if (!Double.isNaN(fcScores[i])) {
                        firstCharLp.put(firstChars.get(i).charAt(0), fcScores[i]);
                    }
                }
            }
        }

        double bestNn = Double.NEGATIVE_INFINITY;
        for (double s : nnScores) {
            if (!Double.isNaN(s) && s > bestNn) bestNn = s;
        }
        if (bestNn == Double.NEGATIVE_INFINITY) return;

        final double[] fused = new double[pool.size()];
        Integer[] order = new Integer[pool.size()];
        for (int i = 0; i < pool.size(); i++) {
            order[i] = i;
            double nn = Double.isNaN(nnScores[i]) ? (bestNn - 6.0) : nnScores[i];
            if (firstCharLp != null && !Double.isNaN(nnScores[i])) {
                Double lp1 = firstCharLp.get(pool.get(i).word.charAt(0));
                if (lp1 != null) {
                    double lp2 = nn - lp1;
                    nn = 0.78 * lp1 + 1.15 * lp2;
                }
            }
            fused[i] = 0.16 * pool.get(i).score + nn;
        }
        Arrays.sort(order, new java.util.Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                int cmp = Double.compare(fused[b], fused[a]);
                return cmp != 0 ? cmp : Double.compare(pool.get(b).score, pool.get(a).score);
            }
        });

        Map<String, Double> nnMap = new HashMap<>(pool.size() * 2);
        for (int i = 0; i < pool.size(); i++) {
            if (!Double.isNaN(nnScores[i])) nnMap.put(pool.get(i).word, nnScores[i]);
        }

        int refill = Math.min(slotIndices.size(), order.length);
        for (int k = 0; k < refill; k++) {
            result.set(slotIndices.get(k), pool.get(order[k]));
        }
        // When T9 completions/corrections left room below max, also surface up to 3 additional
        // high-fluency 1+1 composed candidates (e.g. unlisted 抵税/续贷/封窗) on Page 1.
        int extraAdded = 0;
        for (int k = refill; k < order.length && result.size() < max && extraAdded < 3; k++) {
            Cand extra = pool.get(order[k]);
            Double nn = nnMap.get(extra.word);
            if (nn == null || nn < -17.5 || nn < bestNn - 2.0) break;
            if (!contains(result, extra.word)) {
                result.add(extra);
                extraAdded++;
            }
        }

        // Prune excessive unattested 1+1 gibberish (e.g. 地睡/低谁/第税/敌谁) once sufficient
        // exact or fluent candidates exist, keeping top fluent 1+1 slots and all exact words intact.
        List<Cand> kept = new ArrayList<>(result.size());
        int keptTwoChar = 0;
        for (int i = 0; i < result.size(); i++) {
            Cand c = result.get(i);
            if (isComposedTwoChar(c, inputLen)) {
                Double nn = nnMap.get(c.word);
                boolean fluent = nn != null && nn >= Math.max(-18.2, bestNn - 2.4);
                boolean severe = nn != null
                        && ((nn < -18.4 && nn < bestNn - 2.3)
                            || (hasExactSeg1 && nn < -19.0));
                int minKeep = hasExactSeg1 ? 2 : 5;
                if (severe && keptTwoChar >= minKeep && (i > 0 || hasExactSeg1)) {
                    continue;
                }
                if (!fluent && nn == null && keptTwoChar >= minKeep && (i > 0 || hasExactSeg1)) {
                    continue;
                }
                keptTwoChar++;
            }
            kept.add(c);
        }
        if (kept.size() < result.size() && !kept.isEmpty()) {
            result.clear();
            result.addAll(kept);
        }
    }

    private void filterDeleted(List<Cand> list) {
        if (userLexicon == null || !userLexicon.hasDeletedWords() || list.isEmpty()) return;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (userLexicon.isDeleted(list.get(i).word)) {
                list.remove(i);
            }
        }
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

    private List<String> candSyllables(Cand c) {
        List<String> out = new ArrayList<>();
        appendCandSyllables(c, out);
        return out;
    }

    private void appendCandSyllables(Cand c, List<String> out) {
        if (c == null) return;
        if (c.previous != null) appendCandSyllables(c.previous, out);
        if (c.entry != null) out.addAll(dict.splitWordSyllables(c.entry.word, c.entry.key));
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
