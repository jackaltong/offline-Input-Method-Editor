# A 股、港股名称快照

数据日期：2026-11-20。覆盖交易所当日名单中的股票证券简称；保留停牌等仍在名单中的记录。香港人民币柜台、不同股份类别及两地上市记录不合并为“公司数”。不包含已经退市的历史名称。

| 来源 | 收录记录 | 名称范围 |
|---|---:|---|
| 上交所 | 2,319 | A 股简称、公司全称 |
| 深交所 | 2,905 | A 股简称、公司全称 |
| 北交所 | 356 | 股票简称 |
| 港交所 | 2,805 | 主板、GEM、投资公司、预托证券简称 |

港股包括 2,782 个主板/GEM柜台、21 个投资公司柜台、2 个预托证券柜台；共有 2,743 个不同 ISIN，不能据此直接推定发行人数量。不纳入权证、牛熊证、债券、ETF、REIT，以及分类为“非上市可交易证券”的条目。北交所、港股法定公司全称不在本快照覆盖承诺内。

## 官方来源

- 上交所：https://query.sse.com.cn/sseQuery/commonQuery.do  
  `sqlId=COMMON_SSE_CP_GPJCTPZ_GPLB_GP_L&STOCK_TYPE=1,8&COMPANY_STATUS=2,4,5,7,8&type=inParams&isPagination=true&pageHelp.pageSize=10000&pageHelp.pageNo=1`，Referer 为上交所股票列表页。校验返回总数。
- 深交所：https://www.szse.cn/api/report/ShowReport?SHOWTYPE=xlsx&CATALOGID=1110&TABKEY=tab1
- 北交所官方行情信息：https://www.bseinfo.net/nq/listedcompany.html ，分页接口 `/nqxxController/nqxxCnzq.do`；18 页汇总为 `bse.json`，按代码去重并校验返回总数。
- 港交所：https://www.hkex.com.hk/chi/services/trading/securities/securitieslists/ListOfSecurities_c.xlsx ，表内日期为 20/11/2026。

原始的交易所导出文件**不随仓库分发**（各交易所对其名单汇编主张权利，本项目不主张、也不转授这些原始资料的许可）。`manifest.json` 保留了每个文件的 SHA-256，`securities.json` 保存逐证券记录，`coverage.tsv` 保存简称输入编码。

需要重新生成词表时，按上面的官方地址重新下载「数据日期 2026-11-20」附近的快照，放入 `sources/` 并用 `manifest.json` 校验，再执行下面的生成命令。下载失败或校验不符时应停止，不要用其它日期的名单替代，否则会改变词表内容。

## 生成及输入

安装构建依赖 `openpyxl`、`pypinyin==0.55.0`、`opencc-python-reimplemented==0.1.7`，把校验过的原始文件放进 `sources/` 后运行：

```sh
python tools/build_stock_lexicon.py tools/lexicon/stocks/sources
```

`sources/` 默认不存在的文件不会被读取；仓库提交的 `stocks.tsv` / `securities.json` / `coverage.tsv` 已由这些快照生成。

产物为独立的 `app/src/main/assets/stocks.tsv`。原有中文、英文及混合词资产不改写。股票名称在中文全拼或九键模式输入完整编码后参与整词候选；输入法无需网络权限。默认中文首选保留，新增股票完整匹配进入后续候选，不以股票名称填满短拼音前缀。手动选音/分段时不插入此补充候选，返回“整词”即可。

- 同时提供官方原名、规范空格及全角字母后的名称、简体名称。
- 支持去除 ST/*ST、XD/XR/DR、新股 N/C、A/B/H 和港股常见后缀的常用名称；没有去掉原始证券名。
- `腾讯控股 → tengxunkonggu`；`阿里巴巴-W → alibabaw`，也可用 `alibaba`；`*ST长投 → stchangtou`，也可用 `changtou`；数字按单个数字拼音输入，如 `５１００藏冰川 → wuyilinglingzangbingchuan`。
- 拼音超过 40 字母的公司全称，输入前 40 字母或整串拼音首字母选择；这是既有键盘 40 键上限下的额外全称入口。官方证券简称均未超过此上限。
- 多音字覆盖规则在 `build_stock_lexicon.py` / `readings.json`。这是对名称的普通话拼音编码，不是交易所官方提供的读音。

名单只读快照不会在设备上联网自动更新；之后新上市、更名需重新生成并发布词库。来源归各交易所；不对其原始资料授予新的开放许可。
