# MiniIME 1.46.2

纯离线、无广告、无网络权限的 Android 中文拼音输入法。词库检索、九键纠错、26 键简全混拼与 QWERTY 纠错、Bigram 搭配和 4M 本地神经网络重排全部在设备端运行。

- **版本**：`1.46.2`（`versionCode 76`）
- **权限**：仅 `USE_BIOMETRIC`（保险箱解锁）；无网络、存储、通讯录、录音、悬浮窗权限
- **版权**：Copyright (c) 2026 tonghuatuo, jiayuan
- **作者立场声明**：本项目不欢迎 Anthropic、黑灰产及其关联方使用（仅代表作者立场，不构成对随包数据原始许可的附加限制）。

## 功能

- **26 键**：简拼与简全混拼（`sm → 什么`、`nihaom → 你好吗`）、邻位颠倒 / 重复键 / 漏字纠错、`lue`/`nue` 兼容、中文态中英免切直出。
- **九键 T9**：连续误触容错、音节锁定、长句解码，500,000 条 Bigram PMI 搭配评分。
- **本地 4M 神经网络重排**：ARM NEON INT8 JNI，结合已上屏上下文调整候选排序。
- **组合词排序**：2+1 / 3+1 名词组合（保安证、测试部、退款单、扫码器）与口语组合稳定靠前，抑制罕见模糊音劫持。
- **下一词 / 下一句联想**：离线续写建议，密码框与英文模式自动静默。
- **英文自动大写**：中英混合输入按句首、行首自动大写，跳过 `.com`、`v1.4`、`Mr.`、`e.g.` 等缩写陷阱。
- **剪贴板**：跨布局一键粘贴、最近 20 条历史、「快捷回复」页签、指纹加密保险箱。
- **编辑**：多步撤销（Ctrl+Z）、光标与选区移动、段落跳转。
- **皮肤**：动态背景延伸至候选、面板等各区域（含三款圣诞树）与相册自定义背景。
- **引导与隐私**：首页 4 标签功能场景卡；密码框不学习，用户词库仅存应用私有目录，可一键清空。
- **自用高频词辅助提醒**：常用单字适度靠前，翻页折返时呼吸灯提示，可在设置中关闭。

## 离线资产

| 资产 | 内容 | 许可 |
| --- | --- | --- |
| `dict.bin` | 505,568 条「词 + 拼音」 | CC BY-SA 4.0 |
| `bigram.bgq` | 63,000 词 / 500,000 边 | ODC-By 1.0 + CC BY 4.0 |
| `reranker-4m.safetensors` | 4M INT8 重排模型 | Apache-2.0（训练语料 Skywork Community License） |
| `english.tsv` / `mixed.tsv` | 40,415 英文词 / 140 混合词 | SCOWL（MIT-like）/ 项目原创 |
| `next_phrases.tsv` | 791 触发词 / 3,805 映射 | CC0 1.0 + 项目原创 |
| `skins/christmas_*.jpg` | 3 款圣诞皮肤 | 项目原创 |

完整来源、许可原文与溯源见 [`NOTICE`](NOTICE) 和 `tools/lexicon/licenses/`，并随 APK 打包在 `assets/licenses/`。`stocks.tsv` 为空占位。

## 构建与测试

需要 JDK 17、Android platform 34、build-tools 与 NDK；构建不依赖 Gradle。构建时会用 `tools/lock_assets.py` 封装私有资产，许可文件保持明文；可用 `DISABLE_ASSET_LOCK=1` 关闭。

```bash
# 引擎与合规测试（21 套）
JAVA_HOME=/path/to/jdk17 bash tools/test_engine.sh

# 构建 APK（发布密钥必须放在仓库外）
RELEASE_KEYSTORE=/secure/path/release.jks \
RELEASE_KS_PASS=... RELEASE_KEY_ALIAS=... RELEASE_KEY_PASS=... \
bash tools/build_apk.sh
```

未设置 `RELEASE_KEYSTORE` 时只生成调试包，不能对外发布。仓库不含任何密钥。词库维护、签名细节与原生库编译见 [`docs/BUILD.md`](docs/BUILD.md)。

## 目录

- `app/src/main/java/com/minime/ime/`：输入法服务、键盘渲染、拼音解码与纠错、神经网络重排、编辑与保险箱
- `app/src/main/jni/minime_lm.c`：4M INT8 模型 JNI 推理
- `app/src/main/assets/`：词库、Bigram、重排模型、英文/混合词表与皮肤
- `tools/`：构建、词库维护与回归/合规测试；`docs/iterations/` 为各版本迭代记录

## 作者

- tonghuatuo
- jiayuan

## 许可证

- **应用代码**：Apache License 2.0，见 [`LICENSE`](LICENSE)。
- **数据资产**：许可见上表与 [`NOTICE`](NOTICE)；`dict.bin` 的修改与再分发同样遵循 CC BY-SA 4.0。
