# MiniIME 1.41.1（离线拼音输入法 · 商用净室版）

MiniIME 是一款**纯离线、无广告、无网络权限**的 Android 中文拼音输入法，全部词库检索、九键纠错、Bigram 搭配与 4M 本地神经网络上下文重排均在设备本地运行。

- **当前版本**：`1.41.1`（`versionCode = 63`）
- **应用权限**：仅申请 `android.permission.USE_BIOMETRIC`（仅用于本机加密保险箱的硬件生物识别解锁）；**未申请 `INTERNET`、存储、通讯录、录音或悬浮窗权限**。
- **版权归属**：Copyright (c) 2026 tonghuatuo, jiayuan

---

## 一、核心特性

1. **全拼 26 键 & 九键 T9 混合输入**
   - 支持全拼与九键即时切换、模糊音（`z/zh`、`c/ch`、`s/sh`、`l/n`、`in/ing`、`en/eng` 等）、隔音符号「分词」（如 `xian` → `xi'an`）、九键无抖动单格拼音编辑栏与左侧音节锁定。
   - **长句与纠错引擎**：支持九键单键误触/多键连续误触容错、非连贯组合词剪枝、500,000 条中文词级 Bigram PMI 搭配评分。
   - **本地 4M 神经网络上下文重排（ARM NEON INT8 JNI）**：`app/src/main/assets/reranker-4m.safetensors`（6 层 Pre-LN GPT-2，4.49 MB，ARM64 实测推理延迟 p50 ≈ 2.0 ms），结合已上屏上下文自动拉升语义最匹配的候选词。
   - **纯离线下一词 / 下一句智能联想**：中文上屏后自动在候选条展示高概率下一词/口语短句（支持横向滑动、展开选择与右上角 `×` 一键清空，无多余空白编辑栏，继续输入拼音即刻让位，密码框与英文模式自动静默），融合「个人自学习 Bigram + CC0 1.0 联想词表与项目短锚点 `next_phrases.tsv` + 零 SA 50 万条 Bigram + 4M 本地 PMI 上下文重排」，零外部版权风险。
   - **自用高频单字提权与「自用高频词辅助提醒」（v1.40.0 新增）**：用户常选的单字以及之前使用过的词语所包含的单字，在单字候选中会自动适度靠前排序（不挤压高频首位字）；当用户在展开候选面板翻页寻找后折返到常用字/词所在页时，会触发一次零 GC 呼吸灯轻闪提醒（760 ms 自动熄灭，零常驻开销），支持在键盘「设置 → 体验 → 自用高频词辅助提醒」中随时关闭。
2. **跨布局剪贴板一键粘贴**
   - 复制文本后首次打开键盘（覆盖九键、26 键、英文、数字、符号全部布局），顶部候选条自动弹出预览胶囊，点击即可一键上屏，单次生效不反复打扰；对系统标记 `EXTRA_IS_SENSITIVE` 的敏感剪贴板内容自动脱敏隐藏。
   - 内置本机剪贴板历史（保留最近 20 条，支持一键上屏/转存快捷短句/删除/清空）、**右侧「贴」徽标直达双页签面板（默认「最近记录」+ 并列「快捷回复」自定义短句，v1.41.0 新增）**与硬件指纹加密「保险箱」（Android Keystore AES-GCM，数据仅存应用私有目录）。
3. **动态与自定义键盘皮肤**
   - 内置多套低功耗零 GC 动态主题背景（含三款全新高清实景质感「圣诞树（金色）」「圣诞树（原色）」「圣诞树（粉色）」叠加实时呼吸星芒与星尘光晕、流星夜空、火树银花、樱花飘落、新年烟花）及本地相册图片裁剪背景。
4. **隐私与合规设计**
   - 密码输入框自动关闭自学习与记忆；用户词库 `userdict.tsv` 仅存应用私有目录，支持一键清空。
   - 应用首页内置「查看开源许可与数据署名 ›」弹窗，并在 APK 内 `assets/licenses/` 随包分发全部开源协议原文。

---

## 二、离线资产清单（商用净室版）

| 资产文件 | 规模 | 体积 | 来源与许可说明 |
| --- | --- | --- | --- |
| `app/src/main/assets/dict.bin` | **505,568** 条中文“词+拼音” | ~12.4 MB | 基于 `FineWeb-2 cmn_Hani`（ODC-By 1.0，2022–2024 多字现代词频与 17,445 条清洗新词）、`OPUS-OpenSubtitles`（CC BY 4.0）、`CC-CEDICT`（CC BY-SA 4.0）、`wordfreq`（CC BY-SA 4.0）、`THUOCL`（MIT）、`phrase-pinyin-data` / `pinyin-data` / `jieba`（MIT）、`Administrative-divisions-of-China`（WTFPL-2.0）及项目自研词表构建；**衍生词库及本项目全部修改按 CC BY-SA 4.0 发布** |
| `app/src/main/assets/bigram.bgq` | **63,000** 词 / **500,000** 边 | ~2.8 MB | **零 ShareAlike 现代语料构建**：由 `FineWeb-2 cmn_Hani`（ODC-By 1.0，3,789 万句）+ `OPUS-OpenSubtitles`（CC BY 4.0，776 万口语句，2× 权重）从头统计生成，完全移除旧版维基百科 CC BY-SA 依赖，完整分片溯源见 `corpus_provenance.json` |
| `app/src/main/assets/reranker-4m.safetensors` | 4M INT8 参数 / 8,192 词表 | ~4.3 MB | 权重许可 `Apache-2.0`；由 `SkyPile-150B` 精选分片（`Skywork Community License`）+ 项目原创合成短句从头训练，**0 LCCC / 0 仅限科研语料**，33 条评测句防泄漏 0 命中 |
| `app/src/main/assets/english.tsv` | **40,415** 英文词条 | ~877 KB | 直接从 `SCOWL en_US 2020.12.07`（MIT-like）展开生成，叠加项目原创高频分层权重 |
| `app/src/main/assets/mixed.tsv` | **140** 中英/数字混合词 | ~3.3 KB | 项目独立编写（`tools/lexicon/mixed-curated.tsv`），覆盖 `AI助手`、`5G网络`、`A股`、`B超`、`WiFi密码`、`PDF文档`、`1号线` 等高频词 |
| `app/src/main/assets/next_phrases.tsv` | **791** 组续写触发词 / **3,805** 映射 | ~61 KB | 由 `tools/lexicon/next-phrases-v1-cc0.tsv`（CC0 1.0 Universal，679 触发词 / 45 场景）+ 项目原创短锚点表 `next-phrases-anchors.tsv`（123 触发词）合并构建，零外部版权风险 |
| `app/src/main/assets/skins/christmas_*.jpg` | **3** 款圣诞树皮肤底图 | ~516 KB | 项目独立原创高清实景质感皮肤素材（金色 / 原色 / 粉色） |
| `app/src/main/assets/stocks.tsv` | **0** 条（空占位） | 200 B | 净室版已彻底移除所有无开放数据许可的交易所行情表 |

### 架构分离与许可全文
- **应用源码独立性**：Java / Android 资源 / JNI C 代码由本项目独立编写，运行期以独立数据文件读取 `assets/`，不构成对 CC BY-SA 4.0 数据集的代码派生。
- **完整法律文本**：所有上游许可原文与溯源清单均存放在 `tools/lexicon/licenses/`（含 `ODC-BY-1.0.txt`、`CC-BY-4.0.txt`、`CC-BY-SA-4.0.txt`、`Skywork-Community-License.pdf` 与 `corpus_provenance.json`），并在构建时自动打包进 APK 的 `assets/licenses/` 目录。详见根目录 `NOTICE`。
- **净室清理说明**：自 1.36.0 起，历史上曾测试导入的所有无再分发许可第三方文件（五笔86词库、主拼音词组库、`bedlate/cn-corpus`、交易所证券名单及相关脚本）已全部永久删除。

---

## 三、构建、签名与测试

MiniIME 采用**零 Gradle 原生脚本构建**（`aapt2` → `javac` → `d8` → NDK `clang` → `zipalign -P 16` → `apksigner`），原生支持 Android 15+ 16 KB 内存页对齐。

### 1. 运行全量离线引擎与合规测试（16 套测试）

```bash
JAVA_HOME="/path/to/jdk17+" \
  PATH="$JAVA_HOME/bin:$PATH" \
  bash tools/test_engine.sh
```

若本机已编译宿主机 `libminime_lm.dylib` / `.so`，可额外传入 `MINIIME_NATIVE_LIB_DIR=/path/to/native` 开启 ARM NEON / JNI 路径实测。

### 2. 更新词库与语言补充资产

```bash
# 重新应用维护词表并验证幂等性
python3 tools/update_dict.py app/src/main/assets/dict.bin
python3 tools/test_financial_dictionary.py

# 重新从 SCOWL 与自研混合词表构建 english.tsv / mixed.tsv
python3 tools/build_language_supplements.py
python3 tools/test_language_supplements.py
```

### 3. 构建与签名 APK

> **安全红线**：本仓库**不包含任何签名密钥或密码**，`.gitignore` 已屏蔽 `*.keystore`、`*.jks`、`*.p12`。正式发布必须使用存放在仓库外部的私有 Keystore：

```bash
JAVA_HOME="/path/to/jdk17+" \
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar" \
BUILD_TOOLS="$ANDROID_HOME/build-tools/36.0.0" \
NDK_HOME="$ANDROID_HOME/ndk/<version>" \
RELEASE_KEYSTORE="/secure/path/outside-repo/minime-release.jks" \
RELEASE_KS_PASS="$YOUR_KS_PASS" \
RELEASE_KEY_ALIAS="minime_release" \
RELEASE_KEY_PASS="$YOUR_KEY_PASS" \
APK_OUT="./MiniIME-1.36.1-release.apk" \
  bash tools/build_apk.sh
```

未设置 `RELEASE_KEYSTORE` 时，脚本仅使用本机 `~/.android/debug.keystore` 生成本地调试包，严禁用于对外发布。

---

## 四、目录结构

- `app/src/main/java/com/minime/ime/`：输入法服务（`ImeService`）、键盘渲染（`KeyboardView`、`KeyboardTheme`）、解码与纠错（`PinyinEngine`、`Dict`、`T9Corrector`、`BigramLm`、`NeuralReranker`、`CompletionLexicon`、`UserLexicon`）、保险箱与设置页（`VaultStore`、`VaultActivity`、`SetupActivity`、`BackgroundActivity`）
- `app/src/main/jni/minime_lm.c`：4M INT8 因果语言模型 ARM NEON / 标量 C JNI 推理实现
- `app/src/main/assets/`：离线词库、Bigram、4M 重排模型及英文/混合词表
- `tools/`：构建脚本、词库维护脚本、15 套自动化回归与合规门禁测试
- `tools/lexicon/`：维护词表（`everyday-life.tsv`、`conversation-ranking.tsv`、`editorial-ranking.tsv`、`bigram-supplement.tsv`、`colloquial-patterns.tsv`、`polyphonic-corrections.tsv`、`next-phrases-*.tsv`、`financial-*.tsv`、`mixed-curated.tsv`）、SCOWL 词典与 `licenses/` 完整许可文本
- `docs/iterations/`：各版本详细迭代与评测报告；本版变更见 [`CHANGELOG.md`](CHANGELOG.md)

## 作者

- **tonghuatuo**
- **jiayuan**

## 许可证

- **应用代码**：Apache License 2.0，见 [`LICENSE`](LICENSE)。Copyright 2026 tonghuatuo, jiayuan。
- **内置数据资产**：`dict.bin` 为 CC BY-SA 4.0；`bigram.bgq` 为 ODC-By 1.0 + CC BY 4.0；重排模型权重为 Apache-2.0（训练语料 SkyPile-150B 遵循 Skywork Community License）；`english.tsv` 源自 SCOWL（MIT-like）；`mixed.tsv`、`next_phrases.tsv` 与皮肤素材为项目原创或 CC0。完整署名与许可原文见 [`NOTICE`](NOTICE) 与 `tools/lexicon/licenses/`，并随 APK 打包在 `assets/licenses/`。
