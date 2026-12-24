# Folia Android 个人构建 · 更新源

本仓库是 [chthollyphile/folia-major](https://github.com/chthollyphile/folia-major) 转换为 Android APK 后的**自动更新发布源**。

## 手机端怎么拿到更新

安装包名 `top.izuna.foliamajor.mobile` 的 Folia APK 后，应用每次启动会用原生 `AppUpdater` 插件访问本仓库的 Releases 最新发布：

1. 优先读取发布附件 `update.json`（`versionCode` / `versionName` / `apkUrl` / `sha256` / `notes`）；
2. 没有 `update.json` 时取第一个 `.apk` 附件，版本号取自 `tag_name`。

发现 `versionCode` 大于已安装版本时，应用顶部出现「发现新版本」提示条；点击「立即更新」会下载 APK、校验 SHA-256，并拉起系统安装界面确认（系统要求允许 Folia「安装未知应用」）。安装包使用同一把签名密钥，因此可覆盖升级，数据保留。

## 发布一个新版本

在 Releases 页面新建发布，Tag 形如 `v0.8.5`，上传新的 `Folia-Android-0.8.5.apk`；可再把 `update.json` 作为附件上传，写入准确的 `versionCode` 与 `sha256`。

`versionCode` 规则：`major*10000 + minor*100 + patch`（0.8.4 → 80400）。

## 构建方式

APK 由 folia-major 的 Web 构建（`FOLIA_BUILD_TARGET=capacitor`）经 Capacitor 8 容器打包，容器内新增 `AppUpdater` 原生插件（检查更新 / 下载 / SHA-256 校验 / 拉起安装）。包名 `top.izuna.foliamajor.mobile`。
