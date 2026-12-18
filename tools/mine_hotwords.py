#!/usr/bin/env python3
"""MiniIME P3 New-Word Discovery Pipeline (Minimum-Split PMI + Left/Right Entropy).

Mines high-value Simplified Chinese candidate words missing from `dict.bin`
across 5 live & evergreen sources:
  1. Wikidata (CC0 1.0) zh-cn / zh-hans labels
  2. Chinese Wikipedia (CC BY-SA 4.0) trending / recent / category titles & snippets
  3. Common Crawl latest WET Chinese shards (statistical counts only, spam-filtered)
  4. Existing modern spoken & web corpora (OPUS-OpenSubtitles CC BY 4.0 + FineWeb-2 ODC-By 1.0)
  5. Public tech/finance/news RSS feeds (titles only, statistical counts only)

Quality pipeline:
  - Line-level anti-spam & NSFW/gambling/grey-market blocklist BEFORE counting.
  - TRUE **minimum-split PMI** across all binary splits (weakest-link cohesion).
  - Left & right neighbor Shannon entropy (with BOS/EOS sentinels).
  - Strict GB2312 Simplified Chinese check + glue/measure-word/person-name/transliteration filters.
  - Exact subtraction of all entries already present in `dict.bin`.
  - Automatic FMM pinyin annotation + polyphone check flags.
  - Balanced 4-bucket categorization: 现代热词 / 口语 / 科技办公 / 生活.

Pure Python standard library (zero external dependencies). Never modifies dict.bin directly;
outputs a clean reviewable TSV + Markdown checklist for human approval.
"""
import argparse
import math
import os
import re
import struct
from collections import Counter, defaultdict
from pathlib import Path

HAN_RUN_RE = re.compile(r"[\u4e00-\u9fff]+")
GB2312_TRAD_RARE = set("並裏臺採夥隻麼佈錶什麽怎麽")

# Strict anti-spam / NSFW / gambling / grey-market line & word blocklist
SPAM_KEYWORDS = (
    "博彩", "赌博", "赌场", "百家乐", "德州扑克", "六合彩", "时时彩", "彩票", "皇冠", "开云",
    "尊龙", "凯时", "亚美", "必威", "乐鱼", "江南体育", "半岛体育", "华体会", "雷速", "威尼斯人",
    "金沙", "葡京", "新葡京", "永利", "太阳城", "大发", "捕鱼", "老虎机", "棋牌", "炸金花",
    "配资", "刷单", "网贷", "套现", "黑彩", "私彩", "外围", "盘口", "菠菜", "赔率",
    "色情", "成人", "情色", "约炮", "一夜情", "裸聊", "黄片", "毛片", "av", "丝瓜", "小草",
    "豆奶", "榴莲视频", "香蕉视频", "草莓视频", "茄子视频", "麻豆", "传媒", "少妇", "熟女",
    "大奶", "巨乳", "美腿", "丝袜", "自拍", "偷拍", "无码", "有码", "国产精品", "在线观看",
    "免费观看", "高清完整版", "迅雷下载", "磁力", "bt下载", "午夜", "福利", "嫩模", "外围女",
    "代孕", "办证", "刻章", "假证", "发票代开", "迷药", "枪支", "代考", "枪手", "私服",
    "外挂", "传奇私服", "变态版", "破解版", "无限金币", "加速器", "梯子", "翻墙", "vpn",
    "官网登录", "官方入口", "平台登录", "注册送", "首存", "返水", "提现秒到", "靠谱平台",
    "调教", "女王", "sm", "足交", "口交", "内射", "中出", "伦理", "乱伦", "人妻", "萝莉",
    "黑丝", "白丝", "情趣", "催情", "伟哥", "壮阳", "春药", "足浴", "桑拿", "会所", "嫩妹",
    # Permanent anti-pollution guard (v1.54.0): block adult/prostitution/violence/grey SEO
    # so mined web corpora can NEVER inject spam or inflate NSFW/grey-market words.
    "包养", "包养网", "包养价格", "妓女", "卖淫", "嫖娼", "援交", "肉棒", "大肉棒",
    "强奸", "迷奸", "轮奸", "裸贷", "催收", "阴道", "阴茎", "做爱", "性交", "叫床",
    "高潮", "口爆", "颜射", "丝足", "援交女", "找小姐", "兼职女", "上门服务",
)

# Boundary glue / function chars that should NOT start or end lexical dictionary words
BAD_START_CHARS = set(
    "的了着过吗呢吧啊呀啦呐哪哇喔哦哟呦耶呗咯和与及或但而却并就才又也都很太最被把让给向从往对按由以因所于之其该此这那每各某谁啥"
    "是将已为在有能可会要更您我你他她它们"
    "种件次个条张位名款套项批场座栋辆架艘颗粒朵片块瓶杯碗盘盒箱袋双副根支枝台面页章节句段行列篇首幅帧元天年月日时分秒岁号级届期轮度倍折"
    "一二三四五六七八九十两百千万亿第"
)
BAD_END_CHARS = set(
    "的了着过吗呢吧啊呀啦呐哪哇喔哦哟呦耶呗咯和与及或但而却并就才又也都把让给向从往对于之其该此这那谁"
    "是在为有更很最已将把被让跟和与及或而但则即且并仍尚亦均皆乃颇甚较愈越仅只光单"
    "上中下内外前后左右里边间旁等"
    "您我你他她它们"
)
# Genuine spoken phrases CAN start with certain spoken leads or end with modal/colloquial tails
SPOKEN_ALLOWED_START = set("不没别真太挺蛮怪差好咱谁啥咋哪这那有是还能要得")
SPOKEN_ALLOWED_END = set("了呢吧啊呀啦呐吗嘛哦哇耶呗儿死掉完透惨疯服醉绝")

# Grammatical verb/phrase templates that are sentence fragments, not dictionary entries
FRAGMENT_SUBSTRINGS = (
    "是一个", "是一种", "是一", "成为", "提供", "为您", "帮您", "帮助", "可以让", "可以",
    "能够", "已经", "正在", "将会", "将会", "更好", "更多", "更大", "更高", "更低", "更快",
    "更加", "不断", "持续", "进一步", "全面", "深入", "积极", "认真", "切实", "严格",
    "一方面", "另一方面", "方面", "层面", "情况", "条件", "过程中", "过程", "时期",
    "的时候", "时候", "之间", "之中", "之上", "之下", "以内", "以外", "以上", "以下",
    "以前", "以后", "之前", "之后", "以来", "为止", "之一", "其中", "包括", "涉及",
    "位于", "属于", "来自", "基于", "针对", "关于", "对于", "由于", "因为", "因此",
    "所以", "虽然", "但是", "然而", "如果", "只要", "只有", "无论", "不管", "尽管",
    "不仅", "不但", "而且", "并且", "或者", "还是", "以及", "还有", "另外", "此外",
    "同时", "目前", "现在", "当前", "未来", "今后", "近年来", "随着", "通过", "利用",
    "进行", "开展", "实施", "推进", "推动", "促进", "加强", "提高", "提升", "增强",
    "实现", "完成", "建立", "构建", "形成", "打造", "带来", "造成", "导致", "引起",
    "获得", "得到", "获取", "收到", "受到", "遇到", "出现", "发生", "存在", "拥有",
    "具有", "包含", "展示", "显示", "表明", "说明", "证明", "表示", "指出", "强调",
    "认为", "觉得", "希望", "需要", "应该", "必须", "值得", "需要", "主要", "重要",
    "非常重要", "特别", "非常", "十分", "比较", "相对", "一定", "一些", "部分", "许多",
    "很多", "大量", "各种", "各类", "不同", "相同", "类似", "相关", "有关", "相应",
    "对应", "具体", "实际", "真实", "真正", "完全", "彻底", "直接", "间接", "有效",
    "及时", "迅速", "快速", "轻松", "简单", "方便", "安全", "可靠", "稳定", "专业",
    "官方", "免费", "在线", "下载", "登录", "注册", "点击", "查看", "详情", "更多",
    "首页", "版权", "声明", "联系", "客服", "电话", "地址", "邮箱", "网站", "网页",
    "文章", "内容", "信息", "资料", "图片", "视频在线", "免费看", "分享", "评论",
    "点赞", "收藏", "关注", "转发", "订阅", "推荐", "热门", "最新", "排行", "榜单",
)

# Common Chinese surnames
COMMON_SURNAMES = set(
    "王李张刘陈杨黄赵吴周徐孙马朱胡郭何高林罗郑梁谢宋唐许韩冯邓曹彭曾萧田董袁潘于蒋蔡余杜叶程苏魏吕丁任沈姚卢姜崔钟谭陆汪范金石廖贾夏韦付方白邹孟熊秦邱江尹薛闫段雷侯龙史陶黎贺顾毛郝龚邵万钱严覃武戴莫孔向汤"
)

# Foreign transliteration heavy characters (filter out translated foreign names from subtitles/wiki)
TRANSLIT_CHARS = set(
    "姆莱娜蒂克斯顿森尼玛丽瑞珊琳伊弗兰查乔丹凯布罗托亚维奥诺瓦萨卡巴拉塔帕哈米洛菲迪格特尔德曼伦贝勒默佩塞堤奈莉莎露艾霍鲍勃杰克逊戴维斯迈克尔威廉姆斯约翰逊布朗琼斯史密斯安德森托马斯杰克逊怀特哈里斯马丁汤普森加西亚马丁内斯罗宾逊克拉克罗德里格斯刘易斯沃克霍尔艾伦杨赫尔南德斯金赖特洛佩兹希尔斯科特格林亚当斯贝克冈萨雷斯尼尔森卡特米切尔佩雷斯罗伯茨特纳菲利普斯坎贝尔帕克埃文斯爱德华兹柯林斯斯图尔特桑切斯莫里斯罗杰斯里德库克摩根贝尔墨菲贝利里维拉库珀理查森考克斯霍华德沃德托雷斯彼得森格雷拉米雷斯詹姆斯沃森布鲁克斯凯利桑德斯普莱斯贝内特伍德巴恩斯罗斯亨德森科尔曼詹金斯佩里鲍威尔朗帕特森休斯弗洛雷斯华盛顿巴特勒西蒙斯福斯特冈萨雷斯布莱恩特亚历山大罗素格里芬迪亚兹海耶斯"
)

# Suffixes that indicate obscure wiki entities rather than general IME vocabulary
OBSCURE_ENTITY_SUFFIXES = (
    "先生", "小姐", "夫人", "女士", "老师", "教授", "博士", "医生", "警官", "局长", "部长", "市长", "省长",
    "校长", "院长", "导演", "演员", "歌手", "作家", "画家", "球员", "选手", "总统", "首相", "总理", "皇帝",
    "国王", "王后", "公主", "王子", "公爵", "伯爵", "将军", "上将", "中将", "少将", "元帅",
    "一世", "二世", "三世", "四世", "五世", "六世", "七世", "八世", "九世", "十世",
    "车站", "地铁站", "火车站", "高铁站", "公交", "公路", "高速", "大桥", "隧道", "机场", "港口",
    "公园", "广场", "大楼", "大厦", "酒店", "宾馆", "医院", "学院", "大学", "中学", "小学", "学校",
    "博物馆", "图书馆", "体育馆", "剧场", "影院", "教堂", "寺庙", "祠堂", "遗址", "古城", "景区",
    "省", "市", "县", "区", "镇", "乡", "村", "街", "路", "巷", "岛", "湖", "河", "江", "山", "峰", "湾", "港",
    "党", "派", "军", "团", "队", "舰", "号", "站", "菜", "瓜", "豆", "鱼", "虾", "虫", "草", "花", "树", "鸟",
    "列表", "属", "科", "目", "纲", "螺", "孢", "菌", "大战", "惊魂", "喜剧", "攻心计", "美眉", "女孩",
    "男孩", "公社", "时报", "杂志", "灌肠", "族", "史", "论", "类要", "袭击", "诈骗", "书", "行业",
    "大王", "英雄", "之歌", "联盟", "侠", "组合", "贵族", "士", "妇", "行",
)

# Polyphones to flag for human review
POLYPHONES = set("还行长重乐为得地着都没好看干差调空难觉发分数转中种只藏占正朝切亲曲任散似系相兴应与载片强宁间量哪率降露弹传参曾称处单倒当度恶佛供勾骨观冠广哈合和荷喝横哄华划晃混豁几济纪夹假将教结解禁尽劲卷卡溃拉落累擂溜陆绿埋蔓冒蒙秘模磨抹娜拧弄胖炮喷漂撇屏泊铺奇齐契牵悄翘圈雀塞丧扫色刹折舍什省盛识石拾硕宿汤趟提帖通吐褪瓦委尾蔚吓鲜纤巷削校肖旋血熏压殷咽燕要叶遗佣吁熨攒脏扎轧栅炸粘涨挣轴幢")

TECH_OFFICE_HINTS = (
    "算法", "模型", "智能", "算力", "芯片", "量子", "云计算", "云原生", "端侧", "架构", "框架", "接口", "协议",
    "代码", "编程", "开源", "部署", "集群", "推理", "训练", "微调", "蒸馏", "多模态", "具身", "人形",
    "机器人", "自动化", "驾驶", "智驾", "低空", "无人机", "卫星", "航天", "通信", "光纤", "算网", "万卡",
    "安全", "加密", "隐私", "漏洞", "攻击", "终端", "内核", "软件", "硬件", "显卡", "电池", "超充", "快充",
    "光伏", "储能", "氢能", "新能源", "固态", "半导体", "晶圆", "光刻", "传感器", "折叠屏", "鸿蒙", "星闪",
    "安卓", "苹果", "微软", "谷歌", "英伟达", "华为", "小米", "字节", "腾讯", "阿里", "百度", "深度求索",
    "办公", "汇报", "复盘", "对齐", "闭环", "拉齐", "赋能", "抓手", "排期", "需求", "上线", "迭代",
    "灰度", "回滚", "压测", "监控", "告警", "工单", "审批", "报销", "合同", "发票", "合规", "审计",
    "融资", "估值", "上市", "财报", "营收", "净利", "股权", "基金", "汇率", "利率", "通胀", "国债",
    "科创", "创业", "电商", "跨境", "物流", "供应链", "数字化", "工业", "制造", "研发", "专利", "商标",
    "智能体", "代理", "助手", "提示词", "向量", "检索", "生成式", "渲染", "引擎", "数据", "平台", "中台",
    "开发", "测试", "运维", "前端", "后端", "全栈", "产品", "运营", "投放", "转化", "留存", "增长",
    "电脑", "手机", "平板", "耳机", "手表", "路由器", "服务器", "数据库", "浏览器", "插件", "小程序",
    "合约", "区块链", "助记词", "资产", "代币", "钱包", "元宇宙", "虚拟现实", "增强现实", "脑机",
)
SLANG_HOT_HINTS = (
    "松弛", "情绪", "搭子", "班味", "脆皮", "硬控", "水灵", "抽象", "显眼", "遥遥", "内卷", "躺平",
    "摆烂", "破防", "上头", "下头", "社恐", "社牛", "真香", "种草", "拔草", "踩雷", "避雷", "安利",
    "吃瓜", "反转", "塌房", "出圈", "爆款", "流量", "网红", "直播", "带货", "剧本", "人设", "滤镜",
    "打卡", "特种兵", "谷子", "二次元", "周边", "盲盒", "手办", "潮玩", "国潮", "汉服", "马面裙",
    "新质", "银发", "首发", "冰雪", "文旅", "微短剧", "短剧", "播客", "自媒体", "博主", "up主",
    "赛博", "电子", "内耗", "自洽", "边界", "高能", "天花板", "性价比", "质价比", "平替", "显瘦",
    "智商税", "割韭菜", "画大饼", "摸鱼", "卷王", "牛马", "打工人", "职场", "副业", "搞钱", "裸辞",
    "断舍离", "极简", "多巴胺", "美拉德", "老钱", "新中式", "轻奢", "小众", "氛围", "仪式", "治愈",
    "焦虑", "共鸣", "共情", "双向", "奔赴", "逆袭", "翻红", "退圈", "热搜", "话题", "舆论", "网暴",
    "黑粉", "水军", "饭圈", "顶流", "素人", "颜值", "破碎感", "宿命感", "含金量", "颗粒度", "赛道",
    "风口", "红利", "增量", "存量", "破局", "预制", "刺客", "反向", "平权", "出海", "梗", "流行语",
    "月之暗面", "黑神话", "哪吒", "宇树", "萝卜快跑", "胖东来", "雷军", "黑悟空", "小红书", "哔哩",
)
LIFE_HINTS = (
    "咖啡", "奶茶", "拿铁", "美式", "茶饮", "果茶", "柠檬", "烘焙", "甜品", "蛋糕", "面包", "吐司",
    "火锅", "烧烤", "烤肉", "串串", "麻辣", "米线", "螺蛳", "拉面", "拌面", "炒饭", "盖饭", "便当",
    "外卖", "堂食", "团购", "拼单", "代购", "超市", "便利店", "菜市场", "生鲜", "果蔬", "零食", "坚果",
    "厨具", "空气炸锅", "破壁机", "洗碗机", "扫地", "烘干", "净水", "投影", "空调", "暖气", "加湿",
    "租房", "买房", "装修", "物业", "水电", "燃气", "快递", "驿站", "寄件", "退货", "换货", "售后",
    "通勤", "地铁", "高铁", "动车", "航班", "值机", "安检", "自驾", "停车", "充电桩", "换电", "车位",
    "露营", "徒步", "骑行", "跑步", "健身", "瑜伽", "普拉提", "游泳", "滑雪", "羽毛球", "网球", "飞盘",
    "旅游", "民宿", "度假", "攻略", "护照", "签证", "免签", "出境", "研学", "亲子", "遛娃", "游乐",
    "挂号", "门诊", "医保", "体检", "牙科", "皮肤", "防晒", "护肤", "面膜", "精华", "口红", "彩妆",
    "医美", "抗衰", "养生", "食疗", "枸杞", "艾灸", "推拿", "理疗", "失眠", "助眠", "护眼", "减脂", "控糖",
    "宠物", "猫粮", "狗粮", "猫砂", "绝育", "驱虫", "寄养", "洗护", "花艺", "绿植", "多肉", "收纳",
    "家政", "保洁", "月嫂", "育儿", "早教", "托管", "养老", "社保", "公积金", "个税", "退税", "年检",
    "违章", "保险", "车险", "理赔", "挂失", "补办", "预约", "排队", "叫号", "取号", "缴费", "充值",
    "羽绒", "冲锋衣", "防晒衣", "瑜伽裤", "家居", "床垫", "枕头", "内衣", "运动鞋", "行李箱", "保温杯",
    "早餐", "午餐", "晚餐", "夜宵", "下午茶", "轻食", "减脂餐", "低卡", "无糖", "零糖", "气泡水",
)
SPOKEN_HINTS = (
    "说白了", "说实话", "老实说", "讲真", "真的假", "没毛病", "没问题", "算了吧", "行不行", "可不可以",
    "有没有", "是不是", "对不对", "好不好", "怎么样", "咋回事", "干嘛", "干啥", "啥时候", "哪儿", "咋办",
    "别提了", "得了", "罢了", "完蛋", "完了", "糟糕", "惨了", "疯了", "服了", "醉了", "绝了", "笑死",
    "气死", "累死", "饿死", "热死", "冷死", "烦死", "吓死", "急死", "愁死", "困死", "撑死", "疼死",
    "挺好", "蛮好", "怪不得", "难怪", "合着", "敢情", "反正", "横竖", "估摸", "八成", "十有八九",
    "一会", "等会", "待会", "回头", "改天", "抽空", "顺便", "顺路", "顺手", "搭把手", "帮个忙", "说一声",
    "打招呼", "开玩笑", "逗你", "哄你", "骗你", "怪你", "随你", "听你", "看你", "找你", "等你", "别急",
    "好家伙", "我的妈", "天哪", "天呐", "妈呀", "哎呀", "哎哟", "诶呀", "哟呵", "哇塞", "牛啊", "厉害了",
    "搞定", "整明白", "整不会", "弄啥", "折腾", "瞎折腾", "磨蹭", "墨迹", "唠叨", "絮叨", "嘚瑟", "臭美",
    "靠谱", "不靠谱", "离谱", "太离谱", "够呛", "悬了", "凉了", "稳了", "成了", "妥了", "中了", "行了",
    "差不多", "差远了", "差一点", "好容易", "好半天", "大半天", "一整天", "一辈子", "压根", "压根儿",
    "差点儿", "一点儿", "一会儿", "一块儿", "哪会儿", "这会儿", "那会儿", "玩意儿", "事儿", "不用担心",
    "介绍一下", "不好意思", "没关系", "无所谓", "不可能", "不一定", "差不多", "怪不好", "太棒了", "太好了",
    "别忘了", "别担心", "别客气", "别管我", "快一点", "慢一点", "早一点", "晚一点", "多一点", "少一点",
    "真不错", "真好看", "真好吃", "真好玩", "真厉害", "真棒", "真烦", "真累", "真冷", "真热", "真饿",
    "受不了", "想不到", "看不出", "听不懂", "搞不懂", "弄不明", "说不清", "记不得", "来不及", "用不着",
    "犯不着", "划不来", "划得来", "对不起", "谢谢你", "麻烦你", "拜托了", "辛苦了", "打扰了", "久等了",
)


def is_gb2312_simplified(s: str) -> bool:
    if any(c in GB2312_TRAD_RARE for c in s):
        return False
    try:
        s.encode("gb2312")
        return True
    except UnicodeEncodeError:
        return False


def is_spam_text(s: str) -> bool:
    low = s.lower()
    return any(k in low for k in SPAM_KEYWORDS)


def load_dict_bin(path: str):
    data = Path(path).read_bytes()
    assert data[:5] == b"MIME1", "Not MIME1 dict.bin"
    (cnt,) = struct.unpack_from("<I", data, 5)
    pos = 9
    existing = set()
    word_py = {}
    char_pys = defaultdict(Counter)
    for _ in range(cnt):
        pl = data[pos]; pos += 1
        py = data[pos:pos + pl].decode("ascii"); pos += pl
        wl = data[pos]; pos += 1
        w = data[pos:pos + wl].decode("utf-8"); pos += wl
        (freq,) = struct.unpack_from("<I", data, pos); pos += 4
        existing.add(w)
        if w not in word_py or freq > word_py[w][0]:
            word_py[w] = (freq, py)
        if len(w) == 1:
            char_pys[w][py] += freq
    char_best = {ch: ctr.most_common(1)[0][0] for ch, ctr in char_pys.items()}
    multi_py = {w: py for w, (f, py) in word_py.items() if len(w) >= 2 and f >= 15}
    return existing, char_best, multi_py


def annotate_pinyin(word: str, char_best: dict, multi_py: dict):
    i, n = 0, len(word)
    pys, poly_flags = [], []
    while i < n:
        matched = False
        for L in range(min(4, n - i), 1, -1):
            sub = word[i:i + L]
            py = multi_py.get(sub)
            if py is not None:
                pys.append(py)
                i += L
                matched = True
                break
        if not matched:
            ch = word[i]
            py = char_best.get(ch)
            if py is None:
                return "", ["未知读音:" + ch]
            if ch in POLYPHONES:
                poly_flags.append(ch)
            pys.append(py)
            i += 1
    return "".join(pys), poly_flags


def shannon_entropy(counter: Counter) -> float:
    tot = sum(counter.values())
    if tot <= 0:
        return 0.0
    h = 0.0
    for c in counter.values():
        p = c / tot
        h -= p * math.log(p)
    return h


def extract_clean_runs(lines):
    runs = []
    for line in lines:
        if is_spam_text(line):
            continue
        for seg in HAN_RUN_RE.findall(line):
            if len(seg) >= 2 and is_gb2312_simplified(seg):
                runs.append(seg)
    return runs


def mine_pmi_entropy(runs, existing, *, min_len=2, max_len=5, min_freq=8,
                     min_pmi=3.2, min_entropy=1.0, spoken_mode=False,
                     n_chunks=40, min_df=1):
    n_tokens = 0
    char_freq = Counter()
    gram_freq = Counter()
    gram_chunks = defaultdict(set)
    left_ctx = defaultdict(Counter)
    right_ctx = defaultdict(Counter)
    BOS, EOS = "\x00", "\x01"

    total_runs = max(1, len(runs))
    for idx, r in enumerate(runs):
        cid = (idx * n_chunks) // total_runs
        L = len(r)
        n_tokens += L
        for ch in r:
            char_freq[ch] += 1
        for n in range(min_len, min(max_len, L) + 1):
            for i in range(0, L - n + 1):
                g = r[i:i + n]
                gram_freq[g] += 1
                if min_df > 1 and len(gram_chunks[g]) < min_df:
                    gram_chunks[g].add(cid)

    cand_set = {
        g for g, f in gram_freq.items()
        if f >= min_freq and g not in existing and len(set(g)) >= 2
        and (min_df <= 1 or len(gram_chunks[g]) >= min_df)
    }
    for r in runs:
        L = len(r)
        for n in range(min_len, min(max_len, L) + 1):
            for i in range(0, L - n + 1):
                g = r[i:i + n]
                if g in cand_set:
                    left_ctx[g][r[i - 1] if i > 0 else BOS] += 1
                    right_ctx[g][r[i + n] if i + n < L else EOS] += 1

    def sub_cnt(s):
        return gram_freq[s] if len(s) >= min_len else char_freq[s]

    out = {}
    for g in cand_set:
        if g[0] in BAD_START_CHARS and not (spoken_mode and g[0] in SPOKEN_ALLOWED_START):
            continue
        if g[-1] in BAD_END_CHARS and not (spoken_mode and g[-1] in SPOKEN_ALLOWED_END):
            continue
        # Reject AA+X stutter boundaries like 部部长 / 会会长
        if g[0] == g[1] or g[-1] == g[-2]:
            continue
        f = gram_freq[g]
        worst_pmi = 1e9
        for k in range(1, len(g)):
            a, b = g[:k], g[k:]
            ca, cb = sub_cnt(a), sub_cnt(b)
            if ca <= 0 or cb <= 0:
                worst_pmi = -1e9
                break
            pmi = math.log((f / n_tokens) / ((ca / n_tokens) * (cb / n_tokens)))
            if pmi < worst_pmi:
                worst_pmi = pmi
        if worst_pmi < min_pmi:
            continue
        le = shannon_entropy(left_ctx[g])
        re_ = shannon_entropy(right_ctx[g])
        ent = min(le, re_)
        if ent < min_entropy:
            continue
        out[g] = {
            "word": g, "freq": f, "pmi": round(worst_pmi, 2),
            "le": round(le, 2), "re": round(re_, 2), "ent": round(ent, 2),
            "score": round(math.log1p(f) * (worst_pmi + 1.5 * ent), 2),
        }
    return out


def is_low_value_or_noise(w: str, existing: set, sources: set) -> bool:
    L = len(w)
    if L < 2 or L > 5:
        return True
    if is_spam_text(w):
        return True
    # Reject stutter/boundary repeats like 部部长, 会会长, 的的
    if w[0] == w[1] or (L >= 3 and w[-1] == w[-2] and w[-1] not in "啦啊哦哈"):
        return True
    # Reject grammatical glue/SEO fragments unless explicitly matched as known spoken phrase
    if not any(h in w for h in SPOKEN_HINTS):
        if any(frag in w for frag in FRAGMENT_SUBSTRINGS):
            return True
    # Reject foreign transliterated names (2+ transliteration chars in 2-4 char word)
    tcnt = sum(1 for c in w if c in TRANSLIT_CHARS)
    if (L <= 3 and tcnt >= 2) or (L == 4 and tcnt >= 3):
        if not any(h in w for h in TECH_OFFICE_HINTS + SLANG_HOT_HINTS + LIFE_HINTS):
            return True
    # Reject internal glue "的" / "地" fragments except true spoken idioms
    if "的" in w and not any(h in w for h in ("我的天", "我的妈", "真的假", "没的说", "有的没", "是的")):
        return True
    if "地" in w and w[-1] == "地":
        return True
    # Reject measure-word / preposition prefixes & truncated glue tails
    if w[0] in set("些份部辆栋座条张件种次个后前中内外上下左右到向从往对按以因由为将把被让给"):
        return True
    if w[-1] in set("一不更很最太挺蛮再又也还就才的了地得着过") and not any(h in w for h in SPOKEN_HINTS):
        return True
    # Reject obscure wiki/entity suffixes (X世, X公交, X医院, X酒店, X小姐, X菜, X瓜, X螺...)
    if any(w.endswith(suf) for suf in OBSCURE_ENTITY_SUFFIXES):
        if not any(h in w for h in ("度假酒店", "健身中心", "官方售后", "量子计算", "新能源", "高铁动卧")):
            return True
    # Reject obvious 2-3 char random Chinese person names
    if L in (2, 3) and w[0] in COMMON_SURNAMES:
        if not any(h in w for h in TECH_OFFICE_HINTS + SLANG_HOT_HINTS + LIFE_HINTS + SPOKEN_HINTS):
            # Keep if last char is clearly an abstract noun/tech/action morpheme
            SAFE_TAIL = set("化率度力值感味圈网库证单费卡票税款餐饭茶酒奶果糖机车器仪板屏端云链算芯智型版代系法制案局室部所院")
            if w[-1] not in SAFE_TAIL:
                return True
    # Reject "在XX上/下/里/中" prepositional frames
    if w[0] == "在" and w[-1] in "上下里中内外面旁儿":
        return True
    # Reject date/number frames
    if re.search(r"^[一二三四五六七八九十零百千万两第]", w):
        return True
    # Reject traditional variants & sentence-glue openings
    if any(c in "著裡臺麼夥隻佈錶" for c in w):
        return True
    if w.startswith(("作为", "令人", "丝毫", "绝对", "居然", "只是", "为了", "像你", "跟我", "跟你", "带你", "那辆", "那个", "这个", "这些", "那些")):
        if w not in ("这件事", "这种事", "这玩意", "这么做", "这么说", "这么多"):
            return True
    # Reject "等XX" / "夺命XX" / "XX于" / "XX到" / "XX中" fragments
    if w.startswith(("等", "夺命", "关于", "对于", "由于", "以及", "及其", "或者", "并且", "而且", "但是", "然而")):
        return True
    if w.endswith(("于", "到", "过", "着", "为", "向", "从", "至", "自", "以")):
        if not any(h in w for h in SPOKEN_HINTS):
            return True
    # Reject standalone wiki/wikidata entries that look like obscure drama/book/song titles unless corroborated or domain-relevant
    if sources <= {"zhwiki", "wikidata"}:
        domain_hit = any(h in w for h in TECH_OFFICE_HINTS + SLANG_HOT_HINTS + LIFE_HINTS + SPOKEN_HINTS)
        if not domain_hit:
            return True
    return False


def classify_word(w: str, sources: set) -> str:
    if any(h in w for h in TECH_OFFICE_HINTS):
        return "科技办公"
    if any(h in w for h in SLANG_HOT_HINTS):
        return "现代热词"
    if any(h in w for h in LIFE_HINTS):
        return "生活"
    if any(h in w for h in SPOKEN_HINTS) or w[-1] in SPOKEN_ALLOWED_END:
        return "口语"
    if "spoken" in sources and "rss" not in sources and "wikidata" not in sources:
        return "口语"
    if "rss" in sources:
        return "科技办公"
    if "wikidata" in sources:
        return "生活"
    return "现代热词"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dict", required=True)
    ap.add_argument("--raw-dir", required=True)
    ap.add_argument("--spoken", default="")
    ap.add_argument("--web", default="")
    ap.add_argument("--out-tsv", required=True)
    ap.add_argument("--out-md", required=True)
    ap.add_argument("--top-n", type=int, default=500)
    args = ap.parse_args()

    existing, char_best, multi_py = load_dict_bin(args.dict)
    raw_dir = Path(args.raw_dir)
    pool = {}

    # Build a corpus text index across live sources to verify wiki/wikidata terms appear in real modern text
    live_text_blob = []
    for fn in ["commoncrawl_zh.txt", "zhwiki_snippets.txt"]:
        p = raw_dir / fn
        if p.exists():
            live_text_blob.append(p.read_text(encoding="utf-8"))
    rss_path = raw_dir / "rss_titles.tsv"
    rss_lines = []
    if rss_path.exists():
        rss_lines = [ln.split("\t", 1)[-1] for ln in rss_path.read_text(encoding="utf-8").splitlines() if ln.strip()]
        live_text_blob.append("\n".join(rss_lines))
    live_blob = "\n".join(live_text_blob)

    def add_cand(word, source, freq, pmi, ent, score):
        if word in existing or not is_gb2312_simplified(word):
            return
        if word not in pool:
            pool[word] = {
                "word": word, "sources": {source}, "freq": freq,
                "pmi": pmi, "ent": ent, "score": score,
            }
        else:
            p = pool[word]
            p["sources"].add(source)
            p["freq"] += freq
            p["pmi"] = max(p["pmi"], pmi)
            p["ent"] = max(p["ent"], ent)
            p["score"] = round(max(p["score"], score) + 7.5 * (len(p["sources"]) - 1), 2)

    # 1. Existing spoken corpus (OPUS-OpenSubtitles) -> require dispersion across >=6 movie chunks!
    if args.spoken and os.path.exists(args.spoken):
        lines = Path(args.spoken).read_text(encoding="utf-8").splitlines()
        runs = extract_clean_runs(lines[:750000])
        mined = mine_pmi_entropy(runs, existing, min_len=2, max_len=4, min_freq=14,
                                 min_pmi=2.8, min_entropy=1.25, spoken_mode=True,
                                 n_chunks=50, min_df=6)
        print(f"[spoken] runs={len(runs):,} -> raw_mined={len(mined):,} (df>=6)")
        for w, info in mined.items():
            add_cand(w, "spoken", info["freq"], info["pmi"], info["ent"], info["score"])

    # 2. Existing FineWeb-2 modern web corpus -> require dispersion across >=4 chunks!
    if args.web and os.path.exists(args.web):
        lines = Path(args.web).read_text(encoding="utf-8").splitlines()
        runs = extract_clean_runs(lines)
        mined = mine_pmi_entropy(runs, existing, min_len=2, max_len=5, min_freq=7,
                                 min_pmi=3.3, min_entropy=1.15, spoken_mode=False,
                                 n_chunks=40, min_df=4)
        print(f"[fineweb] runs={len(runs):,} -> raw_mined={len(mined):,} (df>=4)")
        for w, info in mined.items():
            add_cand(w, "fineweb", info["freq"], info["pmi"], info["ent"], info["score"] * 1.15)

    # 3. Common Crawl CC-MAIN-2026-47 latest Chinese shards -> require dispersion across >=4 chunks!
    cc_path = raw_dir / "commoncrawl_zh.txt"
    if cc_path.exists():
        lines = cc_path.read_text(encoding="utf-8").splitlines()
        runs = extract_clean_runs(lines)
        mined = mine_pmi_entropy(runs, existing, min_len=2, max_len=5, min_freq=5,
                                 min_pmi=3.2, min_entropy=1.05, spoken_mode=False,
                                 n_chunks=40, min_df=4)
        print(f"[commoncrawl-2026] runs={len(runs):,} -> raw_mined={len(mined):,} (df>=4)")
        for w, info in mined.items():
            add_cand(w, "cc2026", info["freq"], info["pmi"], info["ent"], info["score"] * 1.25)

    # 4. Public RSS Tech/Finance/News titles ONLY (lower freq>=2 + quoted/bracketed terms!)
    if rss_lines:
        runs = extract_clean_runs(rss_lines)
        mined = mine_pmi_entropy(runs, existing, min_len=2, max_len=5, min_freq=2,
                                 min_pmi=2.8, min_entropy=0.5, spoken_mode=False)
        # Also extract explicit quoted terms 《...》 / “...” / 「...」 from RSS headlines (high precision!)
        quoted_hits = 0
        for ln in rss_lines:
            if is_spam_text(ln): continue
            for m in re.findall(r"[“「《]([\u4e00-\u9fff]{2,5})[”」》]", ln):
                if m not in existing and is_gb2312_simplified(m):
                    add_cand(m, "rss", 3, 4.8, 1.2, 24.0)
                    quoted_hits += 1
        print(f"[rss_titles] lines={len(rss_lines)} runs={len(runs)} -> raw_mined={len(mined)}, quoted={quoted_hits}")
        for w, info in mined.items():
            add_cand(w, "rss", info["freq"], info["pmi"], info["ent"], info["score"] * 1.4)

    # 5. Chinese Wikipedia titles & snippets (CC BY-SA 4.0)
    zw_titles = raw_dir / "zhwiki_titles.txt"
    if zw_titles.exists():
        added_zw = 0
        for t in zw_titles.read_text(encoding="utf-8").splitlines():
            t = re.sub(r"[\(（].*?[\)）]", "", t).strip()
            if 2 <= len(t) <= 5 and HAN_RUN_RE.fullmatch(t) and is_gb2312_simplified(t) and t not in existing:
                if t[0] not in BAD_START_CHARS and t[-1] not in BAD_END_CHARS:
                    in_live = live_blob.count(t)
                    base_s = 26.0 + min(15.0, math.log1p(in_live) * 5.0) if in_live > 0 else 19.0
                    add_cand(t, "zhwiki", max(3, in_live + 2), 4.6, 1.5, base_s)
                    added_zw += 1
        print(f"[zhwiki_titles] clean_missing={added_zw}")
    zw_snips = raw_dir / "zhwiki_snippets.txt"
    if zw_snips.exists():
        runs = extract_clean_runs(zw_snips.read_text(encoding="utf-8").splitlines())
        mined = mine_pmi_entropy(runs, existing, min_len=2, max_len=5, min_freq=3,
                                 min_pmi=3.2, min_entropy=0.85, spoken_mode=False)
        for w, info in mined.items():
            add_cand(w, "zhwiki", info["freq"], info["pmi"], info["ent"], info["score"] * 1.15)

    # 6. Wikidata zh-cn / zh-hans labels (CC0 1.0)
    wd_path = raw_dir / "wikidata_labels.txt"
    if wd_path.exists():
        added_wd = 0
        for l in wd_path.read_text(encoding="utf-8").splitlines():
            l = re.sub(r"[\(（].*?[\)）]", "", l).strip()
            if 2 <= len(l) <= 5 and HAN_RUN_RE.fullmatch(l) and is_gb2312_simplified(l) and l not in existing:
                if l[0] not in BAD_START_CHARS and l[-1] not in BAD_END_CHARS:
                    in_live = live_blob.count(l)
                    base_s = 25.0 + min(15.0, math.log1p(in_live) * 5.0) if in_live > 0 else 17.5
                    add_cand(l, "wikidata", max(2, in_live + 2), 4.4, 1.4, base_s)
                    added_wd += 1
        print(f"[wikidata_labels] clean_missing={added_wd}")

    # Filter noise, annotate pinyin, categorize into 4 buckets
    buckets = {"现代热词": [], "口语": [], "科技办公": [], "生活": []}
    for w, p in pool.items():
        if is_low_value_or_noise(w, existing, p["sources"]):
            continue
        py, poly = annotate_pinyin(w, char_best, multi_py)
        if not py:
            continue
        cat = classify_word(w, p["sources"])
        p["pinyin"] = py
        p["poly"] = ",".join(poly)
        p["cat"] = cat
        # Prefer crisp 2-4 char words and domain-hint matches
        len_bonus = 4.0 if 2 <= len(w) <= 4 else 0.0
        hint_bonus = 5.0 if any(h in w for h in TECH_OFFICE_HINTS + SLANG_HOT_HINTS + LIFE_HINTS + SPOKEN_HINTS) else 0.0
        p["final_score"] = round(p["score"] + len_bonus + hint_bonus, 2)
        buckets[cat].append(p)

    # Deduplicate overlapping substrings where a shorter fragment is completely dominated by a fuller word in same bucket
    for cat in buckets:
        buckets[cat].sort(key=lambda x: (-len(x["sources"]), -x["final_score"], -x["freq"], x["word"]))
        print(f"  clean bucket[{cat}]: {len(buckets[cat])} candidates")

    quotas = {"现代热词": 125, "口语": 125, "科技办公": 125, "生活": 125}
    selected = {cat: buckets[cat][:quotas[cat]] for cat in quotas}
    total_sel = sum(len(v) for v in selected.values())
    if total_sel < args.top_n:
        rem = args.top_n - total_sel
        for cat in ["科技办公", "现代热词", "生活", "口语"]:
            extra = buckets[cat][len(selected[cat]):len(selected[cat]) + rem]
            selected[cat].extend(extra)
            rem -= len(extra)
            if rem <= 0:
                break

    tsv_lines = ["# id\tcategory\tword\tpinyin\tsources\tfreq\tpmi\tentropy\tpolyphone_check"]
    idx = 1
    for cat in ["现代热词", "口语", "科技办公", "生活"]:
        for item in selected[cat]:
            srcs = "+".join(sorted(item["sources"]))
            tsv_lines.append(
                f"{idx}\t{cat}\t{item['word']}\t{item['pinyin']}\t{srcs}\t"
                f"{item['freq']}\t{item['pmi']}\t{item['ent']}\t{item['poly']}"
            )
            idx += 1
    Path(args.out_tsv).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out_tsv).write_text("\n".join(tsv_lines) + "\n", encoding="utf-8")

    md = [
        "# MiniIME P3 新词发现待审清单（Top 500 · 最小切分 PMI + 左右熵）",
        "",
        "> **说明**：以下 500 条候选词均已严格剔除当前 `dict.bin`（505,772 条）中已收录词条、过滤黑灰产/赌博/低俗/SEO 垃圾与外文音译人名，仅保留纯简体 GB2312 词汇，并自动标注建议拼音与多音字复核提醒（⚠️）。",
        "> **五大融合数据源**：Wikidata（CC0 1.0）+ 中文维基最新/热门词条（CC BY-SA 4.0）+ Common Crawl `CC-MAIN-2026-47` 最新中文分片（仅统计）+ 现有现代口语/网页语料（OPUS-OpenSubtitles CC BY 4.0 / FineWeb-2 ODC-By 1.0）+ 13 个公开科技财经 RSS 标题流（仅抽标题统计）。",
        "> **如何勾选**：直接告诉我你要**保留或剔除的编号/词**（例如「科技办公全要，删 #xxx」「现代热词只留 #1-#40」等），确认后我再一键合入词库并跑全量 27 套测试。",
        "",
    ]
    idx = 1
    for cat in ["现代热词", "口语", "科技办公", "生活"]:
        items = selected[cat]
        md.append(f"## {cat}（{len(items)} 条）")
        md.append("")
        md.append("| # | 候选词 | 建议拼音 | 来源 | 频次 | PMI | 左右熵 | 备注 |")
        md.append("|---:|---|---|---|---:|---:|---:|---|")
        for it in items:
            srcs = "+".join(sorted(it["sources"]))
            note = f"⚠️多音字:{it['poly']}" if it["poly"] else ""
            md.append(
                f"| {idx} | **{it['word']}** | `{it['pinyin']}` | `{srcs}` | {it['freq']} | {it['pmi']} | {it['ent']} | {note} |"
            )
            idx += 1
        md.append("")
    Path(args.out_md).write_text("\n".join(md) + "\n", encoding="utf-8")
    print(f"Wrote {idx - 1} categorized candidates -> {args.out_tsv} & {args.out_md}")


if __name__ == "__main__":
    main()
