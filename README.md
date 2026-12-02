<div align="center">

# MiniIME

**完全离线、零网络权限的 Android 中文输入法**

全拼 · 九键 · 英文补全 · 数字 · 符号 · Emoji · 本地神经重排

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-5.0%2B%20(API%2021)-3DDC84.svg)](#系统要求)
[![Version](https://img.shields.io/badge/version-1.34.0-orange.svg)](releases/1.34.0/)
[![Tests](https://img.shields.io/badge/tests-15%20suites-brightgreen.svg)](docs/BUILD.md#测试)
[![Network](https://img.shields.io/badge/network-none-critical.svg)](#隐私与安全)

</div>

---

## 简介

MiniIME 是一个从零实现的离线 Android 中文输入法。它不申请网络权限，不联网，不上传任何输入内容，所有词库、语言模型和排序都在设备本地完成。

项目没有使用 Gradle，也没有引入第三方输入法引擎：词库、解码器、九键纠错、双字语言模型、4M 参数神经重排模型和键盘 UI 都是本项目自研代码，构建脚本直接调用 `aapt2` / `d8` / `apksigner`。

- **中文词条**：约 89 万条（1.34.0 重建后 `890,852` 条记录），含金融、股票、医疗、地名、口语等专项词表
- **英文词条**：5,462 个，支持前缀补全
- **本地重排**：4M 参数、自研训练的神经重排模型，NEON 优化，单次重排 `p50 ≈ 1.9 ms`
- **包体**：15 MB，最低 Android 5.0（API 21），targetSdk 34
- **测试**：15 组引擎回归测试，覆盖排序、九键纠错、导入词库、保险箱等

## 为什么是「离线」

`AndroidManifest.xml` 中唯一的权限是 `USE_BIOMETRIC`（用于保险箱的本地指纹解锁），没有 `INTERNET`、存储、录音或通讯录权限。键盘、候选、词库加载、重排推理全部在设备进程内运行，不存在把输入内容发送到服务器的代码路径。

安装包内附 `NOTICE` 与 `tools/lexicon/licenses/`，完整列出所有内置数据的来源与许可。

## 功能特性

| 分类 | 能力 |
|---|---|
| 中文输入 | 26 键全拼、九键拼音、整句拼词、分段选词、音节锁定、手动分词（`xi'an` / `xian`） |
| 纠错与模糊音 | 九键相邻键替换 / 漏键 / 多键 / 相邻换位；全拼 `zh/z`、`ch/c`、`sh/s`、`n/l`、`ang/an`、`eng/en`、`ing/in` |
| 候选交互 | 单行滑动候选、展开多行、整句最多 160 条、前段候选 200 条、拼音条逐字母光标定位 |
| 英文 | QWERTY 前缀补全，大小写跟随，密码/邮箱/网址输入框自动禁用建议 |
| 中英混合 | `agu → A股`、`qqyouxiang → QQ邮箱`、`jiulinghou → 90后` |
| 数字与符号 | 独立数字页、八类符号表、分类 Emoji（八类，纯内置字符） |
| 编辑能力 | 剪贴板历史（最多 20 条）、方向键、选择 / 全选 / 复制 / 剪切 / 粘贴、逐字删除 |
| 隐私功能 | 保险箱（指纹解锁）、密码框禁用学习与候选召回、不采集敏感的剪贴板文本 |
| 外观 | 5 套动态皮肤、纯色 / 液态玻璃、RGB 调色、夜间模式、背景图片裁剪 |
| 其他 | 触感反馈、双拇指快打、按键容错、时钟显示、误选恢复 |

完整操作说明见 **[docs/USAGE.md](docs/USAGE.md)**。

### 典型输入

来自随包词库、空白用户词库：

| 全拼 | 九键 | 首选 |
|---|---|---|
| `duiya` | `38492` | 对呀 |
| `jiujian` | `5485426` | 九键 |
| `haode` | `42633` | 好的 |
| `nihao` | `64426` | 你好 |
| `jintiantianqihenhao` | `5468426842674436426` | 今天天气很好 |
| `beida` | `23432` | 北大 |

## 下载与安装

1. 打开 [releases/1.34.0](releases/1.34.0/)，下载 `MiniIME-1.34.0.apk`
2. 在手机上允许「安装未知来源应用」
3. 安装后打开 MiniIME，按引导启用输入法并切换

校验下载文件：

```bash
shasum -a 256 -c MiniIME-1.34.0.apk.sha256
```

历史版本统一归档在 [`releases/`](releases/README.md)，每个版本一个目录，包含 APK、SHA-256 与元数据。

## 系统要求

- Android 5.0（API 21）及以上
- 建议 Android 8.0+ 以获得完整表情与夜间模式体验
- 指纹保险箱需要设备具备生物识别硬件

## 项目结构

```
.
├── app/src/main/
│   ├── AndroidManifest.xml        # 唯一权限：USE_BIOMETRIC
│   ├── assets/                    # 词库、双字模型、神经重排权重
│   ├── java/com/minime/ime/       # 21 个源文件：服务、引擎、UI、存储
│   ├── jni/minime_lm.c            # 神经重排推理（NEON / 纯 C）
│   └── res/                       # 键盘布局资源与字符串
├── docs/
│   ├── USAGE.md                   # 完整使用说明
│   ├── DESIGN.md                  # 解码、排序与边界处理
│   ├── BUILD.md                   # 构建、测试、词库维护
│   ├── LIMITATIONS.md             # 已知边界
│   ├── REVIEW.md                  # 1.3.0 审查与修复记录
│   ├── 同花顺输入法排查.md          # 第三方应用兼容性排查
│   └── iterations/                # 各版本迭代说明
├── releases/<version>/            # 每个版本的 APK + 校验和 + 元数据
├── tools/                         # 构建脚本、词库生成、测试与许可
├── NOTICE                         # 第三方数据署名与许可
└── LICENSE                        # Apache-2.0
```

### 核心模块

| 文件 | 职责 |
|---|---|
| `ImeService.java` | 输入法服务、候选协调、上屏与组合区管理 |
| `PinyinEngine.java` | 全拼解码、整句路径搜索、候选评分与截断 |
| `T9Corrector.java` | 九键纠错与模糊音召回 |
| `BigramLm.java` | 双字语言模型 |
| `NeuralReranker.java` + `minime_lm.c` | 本地神经重排（JNI，带纯 Java 回退） |
| `Dict.java` / `UserLexicon.java` | 只读基础词库 / 本地学习词库 |
| `ClipboardHistory.java` / `VaultStore.java` | 剪贴板历史 / 加密保险箱 |
| `KeyboardView.java` / `KeyboardTheme.java` / `DynamicSkinRenderer.java` | 键盘绘制、主题与动态皮肤 |

## 从源码构建

依赖：JDK 17+、Android SDK（platform + build-tools）、可选 NDK（用于原生重排）。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_JAR=$HOME/Library/Android/sdk/platforms/android-35/android.jar
export BUILD_TOOLS=$HOME/Library/Android/sdk/build-tools/36.0.0
bash tools/build_apk.sh
```

产物为仓库根目录的 `MiniIME.apk`。`tools/build_apk.sh` 已处理 16 KB 页对齐（`zipalign -P 16`）与签名。

> 发布用的签名密钥**不在本仓库中**。用 `MINIME_KEYSTORE=/path/to/release.keystore bash tools/build_apk.sh` 指定；缺失时脚本会生成一把仅用于本地调试的临时密钥并打印警告。**同一条发布线必须始终使用同一把密钥**，否则已安装用户无法覆盖升级。

测试：

```bash
bash tools/test_engine.sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tools -p 'test_*.py'
```

详见 **[docs/BUILD.md](docs/BUILD.md)**。

## 词库与第三方数据

内置 `dict.bin` 是由开放语料**重新编译**的衍生词库，不是任何单一来源的原样拷贝。主要来源包括 CC-CEDICT、wordfreq（CC BY-SA 4.0）、THUOCL（MIT）、`phrase-pinyin-data` / `pinyin-data`（MIT）、jieba（MIT）、中国行政区划数据（WTFPL-2.0），构建期使用 pypinyin 与 OpenCC；股票词表来自沪深北交易所与港交所公开名单；神经重排模型使用 SkyPile-150B 数据自研训练。

逐项署名、许可、改动说明与校验值见 **[NOTICE](NOTICE)** 和 `tools/lexicon/licenses/`。

## 版本历史

完整变更记录见 **[CHANGELOG.md](CHANGELOG.md)**，每个版本的详细技术说明位于 [`docs/iterations/`](docs/iterations/)。

| 版本 | 主要变化 |
|---|---|
| [1.34.0](docs/iterations/ITERATION-1.34.0.md) | 修复音节点选后候选稀疏；扩充医疗/地名/民生词表；圣诞树动态皮肤重绘 |
| [1.33.0](docs/iterations/ITERATION-1.33.0.md) | 4M 神经重排权重改为洁净室自研训练，移除上游研究许可依赖 |
| [1.32.0](docs/iterations/ITERATION-1.32.0.md) | 定位 `红烧` 等词的候选缺失根因，修正词库与排序 |
| [1.30.0](docs/iterations/ITERATION-1.30.0.md) | 系统性词库与排序修复；长文本输入卡顿优化 |

## 已知边界

没有上下文语言模型，九键同码歧义、词内音节切分歧义仍然存在；词频来自约 2021 年的公开语料快照，不是实时输入统计；个人学习词库上限 5,000 条。完整列表见 **[docs/LIMITATIONS.md](docs/LIMITATIONS.md)**。

## 隐私与安全

- 无网络权限，全部推理在本地
- 密码框不学习、不召回个人词条、不保存误选快照
- 剪贴板历史仅保存在应用私有目录，最多 20 条、单条 10,000 字符
- 保险箱使用本地生物识别解锁
- 安全问题请按 [SECURITY.md](SECURITY.md) 私下报告，不要公开提交 issue

## 参与贡献

欢迎提交 issue 与 PR。请先阅读 [CONTRIBUTING.md](CONTRIBUTING.md)，并确保 `bash tools/test_engine.sh` 全部通过。

## 作者

- **tonghuatuo**
- **jiayuan**

## 许可证

应用代码以 **Apache License 2.0** 发布，见 [LICENSE](LICENSE)。Copyright 2026 tonghuatuo, jiayuan。内置词库与模型权重来自不同来源，各自遵循 [NOTICE](NOTICE) 中声明的许可；其中由 CC BY-SA 4.0 数据衍生的部分继续适用 CC BY-SA 4.0。
