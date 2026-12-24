# Folia Android 个人构建 · 更新源

本仓库是 [chthollyphile/folia-major](https://github.com/chthollyphile/folia-major) 转换为 Android APK 后的**自动更新发布源**。

## 手机端怎么拿到更新

安装包名 `top.izuna.foliamajor.mobile` 的 Folia APK 后，应用每次启动会用原生 `AppUpdater` 插件访问本仓库的 Releases 最新发布：

1. 优先读取发布附件 `update.json`（`versionCode` / `versionName` / `apkUrl` / `sha256` / `notes`）；
2. 没有 `update.json` 时取第一个 `.apk` 附件，版本号取自 `tag_name`。

发现 `versionCode` 大于已安装版本时，应用顶部出现「发现新版本」提示条；点击「立即更新」会下载 APK、校验 SHA-256，并拉起系统安装界面确认（系统要求允许 Folia「安装未知应用」）。安装包使用同一把签名密钥，因此可覆盖升级，数据保留。

## 更新源与备用线路

- 主更新源：GitHub Releases API（`https://api.github.com/repos/ladaran6566/folia-android/releases/latest`）。
- 备用更新源：仓库 main 分支的 `latest.json`，经 jsDelivr CDN（`https://cdn.jsdelivr.net/gh/ladaran6566/folia-android@main/latest.json`）读取；每次发布后工作流会自动更新它。
- APK 下载地址为 GitHub Release 资产；若直连失败，App 会自动改用 `https://ghfast.top/<原地址>` 镜像重试一次。
- `PORT_VERSION`（工作流 env）变更时——即改动 port/ 覆盖包后 +1，已有发布里的 `port` 不一致——工作流会重建并替换同一版本的发布。

## 发布一个新版本

推送到 main、每天定时任务（UTC 03:17，北京时间 11:17）或手动触发 `Build Android APK` 工作流时，会拉取上游 folia-major 的最新正式版，按 `port/` 内的覆盖文件构建并发布 `v<版本>`。

> 注意：GitHub Actions 的定时工作流在仓库连续 60 天无提交后会被自动禁用，可在 Actions 页面点 “Enable workflow” 重新开启；手动在 GitHub 网页点 “Run workflow” 也能立即补发最新版本。

`versionCode` 规则：`major*10000 + minor*100 + patch`（0.8.4 → 804）。

## 构建方式

APK 由 folia-major 的 Web 构建（`FOLIA_BUILD_TARGET=capacitor`）经 Capacitor 8 容器打包，容器内新增 `AppUpdater` 原生插件（检查更新 / 下载 / SHA-256 校验 / 拉起安装）。包名 `top.izuna.foliamajor.mobile`。
