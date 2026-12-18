package com.minime.ime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Offline 9-key (T9) error-tolerant lattice decoder.
 *
 * Covers:
 *   - orthogonal / diagonal neighbour substitutions (with optional touch-offset reweighting)
 *   - duplicate / adjacent-key insertions (with optional inter-key timing reweighting)
 *   - key omissions (deletions) and intra-/cross-syllable transpositions
 *   - T9 fuzzy pinyin (zh/z, ch/c, sh/s, ang/an, eng/en, ing/in, n/l, f/h)
 *   - consecutive same-direction key drift ("burst2 / burst3") counted as one error event
 *   - multi-word sentence decoding and multiple independent errors within a length-scaled budget
 */
public final class T9Corrector {

    /** Optional per-keystroke touch metadata from KeyboardView. */
    public static final class Tap {
        public final char digit;
        /** Normalized offset from key center in [-1, 1]; Float.NaN if unavailable. */
        public final float nx;
        public final float ny;
        /** Event timestamp in ms; <= 0 if unavailable. */
        public final long timeMs;

        public Tap(char digit, float nx, float ny, long timeMs) {
            this.digit = digit;
            this.nx = nx;
            this.ny = ny;
            this.timeMs = timeMs;
        }

        public boolean hasCoords() {
            return !Float.isNaN(nx) && !Float.isNaN(ny);
        }
    }

    static final double SUB_ORTH = 4.2;
    static final double SUB_DIAG = 4.8;
    static final double BURST_NEXT = 0.8;
    static final double INS_DUP = 3.8;
    static final double INS_ADJ = 4.5;
    static final double DELETE_COST = 4.6;
    static final double TRANSPOSE_COST = 4.2;
    static final double FUZZY_COST = 3.2;

    private static final double MAX_SYL_COST = 6.6;
    private static final int SPAN_KEEP = 10;
    private static final int EDGE_EDIT_KEEP = 12;
    private static final int WORD_EVENTS = 2;
    private static final double WORD_COST = 8.6;
    private static final int MAX_WORD_SYLLABLES = 4;

    // Keypad coordinates for digits '2'..'9' (index = digit - '0')
    private static final int[] ROW = {-1, 0, 0, 0, 1, 1, 1, 2, 2, 2};
    private static final int[] COL = {-1, 0, 1, 2, 0, 1, 2, 0, 1, 2};

    private static final String[][] FUZZY_RULES = {
            {"zh", "z"}, {"ch", "c"}, {"sh", "s"},
            {"z", "zh"}, {"c", "ch"}, {"s", "sh"},
            {"ang", "an"}, {"eng", "en"}, {"ing", "in"},
            {"an", "ang"}, {"en", "eng"}, {"in", "ing"},
            {"n", "l"}, {"l", "n"}, {"f", "h"}, {"h", "f"}
    };

    static final class SylOption {
        final String code;
        final float cost;
        final byte events;
        final boolean fuzzy;

        SylOption(String code, float cost, byte events, boolean fuzzy) {
            this.code = code;
            this.cost = cost;
            this.events = events;
            this.fuzzy = fuzzy;
        }
    }

    private static final class Edge {
        final int end;
        final String code;
        final double cost;
        final int events;

        Edge(int end, String code, double cost, int events) {
            this.end = end;
            this.code = code;
            this.cost = cost;
            this.events = events;
        }
    }

    private static final class Frontier {
        final String form;
        final float cost;
        final byte events;
        final byte lastPos;
        final byte lastDr;
        final byte lastDc;

        Frontier(String form, float cost, byte events, byte lastPos, byte lastDr, byte lastDc) {
            this.form = form;
            this.cost = cost;
            this.events = events;
            this.lastPos = lastPos;
            this.lastDr = lastDr;
            this.lastDc = lastDc;
        }
    }

    private static final class TableHolder {
        static final Map<String, SylOption[]> TABLE = buildTypoTable();
    }

    private T9Corrector() {
    }

    static int budget(int n) {
        if (n < 3) return 0;
        if (n <= 5) return 1;
        if (n <= 10) return 2;
        if (n <= 16) return 3;
        return 4;
    }

    static double margin(int n) {
        return n <= 5 ? 1.5 : 1.0;
    }

    static boolean isNeighbour(char a, char b) {
        if (a < '2' || a > '9' || b < '2' || b > '9' || a == b) return false;
        int dr = Math.abs(ROW[a - '0'] - ROW[b - '0']);
        int dc = Math.abs(COL[a - '0'] - COL[b - '0']);
        return dr <= 1 && dc <= 1;
    }

    static double staticSubCost(char a, char b) {
        int dr = Math.abs(ROW[a - '0'] - ROW[b - '0']);
        int dc = Math.abs(COL[a - '0'] - COL[b - '0']);
        return (dr == 0 || dc == 0) ? SUB_ORTH : SUB_DIAG;
    }

    /** Adjusts substitution cost using touch coordinates and learned personal offsets/confusions. */
    static double subCost(char typed, char target, Tap tap) {
        return subCost(typed, target, tap, null, false);
    }

    static double subCost(char typed, char target, Tap tap, UserLexicon user, boolean landscape) {
        double base = staticSubCost(typed, target);
        if (user != null) {
            base = Math.max(2.0, base - user.personalSubDiscount(typed, target));
        }
        if (tap == null || !tap.hasCoords()) return base;
        float adjNx = tap.nx - (user == null ? 0f : user.touchOffsetX(landscape, typed));
        float adjNy = tap.ny - (user == null ? 0f : user.touchOffsetY(landscape, typed));
        int dr = ROW[target - '0'] - ROW[typed - '0'];
        int dc = COL[target - '0'] - COL[typed - '0'];
        double norm = Math.sqrt(dr * dr + dc * dc);
        if (norm == 0) return base;
        // Projection of de-biased touch offset onto the direction toward target key
        double proj = (dc * adjNx + dr * adjNy) / norm;
        if (proj >= 0.20) {
            double reduction = Math.min(2.6, (proj - 0.15) * 5.0);
            return Math.max(1.4, base - reduction);
        }
        if (proj <= -0.15) {
            return base + 2.0;
        }
        if (Math.abs(adjNx) < 0.15f && Math.abs(adjNy) < 0.15f) {
            return base + 1.2;
        }
        return base;
    }

    /** Adjusts extra-key insertion cost using inter-key timing when available. */
    static double insCost(String input, int i, List<Tap> taps) {
        boolean dup = i > 0 && input.charAt(i) == input.charAt(i - 1);
        double base = dup ? INS_DUP : INS_ADJ;
        if (taps == null || i <= 0 || i >= taps.size()) return base;
        long t1 = taps.get(i).timeMs;
        long t0 = taps.get(i - 1).timeMs;
        if (t1 <= 0 || t0 <= 0) return base;
        long dt = t1 - t0;
        if (dup) {
            if (dt >= 0 && dt < 100) return 2.2;
            if (dt > 250) return 4.8;
        } else if (dt >= 0 && dt < 75 && isNeighbour(input.charAt(i), input.charAt(i - 1))) {
            return 3.0;
        }
        return base;
    }

    /** Adjusts a precompiled syllable edge's cost with touch/timing/personal signals. */
    private static double adjustEdgeCost(String typed, String target, double baseCost, int start,
                                         List<Tap> taps, UserLexicon user, boolean landscape) {
        if (typed.length() == target.length()) {
            int diffs = 0;
            int diffPos = -1;
            for (int k = 0; k < typed.length(); k++) {
                if (typed.charAt(k) != target.charAt(k)) {
                    diffs++;
                    diffPos = k;
                }
            }
            if (diffs == 1 && isNeighbour(typed.charAt(diffPos), target.charAt(diffPos))) {
                double staticC = staticSubCost(typed.charAt(diffPos), target.charAt(diffPos));
                Tap tap = (taps != null && start + diffPos < taps.size()) ? taps.get(start + diffPos) : null;
                double dynC = subCost(typed.charAt(diffPos), target.charAt(diffPos), tap, user, landscape);
                return Math.max(1.2, baseCost - staticC + dynC);
            }
            if (diffs >= 2 && taps != null && taps.size() >= start + typed.length()) {
                double delta = 0;
                for (int k = 0; k < typed.length(); k++) {
                    if (typed.charAt(k) != target.charAt(k) && isNeighbour(typed.charAt(k), target.charAt(k))) {
                        Tap tap = taps.get(start + k);
                        if (tap != null && tap.hasCoords()) {
                            float adjNx = tap.nx - (user == null ? 0f : user.touchOffsetX(landscape, typed.charAt(k)));
                            float adjNy = tap.ny - (user == null ? 0f : user.touchOffsetY(landscape, typed.charAt(k)));
                            int dr = ROW[target.charAt(k) - '0'] - ROW[typed.charAt(k) - '0'];
                            int dc = COL[target.charAt(k) - '0'] - COL[typed.charAt(k) - '0'];
                            double norm = Math.sqrt(dr * dr + dc * dc);
                            double proj = (dc * adjNx + dr * adjNy) / norm;
                            if (proj >= 0.18) delta -= Math.min(1.2, proj * 2.5);
                            else if (proj <= -0.18) delta += 1.0;
                        }
                    }
                }
                return Math.max(1.8, baseCost + delta);
            }
        } else if (typed.length() == target.length() + 1 && taps != null && taps.size() >= start + typed.length()) {
            for (int k = 1; k < typed.length(); k++) {
                if (typed.charAt(k) == typed.charAt(k - 1)) {
                    long dt = taps.get(start + k).timeMs - taps.get(start + k - 1).timeMs;
                    if (dt > 0 && dt < 100) return Math.max(2.0, baseCost - 1.4);
                    if (dt > 250) return baseCost + 0.8;
                }
            }
        }
        return baseCost;
    }

    /**
     * Runs the syllable-lattice + word-level beam decoder and returns edited
     * candidate paths (always with events > 0).
     */
    static List<PinyinEngine.Cand> decode(String input, Dict dict, PinyinEngine engine,
                                          List<Tap> taps, boolean allowIndel,
                                          UserLexicon user, boolean landscape) {
        return decode(input, dict, engine, taps, allowIndel, user, landscape, Collections.<String>emptyList());
    }

    /**
     * Lock-prefix-aware syllable-lattice + word-beam decoder.
     * Locked prefix syllables in {@code locks} remain strictly uneditable (exact
     * reading & boundaries preserved), while the unlocked suffix runs the full
     * error-tolerant lattice (substitutions, indels, transpositions, fuzzy, multi-word).
     */
    static List<PinyinEngine.Cand> decode(String input, Dict dict, PinyinEngine engine,
                                          List<Tap> taps, boolean allowIndel,
                                          UserLexicon user, boolean landscape,
                                          List<String> locks) {
        return decode(input, dict, engine, taps, allowIndel, user, landscape, locks, 0L);
    }

    static List<PinyinEngine.Cand> decode(String input, Dict dict, PinyinEngine engine,
                                          List<Tap> taps, boolean allowIndel,
                                          UserLexicon user, boolean landscape,
                                          List<String> locks, long budgetMs) {
        int n = input.length();
        int maxEvents = budget(n);
        if (maxEvents == 0 || n > 40) return Collections.emptyList();
        Map<String, SylOption[]> table = TableHolder.TABLE;
        long deadlineNs = (budgetMs > 0 && n > 28) ? (System.nanoTime() + budgetMs * 1_000_000L) : Long.MAX_VALUE;
        int editKeep = n > 28 ? 8 : EDGE_EDIT_KEEP;

        boolean hasLocks = locks != null && !locks.isEmpty();
        boolean hasTrailingInit = false;
        int lockLen = 0;
        int[] lockEnds = null;
        String[] lockCodes = null;
        if (hasLocks) {
            lockEnds = new int[n];
            lockCodes = new String[n];
            for (String s : locks) {
                String code = Syllables.code(s);
                if (code == null || lockLen + code.length() > n) return Collections.emptyList();
                if (!input.regionMatches(lockLen, code, 0, code.length())) return Collections.emptyList();
                if (!Syllables.isSyllable(s)) {
                    // Trailing initial lock (e.g. ["bang", "b"]): do not freeze a 1-digit syllable edge;
                    // PinyinEngine.allowed() enforces startsWith(s) on any full syllable starting at lockLen.
                    if (lockLen + code.length() >= n) return Collections.emptyList();
                    hasTrailingInit = true;
                    break;
                }
                lockEnds[lockLen] = lockLen + code.length();
                lockCodes[lockLen] = code;
                lockLen += code.length();
            }
            if (lockLen >= n) return Collections.emptyList();
        }
        @SuppressWarnings("unchecked")
        List<Edge>[] exactEdges = new List[n];
        @SuppressWarnings("unchecked")
        List<Edge>[] editEdges = new List[n];

        for (int i = 0; i < n; i++) {
            List<Edge> ex = new ArrayList<Edge>(8);
            List<Edge> ed = new ArrayList<Edge>(editKeep + 4);
            if (hasLocks && i < lockLen) {
                // Strictly lock the prefix: only the exact locked syllable boundary is allowed, zero edits.
                if (lockEnds[i] > 0) {
                    ex.add(new Edge(lockEnds[i], lockCodes[i], 0.0, 0));
                }
                exactEdges[i] = ex;
                editEdges[i] = ed;
                continue;
            }
            int maxEnd = Math.min(n, i + 7);
            for (int j = i + 1; j <= maxEnd; j++) {
                String span = input.substring(i, j);
                SylOption[] opts = table.get(span);
                if (opts == null) continue;
                int spanEdits = 0;
                for (SylOption opt : opts) {
                    if (opt.events == 0) {
                        ex.add(new Edge(j, opt.code, 0.0, 0));
                    } else if (opt.events <= maxEvents && spanEdits < 4) {
                        if (!allowIndel && !opt.fuzzy && opt.code.length() != span.length()) continue;
                        double adj = adjustEdgeCost(span, opt.code, opt.cost, i, taps, user, landscape);
                        ed.add(new Edge(j, opt.code, adj, opt.events));
                        spanEdits++;
                    }
                }
            }
            if (ed.size() > editKeep) {
                Collections.sort(ed, new Comparator<Edge>() {
                    @Override public int compare(Edge a, Edge b) {
                        // Slightly favour longer spans so 4-6 key burst syllables aren't starved by 1-2 key edits
                        double sa = a.cost - 0.35 * (a.end - b.end);
                        return Double.compare(sa, b.cost);
                    }
                });
                ed = new ArrayList<Edge>(ed.subList(0, editKeep));
            }
            exactEdges[i] = ex;
            editEdges[i] = ed;
        }

        // Collect word hits per (start, end)
        Map<Integer, List<PinyinEngine.Cand>> hits = new HashMap<Integer, List<PinyinEngine.Cand>>();
        Map<String, List<Dict.Entry>> exactCache = new HashMap<String, List<Dict.Entry>>(256);
        Map<String, Boolean> prefixCache = new HashMap<String, Boolean>(256);
        int maxWordEvents = n > 12 ? 1 : Math.min(maxEvents, WORD_EVENTS);
        int maxWordSyls = n > 12 ? 3 : MAX_WORD_SYLLABLES;
        int maxSpan = n > 28 ? 16 : 24;
        List<Integer> noBreaks = Collections.emptyList();

        for (int s = 0; s < n; s++) {
            if (deadlineNs != Long.MAX_VALUE && (s & 3) == 0 && System.nanoTime() > deadlineNs) {
                return Collections.emptyList();
            }
            if (hasLocks && s < lockLen && lockEnds[s] == 0) continue;
            int maxE = Math.min(n, s + maxSpan);
            boolean needLockFilter = hasLocks && (s < lockLen || (hasTrailingInit && s == lockLen));
            for (int e = s + 1; e <= maxE; e++) {
                String sub = input.substring(s, e);
                if (!cachedHasPrefix(dict, prefixCache, sub)) break;
                if (hasLocks && e < lockLen && lockEnds[e] == 0) continue;
                if (!dict.hasKeyLength(e - s)) continue;
                List<Dict.Entry> ents = needLockFilter
                        ? dict.exact(sub, Dict.MODE_T9)
                        : cachedExactTop(dict, exactCache, sub, 12);
                if (!ents.isEmpty()) {
                    List<PinyinEngine.Cand> exactHits = new ArrayList<PinyinEngine.Cand>(ents.size());
                    for (Dict.Entry ent : ents) {
                        if (!needLockFilter || engine.allowed(ent, s, locks, noBreaks)) {
                            exactHits.add(engine.makeWord(ent, 0.0, 0));
                        }
                    }
                    if (!exactHits.isEmpty()) {
                        Collections.sort(exactHits);
                        if (exactHits.size() > 10) exactHits = new ArrayList<PinyinEngine.Cand>(exactHits.subList(0, 10));
                        hits.put(spanKey(s, e), exactHits);
                    }
                }
            }

            // Iterative DFS for words containing >= 1 edited syllable
            List<DfsState> stack = new ArrayList<DfsState>(24);
            stack.add(new DfsState(s, "", 0.0, 0, 0));
            while (!stack.isEmpty()) {
                DfsState st = stack.remove(stack.size() - 1);
                for (Edge edge : exactEdges[st.pos]) {
                    String nc = st.codes + edge.code;
                    if (!cachedHasPrefix(dict, prefixCache, nc)) continue;
                    if (st.events > 0) {
                        addWordHits(hits, s, edge.end, nc, st.cost, st.events, dict, engine,
                                needLockFilter ? locks : null, noBreaks, exactCache);
                    }
                    if (edge.end < n && st.ns + 1 < maxWordSyls) {
                        stack.add(new DfsState(edge.end, nc, st.cost, st.events, st.ns + 1));
                    }
                }
                if (st.events < maxWordEvents) {
                    List<Edge> eList = editEdges[st.pos];
                    int limit = st.events == 0 ? eList.size() : Math.min(4, eList.size());
                    for (int idx = 0; idx < limit; idx++) {
                        Edge edge = eList.get(idx);
                        int nev = st.events + edge.events;
                        double ncost = st.cost + edge.cost;
                        if (nev > maxWordEvents || ncost > WORD_COST) continue;
                        String nc = st.codes + edge.code;
                        if (!cachedHasPrefix(dict, prefixCache, nc)) continue;
                        addWordHits(hits, s, edge.end, nc, ncost, nev, dict, engine,
                                needLockFilter ? locks : null, noBreaks, exactCache);
                        if (edge.end < n && st.ns + 1 < maxWordSyls) {
                            stack.add(new DfsState(edge.end, nc, ncost, nev, st.ns + 1));
                        }
                    }
                }
            }
        }

        for (Map.Entry<Integer, List<PinyinEngine.Cand>> entry : hits.entrySet()) {
            entry.setValue(PinyinEngine.ranked(entry.getValue(), n > 28 ? 6 : 10));
        }

        // Beam search over word lattice
        List<List<PinyinEngine.Cand>> paths = new ArrayList<List<PinyinEngine.Cand>>(n + 1);
        for (int i = 0; i <= n; i++) paths.add(new ArrayList<PinyinEngine.Cand>());
        paths.get(0).add(new PinyinEngine.Cand("", "", 0.0, null, null, 0));
        int beam = n <= 12 ? 48 : (n <= 28 ? 28 : 14);

        for (int end = 1; end <= n; end++) {
            if (deadlineNs != Long.MAX_VALUE && (end & 3) == 0 && System.nanoTime() > deadlineNs) {
                return Collections.emptyList();
            }
            List<PinyinEngine.Cand> choices = new ArrayList<PinyinEngine.Cand>();
            int minStart = Math.max(0, end - maxSpan);
            for (int start = minStart; start < end; start++) {
                List<PinyinEngine.Cand> prevs = paths.get(start);
                if (prevs.isEmpty()) continue;
                List<PinyinEngine.Cand> wordHits = hits.get(spanKey(start, end));
                if (wordHits == null) continue;
                double wp = start == 0 ? 0.0 : PinyinEngine.WORD_PENALTY;
                for (PinyinEngine.Cand h : wordHits) {
                    for (PinyinEngine.Cand p : prevs) {
                        int ev = p.events + h.events;
                        if (ev > maxEvents) continue;
                        double tb = start == 0
                                ? engine.contextBonus(h.word)
                                : engine.transitionBonus(p.lastWord, h.word, end == n, h.key);
                        int bg = p.bigramHits + (start > 0 && engine.hasExplicitTransition(p.lastWord, h.word) ? 1 : 0);
                        choices.add(new PinyinEngine.Cand(
                                p.word + h.word, p.key + h.key,
                                p.score + h.score - wp + tb, p, h.entry, ev, bg));
                    }
                }
            }
            paths.set(end, PinyinEngine.ranked(choices, beam));
        }

        List<PinyinEngine.Cand> out = new ArrayList<PinyinEngine.Cand>();
        for (PinyinEngine.Cand c : paths.get(n)) {
            if (c.events > 0) out.add(c);
        }
        return out;
    }

    private static int spanKey(int s, int e) {
        return (s << 8) | e;
    }

    private static boolean cachedHasPrefix(Dict dict, Map<String, Boolean> cache, String code) {
        Boolean v = cache.get(code);
        if (v != null) return v.booleanValue();
        boolean res = dict.hasPrefix(code, Dict.MODE_T9);
        cache.put(code, res ? Boolean.TRUE : Boolean.FALSE);
        return res;
    }

    private static List<Dict.Entry> cachedExactTop(Dict dict, Map<String, List<Dict.Entry>> cache,
                                                   String code, int limit) {
        List<Dict.Entry> v = cache.get(code);
        if (v != null) return v;
        List<Dict.Entry> res = dict.exactTop(code, Dict.MODE_T9, limit);
        cache.put(code, res);
        return res;
    }

    private static void addWordHits(Map<Integer, List<PinyinEngine.Cand>> hits, int start, int end,
                                    String code, double cost, int events, Dict dict, PinyinEngine engine,
                                    List<String> locks, List<Integer> breaks,
                                    Map<String, List<Dict.Entry>> exactCache) {
        List<Dict.Entry> ents = locks == null
                ? cachedExactTop(dict, exactCache, code, 10)
                : dict.exact(code, Dict.MODE_T9);
        if (ents.isEmpty()) return;
        int key = spanKey(start, end);
        List<PinyinEngine.Cand> list = hits.get(key);
        if (list == null) {
            list = new ArrayList<PinyinEngine.Cand>(8);
            hits.put(key, list);
        }
        if (ents.size() <= 8) {
            for (Dict.Entry ent : ents) {
                if (locks == null || engine.allowed(ent, start, locks, breaks)) {
                    double extra = (end - start > code.length() && start == 0
                            && ent.word.codePointCount(0, ent.word.length()) == 1
                            && cost >= INS_ADJ - 0.1) ? 2.4 : 0.0;
                    list.add(engine.makeWord(ent, cost + extra, events));
                }
            }
        } else {
            List<PinyinEngine.Cand> tmp = new ArrayList<PinyinEngine.Cand>(ents.size());
            for (Dict.Entry ent : ents) {
                if (locks == null || engine.allowed(ent, start, locks, breaks)) {
                    double extra = (end - start > code.length() && start == 0
                            && ent.word.codePointCount(0, ent.word.length()) == 1
                            && cost >= INS_ADJ - 0.1) ? 2.4 : 0.0;
                    tmp.add(engine.makeWord(ent, cost + extra, events));
                }
            }
            Collections.sort(tmp);
            int lim = Math.min(6, tmp.size());
            for (int i = 0; i < lim; i++) list.add(tmp.get(i));
        }
    }

    private static final class DfsState {
        final int pos;
        final String codes;
        final double cost;
        final int events;
        final int ns;

        DfsState(int pos, String codes, double cost, int events, int ns) {
            this.pos = pos;
            this.codes = codes;
            this.cost = cost;
            this.events = events;
            this.ns = ns;
        }
    }

    // --------------------------------------------------------- typo table build

    private static Map<String, SylOption[]> buildTypoTable() {
        String[] all = Syllables.allSyllables();
        Map<String, Set<String>> codeToSyls = new HashMap<String, Set<String>>();
        for (String s : all) {
            String c = Syllables.code(s);
            if (c == null) continue;
            Set<String> set = codeToSyls.get(c);
            if (set == null) {
                set = new HashSet<String>();
                codeToSyls.put(c, set);
            }
            set.add(s);
        }

        List<Seed> seeds = new ArrayList<Seed>(codeToSyls.size() * 2);
        for (String code : codeToSyls.keySet()) {
            seeds.add(new Seed(code, code, 0.0f, (byte) 0));
        }
        for (String s : all) {
            String sc = Syllables.code(s);
            if (sc == null) continue;
            for (String[] rule : FUZZY_RULES) {
                String v = applyFuzzy(s, rule[0], rule[1]);
                if (v == null) continue;
                String vc = Syllables.code(v);
                if (vc != null && !vc.equals(sc)) {
                    Set<String> validSet = codeToSyls.get(vc);
                    if (validSet != null && validSet.contains(v)) {
                        seeds.add(new Seed(vc, sc, (float) FUZZY_COST, (byte) 1));
                    }
                }
                // Also allow simultaneous initial + final fuzzy in one syllable (e.g. san <-> shang)
                for (String[] rule2 : FUZZY_RULES) {
                    String v2 = applyFuzzy(v, rule2[0], rule2[1]);
                    if (v2 == null || v2.equals(s) || v2.equals(v)) continue;
                    String vc2 = Syllables.code(v2);
                    if (vc2 != null && !vc2.equals(sc)) {
                        Set<String> validSet2 = codeToSyls.get(vc2);
                        if (validSet2 != null && validSet2.contains(v2)) {
                            seeds.add(new Seed(vc2, sc, (float) (FUZZY_COST + 0.6), (byte) 1));
                        }
                    }
                }
            }
        }

        Map<String, Map<String, SylOption>> raw = new HashMap<String, Map<String, SylOption>>(32768);
        for (Seed seed : seeds) {
            putOption(raw, seed.form, seed.code, seed.cost, seed.events, seed.events > 0);
            int maxEv = seed.code.length() >= 3 ? 2 : 1;
            List<Frontier> frontier = new ArrayList<Frontier>(1);
            frontier.add(new Frontier(seed.form, seed.cost, seed.events, (byte) -2, (byte) 0, (byte) 0));
            for (int depth = 0; depth < 3 && !frontier.isEmpty(); depth++) {
                List<Frontier> next = new ArrayList<Frontier>();
                for (Frontier f : frontier) {
                    expandOneEdit(f, seed.code, maxEv, raw, next);
                }
                frontier = next;
            }
        }

        Map<String, SylOption[]> result = new HashMap<String, SylOption[]>(raw.size() * 2);
        Comparator<SylOption> cmp = new Comparator<SylOption>() {
            @Override public int compare(SylOption a, SylOption b) {
                int d = Float.compare(a.cost, b.cost);
                return d != 0 ? d : Integer.compare(a.events, b.events);
            }
        };
        for (Map.Entry<String, Map<String, SylOption>> entry : raw.entrySet()) {
            List<SylOption> list = new ArrayList<SylOption>(entry.getValue().values());
            Collections.sort(list, cmp);
            List<SylOption> kept = new ArrayList<SylOption>(Math.min(list.size(), SPAN_KEEP + 1));
            for (SylOption opt : list) {
                if (opt.events == 0 || kept.size() < SPAN_KEEP) {
                    kept.add(opt);
                }
            }
            result.put(entry.getKey(), kept.toArray(new SylOption[kept.size()]));
        }
        return result;
    }

    private static void putOption(Map<String, Map<String, SylOption>> raw,
                                  String form, String code, float cost, byte events) {
        putOption(raw, form, code, cost, events, false);
    }

    private static void putOption(Map<String, Map<String, SylOption>> raw,
                                  String form, String code, float cost, byte events, boolean fuzzy) {
        if (cost > MAX_SYL_COST || form.isEmpty()) return;
        Map<String, SylOption> m = raw.get(form);
        if (m == null) {
            m = new HashMap<String, SylOption>(4);
            raw.put(form, m);
        }
        SylOption old = m.get(code);
        if (old == null || cost < old.cost || (cost == old.cost && events < old.events)) {
            m.put(code, new SylOption(code, cost, events, fuzzy || (old != null && old.fuzzy)));
        } else if (fuzzy && !old.fuzzy) {
            m.put(code, new SylOption(code, old.cost, old.events, true));
        }
    }

    private static void expandOneEdit(Frontier f, String trueCode, int maxEv,
                                      Map<String, Map<String, SylOption>> raw, List<Frontier> next) {
        String form = f.form;
        int n = form.length();
        // 1. Neighbour substitutions (with burst continuation)
        for (int i = 0; i < n; i++) {
            char ch = form.charAt(i);
            String nb = Syllables.neighbours(ch);
            for (int j = 0; j < nb.length(); j++) {
                char k = nb.charAt(j);
                if (k < '2' || k > '9') continue;
                byte dr = (byte) (ROW[k - '0'] - ROW[ch - '0']);
                byte dc = (byte) (COL[k - '0'] - COL[ch - '0']);
                boolean burst = f.lastPos >= 0 && Math.abs(f.lastPos - i) == 1
                        && f.lastDr == dr && f.lastDc == dc;
                int de = burst ? 0 : 1;
                int e2 = f.events + de;
                if (e2 > maxEv) continue;
                float c2 = f.cost + (float) (burst ? BURST_NEXT : staticSubCost(ch, k));
                if (c2 > MAX_SYL_COST) continue;
                String f2 = form.substring(0, i) + k + form.substring(i + 1);
                putOption(raw, f2, trueCode, c2, (byte) e2);
                if (de == 0 || e2 < maxEv) {
                    next.add(new Frontier(f2, c2, (byte) e2, (byte) i, dr, dc));
                }
            }
        }
        if (f.events >= maxEv) return;
        int e2 = f.events + 1;
        // 2. Duplicate & adjacent insertions, deletions, transpositions
        for (int i = 0; i < n; i++) {
            char ch = form.charAt(i);
            float cDup = f.cost + (float) INS_DUP;
            if (cDup <= MAX_SYL_COST) {
                String f2 = form.substring(0, i + 1) + ch + form.substring(i + 1);
                putOption(raw, f2, trueCode, cDup, (byte) e2);
                if (e2 < maxEv) next.add(new Frontier(f2, cDup, (byte) e2, (byte) -2, (byte) 0, (byte) 0));
            }
            float cAdj = f.cost + (float) INS_ADJ;
            if (cAdj <= MAX_SYL_COST) {
                String nb = Syllables.neighbours(ch);
                for (int j = 0; j < nb.length(); j++) {
                    char k = nb.charAt(j);
                    if (k < '2' || k > '9') continue;
                    String fAfter = form.substring(0, i + 1) + k + form.substring(i + 1);
                    putOption(raw, fAfter, trueCode, cAdj, (byte) e2);
                    String fBefore = form.substring(0, i) + k + form.substring(i);
                    putOption(raw, fBefore, trueCode, cAdj, (byte) e2);
                }
            }
            if (n > 1) {
                float cDel = f.cost + (float) DELETE_COST;
                if (cDel <= MAX_SYL_COST) {
                    String f2 = form.substring(0, i) + form.substring(i + 1);
                    putOption(raw, f2, trueCode, cDel, (byte) e2);
                    if (e2 < maxEv) next.add(new Frontier(f2, cDel, (byte) e2, (byte) -2, (byte) 0, (byte) 0));
                }
            }
            if (i + 1 < n && ch != form.charAt(i + 1)) {
                float cTr = f.cost + (float) TRANSPOSE_COST;
                if (cTr <= MAX_SYL_COST) {
                    String f2 = form.substring(0, i) + form.charAt(i + 1) + ch + form.substring(i + 2);
                    putOption(raw, f2, trueCode, cTr, (byte) e2);
                    if (e2 < maxEv) next.add(new Frontier(f2, cTr, (byte) e2, (byte) -2, (byte) 0, (byte) 0));
                }
            }
        }
    }

    private static String applyFuzzy(String s, String a, String b) {
        if (a.equals("ang") || a.equals("eng") || a.equals("ing")
                || a.equals("an") || a.equals("en") || a.equals("in")) {
            if (!s.endsWith(a)) return null;
            if ((a.equals("an") || a.equals("en") || a.equals("in")) && s.endsWith(a + "g")) return null;
            return s.substring(0, s.length() - a.length()) + b;
        }
        if (!s.startsWith(a)) return null;
        if ((a.equals("z") || a.equals("c") || a.equals("s")) && s.length() > 1 && s.charAt(1) == 'h') return null;
        return b + s.substring(a.length());
    }

    private static final class Seed {
        final String form;
        final String code;
        final float cost;
        final byte events;

        Seed(String form, String code, float cost, byte events) {
            this.form = form;
            this.code = code;
            this.cost = cost;
            this.events = events;
        }
    }
}
