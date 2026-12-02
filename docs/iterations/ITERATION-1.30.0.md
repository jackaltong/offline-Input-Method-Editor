# MiniIME 1.30.0 Iteration Notes

Version: `1.30.0` (`versionCode = 43`)

## 1. Systemic Dictionary & Ranking Fixes (Triggered by `shuidedailihang` / `shuide` / `shui`)

Auditing the reported 9-key failure (`shuidedailihang` → `说的大将` instead of `谁的代理行`, `shuide` missing `谁的`, `shui` missing `谁` with traditional variants ranked higher) uncovered **five systemic root causes** across the 890k-entry lexicon, all fixed structurally rather than as single-word patches:

1. **Missing colloquial / secondary single-character readings**:
   - `谁` only existed under `shei` (missing everyday spoken `shui`), while Traditional `誰` had `shui=8`. The same gap affected `那/nei`, `血/xie`, and `熟/shou`.
   - Added missing colloquial readings in `tools/colloquial.tsv` and ranking floors in `tools/lexicon/conversation-ranking.tsv` (including high-frequency `谁+X` phrases across both `shui` and `shei`).
2. **Archaic / rare polyphonic readings inheriting full wordfreq weights**:
   - Because `wordfreq.tsv` is keyed by character rather than `(character, pinyin)`, ultra-common characters leaked full modern weights onto archaic/rare readings (e.g. `说/shui=354813`, `和/hu=724436`, `将/qiang=194984`, `大/dai=169824`, `那/nuo=102329`, `万/mo=50119`, `听/yin=48978`, `区/ou=43652`, `见/xian=38905`, `行/heng=26915`, `派/pa=19055`, `若/re=16982`, etc.), hijacking Top-1 of 20+ everyday syllables.
   - Added `cap` rules for 28 archaic polyphonic single-char readings and 5 GB2312 traditional variants (`後/hou`, `麽/mo`, `於/wu`, `夥/huo`, `摺/zhe`) in `tools/lexicon/conversation-ranking.tsv`.
3. **1,341 uncalibrated non-GB2312 UTF-8→GBK mojibake & rare traditional single characters**:
   - Legacy dictionary rows not covered by `wordfreq.tsv` retained raw Jieba frequencies (e.g. `紝=11651`, `鐨=5901`, `簡=3221`, `鏈=2960`, `笉=2798`, `鈥=2416`, `涗=318`), pushing mojibake and rare traditional characters ahead of standard simplified characters.
   - Added idempotent `apply_systemic_cleanup()` in `tools/update_dict.py` to cap all 1,341 uncalibrated non-GB2312 single chars (excluding protected imported entries) to `4`.
4. **75+ banking / institutional `*行` terms misread as `...xing` instead of `...hang`**:
   - Terms like `代理行`, `承兑行`, `议付行`, `该行`, `欧洲央行`, `国家银行`, `外资银行`, `分支行` only had `...xing` readings.
   - Added automatic `...hang` reading synthesis for all banking/institution `*行` words in `tools/update_dict.py`, plus explicit banking phrases and ranking floors in `tools/colloquial.tsv` and `tools/lexicon/conversation-ranking.tsv`.
5. **High-frequency `谁的` (`shuide`/`sheide`) buried at fallback frequency `2`**:
   - Restored `谁的` and 15+ core `谁+X` conversational phrases to proper floor weights under both `shui` and `shei`.

## 2. Long-Text Typing Lag Root Cause & Optimizations

Profiling continuous 9-key typing from 6 to 45 keys revealed that long-text lag was **primarily a legacy engine bottleneck (~85–90%)**, amplified **secondarily (~10–15%)** by 30 fps dynamic-skin redraws in `KeyboardView`:

- **`PinyinEngine.sentenceTable()` reuse**: Previously `predictions` re-ran `sentences()` up to 6 extra times from index 0 on every incomplete-syllable keystroke, spiking `len=40` `clean_only` to `51.52 ms` on arm64 Mac (~150 ms on phone). Now `predictions` reuses the already-computed prefix DP table `sentPaths.get(start)` (dropping `len=40` `clean_only` from `51.52 ms → 8.52 ms`).
- **Zero-tail-allocation `Dict.exactTop()` + `Dict.hasKeyLength()`**: `Dict.exact()` previously decoded UTF-8/ASCII Strings and allocated `Entry` objects for up to 400 homophones on every span lookup just to keep the top 6–10. `exactTop()` ranks via primitive `int[] freq` first and allocates `String`/`Entry` only for the winners. `hasKeyLength()` skips impossible span lengths and ~500 redundant edit binary searches on long sentences.
- **`T9Corrector.decode()` per-call prefix/exact caches + long-stream guard**: Added per-call `prefixCache`/`exactCache` (backed by `exactTop`), early-break on `!hasPrefix`, and skipped redundant full-prefix typo DFS on `len > 28` streams that already parse cleanly or mid-syllable (`len=30..40` total dropped `38–86 ms → 4–8 ms`, **10× faster** on host; mixed 200-query 9-key suite dropped `1883 ms → 1051 ms`).
- **`KeyboardView` candidate measurement caching & viewport culling**: Dynamic skins trigger 30 fps `onDraw()`. Previously `onDraw()` re-measured `textPaint.measureText()` and allocated `new RectF` for all 160 candidates every 33 ms even when scrolled off-screen. Widths/labels are now cached in `rebuildCandidateWidths()`, `RectF` objects are reused in-place, and off-screen candidates are culled before drawing.
- **`ImeService.refreshCandidates()` Binder IPC merge**: Merged `validLastCommitted` and `readCommittedContext` into a single `ic.getTextBeforeCursor` IPC call per keystroke.

## 3. Verification

- Rebuilt `app/src/main/assets/dict.bin` (`890,808` records) cleanly via `tools/update_dict.py`.
- All **15** test suites in `tools/test_engine.sh` pass (`RegressionTest` 1101, `T9EditTest` 194, `T9CorrectionV2Test` 57, `NeuralRerankerTest` 29 with NEON, `ConversationRankingTest` 46 with 155 entries + systemic polyphonic/mojibake/banking checks, `RankingTest` 51, `CharacterRankingTest` 266, `LexiconTest` 173+388, `test_financial_dictionary.py` 3/3, `ImportedLexiconTest` 407,502, `CompletionLexiconTest`, `StockTest` 8,385, `VaultStoreTest` 25).
- APK built via `tools/build_apk.sh` with 16 KB ELF/zip alignment (`zipalign -P 16`), verified via `aapt2`, `zipalign -c -P 16`, and `apksigner verify`.
