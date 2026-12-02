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

> 词库相关的 `.json` 清单记录的是**生成当时**的数量与哈希。后续版本会正常重建 `dict.bin`，所以这些测试校验的是「词库不小于清单」「重复执行结果不变」「补充读音只升不降」等不变量，而不是和旧版本逐字相等。

Android 服务和绘制键盘的 JVM 回归测试使用 Robolectric：

```bash
cd tools/android-tests
JAVA_HOME=/path/to/jdk17 gradle --no-daemon test
```

测试覆盖预览与确认、标点不丢字、长按数字、读音切换与连续选字、模式切换、候选与拼音条滑动、光标移动、输入框切换、密码框不学习和长按删除松手不多删一次。默认构建输出位于 `/tmp/minime-android-tests`，可用 `MINIME_ANDROID_TEST_OUT` 调整。

词库固定验收集共 173 个词。这是固定验收集的结果，不是所有中文词语的准确率。`tools/lexicon/coverage.json` 保存 1.6.0 词库扩充前后对比。本版新增常用高校名称整词输入、筛选恢复、数字页直达英文、数字页几何布局与 Emoji 分类、组合输入删除检查。结果见 `iterations/ITERATION-1.17.0.md`。

测试覆盖主键盘、五行候选、左侧选音、分词、设置、英文、数字、符号、分段选词、剪贴板和编辑面板。预览图来自 Robolectric 原生绘制，未进行 Android 真机或模拟器安装验证；不同厂商编辑框的组合区回调及系统剪贴板访问限制仍需设备验收。精简源码包省略历史截图与历史迭代说明。

## 构建 APK

需要 JDK 17、Android platform 34 的 `android.jar` 和 build-tools 34。APK 构建不依赖 Gradle：

```bash
JAVA_HOME=/path/to/jdk17 \
ANDROID_JAR=/path/to/android-34/android.jar \
BUILD_TOOLS=/path/to/build-tools/34.0.0 \
bash tools/build_apk.sh
```

输出为 `MiniIME.apk`。支持 `OUT` 指定中间目录、`APK_OUT` 指定 APK 路径。构建会清空 `OUT`，请为其指定专用目录。

发布签名密钥**不在仓库中**，通过 `MINIME_KEYSTORE` 指定：

```bash
MINIME_KEYSTORE=/secure/path/release.keystore bash tools/build_apk.sh
```

同一个发布版本线必须始终使用同一把密钥，否则已安装用户无法覆盖升级。`tools/build_apk.sh` 在找不到密钥时会生成一把临时开发密钥并打印警告，它只能用于本地调试，不能发布。

## 词库维护

随包资产共 890,498 条“词＋读音”记录。第三列是排序权重。先合并历史维护词表，再用 `wordfreq.tsv` 校准有语料支持的原有词权重。最后应用 `pinyin-reference.tsv` 的固定增量权重，避免把新补充读音提升为整词频率。新词的 25,344 条读音使用 wordfreq 3.1.1 中文直接估计，换算为 `max(1, round(frequency × 100000000))`；另 353,173 条新词读音使用保守权重 8；已有词补充的 2,582 条读音使用 `min(8, 旧词最大权重)`。兜底/封顶权重不是统计频次。应用操作可重复执行，且不依赖联网或第三方 Python 库：

```bash
python3 tools/update_dict.py app/src/main/assets/dict.bin
```

维护文件：

- `tools/lexicon/cn-corpus-ranking.tsv` / `.json`：现代字词频排序下限和少数读音单字权重上限，包含来源固定提交、哈希和推导证据。`tools/calibrate_cn_corpus.py` 可从原 1.17.1 词库与固定 XLS 重建，需要 `xlrd==2.0.2`、`pypinyin==0.55.0`。日常 APK 构建不需要这些依赖。
- `tools/lexicon/conversation-ranking.tsv`：39 个经人工审核的日常短语排序下限，非统计频次。这两份排序规则在参考词库导入后执行，只改已有词语/读音，支持重复应用。
- `app/src/main/assets/english.tsv` / `mixed.tsv`：本版英文及汉字混合词库，由独立补全组件读取。原中文词库无需重写。
- `tools/lexicon/language-supplements.json`：本版来源、过滤规则、词条数量和校验值；`tools/build_language_supplements.py` 可重建这两份词表。拼写校验源及完整署名随源码保留。
- `tools/lexicon/pinyin-reference.tsv` / `.json`：本次主拼音参考词库的实际增量、来源、校验值、去重统计；源文件拼音只做 lue/nue → lve/nve 规范化。
- `tools/lexicon/user-reference.tsv` / `user-reference.json`：1.11.0 五笔参考词库的增量与来源、校验值、去重统计。`reference-readings.tsv` 保存该次读音与输入拼写校正。
- `tools/lexicon/wordfreq.tsv` / `wordfreq.json`：公开语料权重及来源校验信息；构建时安装 `wordfreq==3.1.1` 后可用 `tools/calibrate_frequencies.py` 重新导出，再运行 `update_dict.py`。
- `tools/lexicon/input-and-editing.tsv`：本版人工维护的 72 条输入法、键盘和日常编辑用语及读音。
- `tools/lexicon/common-scenes.txt`：2,418 个不同的常用词，按 16 个生活场景组织，补足新词、口语、简称和俚语。
- `tools/lexicon/readings.tsv`：特殊地名和多音词的读音校正。
- `tools/lexicon/expanded.tsv`：已生成的 130,232 条开放词表/场景词增补，附类别、来源和注音来源；与旧词库存在重叠，不能直接相加。
- `tools/lexicon/sources.json`：上游固定提交、URL、内容校验值、分类数量和权重规则。
- `tools/lexicon/acceptance.tsv`：独立核对的 173 个验收输入。

> 许可说明：`user-reference.tsv` 与 `pinyin-reference.tsv` 只用于离线重建并校验已提交的 `dict.bin`，不是 Apache-2.0 代码的一部分，也**没有**开放数据许可；它们派生自用户提供的 CSV，原始权利归其作者。股票快照的交易所原始导出文件（`sse.json`、`szse.xlsx`、`bse.json`、`hkex.xlsx`）**不在仓库中**，需要时按 `tools/lexicon/stocks/README.md` 的官方地址重新下载并用 `manifest.json` 校验。详见根目录 `NOTICE`。

修改场景词表或读音后，重新生成增补表并应用：

```bash
python3 -m venv /tmp/minime-lexicon-venv
/tmp/minime-lexicon-venv/bin/pip install -r tools/lexicon/requirements.txt
/tmp/minime-lexicon-venv/bin/python tools/expand_dictionary.py
python3 tools/update_dict.py app/src/main/assets/dict.bin
bash tools/test_engine.sh
```

原始下载缓存默认放在 `/tmp/minime-lexicon-sources`。增补操作不删除旧记录；参考拼音增量在语料校准之后应用，保留导入时确定的权重。如需更改该增量内的读音或权重，应同步修改增量及资产、更新来源校验，避免重新应用时恢复旧值。

从上游语料重新构建：

```bash
bash tools/fetch_data.sh
python3 tools/build_dict.py /tmp/cedict.u8 /tmp/phrase.txt /tmp/jieba_dict.txt 600000 /tmp/chars.txt
```

上游数据仅在构建时下载。1.6.0 保留原始资产，并引入 THUOCL 的九类词表、2023 年省/地/县级地名以及维护场景词。那次扩充优先使用固定版本的 phrase-pinyin-data 注音，缺失时使用 pypinyin 的上下文读音，再应用人工校正；1.8.0 的输入与编辑用语由人工维护读音。

词库来源：CC-CEDICT、wordfreq（数据 CC BY-SA 4.0）、mozillazg/phrase-pinyin-data、mozillazg/pinyin-data、fxsjy/jieba、THUOCL（MIT），以及 Administrative-divisions-of-China（WTFPL-2.0）；构建时使用 pypinyin（MIT）。1.11.0、1.12.0 另合并用户提供的五笔86和主拼音参考 CSV，未将未附许可声明的参考表标注为开放授权。完整署名和来源见 `NOTICE` 及 `tools/lexicon/licenses/`，不含个人输入历史。
