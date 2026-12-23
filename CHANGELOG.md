# 更新日志

本项目采用语义化版本号（`MAJOR.MINOR.PATCH`）。每个版本的完整技术说明见 [`docs/iterations/`](docs/iterations/)。

| 版本 | 日期 | 主要内容 | 详情 |
|---|---|---|---|
| **1.62.0** | 2026-12-23 | 融合统一主干推出 Lite（`com.minime.ime`）与 Pro（`com.minime.ime.pro`）双包名并存版本；新增 ARMv8.2 `sdot` 运行时硬件加速、未登录二字词神经拉升、80 个现代常用词及英文花体字智能避让 | [说明](docs/iterations/ITERATION-1.62.0.md) |
| **1.59.0** | 2026-12-20 | 词库碎片净化、新增 18 类词性 3-gram 语法模型（`poslm.bin`）、26 键长简拼/混拼升级 Beam-CLM 解码与低延迟优化、升级 80k 步净室 4M INT8 模型并完成条件 PMI/分层权重/EOS 完整度校准，包体较 1.58.x 净瘦身约 1.18 MB | — |
| **1.58.2** | 2026-12-18 | 字音对齐音节切分修复锁音/分词/简拼边界歧义（蛋糕、严格、河南等）、锁音态外部词库生效、横屏自适应布局、外部词库导入（.txt/.tsv/.csv/.scel/.dict.yaml）、单手模式、双模型防乱组词、26 键老年大写、英文花体与 3D 图标、离线计算器及 MENC-Seal v2 原生封装 | — |
| **1.46.2** | 2026-12-08 | 英文自动大写、组合词排序、4 标签引导卡、动态皮肤跨面板与构建期资产封装 | — |
| **1.44.1** | 2026-12-06 | 多步撤销、光标/选区与段落跳转、设置页动效开关及稳定性修复 | — |
| **1.43.0** | 2026-12-06 | 26 键中英免切、顶排长按数字、键盘内编辑态与底栏保险箱入口 | — |
| **1.42.0** | 2026-12-06 | 26 键简拼/简全混拼组词与 QWERTY 高速拼写纠错 | — |
| **1.41.2** | 2026-12-05 | 稳定性与合规维护 | — |
| **1.41.1** | 2026-12-05 | 下一词/下一句联想、快捷回复页签、自用高频提权、三款圣诞动态皮肤、FineWeb-2 零 SA Bigram 与合规资产更新 | — |
| **1.41.0** | 2026-12-05 | 剪贴板面板新增「快捷回复」自定义短句页签 | — |
| **1.40.0** | 2026-12-04 | 自用高频单字提权与自用高频词呼吸灯辅助提醒（可关闭） | — |
| **1.39.1** | 2026-12-04 | 纯离线下一词/下一句智能联想（CC0 1.0 联想词表 + 项目原创短锚点） | — |
| **1.38.0** | 2026-12-03 | 外部现代语料消融选优：FineWeb-2 + OpenSubtitles 重建 Bigram，移除 CC BY-SA 语料依赖 | [说明](docs/iterations/ITERATION-1.38.0.md) |
| **1.37.0** | 2026-12-03 | 全库多音字错读系统性根治 + 口语叠词/程度词体系化补齐 | [说明](docs/iterations/ITERATION-1.37.0.md) |
| **1.36.3** | 2026-12-03 | 口语化长句解码、剪枝与词库系统性优化 | [说明](docs/iterations/ITERATION-1.36.3.md) |
| **1.36.2** | 2026-12-03 | 深色背景 + 浅色外观对比度修复 | [说明](docs/iterations/ITERATION-1.36.2.md) |
| **1.36.1** | 2026-12-02 | 合规与安全 Review 全项闭环：移除签名密钥、补 CC BY-SA 全文 | [说明](docs/iterations/ITERATION-1.36.1.md) |
| **1.36.0** | 2026-12-02 | 商用合规净室版：删除未授权第三方词库与交易所名单 | [说明](docs/iterations/ITERATION-1.36.0.md) |
| **1.35.0** | 2026-12-02 | 跨布局剪贴板一键粘贴预览条 | [说明](docs/iterations/ITERATION-1.35.0.md) |
| **1.34.0** | 2026-12-02 | Candidate Selection Logic Fix & Broad Medical / Geographic / Civic Lexicon Expansion | [说明](docs/iterations/ITERATION-1.34.0.md) |
| **1.33.0** | 2026-12-02 | Clean-Room 4M Neural Reranker Weight Replacement & Compliance Archival | [说明](docs/iterations/ITERATION-1.33.0.md) |
| **1.32.0** | 2026-11-28 | Root Causes Uncovered From hongshaoguiyu / 红烧 → guiyu | [说明](docs/iterations/ITERATION-1.32.0.md) |
| **1.31.0** | 2026-11-27 | Macro/Financial Lexicon & Context Rerank After Partial Commit (jiangzhunjiangxi / 降准 → 降息) | [说明](docs/iterations/ITERATION-1.31.0.md) |
| **1.30.0** | 2026-11-25 | Systemic Dictionary & Ranking Fixes (Triggered by shuidedailihang / shuide / shui) | [说明](docs/iterations/ITERATION-1.30.0.md) |
| **1.29.0** | 2026-11-25 | 九键隐藏指纹加密保险箱 + 背景 5 套动态特效皮肤 | [说明](docs/iterations/ITERATION-1.29.0.md) |
| **1.28.0** | 2026-11-25 | 口语词库护栏 + 锁音完整纠错 + 学习防污染 + 发版加固 | [说明](docs/iterations/ITERATION-1.28.0.md) |
| **1.27.2** | 2026-11-25 | 九键左侧符号栏扩展与上下滑动 | [说明](docs/iterations/ITERATION-1.27.2.md) |
| **1.27.1** | 2026-11-25 | 体验设置“本地 AI 重排”开关 + 剪贴板列表间距优化 | [说明](docs/iterations/ITERATION-1.27.1.md) |
| **1.27.0** | 2026-11-24 | 端侧 4M 神经语言模型同步重排（C + ARM NEON JNI） | [说明](docs/iterations/ITERATION-1.27.0.md) |
| **1.26.0** | 2026-11-24 | 离线 2-gram 语言模型 + 端侧个性化学习 + 锁音纠错修复 | [说明](docs/iterations/ITERATION-1.26.0.md) |
| **1.25.0** | 2026-11-24 | 九键离线纠错引擎升级（音节格 + 多键连错 + 触点坐标/时序融合） | [说明](docs/iterations/ITERATION-1.25.0.md) |
| **1.24.0** | 2026-11-23 | 金融词库系统补查 | [说明](docs/iterations/ITERATION-1.24.0.md) |
| **1.23.0** | 2026-11-23 | 回车布局 | [说明](docs/iterations/ITERATION-1.23.0.md) |
| **1.22.0** | 2026-11-22 | 持续使用性能 | [说明](docs/iterations/ITERATION-1.22.0.md) |
| **1.21.0** | 2026-11-22 | 左侧选音后的单字候选 | [说明](docs/iterations/ITERATION-1.21.0.md) |
| **1.20.0** | 2026-11-20 | 股票名称补词 | [说明](docs/iterations/ITERATION-1.20.0.md) |
| **1.19.2** | 2026-11-20 | 顶部隐藏键 | [说明](docs/iterations/ITERATION-1.19.2.md) |
| **1.19.1** | 2026-11-20 | 时间显示：三连点切换 | [说明](docs/iterations/ITERATION-1.19.1.md) |
| **1.19.0** | 2026-11-20 | 本地背景 | [说明](docs/iterations/ITERATION-1.19.0.md) |
| **1.18.1** | 2026-11-19 | 修复隐藏时间后的长按恢复 | [说明](docs/iterations/ITERATION-1.18.1.md) |
| **1.18.0** | 2026-11-19 | 固定栏高、底部信息栏与连续选音 | [说明](docs/iterations/ITERATION-1.18.0.md) |
| **1.17.3** | 2026-11-19 | 修复学习记录覆盖单字词频 | [说明](docs/iterations/ITERATION-1.17.3.md) |
| **1.17.2** | 2026-11-19 | 常用短语与九键排序 | [说明](docs/iterations/ITERATION-1.17.2.md) |
| **1.17.1** | 2026-11-19 | 整词预览与候选一致 | [说明](docs/iterations/ITERATION-1.17.1.md) |
| **1.17.0** | 2026-11-19 | 整词输入 | [说明](docs/iterations/ITERATION-1.17.0.md) |
| **1.16.1** | 2026-11-18 | 本次调整候选上方拼音字母间距，versionCode 21。 | [说明](docs/iterations/ITERATION-1.16.1.md) |
| **1.16.0** | 2026-11-18 | 本次调整 | [说明](docs/iterations/ITERATION-1.16.0.md) |
| **1.15.1** | 2026-11-18 | 修复拼音编辑条显示数字 | [说明](docs/iterations/ITERATION-1.15.1.md) |
| **1.15.0** | 2026-11-17 | 点选任意拼音位置插入 | [说明](docs/iterations/ITERATION-1.15.0.md) |
| **1.14.0** | 2026-11-17 | 双指快打与九键缺键、多键纠错 | [说明](docs/iterations/ITERATION-1.14.0.md) |
| **1.13.0** | 2026-11-17 | 汉字混合词与英文候选补全 | [说明](docs/iterations/ITERATION-1.13.0.md) |
| **1.12.0** | 2026-11-17 | 主拼音词组库合并 | [说明](docs/iterations/ITERATION-1.12.0.md) |
| **1.11.0** | 2026-11-17 | 用户参考词库合并 | [说明](docs/iterations/ITERATION-1.11.0.md) |
| **1.10.0** | 2026-11-17 | 常用符号与剪贴板历史 | [说明](docs/iterations/ITERATION-1.10.0.md) |
| **1.9.0** | 2026-11-16 | 同码排序与选词记忆 | [说明](docs/iterations/ITERATION-1.9.0.md) |
| **1.8.0** | 2026-11-16 | 前段候选与左侧逐字选音 | [说明](docs/iterations/ITERATION-1.8.0.md) |
| **1.7.0** | 2026-11-16 | 九键读音选择与连续选字 | [说明](docs/iterations/ITERATION-1.7.0.md) |
| **1.6.0** | 2026-11-16 | 中文词库扩充 | [说明](docs/iterations/ITERATION-1.6.0.md) |
| **1.5.0** | 2026-11-16 | 迭代说明 | [说明](docs/iterations/ITERATION-1.5.0.md) |
| **1.4.0** | 2026-11-16 | 迭代说明 | [说明](docs/iterations/ITERATION-1.4.0.md) |

## 版本号规则

- **MAJOR**：不兼容的存储格式或行为变更
- **MINOR**：新增功能、词库扩充或排序策略调整
- **PATCH**：缺陷修复，不改变数据结构

## 发布流程

1. 更新 `app/src/main/AndroidManifest.xml` 中的 `versionName` / `versionCode`
2. 在 `docs/iterations/` 新增 `ITERATION-<version>.md`
3. 构建并验证 APK：`bash tools/build_apk.sh`
4. 归档到 `releases/<version>/`（APK、`.sha256`、`release.json`）
5. 在本文件表格中追加一行
