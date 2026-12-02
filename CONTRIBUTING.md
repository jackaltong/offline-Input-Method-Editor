# 参与贡献

感谢你关注 MiniIME。这是一个纯离线的 Android 输入法，代码、词库和排序逻辑都希望保持可读、可验证。

## 开发环境

- JDK 17 或更高版本
- Android SDK（platform + build-tools），仅在构建 APK 时需要
- Android NDK（可选，用于编译原生神经重排推理）
- Python 3.10+（仅在重新生成词库时需要）

## 提交前自检

```bash
# 纯 Java 引擎测试，不需要 Android SDK
bash tools/test_engine.sh

# Python 词库工具测试
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s tools -p 'test_*.py'

# 构建 APK
bash tools/build_apk.sh
```

涉及排序或召回逻辑的改动，请在 PR 中说明：

1. 复现输入（全拼 / 九键编码）与期望候选
2. 修改前后在同一份词库下的对比
3. 是否影响已有测试用例

## 代码约定

- Java 源码放在 `app/src/main/java/com/minime/ime/`，保持 Android API 21 兼容
- **不要新增网络、存储、通讯录等权限**；唯一允许的权限是 `USE_BIOMETRIC`
- 词库资产由 `tools/` 下的脚本生成，不要手工编辑 `app/src/main/assets/dict.bin`
- 排序权重、回退值等人工参数必须注明「非语料实测」，与统计权重区分
- 新增第三方数据必须同时更新 `NOTICE`、`tools/lexicon/licenses/` 与校验值

## 提交信息

采用 Conventional Commits 风格，例如：

```
fix(engine): 修复锁定音节后整词候选被单字挤占
feat(keyboard): 九键左侧符号栏支持上下滑动
docs(readme): 补充构建步骤
```

## 词库与数据贡献

提交新词表时请提供：

- 来源 URL、许可协议、抓取日期
- 生成或清洗脚本
- 与既有词条的冲突处理方式

不接受来源不明、许可不明或需要联网运行的数据。

## 发布流程

1. 修改 `AndroidManifest.xml` 的 `versionName` / `versionCode`
2. 在 `docs/iterations/` 新增 `ITERATION-<version>.md`
3. 构建并验证 APK
4. 归档到 `releases/<version>/`：APK、`.sha256`、`release.json`
5. 更新 `CHANGELOG.md` 与 `releases/README.md`

## 行为准则

请保持技术讨论的礼貌与具体：描述现象、复现步骤和期望结果，避免针对个人的评价。
