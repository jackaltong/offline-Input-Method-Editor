# MiniIME 1.36.0 迭代说明（方案 A · 商用合规净室版）

- **版本号**：`1.36.0`（`versionCode = 49`）
- **发布日期**：2026-12-02
- **核心目标**：落地**方案 A（低风险商用净室版）**——彻底剥离仓库与二进制词库中所有无再分发授权的第三方词库与交易所行情名单，用合法开放数据与项目原创词表完成无损补齐，完善应用内/随包合规署名，同时实现词库瘦身近半、启动提速约 2 倍、内存占用减半。

---

## 一、核心变更详情

### 1. 彻底清除无授权第三方词库与行情表（零残留）
- **中文词库 `app/src/main/assets/dict.bin` 净室重建**：
  - 永久剔除源自 `五笔86词库.csv`（`sgim_gd_wb86.bin`，26,403 条）与 `主拼音词组库.csv`（381,099 条）的全部 **407,337 条**无授权记录，删除 `tools/lexicon/user-reference.*`、`pinyin-reference.*` 及对应导入脚本。
  - 永久移除 `bedlate/cn-corpus`（`tools/lexicon/cn-corpus-ranking.*` 与 `calibrate_cn_corpus.py`），改用项目原创的普通话多音字次读音上限表 `tools/lexicon/editorial-ranking.tsv`（覆盖 `的/di`、`了/liao`、`给/ji`、`都/du`、`呢/ni`、`红/gong` 等 51 项次读音，杜绝高频虚词劫持无关音节）。
  - **体验无损补偿**：
    - 从已合法随包的 `bigram.bgq` + 纯 MIT 单音字读音确定性生成 `tools/lexicon/bigram-supplement.tsv`（3,575 条高频单音双/三字词，如 `两人`、`多人`、`号线`、`很难`、`中有`、`极高`、`一是`）。
    - 在 `tools/lexicon/everyday-life.tsv` 补充 80 条人工核验的高频日常口语短词（`这是`、`这一`、`有个`、`我要`、`我能`、`还会`、`只会`、`吃饭吧` 等），并在 `tools/update_dict.py` 中允许项目自研 `conversation-ranking.tsv` 自动补齐缺失词条并保持 100% 幂等性。
- **彻底切断 `english.tsv` 与 `mixed.tsv` 对 `主拼音词组库.csv` 的血统**：
  - 重写 `tools/build_language_supplements.py`，直接从随库保留的 **SCOWL `en_US` 2020.12.07（MIT-like）** 展开生成 `app/src/main/assets/english.tsv`（**40,415** 英文词条，较旧版 5,462 词大幅扩容 7.4 倍，叠加项目原创高频常用词排序分层）。
  - 新增项目原创 `tools/lexicon/mixed-curated.tsv`，生成干净现代的 `app/src/main/assets/mixed.tsv`（140 条常用中英/数字混合词，覆盖 `AI助手`、`5G网络`、`A股`、`B超`、`CT检查`、`WiFi密码`、`PDF文档`、`ETF基金`、`LPR利率`、`1号线`–`10号线` 等，清除旧版陈旧/噪声网词）。
- **彻底移除交易所行情表 `stocks.tsv`**：
  - 删除 `tools/lexicon/stocks/` 全部归档与 `tools/build_stock_lexicon.py`，将 `app/src/main/assets/stocks.tsv` 替换为空占位文件（0 条记录），运行时安全加载无异常。

### 2. 合规署名与签名体系升级
- **重写 `NOTICE` 与 `SetupActivity.java` 许可弹窗**：
  - 明确声明 **App 源码（独立编写）与衍生数据文件（`dict.bin` / `bigram.bgq`，CC BY-SA 4.0）架构分离**。
  - 补全所有保留开源数据署名：`CC-CEDICT`（CC BY-SA 4.0）、`wordfreq`（CC BY-SA 4.0 + SUBTLEX-CH / OpenSubtitles / Wikipedia）、`inputx-bigrams`（Apache-2.0 / MIT + `zh-wikipedia` CC BY-SA 4.0 + `OPUS-OpenSubtitles` CC BY 4.0）、`THUOCL`（MIT）、`phrase-pinyin-data` / `pinyin-data` / `pypinyin` / `jieba`（MIT）、`Administrative-divisions-of-China`（WTFPL v2）、`SCOWL en_US`（MIT-like）、`reranker-4m.safetensors`（Apache-2.0；`SkyPile-150B` Skywork Community License）。
- **发布签名支持私有 Keystore 环境变量**：
  - `tools/build_apk.sh` 新增 `RELEASE_KEYSTORE`、`RELEASE_KS_PASS`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASS` 支持；未配置时自动回退本地开发密钥 `tools/minime.keystore`（方便本地直接覆盖升级安装），并在构建日志提示商用上架前替换为私有签名证书。

---

## 二、实测性能与体积收益（1.35.0 → 1.36.0）

| 指标 | 1.35.0（剥离前） | 1.36.0（方案 A 净室版） | 变化 |
| --- | --- | --- | --- |
| `dict.bin` 词条数 | 890,852 | **487,156** | -45.3%（剔除 40.7 万无授权词） |
| `dict.bin` 体积 | 22.12 MB | **12.0 MB** | **-45.8%** |
| 词库常驻内存（`retained_MiB`） | ~72 MiB | **38 MiB** | **-47.2%** |
| 词库加载耗时（`load_ms`） | ~1,000 ms | **~500 ms** | **提速约 2×** |
| `english.tsv` 英文词量 | 5,462（无授权衍生） | **40,415（纯 SCOWL）** | **+640%** |
| `stocks.tsv` 交易所记录 | 8,385（无许可） | **0（净室空占位）** | 彻底清零 |
| 4M 重排延迟（ARM64 NEON） | ~2.0 ms | **p50 = 1.99 ms / p95 = 2.09 ms** | 保持极速 |

---

## 三、全量自动化验证结果（15/15 全部通过）

- `EngineTest`: **13/13 PASS**
- `RegressionTest`: **953 checks PASS**
- `T9EditTest`: **194 checks PASS**
- `T9CorrectionV2Test`: **57 checks PASS**
- `NeuralRerankerTest`: **29 checks PASS**（`native=true neon=true`）
- `ConversationRankingTest`: **93 checks PASS**（`213` 口语与金融词，`fullT1=205, fullT3=212, t9T6=211`）
- `RankingTest`: **51 checks PASS**
- `CharacterRankingTest`: **266 checks PASS**
- `LexiconTest`（常规 173 词 + 金融 388 词）: **173/173 PASS** + **388/388 PASS**
- `test_financial_dictionary.py`: **3/3 OK**（`dict.bin` 100% 幂等重建）
- `test_language_supplements.py`: **2/2 OK**（确认全部无授权文件已物理删除、`stocks.tsv` 为 0 条、`NOTICE` 署名完整）
- `CleanComplianceTest`（新增合规门禁）: **52 checks PASS**
- `CompletionLexiconTest`: **PASS**（40,415 英文词 + 140 混合词全拼/九键全覆盖）
- `VaultStoreTest`: **25 checks PASS**
- `RerankerBench`: `errT1: 4/10 -> 5/10 | ctxT1: 4/10 -> 8/10`（重排增益完全持平）
- APK 校验：`versionCode=49`、`versionName=1.36.0`、仅含 `USE_BIOMETRIC` 权限（0 网络/存储权限）、16 KB 页对齐（`zipalign -c -P 16 4`）通过、`apksigner verify` 通过。
