# MiniIME 1.27.1：体验设置“本地 AI 重排”开关 + 剪贴板列表间距优化

版本 1.27.1 / versionCode 39。沿用原签名，Android 5.0+，无新增权限，可直接覆盖安装。

## 改动内容

1. **设置 →「体验」新增「本地 AI 重排」开关（默认开启）**
   - [ImePanels.java](app/src/main/java/com/minime/ime/ImePanels.java) 在设置面板「体验」分页增加 `本地 AI 重排 · 已开启 / 已关闭` 按钮，持久化在 `SharedPreferences("minime")` 的 `ai_rerank`（默认 `true`）。
   - [ImeService.java](app/src/main/java/com/minime/ime/ImeService.java) 响应开关变化：关闭后立即解除引擎绑定并后台释放原生权重内存（省约 5–6 MB 常驻内存，跳过神经重排）；重新打开时异步加载并刷新候选；`loadDictionaryAsync()` 也会遵循该开关，关闭状态下启动不加载模型。
2. **修复剪贴板最近记录上下条目视觉重叠**
   - 原实现覆写了按钮 `LayoutParams` 导致行间距清零，且 `LinearLayout` 默认 `baselineAligned = true` 在双行文本与单行 `×` 按钮间引发基线偏移。
   - [ImeService.java](app/src/main/java/com/minime/ime/ImeService.java) `renderClipboard()` 现禁用基线对齐、居中对齐每行、为相邻记录增加明确纵向间距（上下各 4 dp，条间 8 dp）与右侧删除按钮间距（6 dp），优化卡片内边距与多行文本换行预览展示（粘贴时仍保持原文不变）。

## 验证

- 全量 13 套测试套件（`tools/test_engine.sh`，链接真实 ARM NEON）全部通过，含新增开关关闭释放/重开重载生命周期测试（`NeuralRerankerTest` 74 项校验通过）。
- `MiniIME-1.27.1.apk`（`versionCode=39`，14 MB）通过 `aapt2 dump badging`（零新增权限）、`zipalign -c -v -P 16 4`（16 KB 页对齐 OK）与 `apksigner verify`。
