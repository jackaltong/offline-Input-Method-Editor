# MiniIME 1.28.0：口语词库护栏 + 锁音完整纠错 + 学习防污染 + 发版加固

版本 1.28.0 / versionCode 41。沿用原签名，Android 5.0+，无新增权限，可直接覆盖安装（包含 1.27.1 体验设置 AI 重排开关与剪贴板间距优化、1.27.2 九键可滑符号栏）。

## 一、核心改动

1. **P1：补齐高频口语叠词、A 不 A 问句与聊天短语首屏排名（`conversation-ranking.tsv` + `dict.bin` + `ConversationRankingTest.java`）**
   - 在 `tools/lexicon/conversation-ranking.tsv` 新增 60 条经人工审核的口语排序下限规则（含 `找找、查查、聊聊、算算、写写、读读、坐坐、修修、练练、测测、歇歇、改改、找找看、试试看、来不来、急不急、要不要、对不对、会不会、贵不贵、吃不吃、去不去、行吗、好吗、对吗、是吗、行吧、算了吧、搞到、搞定、在干嘛、干嘛呢、吃了吗、睡了吗、到了吗、真的吗、怎么了、没事、没空、有空` 等），并通过官方脚本 `tools/update_dict.py` 重新生成 `app/src/main/assets/dict.bin`（保持 890,732 条记录与幂等性）。
   - 新增 `tools/ConversationRankingTest.java` 接入 `tools/test_engine.sh`，在同时挂载 `BigramLm` + `NeuralReranker` 下验证全部 **99/99** 条口语词项均进入 **全拼 Top-3（96/99 第 1）且九键 Top-6 首屏（85/99 第 1）**。
2. **P1：锁音后恢复完整音节格纠错（`T9Corrector.java` + `PinyinEngine.java`）**
   - `T9Corrector.decode(...)` 与 `PinyinEngine.addSingleEditT9(...)` 原生支持锁定前缀 `locks`：锁定区间 `[0, lockLen)` 严格保持读音与切分边界不可编辑，未锁定后缀 `[lockLen, n)` 完整启用邻键替换、漏键、多键、换位、模糊音与多词 Beam 组合。
   - 同时保留 `gaodae` 锁 `gao` → `搞到` 第 1，并恢复 `6426` / `6446` 锁 `ni` → `你好`、`748782` 锁 `shu` → `输入法` 及锁前缀多词长句纠错；锁定冲突读音（如锁 `mi`）绝不篡改锁区。
3. **P2：个性化反馈防污染与可回滚事务（`UserLexicon.java` + `ImeService.java`）**
   - `ImeService.commitText()` 改为返回 `boolean`（检查宿主 `ic.commitText` 返回值），提交失败不再写入个人学习。
   - 区分主动选词（点选候选/空格确认，`explicitPick=true`）与隐式自动提交（`commitPending` 标点/切焦点/移光标触发，`explicitPick=false`），隐式提交不再污染个人词对、触点偏移和错键混淆模型。
   - 新增 `UserLexicon.LearnReceipt` 与 `rollback(LearnReceipt)`：撤销选词（`restoreSelection()`，含退格一键撤销纠错）时精确回滚刚刚写入的词频、组合词、个人 2-gram、触点偏移与错键计数，再记录负反馈。
   - `lastCommittedWord` 在插入标点、移动光标、删除文字、剪贴板粘贴、撤销选词及 `onUpdateSelection` 时自动校验并失效，杜绝跨句/跨光标误学伪词对。
4. **P2：触点时间戳改用每指 `ACTION_DOWN` 时间（`KeyboardView.java`）**
   - `TouchPointer` 新增 `downTime`（在 `ACTION_DOWN` / `ACTION_POINTER_DOWN` 记录按下时刻），`dispatchPointer` 透传至 `onT9Tap`，避免双手交替快打时因抬手顺序导致的连击间隔失真。
5. **发版加固与可复现验证**
   - **分段超时熔断（`minime_lm.c` + `NeuralReranker.java`）**：在 `step_hidden` 每层前、8192 维 `compute_log_probs` 每 1024 行分块处及 `dfs_score` 返回前复检 deadline，防止慢设备单次调用显著超时。
   - **显式 16 KB 页对齐（`tools/build_apk.sh`）**：改为显式 `zipalign -f -P 16 4` 并自动运行 `zipalign -c -P 16 4` 校验。
   - **测试去水分 + 数值一致性 + 可复现基准**：`NeuralRerankerTest` 合并 50 次循环计数为单条汇总断言，并新增 **纯 Java vs 原生 NEON 数值一致性校验**（Top-1 一致、分数误差 < 0.35 nats）；新增独立可运行基准入口 `tools/RerankerBench.java`。
   - **许可说明修正**：更新 `tools/lexicon/licenses/msime-reranker-4M-LICENSE.txt`，如实注明上游 Apache-2.0 与 LCCC 官方 README 的“仅限科研用途”免责条款，以及商业化前替换干净权重的可插拔说明。

## 二、验证结果

- 全量 **14 套**引擎/词库/神经重排/口语护栏测试（`tools/test_engine.sh`，链接真实 ARM NEON）全部通过：
  - `EngineTest`（13/13）、`RegressionTest`（1,101）、`T9EditTest`（194）、`T9CorrectionV2Test`（57）、`NeuralRerankerTest`（29 项去水分校验，含 Java/NEON 一致性与 50/50 预算校验，arm64 NEON `P50=1.92ms / P95=2.45ms`）、`ConversationRankingTest`（99/99 口语词项全拼 Top-3 & 九键 Top-6）、`RankingTest`（51）、`CharacterRankingTest`（266）、`LexiconTest` 验收（173/173）与金融（388/388）、`test_financial_dictionary.py`（3/3）、`ImportedLexiconTest`（407,502）、`CompletionLexiconTest`、`StockLexiconTest`（8,385）。
- `MiniIME-1.28.0.apk` 通过 NDK 30 三架构编译、`zipalign -f -P 16 4` + `zipalign -c -P 16 4` 16 KB 页对齐校验、`aapt2 dump badging`（`versionCode=41`，零新增权限）与 `apksigner verify` 原证书签名校验。
