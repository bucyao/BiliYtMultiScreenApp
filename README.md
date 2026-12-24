# BiliYtMultiScreenApp — Android 平板端「B站 + YouTube 多屏同看」原生 APP

面向 Android 横屏平板的原生 Kotlin + Jetpack Compose + 多路硬件加速 WebView 应用，支持 B 站（直播/视频/合集）与 YouTube（视频/Shorts/直播/播放列表）同屏混播与多音轨同时出声。

## 编译与打包 APK

### 方式 1：GitHub Actions 云端自动编译（推荐）
1. 将本工程推送到 GitHub 仓库的 `main` 或 `master` 分支（或手动触发 `workflow_dispatch`）。
2. 自动执行 `.github/workflows/build-apk.yml`，使用 JDK 17 + Gradle 8.7 编译并上传：
   - `BiliYtMultiScreen-debug-apk`（可直接安装测试）
   - `BiliYtMultiScreen-release-apk`（已混淆压缩并默认使用 debug keystore 签名，可直接安装）

### 方式 2：本地 Android Studio 编译
1. 使用 Android Studio Koala / Ladybug（JDK 17、Android SDK 34）打开 `BiliYtMultiScreenApp` 目录。
2. 等待 Gradle 同步完成。
3. 执行 `Build -> Build Bundle(s) / APK(s) -> Build APK(s)` 或在终端运行：
   ```bash
   gradle assembleDebug
   ```
4. 输出 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。
