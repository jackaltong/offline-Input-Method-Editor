# MiniIME 1.32.0 Iteration Notes

Version: `1.32.0` (`versionCode = 45`)

## Root Causes Uncovered From `hongshaoguiyu` / `红烧` → `guiyu`

Investigating why `hongshaoguiyu` failed to surface `红烧鳜鱼`/`红烧桂鱼` and why selecting `红烧` still buried `鳜鱼`/`桂鱼` uncovered **four systemic engine & dictionary bugs** affecting everyday multi-word Chinese input broadly:

1. **Composed-vs-Atomic Score-Cliff Wipeout (`PinyinEngine.pruneIncoherentComposed`)**:
   - `pruneIncoherentComposed()` previously compared 2-word composed paths (`segCount >= 2`, which incur `-WORD_PENALTY = -18.42`) directly against `segCount == 1` atomic exact entries (which pay `0` penalty). Whenever any obscure 4-char exact entry shared the T9 code (e.g. `红烧鮰鱼` on `4664742648498`), `c.score < bestScore - 8.5` wiped out every legitimate 2-word compound (`红烧+鳜鱼`, `红烧+桂鱼`, `红烧+鲑鱼`).
   - **Universal fix**: Compare `segCount >= 2` paths only against `bestComposedScore` (max score among composed candidates), and protect clean 2-word literal compounds (`segCount == 2 && maxSingleRun == 0 && events == 0`) with conservative cutoffs (`15.5` nats neural / `12.5` score cliff) while keeping strict pruning (`9.5` / `8.5`) for fragmented 3+ segment / single-char / edited salads.
2. **Unigram Double-Penalty in Context Reranking (`PinyinEngine.rerankTop`)**:
   - Raw `log P_NN(w | ctx)` double-counted unigram frequency (already inside `c.score = log(freq)`), heavily penalizing valid domain/everyday words with rarer characters (`鳜鱼`, `桂鱼`, `鸡丁`, `多宝鱼`, `降息`) relative to high-frequency generic distractors (`贵族`, `归于`, `体育`, `一定`, `江西`).
   - **Universal fix**: Implemented **PMI-blended context reranking** (`PMI = log P_NN(w | ctx) - log P_NN(w)` blended with `0.25 * deltaCtx` within the same `16 ms` budget, widening `RERANK_CTX_TOP_K` to `20` for short/medium context queries). Rare domain words that genuinely fit the preceding context (`红烧→桂鱼/鳜鱼`, `爆炒→鸡丁`, `清蒸→多宝鱼`, `降准→降息`) now climb immediately without double-penalization.
3. **Crowded T9 Recall Cutoff & Dangling Classical Particles (`PinyinEngine.sentenceTable` / `transitionBonus`)**:
   - Crowded 5–6 digit T9 codes (`48498` matches 50+ words) cut off valid words at `exactTop(16)` and intermediate beam `16`, while unattested trailing classical single chars (`与/于/之/以/而/则/亦`, e.g. `红俏鬼与`, `工商局与`, `公司安徽与`) polluted top rows.
   - **Universal fix**: Widened T9 multi-syllable (`spanLen >= 4`) `exactTop` to `32`, `WORD_CHOICES` to `24`, final-step beam (`end == n`) to `32`, `RERANK_TOP_K` to `16`, and added a `-3.2` penalty for unattested trailing classical dangling particles.
4. **News/Wikipedia Corpus Bias Crushing Everyday Life Vocabulary (`tools/lexicon/everyday-life.tsv`)**:
   - `wordfreq.tsv` systematically under-weighted everyday dining, cooking, aquatic/ingredient, modern workplace/tech, and daily travel/lifestyle vocabulary to `freq = 1..19` (e.g. `桂鱼=4`, `鳜鱼=46`, `红烧肉=16`, `糖醋排骨=3`, `酸菜鱼=2`, `多宝鱼=2`, `鸡丁=10`, `发版=1`, `埋点=2`, `团建=2`, `复盘=4`, `飞书=3`, `钉钉=2`, `代驾=5`, `微辣=5`, `堂食=2`).
   - **Universal fix**: Added a dedicated, formally validated `tools/lexicon/everyday-life.tsv` (218 everyday life/culinary/workplace/travel floor rules integrated into both `tools/update_dict.py` and `ImportedLexiconTest`), restoring both listed phrases and arbitrary unlisted compositional 2-word pairs (`红烧多宝鱼`, `清蒸石斑鱼`, `蒜蓉大虾`, `钉钉打卡`, `飞书文档`, `团建活动`).

## Verification

- Rebuilt `app/src/main/assets/dict.bin` (`890,850` records).
- All **15** test suites in `tools/test_engine.sh` pass (`ConversationRankingTest`: **81 checks**, `NeuralRerankerTest`: 29 checks NEON `p50=1.91ms`, `p95=2.03ms`, `ImportedLexiconTest`: 407,502 entries verified, `RegressionTest`: 1101, `T9CorrectionV2Test`: 57, `VaultStoreTest`: 25).
- Built, 16 KB page-aligned (`zipalign -P 16`), verified, and signed `MiniIME-1.32.0.apk`.
