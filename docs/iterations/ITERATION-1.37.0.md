# MiniIME 1.37.0 迭代说明（全库多音字错读系统性根治 + 口语叠词/程度词体系化补齐）

- **版本号**：`1.37.0`（`versionCode = 53`）
- **发布日期**：2026-12-03
- **核心目标**：从根本上解决输入法屡次出现“常见词打不出（如 `便宜` / `便宜点` / `重点` / `那些` / `不了` / `事儿` / `嫁给` / `副局长` / `静静地`）与日常口语叠词缺失（如 `瞅瞅`）”的结构性缺陷，不再逐例打补丁。

---

## 一、深层根因排查（全库 48.7 万词交叉审计结果）

使用 MIT 许可权威词典 `mozillazg/phrase-pinyin-data`（已锁定 commit `4afa3226`）与全库模式扫描对 `dict.bin` 全部 **487,282** 条记录做逐词排查后，定位出**两大系统性历史顽疾**：

1. **早期 1.10.0 底座词库存在大面积多音字与儿化音错标**：
   - `CC-CEDICT` 把冷门/书面义项排第一，早期 `build_dict.py` 只取首读音或用 `compose_key()` 盲猜默认读音，把全库一大批高频词标错成错误拼音：
     - **`*便宜*` 标成 `bianyi`**：`便宜`（freq 3,715）、`价格便宜`、`贪小便宜` 均缺 `pianyi`；
     - **`*儿` 儿化音标成 `*r`（1,335 词）**：`事儿=shir`、`点儿=dianr`、`一点儿=yidianr`、`玩意儿=wanyir`、`一块儿=yikuair` 全部缺标准 `er` 拼音；
     - **`*给*` 动词标成 `ji`（192 词）**：`嫁给=jiaji`、`给出=jichu`、`写给=xieji`、`让给=rangji`、`寄给=jiji`、`败给=baiji`；
     - **`*了` 动词/短语标成 `liao`（183 词）**：`太棒了=taibangliao`、`就行了=jiuxingliao`、`受够了=shougouliao`、`亏了=kuiliao`、`受不了/大不了/不得了` 缺 `le`；
     - **`*长` 职务头衔标成 `chang`**：`副局长=fujuchang`、`副省长=fushengchang`、`副会长=fuhuichang`、`检察长=jianchachang`、`大队长=daduichang`、`所长=suochang`、`总长=zongchang`；
     - **`*地` 副词标成 `di`**：`静静地=jingjingdi`、`默默地=momodi`、`悄悄地=qiaoqiaodi`、`轻轻地=qingqingdi`；
     - **其他超高频错标**：`那些=neixie`（freq 37,154 缺 `naxie`）、`重点=chongdian`（freq 17,783 缺 `zhongdian`）、`不了=bule`（freq 13,183 缺 `buliao`）、`复制链接=fuzilianjie`（拼写错漏 `h`）、`一切都是=yiqiedushi`、`都还没=duhuanmei`、`大夫=dafu`、`穿着=chuanzhuo`、`落空=lakong`、`憎恶=zenge`、`不粘锅=buzhanguo`、`都柏林=doubolin`。
   - 此前 1.12.0 导入的无授权 `pinyin-reference.tsv` 掩盖了其中约 2,500 个错误读音；1.36.0 净室剥离无授权表后，1.10.0 底座的多音字历史欠账集中暴露。

2. **口语构词家族（AA / ABAB / X点）覆盖薄弱**：
   - 排查 143 个最常用汉语动词 AA 叠词，发现 **36 个完全缺失**（如 `瞅瞅`、`捏捏`、`揉揉`、`搜搜`、`贴贴`、`蹭蹭`、`扫扫`、`煮煮`、`拌拌`、`啃啃`），另有 **60 个词频 < 100**（如 `唠唠=1`、`吃吃=2`、`烤烤=2`），导致输入时被同音冷门词挤出首屏。

---

## 二、系统性根治方案（零未授权数据，100% 离线可复现）

1. **规则引擎批量修复 10 大多音字/儿化音家族（`tools/update_dict.py` 固定点收敛，净增 +2,842 条正确读音）**：
   - 自动补齐全部 1,335 条 `*儿`（`*r → *er`）、全部非地名 `*地` 副词（`*di → *de`）、全部 `*给`/`给*`/`给了`/`给我` 动词（`ji → gei`）、全部非书面 `*了`（`liao → le`）、全部职务 `*长`（`chang → zhang`）、全部 `*便宜*`（`bianyi → pianyi`）、全部 `*都是*`/`*都还*`、全部 `*谁*`（`shui ↔ shei`）、全部日常 `*着`（`zhuo/zhao → zhe`）及银行机构 `*行`。
2. **MIT 权威词典纠偏表（`tools/lexicon/polyphonic-corrections.tsv`）**：
   - 基于 MIT 协议 `mozillazg/phrase-pinyin-data` 与标准普通话审音，删除 31 条明显错标/拼写错误（如 `重点/chongdian`、`复制链接/fuzilianjie`、`嫁给/jiaji`、`太棒了/taibangliao`、`副局长/fujuchang`），并补齐 140+ 条高频多音字标准/口语双读音。
3. **项目原创口语构词词表（`tools/lexicon/colloquial-patterns.tsv`）**：
   - 系统覆盖 **143 个常用 AA 叠词**（`瞅瞅`、`瞧瞧`、`逛逛`、`尝尝`、`唠唠`、`捏捏`、`搜搜` 等）、**50 个 ABAB 叠词**（`溜达溜达`、`商量商量`、`琢磨琢磨`、`收拾收拾` 等）、**77 个 `X点/X一点/X一眼` 程度修饰短词**（`便宜点`、`便宜一点`、`小心点`、`靠谱点`、`瞅一眼` 等）与 **48 个高频日常/价格口语词**（`好便宜`、`挺划算`、`靠谱`、`离谱`、`溜达` 等）。
4. **永久自动化门禁（`tools/CleanComplianceTest.java`）**：
   - 将 47 组高频多音字、口语叠词、长句及锁定音节场景（`pian’yi’dian → 便宜点 #1`、`pianyi → 便宜 #1`、`chouchou → 瞅瞅 #1`）全部固化为每次发版必跑的强校验用例。

---

## 三、验证结果

- `tools/test_engine.sh` 全部 15 套测试门禁（含 `CleanComplianceTest` 145 项强校验与 `test_financial_dictionary.py` 幂等校验）**100% PASS**。
- `dict.bin` 共 `490,124` 条（12.1 MB），冷加载 `~420 ms`，常驻内存 `38 MiB`（性能与 1.36.x 持平）。
- `MiniIME-1.37.0.apk` 通过 `aapt2`（仅 `USE_BIOMETRIC` 权限）、`zipalign -c -P 16 4` 与 4096 位签名校验（可直接覆盖升级 1.36.1–1.36.3）。
