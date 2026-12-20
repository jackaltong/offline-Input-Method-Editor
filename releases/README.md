# 版本归档

本目录保存每个发布版本的安装包与校验信息。**每个版本一个子目录**，目录名与 `versionName` 一致。

## 目录约定

```
releases/
└── <version>/
    ├── MiniIME-<version>.apk           # 安装包
    ├── MiniIME-<version>.apk.sha256    # SHA-256 校验文件
    └── release.json                    # 版本元数据
```

`release.json` 字段：

| 字段 | 说明 |
|---|---|
| `version` | `versionName` |
| `versionCode` | `versionCode` |
| `package` | 应用包名 |
| `minSdk` / `targetSdk` | 最低与目标 API |
| `apk` | APK 文件名 |
| `sizeBytes` | 文件大小 |
| `sha256` | APK 的 SHA-256 |
| `releasedAt` | 发布日期（YYYY-MM-DD） |
| `signingCertSha256` | 签名证书 SHA-256 指纹 |
| `notes` | 对应的迭代说明路径 |
| `noticeNote` | 可选。该 APK 内嵌 NOTICE 与仓库版本不一致时的说明 |

> 1.34.0 的 APK 构建于仓库切换为 Apache-2.0 之前，包内 `assets/NOTICE.txt` 仍写 “as-is for evaluation”。仓库根目录的 `NOTICE` 是当前有效版本，以仓库为准；后续版本会直接内嵌新 NOTICE。

## 校验下载

```bash
cd releases/<version>
shasum -a 256 -c MiniIME-<version>.apk.sha256
```

## 版本列表

| 版本 | 日期 | versionCode | 大小 | 下载 | 说明 |
|---|---|---:|---:|---|---|
| 1.59.0 | 2026-12-20 | 99 | 12.5 MB | [APK](1.59.0/MiniIME-1.59.0.apk) | [更新日志](../CHANGELOG.md) |
| 1.58.2 | 2026-12-18 | 97 | 13.6 MB | [APK](1.58.2/MiniIME-1.58.2.apk) | [更新日志](../CHANGELOG.md) |
| 1.46.2 | 2026-12-08 | 76 | 12.7 MB | [APK](1.46.2/MiniIME-1.46.2.apk) | [更新日志](../CHANGELOG.md) |
| 1.44.1 | 2026-12-06 | 68 | 12.6 MB | [APK](1.44.1/MiniIME-1.44.1.apk) | [更新日志](../CHANGELOG.md) |
| 1.41.1 | 2026-12-05 | 63 | 12.6 MB | [APK](1.41.1/MiniIME-1.41.1.apk) | [更新日志](../CHANGELOG.md) |
| 1.34.0 | 2026-12-02 | 47 | 14.7 MB | [APK](1.34.0/MiniIME-1.34.0.apk) | [迭代说明](../docs/iterations/ITERATION-1.34.0.md) |

## 添加新版本

1. 构建 APK：`bash tools/build_apk.sh`
2. 新建 `releases/<version>/`，放入 `MiniIME-<version>.apk`
3. 生成校验文件：`shasum -a 256 MiniIME-<version>.apk > MiniIME-<version>.apk.sha256`
4. 复制上一版的 `release.json` 并更新字段（含新的 `signingCertSha256`）
5. 在上表追加一行，并同步更新 `CHANGELOG.md`

> 请始终使用同一个发布签名密钥，否则已安装用户无法覆盖升级。
