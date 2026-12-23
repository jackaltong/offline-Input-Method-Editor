# 版本归档

本目录保存 `1.58.2` 及之后发布版本的正式安装包与校验信息。

## 目录约定

```
releases/
└── <version>/
    ├── MiniIME-<version>-lite.apk (+ .sha256)
    ├── MiniIME-<version>-pro.apk  (+ .sha256)
    └── release.json
```

## 校验下载

```bash
cd releases/1.62.0
shasum -a 256 -c MiniIME-1.62.0-lite.apk.sha256
shasum -a 256 -c MiniIME-1.62.0-pro.apk.sha256
```

## 版本列表

| 版本 | 日期 | versionCode | 大小 | 下载 | 说明 |
|---|---|---:|---:|---|---|
| **1.62.0 (Lite / Pro)** | 2026-12-23 | 102 | 12.5 MB / 19.2 MB | [Lite APK](1.62.0/MiniIME-1.62.0-lite.apk) · [Pro APK](1.62.0/MiniIME-1.62.0-pro.apk) | [迭代说明](../docs/iterations/ITERATION-1.62.0.md) |
| 1.59.0 | 2026-12-20 | 99 | 12.5 MB | [APK](1.59.0/MiniIME-1.59.0.apk) | [更新日志](../CHANGELOG.md) |
| 1.58.2 | 2026-12-18 | 97 | 13.6 MB | [APK](1.58.2/MiniIME-1.58.2.apk) | [更新日志](../CHANGELOG.md) |

> 所有版本均使用同一官方发布签名密钥（`a6acb53c...24b0`）；Lite（`com.minime.ime`）可直接覆盖升级旧版并保留数据，Pro（`com.minime.ime.pro`）可与 Lite 同机并存。
