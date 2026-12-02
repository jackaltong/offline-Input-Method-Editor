# MiniIME 1.31.0 Iteration Notes

Version: `1.31.0` (`versionCode = 44`)

## 1. Macro/Financial Lexicon & Context Rerank After Partial Commit (`jiangzhunjiangxi` / `降准` → `降息`)

- **Root causes**:
  1. `降准降息` and ~28 macro/monetary-policy/market phrases (`隔夜拆借`, `存款利率`, `挂牌利率`, `报价利率`, `净息差`, `不良贷款率`, `拨备覆盖率`, `资本充足率`, `窗口指导`, `沪股通`, `深股通`, `配债`, `化债`, `特别国债`, `专项债`, etc.) were missing from `dict.bin`, while `降息` (`freq=107`), `降准` (`freq=60`), and ~45 other core financial terms (`加息`, `社融`, `息差`, `利差`, `逆回购`, `同业存单`, `可转债`, `平仓`, `爆仓`, `建仓`, `做多`, `做空`, `两融`, `结汇`, `购汇`, etc.) were buried by low fallback frequencies.
  2. `PinyinEngine` previously required `contextText.length() >= 3` and `locks.isEmpty()` to trigger `NeuralReranker`, and only scored the top `6` candidates (`RERANK_TOP_K = 6`). Committing a 2-character word like `降准` (`len=2`, plus `commitPrefix` locking the remaining syllables `["jiang", "xi"]` without updating `lastCommittedWord` / `contextWord`) completely bypassed context-aware reranking even though the 4M neural LM already ranked `降息 (-8.82)` well ahead of `江西 (-10.83)`.
- **Fixes**:
  - Added 29 macro/monetary/market phrases to `tools/colloquial.tsv` and 58 ranking guardrails to `tools/lexicon/conversation-ranking.tsv`, rebuilding `app/src/main/assets/dict.bin` (`890,834` records).
  - Lowered context rerank threshold to `contextText.length() >= 2`, raised `RERANK_TOP_K` from `6` to `12`, and enabled context reranking when `locks` is set (locked remaining syllables after prefix commit).
  - Updated `ImeService.commitPrefix()` to set `lastCommittedWord` and `engine.setContextWord(...)` immediately upon partial commit so both `BigramLm` and `NeuralReranker` see the newly committed prefix word (`降准` + `jiangxi` → `降息` #1).

## 2. Systemic Pruning of Incoherent Multi-Word Candidate Salads (`准备爱和测` / `准备比和测` / `准备吃大颚`)

- **Root cause**: Not dictionary pollution and not neural hallucination — `PinyinEngine.sentences()` and `T9Corrector` previously dumped all 16–40 Cartesian multi-word beam combinations (including 4-word single-character chains such as `准备+爱+和+测`, `准备+比+和+册`, `准备+吃+大+颚`) into the candidate list with zero coherence pruning, and skipped neural scoring/pruning on 4+ char phrases whenever an exact dictionary entry existed.
- **Fixes**:
  - Tracked segment count (`segCount`) and longest consecutive single-character run (`maxSingleRun`) in `PinyinEngine.Cand` (O(1), zero allocation).
  - Added `PinyinEngine.pruneIncoherentComposed()` combining 4 systemic filters (preserving exact atomic words and short inputs untouched):
    1. Drops severely fragmented single-char salads (`maxSingleRun >= 3` and `segCount >= best.segCount + 2` when the top parse is clean);
    2. Drops fragmented 2+ single-char combos trailing a clean multi-char parse by `> 3.5`;
    3. Neural LM naturalness veto (`nn[i] < bestNn - 9.5`, i.e., `> 13,000×` less probable in natural Chinese);
    4. Engine score cliff (`> 8.5` below top after 3 fluent options) + long-sentence full-sentence cap (`<= 8` for `len >= 10`) so useful prefix shortcuts (`准备>`, `准>`) surface promptly instead of 20+ gibberish tail permutations.
  - Enabled neural reranking on long 4+ char exact phrases (`len >= 10`) while keeping exact-word #1 protection intact.

## 3. Jitter-Free 9-Key Composing Bar (Eliminated `[jkl]` / `[wxyz]` Explosions + Typo Highlight)

- **Root cause**: `Syllables.editingCells()` expanded every uncompleted 9-key digit into 5–6 char bracket groups (`[abc]`..`[wxyz]`), causing severe horizontal layout jumping while typing (`pinyin[jkl]`) and deleting (`pin’yin’le` → `pin’yin’[jkl]` → `pin’yin` → `pin’yi` → `pin’[wxyz]`), while also obscuring genuine typos.
- **Fixes**:
  - Replaced bracket expansion in `Syllables.editingCells()` with strictly **1 fixed-width (`12dp`) character per key**:
    - Complete syllables render normally (`CELL_NORMAL`);
    - Incomplete valid pinyin tails resolve to a single matching letter from `topKey` or common pinyin prefixes (`zh/ch/sh`, `l/s/d/z/c/n/h/t`) rendered in a soft muted tint (`CELL_PARTIAL`), eliminating all `[jkl]` jumps during typing and backspacing;
    - Unresolvable digits or auto-corrected typo positions (where `#1` is an edited `T9Corrector` candidate whose key differs from the typed digit, e.g., `zhunbeichiece` → `准备吃饭`) are flagged with `CELL_WARN` (amber tint + subtle 1.5dp underline in `KeyboardView.drawCompositionEditor`) so mistyped keys stand out immediately without layout jitter.

## 4. Verification

- All **15** test suites in `tools/test_engine.sh` pass (`ConversationRankingTest`: **70 checks**, `213` guardrail entries + `jiangzhunjiangxi`, `降准`+`jiangxi` unlocked/locked, `zhunbeichiece`/`zhunbeichifan` gibberish pruning, and `Syllables.editingCells` checks; `NeuralRerankerTest`: 29 checks, NEON `p50=2.13ms`, `p95=2.33ms`; `RegressionTest`: 1101; `T9CorrectionV2Test`: 57; `VaultStoreTest`: 25).
- Built, 16 KB page-aligned (`zipalign -P 16`), verified, and signed `MiniIME-1.31.0.apk`.
