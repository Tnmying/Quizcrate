# 题匣 Android 开发说明

**简体中文** | [English](README.en.md)

题匣使用 Kotlin、Jetpack Compose 和 Room 开发。应用包名为 `com.offlinequiz.app`，支持 Android 10（API 29）及以上，compileSdk/targetSdk 为 36。

[v0.4.1](../docs/releases/0.4.1.md)（内部版本号 36）将签名 APK 分为 ARM64 版和通用版。两版都保留 v0.4.0 的[多格式导入与离线 OCR](../docs/IMPORT_FORMATS.md)、快速校对、自定义组卷、答题卡和间隔复习。

Room schema 仍为 4。v0.4.0 和 v0.4.1 能读取备份格式 1–4，按内容导出为格式 2、3 或 4。v0.3.0 只能读取格式 1、2，且对文字来源和单轮练习记录有更小的容量限制。详见[备份与恢复](../docs/ARCHITECTURE.md#备份与恢复)。

## 构建环境

- JDK 21
- Android SDK platform 36 / build-tools 36.0.0
- Gradle 8.13 wrapper、AGP 8.13.2
- Kotlin 2.2.21、KSP 2.2.21-2.0.5

首次构建需要联网。`stageOcrModels` 通过 Gradle 从 Paddle 官方下载两份 PP-OCRv6 归档并核对 SHA-256，提取模型和字表到生成目录。缓存齐备后可加 `--offline`。手机端无需网络或额外模型包。

从项目根目录运行以下 PowerShell 命令，并将 JDK/SDK 路径换成本机的实际位置：

```powershell
$env:JAVA_HOME = '你的 JDK 21 绝对路径'
$env:ANDROID_HOME = '你的 Android SDK 绝对路径'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = Join-Path $PWD 'work/gradle-user-home'
$env:ANDROID_USER_HOME = Join-Path $PWD 'work/android-user-home'
& ./android/gradlew.bat --project-dir ./android --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

Debug 仅生成 `android/app/build/outputs/apk/debug/app-universal-debug.apk`。如果使用 `android/local.properties`，其中的 SDK 路径也应与本机一致。

`tools/android-build.ps1` 是使用项目内依赖的构建入口，会将 APK 复制到 `outputs/apk/`；使用时请显式指定一个新的 `-ApkName`，避免覆盖同名包。

## Release 双包与本地核验

Release 启用 R8 和资源缩减。两包均内置离线 OCR，安装时只选一个。

| 本地签名包 | 适用设备 |
| --- | --- |
| `Quizcrate-0.4.1-arm64-v8a.apk` | 支持 `arm64-v8a` 的设备，体积较小 |
| `Quizcrate-0.4.1-universal.apk` | 架构不确定时选用，支持 `arm64-v8a`、`armeabi-v7a`、`x86` 和 `x86_64` |

无需签名即可核验包内容。准备一份可信的 v0.4.0 通用 APK 作为基准，按实际位置调整 `-Baseline`。从仓库根目录运行以下命令。

```powershell
& ./android/gradlew.bat --project-dir ./android :app:assembleRelease
$apkDir = 'android/app/build/outputs/apk/release'
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tools/verify-apk-pair.ps1 `
    -Arm64 "$apkDir/app-arm64-v8a-release-unsigned.apk" `
    -Universal "$apkDir/app-universal-release-unsigned.apk" `
    -Baseline 'outputs/releases/0.4.0/Quizcrate-0.4.0.apk'
```

脚本比对两包的 DEX、清单和资源，并对照基准检查原生库、OCR 模型与字表、PDFBox 资源和吉祥物图片。也可传入已签名的两包。此检查不验证签名或设备上的运行效果。

## 本地签名与升级

`tools/android-release.ps1` 运行 Release 单元测试、构建和 Lint，完成 ZIP 对齐和签名，核对两包的包名、版本、架构及签名证书。JDK/SDK 默认取自项目 `work/`，也可通过 `-Jdk` 和 `-Sdk` 指定。

签名材料须提前准备。默认位置为本地忽略目录 `local-inputs/signing/` 下的 `quizcrate-release.p12` 和 `keystore-password.txt`，别名为 `quizcrate-release`；也可使用 `-Keystore`、`-PasswordFile`、`-KeyAlias` 指定自己的材料。私钥和密码应安全备份，不随源码或 APK 分发。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tools/android-release.ps1
```

获取缺失依赖时加 `-Online`，强制重建时加 `-RerunTasks`。两包均通过校验后，脚本仅将 APK 和各自的 `.apk.sha256` 文件写入 `outputs/releases/0.4.1/`。同名包或校验文件已存在时会停止。脚本不会上传或发布。请私下保留 `work/release-build-<时间戳>/mapping.txt`，用于还原该次构建的崩溃堆栈。

从正式版升级时，先在应用内导出备份，再选择同一正式签名、内部版本号更高且适配设备的包覆盖安装。不要先卸载。调试签名或自行生成的密钥无法覆盖原正式版。

## 测试

- `app/src/test/`：JVM 逻辑、服务、控制器与会话测试。
- `app/src/androidTest/`：Room、迁移、事务、备份、文档导入、扫描识别和练习进度等设备自动化测试。
- `tools/pdf-probe/run-tests.ps1`：共享 PDF 解析器的合成回归；没有私有样本时跳过私有样本部分。

在项目根目录运行两种构建的单元测试、打包和 Release Lint，另可编译设备测试包。

```powershell
& ./android/gradlew.bat --project-dir ./android :app:testDebugUnitTest :app:testReleaseUnitTest :app:assembleDebug :app:assembleRelease :app:lintRelease :app:assembleDebugAndroidTest
```

默认调试包与正式包同名，签名不同。请在单独的测试设备或模拟器上运行仪器测试。

```powershell
& ./android/gradlew.bat --project-dir ./android :app:connectedDebugAndroidTest
```

## 架构和许可

模块划分、数据兼容性和判题规则见 [架构说明](../docs/ARCHITECTURE.md)。依赖及资源许可见 [第三方材料与许可说明](../THIRD_PARTY_NOTICES.md)。

部分重复的 `META-INF/LICENSE/NOTICE` 由打包配置排除；对应依赖及资源的许可原文与版权声明保留在 APK 的 `assets/third_party/`。
