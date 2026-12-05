# MiniIME 1.36.1 迭代说明（合规与安全 Review 全项闭环版）

- **版本号**：`1.36.1`（`versionCode = 50`）
- **发布日期**：2026-12-02
- **核心目标**：全面闭环代码与合规 Review 提出的 **P0 / P1 / P2 / P3** 全部问题，并完成 **1.35.0（89 万词）vs 1.36.1（48.7 万词）** 性能与用户体验头对头 A/B 评测。

---

## 一、安全与合规修复清单

### 1. 🔴 P0：签名密钥与密码彻底隔离出仓库
- 永久删除 `tools/minime.keystore`；`.gitignore` 新增 `*.keystore`、`*.jks`、`*.p12`、`*.pk8`、`*.pem` 拦截规则。
- 改造 `tools/build_apk.sh`：彻底删除明文密码 `minime123` 与 `tools/minime.keystore` 引用；正式发布通过环境变量 `RELEASE_KEYSTORE` 指定仓库外私有签名密钥，未指定时仅回退本机 `~/.android/debug.keystore` 供本地调试。
- 删除 `NOTICE` 中的密钥路径与明文密码，本版 APK 已改用仓库外独立生成的全新 4096-bit 签名证书签发（旧测试机安装本版需先卸载旧开发签名包）。

### 2. 🟠 P1：补齐 CC BY-SA 4.0 与 Skywork Community License 全文及完整条款
- 新增官方原文 `tools/lexicon/licenses/CC-BY-SA-4.0.txt`（20 KB，SHA-256 `28a9529c...`）与 `tools/lexicon/licenses/Skywork-Community-License.pdf`（103 KB，4 页官方 PDF，SHA-256 `3b81e9d5...`），均在构建时自动打入 APK 的 `assets/licenses/`。
- 在 `NOTICE` 与 `SetupActivity.java` 许可弹窗中明确补充：**MiniIME 对衍生词库（`dict.bin`）与双字搭配表（`bigram.bgq`）所做的全部修改、筛选、合并与词频校准均继续按 CC BY-SA 4.0 相同方式共享发布，不附加任何额外法律或技术限制（DRM）；应用源码本体作为独立作品单独授权**。

### 3. 🟡 P2 & 🟢 P3：文档对齐、残余清理与版权署名
- 全面重写 `README.md` 为 `MiniIME 1.36.1`（更新准确词条数 `487,155`、SCOWL 英文 `40,415`、混合词 `140`、0 股票表、无过期版本号及自相矛盾描述）。
- 从 `dict.bin` 清除 1 条由历史规则自动派生的漏网记录（`积分行/jifenhang`），验证 100% 幂等；删除废弃文件 `tools/lexicon/reference-readings.tsv`、`同花顺输入法排查.md` 与 `tools/diagnose_ime_binding.py`。
- 在 `NOTICE`、`README.md` 与 `SetupActivity.java` 统一补全版权署名 `Copyright (c) 2026 tonghuatuo, jiayuan`。
- 强化 `tools/test_language_supplements.py` 自动化门禁：强制断言仓库无任何 `.keystore`/`.jks`、无明文密码、无过期文档、协议全文齐全。

---

## 二、性能与用户体验 A/B 实测对比（1.35.0 vs 1.36.1）

| 评估维度 | 1.35.0（剥离前 89 万词） | 1.36.1（净室版 48.7 万词） | 对比结论 |
| --- | --- | --- | --- |
| `dict.bin` 体积 | 22.12 MB | **12.0 MB** | **瘦身 45.8%** |
| APK 安装包体积 | 15 MB | **12 MB** | **瘦身 20.0%** |
| 词库冷加载耗时（`load_ms`） | 731 ms | **427 ms** | **提速 41.6%** |
| 词库常驻堆内存（`retained_MiB`） | 68 MiB | **38 MiB** | **降低 44.1%** |
| 候选+前缀查询延迟 p50（5000 历史） | 3.074 ms | **2.567 ms** | **提速 16.5%** |
| 候选+前缀查询延迟 p95（5000 历史） | 11.088 ms | **9.478 ms** | **提速 14.5%** |
| 173 常规词验收 `pair_p50 / p95` | 7.18 ms / 14.26 ms | **6.46 ms / 11.74 ms** | **提速 10%–17.7%** |
| 173 常规词九键 Top-12 召回 | 166 / 173 | **167 / 173** | **反超 +1** |
| 388 金融词验收 / 213 口语词 | 388/388 · 93 checks | **388/388 · 93 checks** | **100% 持平** |
| 4M 重排 `RerankerBench`（NEON） | err 5/10 · ctx 8/10 | **err 5/10 · ctx 8/10**（p50 `1.89 ms`） | **100% 持平** |
| 英文离线补全词量（`english.tsv`） | 5,462 | **40,415（纯 SCOWL）** | **扩容 7.4×** |
| 冷门证券代码表（`stocks.tsv`） | 8,385 | **0（净室移除）** | 知名公司词仍在主词库；冷门 ST/港股代码简称需拆词输入 |

### 综合结论
- **性能全面提升**：启动提速 41.6%、常驻内存下降 44.1%、日常九键/全拼查询延迟降低 14%–17%，APK 瘦身 3 MB。
- **核心输入体验无损且局部更优**：常规词、金融词、口语短句、医学/地名/餐饮词及 4M 上下文重排 100% 持平或微升，英文补全能力提升 7.4 倍；唯一主动舍弃的边界是冷门个股/ST 证券特殊简称（合规要求清空 `stocks.tsv`）。
