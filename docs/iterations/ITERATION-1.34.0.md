# MiniIME 1.34.0 Iteration Notes

Version: `1.34.0` (`versionCode = 47`)

## 1. Candidate Selection Logic Fix & Broad Medical / Geographic / Civic Lexicon Expansion

- **Root cause of sparse candidates after tapping sidebar pinyin (`changjing` → missing `肠镜`, `xiangfan` → missing `襄樊`)**:
  1. `ImeService.mixPrefixCandidates()` previously kept only **`full.get(0)` (1 whole word)** when `sequentialIndex >= 0 && !lockedSyllables.isEmpty()` (i.e. right after the user selected a pinyin syllable on the left sidebar) and immediately dumped **100+ single characters** ahead of all runner-up whole words — burying `肠镜`, `襄樊`, `相反`, `向导`, etc. past position `#100+`.
  2. `PinyinEngine.candidates()` previously allowed edited T9 typo guesses (`香港`, `相当`) to occupy top slots ahead of exact literal matches (`襄樊`) even after the user explicitly locked a prefix syllable.
  3. Common medical exams/conditions/drugs (`肠镜=2`, `喉镜=5`, `彩超=4`, `甲流=2`, `布洛芬=14`, `奥美拉唑=3`, `血常规=13`, `消化科=5`, `肌酐=9`), historic/regional Chinese place names (`襄樊`, `大庸=5`, `赛里木湖=6`, `喀纳斯=4`), and daily civic/housing terms had depressed weights in `wordfreq.tsv`.
- **Fixes**:
  - Updated `ImeService.mixPrefixCandidates()` to place top non-edited whole-word candidates first (up to `12` when full reading is locked, `8` when prefix-locked), followed by single-character choices for the locked syllable — so `场景`/`肠镜` and `相反`/`襄樊` appear immediately on row 1.
  - Updated `PinyinEngine.candidates()` to reserve the first page for exact literal words (`corrCap = 0`) when `!locks.isEmpty() && strongExact`.
  - Expanded `tools/lexicon/everyday-life.tsv` by **174** verified rules across everyday medicine/exams/departments/drugs (101), Chinese cities/former names/scenic spots (48), and daily civic/housing terms (25), rebuilding `app/src/main/assets/dict.bin` (`890,852` records).

## 2. User-Friendly Setup Screen Copy & In-App Open-Source License Dialog (`SetupActivity.java`)

- Replaced the cryptic `"词库含 CC-CEDICT、wordfreq 等开放数据，许可与署名见随包 NOTICE"` line (invisible to regular Android users) with plain, reassuring Chinese wording (`"开源与数据说明"` + `"内置离线词库与本地重排模型基于公开开放语料与自研词表构建，全程在手机本地运行，不上传任何输入内容"`).
- Added a tappable **`查看开源许可与数据署名 ›`** button directly inside `SetupActivity` that opens an in-app `AlertDialog` with full compliant attribution (Apache-2.0, SkyPile-150B / Skywork Community License, CC-CEDICT, wordfreq / Robyn Speer CC-BY-SA 4.0, THUOCL / phrase / pypinyin MIT, OpenCC, SCOWL, inputx-bigrams).

## 3. Realistic Illustrated Christmas Tree Dynamic Skin (`DynamicSkinRenderer.java`)

- Redesigned **only** `SKIN_CHRISTMAS` (`发光圣诞树`), leaving all other 4 dynamic skins untouched:
  - Replaced abstract neon-outlined triangles with a **6-tier organic evergreen pine tree** featuring curved drooping scalloped boughs, multi-tone spruce shading, individual radiating pine-needle fronds, and soft frosted snow dusting on outer tips, over a snowy winter hill and textured bark trunk.
  - Replaced large random dots with **5 delicate catenary micro-wire garlands** lined with **35 tiny breathing fairy-light bulbs** placed precisely along the garland curves, plus 13 glossy miniature ornaments and a 3D 5-pointed golden star topper.
  - Added **3 wrapped holiday gift boxes** (crimson/gold, royal-blue/silver, emerald/red with overhanging lids, crossed satin ribbons & curved bows) beside the left base and a **plush red-and-white Santa hat** (fluffy scalloped fur brim, curved velvet cone, drooping pom-pom) resting beside the right base — all baked once into the offscreen cached backdrop for zero-GC 30 fps animation.

## 4. Verification

- All **15** test suites in `tools/test_engine.sh` pass (`ConversationRankingTest`: **93 checks**, `NeuralRerankerTest`: 29 checks NEON `p50=1.90ms` / `p95=2.14ms`, `ImportedLexiconTest`: 407,502 entries, `RegressionTest`: 1101, `T9CorrectionV2Test`: 57, `VaultStoreTest`: 25).
- Built, 16 KB page-aligned (`zipalign -P 16`), verified, and signed `MiniIME-1.34.0.apk`.
