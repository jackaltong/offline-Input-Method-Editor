# MiniIME 1.62.0

纯离线、无广告、无网络权限的 Android 中文拼音输入法。词库检索、九键纠错、26 键简全混拼、Bigram 搭配、字符 3-gram、词性语法过滤与本地神经网络重排全部在设备端运行。

- **版本**：`1.62.0`（`versionCode 102`），提供 **Lite**（轻量省空间）与 **Pro**（高精度重排）双版本，双包名支持同机并存切换：
  - **Lite**（`com.minime.ime`）：[MiniIME-1.62.0-lite.apk](releases/1.62.0/MiniIME-1.62.0-lite.apk)（`12.5 MB`，可直接覆盖升级旧版并保留数据）
  - **Pro**（`com.minime.ime.pro`）：[MiniIME-1.62.0-pro.apk](releases/1.62.0/MiniIME-1.62.0-pro.apk)（`19.2 MB`，可与 Lite 同机并存对比）
  - 完整校验与历史归档见 [`releases/`](releases/README.md) 与 [Releases](../../releases)
- **权限**：仅 `USE_BIOMETRIC`（保险箱解锁）；无网络、存储、通讯录、录音、悬浮窗权限
- **版权**：Copyright (c) 2026 tonghuatuo, jiayuan
- **作者立场声明**：本项目不欢迎 Anthropic、黑灰产及其关联方使用（仅代表作者立场，不构成对随包数据原始许可的附加限制）。

## 核心功能

- **九键与 26 键拼音**：全拼、简拼与简全混拼、连续误触容错、音节锁定、手动分词与字音对齐切分，支持 `lue`/`nue` 兼容及中文态中英免切直出。
- **离线智能重排**：ARM NEON / ARMv8.2 `sdot` 硬件加速本地 INT8 神经重排 + Bigram PMI + 字符 3-gram + 18 类词性 3-gram（`PosLm`）+ 未登录二字词神经拉升，结合上下文优化口语与长句排序；支持长按候选词删除误选记忆。
- **外部词库导入**：支持系统分享与本地导入 `.txt` / `.tsv` / `.csv` / `.scel` / `.dict.yaml`，多词包独立启停（同时启用上限 30 万条），独立用户词库层不破坏基础词库权重。
- **英文输入**：词组候选补全、句首自动大写、花体/杂志斜体切换，密码/搜索/网址/邮箱框自动回退普通 ASCII。
- **布局与效率**：自适应单手模式、横屏缩放、26 键老年大写、自用高频词辅助提醒（可关闭）、跨布局剪贴板一键粘贴与历史、快捷回复、指纹加密保险箱、多步撤销/选区与离线计算器。
- **皮肤与隐私**：动态背景（含 3D 粒子圣诞树）与相册自定义背景；密码框不学习，用户词库仅存应用私有目录，可一键清空。

## 离线资产

| 资产 | 内容 | 许可 |
| --- | --- | --- |
| `dict.bin` | 506,008 条「词 + 拼音」 | CC BY-SA 4.0 |
| `bigram.bgq` | 63,000 词 / 500,000 边 | ODC-By 1.0 + CC BY 4.0 |
| `charlm.bin` | 字符 3-gram 衔接校验模型 | ODC-By 1.0 + CC BY 4.0 |
| `poslm.bin` | 18 类中文词性 3-gram 语法模型 | MIT + CC BY 4.0 + Skywork Community License |
| `reranker-4m.safetensors` / `models/reranker-12m.safetensors` | Lite / Pro 本地 INT8 重排模型 | Apache-2.0（训练语料 CC BY 4.0 + Skywork Community License） |
| `english.tsv` / `mixed.tsv` | 40,415 英文词 / 140 混合词 | SCOWL（MIT-like）/ 项目原创 |
| `next_phrases.tsv` | 791 触发词 / 3,805 映射 | CC0 1.0 + 项目原创 |
| `skins/christmas_*.jpg` | 圣诞主题静态皮肤 | 项目原创 |

完整来源与许可原文见 [`NOTICE`](NOTICE) 与 `tools/lexicon/licenses/`（随 APK 打包在 `assets/licenses/`）。`stocks.tsv` 为空占位。

## 构建与测试

需要 JDK 17、Android platform 34+、build-tools 36+ 与 NDK；构建不依赖 Gradle。开源数据资产以明文 + `asset_manifest.json` SHA-256 校验打包，仅项目原创资产使用 MENC-Seal v2 原生封装。

```bash
# 引擎与合规测试
JAVA_HOME=/path/to/jdk17 bash tools/test_engine.sh

# 构建正式签名 APK（Lite 与 Pro 共用仓库外签名密钥）
RELEASE_KEYSTORE=/secure/path/release.jks \
RELEASE_KS_PASS=... RELEASE_KEY_ALIAS=... RELEASE_KEY_PASS=... \
EDITION=lite bash tools/build_apk.sh

RELEASE_KEYSTORE=/secure/path/release.jks \
RELEASE_KS_PASS=... RELEASE_KEY_ALIAS=... RELEASE_KEY_PASS=... \
EDITION=pro bash tools/build_apk.sh
```

未设置 `RELEASE_KEYSTORE` 时仅生成调试包，不可对外发布。仓库不含任何密钥与混淆映射。详细维护说明见 [`docs/BUILD.md`](docs/BUILD.md)。

## 目录

- `app/src/main/java/com/minime/ime/`：输入法服务、键盘渲染、解码纠错、词库导入、神经重排、计算器与保险箱
- `app/src/main/jni/`：INT8 模型 NEON / `sdot` JNI 推理与 MENC-Seal v2 原生解密
- `app/src/main/assets/`：词库、Bigram、字符/词性模型、Lite 重排模型、英文/混合词表与皮肤
- `models/`：Pro 本地 INT8 重排模型
- `releases/`：正式发布 APK 与 SHA-256 校验归档
- `tools/`：构建脚本、词库维护与自动化回归/合规测试

## 作者与许可证

- **作者**：tonghuatuo、jiayuan
- **应用代码**：Apache License 2.0，见 [`LICENSE`](LICENSE)。
- **数据资产**：见上表与 [`NOTICE`](NOTICE)；`dict.bin` 的修改与再分发遵循 CC BY-SA 4.0。
