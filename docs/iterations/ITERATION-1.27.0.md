# MiniIME 1.27.0：端侧 4M 神经语言模型同步重排（C + ARM NEON JNI）

版本 1.27.0 / versionCode 38。沿用原签名，Android 5.0+，无新增权限，100% 本地离线运行。

## 一、核心改动

1. **端侧零依赖 C + ARM NEON 神经 LM 推理内核（`app/src/main/jni/minime_lm.c`）**
   - 完整实现 `msime/pinyin-ime-reranker-4M`（6 层 × 192 维 × 4 头，vocab 8192，context 64，int8 对称量化，tied embeddings）的前向推理，**不引入 ONNX Runtime / TFLite 等重型运行时**。
   - 使用 NDK 30 编译三架构 `.so`（16 KB 页对齐、无压缩打包，总增重不足 50 KB）：
     - `lib/arm64-v8a/libminime_lm.so`（16 KB）
     - `lib/armeabi-v7a/libminime_lm.so`（12 KB）
     - `lib/x86_64/libminime_lm.so`（18 KB）
   - **ARM NEON 4 路分块 `int8 × int8 → int32` 矩阵向量乘**（`vmull_s8` + `vpadalq_s16`，覆盖 ARM64 与 ARMv7a）+ **前文前缀 KV-Cache 复用** + **候选词前缀树（Trie）DFS 共享计算** + `CLOCK_MONOTONIC` 16 ms 硬超时截断。
2. **Java 封装与纯 Java 兜底（`NeuralReranker.java` + `assets/reranker-4m.safetensors`）**
   - 直接从 `assets/reranker-4m.safetensors`（4.28 MB，APK 压缩后约 3.82 MB）加载权重，无额外导出步骤；保留完整上游许可文件 `assets/licenses/msime-reranker-4M-LICENSE.txt`。
   - 优先通过 JNI 调用 `libminime_lm.so`，原生库不可用时自动无缝降级至纯 Java 路径，崩溃或超时自动回退至 1.26.0 候选顺序。
3. **严格门控同步重排（`PinyinEngine.java` + `ImeService.java`）**
   - `ImeService` 在异步加载词库时一并加载神经重排模型；在非密码/非敏感输入框下读取光标前最多 32 个已上屏字符（`readCommittedContext()`）传入 `engine.setContextText(...)`；`onDestroy()` 自动释放原生内存。
   - `PinyinEngine.rerankTop()` 采用**严格门控**，仅在满足以下任一条件时对 Top-6 候选同步重排（预算 16 ms）：
     1. 光标前有 ≥ 3 字已上屏上下文（聊天/连打场景）；
     2. 无上下文但输入 ≥ 6 键且词库无精确整词匹配（长句/错键连打）。
   - **零回归保护**：独立短词、金融专有名词、用户自造词（`userPhrasePinned`）、密码框以及精确整词 #1 保护（存在精确整词时仅允许在精确词间重排，禁止错键候选反超 #1）全部受保护。
4. **构建与单测流水线升级（`tools/build_apk.sh` + `tools/test_engine.sh` + `tools/NeuralRerankerTest.java`）**
   - `build_apk.sh` 自动检测本机 Android NDK 并交叉编译三架构 `.so`，无压缩打入 APK 后执行 16 KB 页对齐与原证书签名。
   - 新增 `NeuralRerankerTest`（69 项校验），覆盖模型加载、JNI/NEON 数值与排序校验、超时熔断、双错长句纠错、上下文消歧及独立词零回归。

## 二、集成自测与基准对比（1.26.0 vs 1.27.0 + ARM NEON）

以下数据为同一 `PinyinEngine`（均启用 `dict.bin` + `bigram.bgq` + `T9Corrector`）在 arm64 主机上链接真实 ARM NEON `libminime_lm` 实测结果：

| 评测维度 | 1.26.0 基线 | 1.27.0（+NEON 4M） | 变化 |
|---|---:|---:|---:|
| 日常长句无错（52 句）Top-1 | 50/52（96.2%） | **52/52（100.0%）** | **+3.8%** |
| 错键长句（260 句，含漏键/连错/双错）Top-1 | 41.9% | **49.2%** | **+7.3%** |
| 错键长句（260 句）Top-3 | 53.1% | **57.3%** | **+4.2%** |
| 聊天上下文消歧（20 句）Top-1 | 11/20（55.0%） | **13/20（65.0%）** | **+10.0%** |
| 独立无错词（200 词）Top-1 / 误纠率 | 72.0% / 2.5% | **72.0% / 2.5%** | **0.0% 回归** |
| 核心验收词表（173 词）Top-1 / Top-12 | 144 / 167 | **144 / 167** | **0.0% 回归** |
| 金融专词词表（388 词）Top-1 / Top-12 | 331 / 377 | **331 / 377** | **0.0% 回归** |
| 纯神经重排延迟（Top-6，arm64 NEON） | — | **P50 1.93 ms / P95 2.12 ms** | 较纯 Java（17.5 ms）快 ~9× |
| 端到端查询 P50（长句 / 上下文 / 独立词） | 14.47 / 5.38 / 6.27 ms | **17.16 / 7.05 / 7.24 ms** | 仅增 **+1.7 ~ +2.7 ms** |
| APK 体积（签名后） | 10 MB | **14 MB** | +4.0 MB（模型 3.82 MB + .so 46 KB） |

## 三、全量测试与交付验证

- 全量 13 项引擎/词库测试套件（`tools/test_engine.sh`，链接真实 ARM NEON）全部通过：
  - `EngineTest`（13/13）、`RegressionTest`（1,101）、`T9EditTest`（193）、`T9CorrectionV2Test`（44）、`NeuralRerankerTest`（69，`native=true neon=true`）、`RankingTest`（51）、`CharacterRankingTest`（266）、`LexiconTest` 验收（173/173）与金融（388/388）、`test_financial_dictionary.py`（3/3）、`ImportedLexiconTest`（407,502）、`CompletionLexiconTest`、`StockLexiconTest`（8,385）。
- `MiniIME-1.27.0.apk` 通过 `aapt2 dump badging`（`versionCode=38`，零权限）、`zipalign -c -v -P 16 4`（全部 `.so` 16 KB 页对齐 OK）与 `apksigner verify`（原证书 `abfa7394...`）。
