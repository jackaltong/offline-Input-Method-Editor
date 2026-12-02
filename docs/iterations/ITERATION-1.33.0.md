# MiniIME 1.33.0 Iteration Notes

Version: `1.33.0` (`versionCode = 46`)

## Clean-Room 4M Neural Reranker Weight Replacement & Compliance Archival

1. **Replaced Upstream `msime` Weights With Clean-Room 4M Weights (`app/src/main/assets/reranker-4m.safetensors`)**:
   - Artifact SHA-256: `d8f5fe325dee1fe132185788a7ee94bc0c16bb2565624537893d69c663c1d002` (`4,494,344` bytes, 101 tensors, all `F32` tensors 4-byte aligned, 0 NaN/Inf, 0 zero scales).
   - Removes all `LCCC (thu-coai/CDial-GPT)` research-only training lineage; trained cleanly from scratch on 8 selected SkyPile-150B shards (`Skywork Community License`, commercial use supported) + self-authored synthetic IME/finance/chat sentences + stage-3 domain tuning with 33-item `NeuralRerankerTest` / `RerankerBench` contamination blocklist (0 hits).
   - Upgraded 8,192-entry character vocabulary: `3` special + `118` Chinese punctuation/digits/ASCII + `8,071` CJK characters (`0` mojibake vs 12 UTF-16 mojibake + 0 punctuation in upstream `msime`).
   - Zero Java/C engine changes required; drop-in replacement for `libminime_lm.so` / `NeuralReranker.java`.

2. **Reconciled Compliance Notice & Provenance Archival**:
   - Removed obsolete `tools/lexicon/licenses/msime-reranker-4M-LICENSE.txt`.
   - Added reconciled `tools/lexicon/licenses/minime-reranker-4M-LICENSE.txt` and `tools/lexicon/licenses/minime-reranker-4M-provenance.json` (fixing stale `known_gaps` and reconciling `vocab_stats` against the verified binary header).

## Verification

- All **15** test suites in `tools/test_engine.sh` pass:
  - `NeuralRerankerTest`: **29 checks PASS** (`native=true neon=true load_ms=24.8 bench_p50=2.18ms bench_p95=4.50ms`, Java vs NEON parity `< 0.35 nats`, 50/50 within 16 ms budget).
  - `ConversationRankingTest`: **81 checks PASS** (`213` guardrails + financial/everyday/gibberish-pruning/editingCells regressions).
  - `RerankerBench`: `errT1: 4/10 -> 5/10`, `ctxT1: 4/10 -> 8/10` (matches previous baseline with verified 0 test-set leakage).
  - `RegressionTest` (1101), `T9EditTest` (194), `T9CorrectionV2Test` (57), `RankingTest` (51), `CharacterRankingTest` (266), `LexiconTest` (173+388), `test_financial_dictionary.py` (3/3), `ImportedLexiconTest` (407,502), `CompletionLexiconTest`, `StockLexiconTest` (8,385), `VaultStoreTest` (25) — all PASS.
- Built, 16 KB page-aligned (`zipalign -P 16`), verified, and signed `MiniIME-1.33.0.apk`.
