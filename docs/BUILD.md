# 构建与词库维护

项目不依赖 Gradle，使用 `aapt2` → `javac` → `d8` → `zipalign` → `apksigner` 的脚本化构建流程；纯 Java 引擎测试不依赖 Android SDK。

## 测试

纯 Java 引擎测试，不依赖 Android SDK。部分排序断言以原生重排模型的打分为基准，缺少原生库时会走纯 Java 回退，个别断言可能不成立：

```bash
# 可选：先用宿主机编译器构建同名原生库，再让测试加载它
cc -O3 -shared -fPIC -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
  app/src/main/jni/minime_lm.c -o /tmp/minime-native/libminime_lm.so -lm
MINIIME_NATIVE_LIB_DIR=/tmp/minime-native bash tools/test_engine.sh
```

macOS 上使用 `-dynamiclib` 并输出 `libminime_lm.dylib`，包含 `-I"$JAVA_HOME/include/darwin"`。

不加载原生库时直接运行：

```bash
bash tools/test_engine.sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tools -p 'test_*.py'
```

> 词库相关的 `.json` 清单记录的是**生成当时**的数量与哈希。后续版本会正常重建 `dict.bin`，所以这些测试校验的是「词库不小于清单」「同一输入重复执行结果不变」「整本词典合并幂等」「补充读音只升不降」等不变量，而不是和旧版本逐字相等。

Android 服务和绘制键盘的 JVM 回归测试使用 Robolectric：

```bash
cd tools/android-tests
JAVA_HOME=/path/to/jdk17 gradle --no-daemon test
```

测试覆盖预览与确认、标点不丢字、长按数字、读音切换与连续选字、模式切换、候选与拼音条滑动、光标移动、输入框切换、密码框不学习和长按删除松手不多删一次。默认构建输出位于 `/tmp/minime-android-tests`，可用 `MINIME_ANDROID_TEST_OUT` 调整。

词库固定验收集共 173 个词，另有 388 个金融场景词与合规门禁。这是固定验收集的结果，不是所有中文词语的准确率。`tools/lexicon/coverage.json` 保存 1.6.0 词库扩充前后对比。结果见 `docs/iterations/`。

测试覆盖主键盘、五行候选、左侧选音、分词、设置、英文、数字、符号、分段选词、剪贴板和编辑面板。预览图来自 Robolectric 原生绘制，未进行 Android 真机或模拟器安装验证；不同厂商编辑框的组合区回调及系统剪贴板访问限制仍需设备验收。

## 构建 APK

需要 JDK 17、Android platform 34 的 `android.jar` 和 build-tools 34。APK 构建不依赖 Gradle：

```bash
JAVA_HOME=/path/to/jdk17 \
ANDROID_JAR=/path/to/android-34/android.jar \
BUILD_TOOLS=/path/to/build-tools/34.0.0 \
bash tools/build_apk.sh
```

输出为 `MiniIME.apk`。支持 `OUT` 指定中间目录、`APK_OUT` 指定 APK 路径。构建会清空 `OUT`，请为其指定专用目录。

构建第一步会调用 `tools/MencPacker.java`（配套 `ProtectedAssetStore` / `minime_lm.c` / `menc_seal.h`）以 MENC-Seal v2 封装资产：7 份开源数据资产（`dict.bin`、`bigram.bgq`、`charlm.bin`、`reranker-4m.safetensors`、`next_phrases.tsv`、`english.tsv`、`stocks.tsv`）与 `NOTICE.txt`、`licenses/` 全部保持明文并写入 `asset_manifest.json` SHA-256 校验；仅项目原创资产（`mixed.tsv`、`skins/*.jpg`）采用原生三因子 AES-256-GCM 封装。设 `DISABLE_ASSET_LOCK=1` 可跳过封装（仅用于本地调试）。

发布签名密钥**不在仓库中**，通过环境变量指定：

```bash
RELEASE_KEYSTORE=/secure/path/release.jks \
RELEASE_KS_PASS=... RELEASE_KEY_ALIAS=... RELEASE_KEY_PASS=... \
bash tools/build_apk.sh
```

同一个发布版本线必须始终使用同一把密钥，否则已安装用户无法覆盖升级。未设置 `RELEASE_KEYSTORE` 时，脚本只使用本机 `~/.android/debug.keystore` 生成调试包，并打印警告；调试包不能对外发布。仓库不包含、也不应提交任何 `.keystore` / `.jks` 文件。

## 词库维护

随包 `dict.bin` 共 505,979 条“词＋读音”记录。第三列是排序权重。构建顺序为：

1. `tools/build_dict.py` 从 CC-CEDICT、phrase-pinyin-data、pinyin-data、jieba 生成基础词库；
2. `tools/expand_dictionary.py` 合入 THUOCL 分类词表、行政区划与维护场景词（`expanded.tsv`）；
3. `tools/update_dict.py` 依次应用语料权重（`wordfreq.tsv`、`fineweb-wordfreq-multi.tsv`）、现代新词（`fineweb-newwords.tsv`）、人工排序下限（`conversation-ranking.tsv`、`everyday-life.tsv`、`editorial-ranking.tsv`、`colloquial-patterns.tsv`）、多音字校正（`polyphonic-corrections.tsv`）、金融词表与 Bigram 增补（`bigram-supplement.tsv`）。

应用操作可重复执行，且不依赖联网或第三方 Python 库：

```bash
python3 tools/update_dict.py app/src/main/assets/dict.bin
```

维护文件：

- `tools/lexicon/wordfreq.tsv` / `wordfreq.json`：公开语料权重及来源校验信息；构建时安装 `wordfreq==3.1.1` 后可用 `tools/calibrate_frequencies.py` 重新导出。
- `tools/lexicon/fineweb-wordfreq-multi.tsv` / `fineweb-newwords.tsv`：由 FineWeb-2 `cmn_Hani`（ODC-By 1.0）与 OPUS-OpenSubtitles（CC BY 4.0）派生的现代多字词频与过滤后的新词；仅含词频/词表，不随包分发原始文本。
- `tools/lexicon/conversation-ranking.tsv`、`everyday-life.tsv`、`editorial-ranking.tsv`、`colloquial-patterns.tsv`：人工审核的排序下限与多音字上限，非统计频次，只改已有词语/读音或补充项目原创词条。
- `tools/lexicon/polyphonic-corrections.tsv`：基于 MIT `mozillazg/phrase-pinyin-data`（固定提交）与人工审音的多音字读音增删表。
- `app/src/main/assets/english.tsv` / `mixed.tsv`：本版英文及汉字混合词库，由独立补全组件读取；分别由 SCOWL `en_US` 与项目原创 `mixed-curated.tsv` 生成。
- `app/src/main/assets/next_phrases.tsv`：下一词/下一句联想表，由 `tools/build_next_phrases.py` 从 CC0 1.0 联想词表与项目原创锚点表确定性生成。
- `tools/lexicon/readings.tsv`：特殊地名和多音词的读音校正。
- `tools/lexicon/expanded.tsv`：已生成的开放词表/场景词增补，附类别、来源和注音来源；与旧词库存在重叠，不能直接相加。
- `tools/lexicon/sources.json`：上游固定提交、URL、内容校验值、分类数量和权重规则。
- `tools/lexicon/acceptance.tsv`：独立核对的 173 个验收输入。
- `tools/lexicon/licenses/`：全部上游许可原文与语料溯源清单（含 CC BY-SA 4.0、CC BY 4.0、ODC-By 1.0、MIT、WTFPL、SCOWL 与 Skywork Community License）。

修改场景词表或读音后，重新生成增补表并应用：

```bash
python3 -m venv /tmp/minime-lexicon-venv
/tmp/minime-lexicon-venv/bin/pip install -r tools/lexicon/requirements.txt
/tmp/minime-lexicon-venv/bin/python tools/expand_dictionary.py
python3 tools/update_dict.py app/src/main/assets/dict.bin
bash tools/test_engine.sh
```

原始下载缓存默认放在 `/tmp/minime-lexicon-sources`。增补操作不删除旧记录；语料权重在人工排序之前应用。

从上游语料重新构建：

```bash
bash tools/fetch_data.sh
python3 tools/build_dict.py /tmp/cedict.u8 /tmp/phrase.txt /tmp/jieba_dict.txt 600000 /tmp/chars.txt
```

上游数据仅在构建时下载。词库来源：CC-CEDICT（CC BY-SA 4.0）、wordfreq（数据 CC BY-SA 4.0）、FineWeb-2（ODC-By 1.0）、OPUS-OpenSubtitles（CC BY 4.0）、mozillazg/phrase-pinyin-data、mozillazg/pinyin-data、fxsjy/jieba、THUOCL（MIT），以及 Administrative-divisions-of-China（WTFPL-2.0）；构建时使用 pypinyin（MIT）。完整署名和来源见 `NOTICE` 及 `tools/lexicon/licenses/`，不含个人输入历史。
