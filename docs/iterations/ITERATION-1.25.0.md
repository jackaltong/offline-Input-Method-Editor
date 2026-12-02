# MiniIME 1.25.0：九键离线纠错引擎升级（音节格 + 多键连错 + 触点坐标/时序融合）

版本 1.25.0 / versionCode 36。沿用原签名，Android 5.0+，无新增权限，100% 本地离线运行。

## 核心改动

1. **新增九键音节格纠错引擎（`T9Corrector.java`）**
   - 预编译 410 个标准音节的九键容错表，覆盖：
     - **邻键误触**：区分正交邻键（代价 4.2）与斜向邻键（代价 4.8）。
     - **多输**：区分重复键连击（3.8）与邻键滑蹭（4.5）。
     - **少输 / 换位**：漏一键（4.6）与音节内/跨音节相邻换位（4.2）。
     - **九键模糊音**：首次在九键模式支持 `zh↔z, ch↔c, sh↔s, ang↔an, eng↔en, ing↔in, n↔l, f↔h` 以及同音节声韵同时模糊（如 `sanhai → 上海`）。
     - **连续多键按错（连错/多错）**：将连续 2~3 键同方向偏移（`burst2 / burst3`）建模为单次错误事件（后续同向键仅追加 +0.8 代价），并按输入长度分配错误事件预算（3~5 键=1，6~10 键=2，11~16 键=3，>16 键=4），支持整句内多处独立错误与“模糊音 + 邻键误触”组合纠错。
   - **整句词级 Beam Search**：纠错不再局限于词库单条整词，可在多词整句路径中定位并修复局部错键。
2. **打通触点坐标与按键时序（`KeyboardView.java` → `ImeService.java` → `PinyinEngine.java`）**
   - `KeyboardView.Listener` 新增默认回调 `onT9Tap(char digit, float nx, float ny, long timeMs)`（向后兼容 `onChar`），透传触点相对按键中心的归一化偏移与时间戳。
   - 触点偏向某邻键边缘时动态降低该方向替换代价（最低至 1.4），反向或正中点击时提高代价以保护正常输入。
   - 相同按键间隔 < 100ms 视为抖动连击（代价降至 2.2），> 250ms 视为有意连按（升至 4.8）。
3. **非侵入式置信门控（不干扰正常输入）**
   - 有合法原样解析时，纠错候选必须超过 `top_clean + margin(n)` 才允许排第 1，否则让位。
   - 输入中途存在合法前缀补全时，提高纠错抢占首位门槛，大幅降低打字过程中的首位抖动。
   - 保留手动锁音、显式分词边界及用户已学习精确词条的免纠错保护。
4. **词库前缀查询加速（`Dict.java`）**
   - 新增 `hasPrefix(String prefix, int mode)`，基于已有有序数组二分查找，零额外内存开销。

## 自测与验证结果

- **全量引擎回归（`tools/test_engine.sh`）**：全部 12 项测试套件通过
  - `EngineTest`：13/13 PASS
  - `RegressionTest`：1,101 项检查 PASS
  - `T9EditTest`：193 项检查 PASS
  - `T9CorrectionV2Test`（新增）：24 项检查 PASS（整句纠错、九键模糊音、连续 2~3 键同向偏移、跨词双错、模糊+误触、触点方向辨析、连击时序辨析、正常输入零误纠）
  - `RankingTest`（51）、`CharacterRankingTest`（266）、`LexiconTest`（173 日常场景 + 388 金融场景）、`test_financial_dictionary.py`（3）、`ImportedLexiconTest`（407,502 条）、`CompletionLexiconTest`（5,462 英文 + 1,167 混合）、`StockLexiconTest`（8,385 证券简称）全部 PASS
- **APK 构建与签名验证**：`MiniIME-1.25.0.apk`（8.7MB）通过 `aapt2 + javac(release 8) + d8 + zipalign + apksigner verify`，证书与 1.24.0 一致，可直接覆盖安装升级。
