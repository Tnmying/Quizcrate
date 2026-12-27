# Android development guide

[简体中文](README.md) | **English**

Quizcrate uses Kotlin, Jetpack Compose, and Room. The application ID is `com.offlinequiz.app`; minimum Android version is 10 (API 29), with compileSdk/targetSdk 36.

[v0.4.1](../docs/releases/0.4.1.md#english) (version code 36) builds signed ARM64 and universal APKs. Both retain [document import and offline OCR](../docs/IMPORT_FORMATS.en.md), quick proofreading, custom practice, answer sheets and spaced review from v0.4.0.

Room stays at schema 4. Both v0.4.0 and v0.4.1 read backup formats 1–4 and write format 2, 3 or 4 based on the data. v0.3.0 reads only formats 1 and 2 and has lower limits for text sources and session records. See [backup and restore](../docs/ARCHITECTURE.en.md#backup-and-restore).

## Build environment

- JDK 21
- Android SDK platform 36 / build-tools 36.0.0
- Gradle 8.13 wrapper and AGP 8.13.2
- Kotlin 2.2.21 and KSP 2.2.21-2.0.5

The first build needs network access. Gradle retrieves two PP-OCRv6 archives from Paddle. `stageOcrModels` checks their SHA-256 digests and stages the models and labels in the generated assets directory. With cached dependencies, use `--offline`. The installed app works offline immediately.

Run from the repository root in PowerShell, replacing the paths with your local JDK and SDK:

```powershell
$env:JAVA_HOME = 'Absolute path to your JDK 21'
$env:ANDROID_HOME = 'Absolute path to your Android SDK'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = Join-Path $PWD 'work/gradle-user-home'
$env:ANDROID_USER_HOME = Join-Path $PWD 'work/android-user-home'
& ./android/gradlew.bat --project-dir ./android --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

Debug builds produce only `android/app/build/outputs/apk/debug/app-universal-debug.apk`. An existing `android/local.properties` must point to the same SDK.

`tools/android-build.ps1` supports dependencies stored inside the project and copies the APK to `outputs/apk/`. Pass a new `-ApkName` explicitly to avoid overwriting an existing build.

## Release APKs and local verification

Release builds use R8 and resource shrinking. Both APKs include offline OCR. Install just one.

| Locally signed APK | Device support |
| --- | --- |
| `Quizcrate-0.4.1-arm64-v8a.apk` | Smaller download for devices supporting `arm64-v8a` |
| `Quizcrate-0.4.1-universal.apk` | Choose this if unsure. Supports `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`. |

You can verify the contents before signing. Use a trusted v0.4.0 universal APK as the baseline and adjust `-Baseline` to its location. Run from the repository root.

```powershell
& ./android/gradlew.bat --project-dir ./android :app:assembleRelease
$apkDir = 'android/app/build/outputs/apk/release'
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tools/verify-apk-pair.ps1 `
    -Arm64 "$apkDir/app-arm64-v8a-release-unsigned.apk" `
    -Universal "$apkDir/app-universal-release-unsigned.apk" `
    -Baseline 'outputs/releases/0.4.0/Quizcrate-0.4.0.apk'
```

The script compares DEX, manifest and resources across both variants. It checks native libraries, OCR models and labels, PDFBox assets and mascot artwork against the baseline. It also accepts signed APKs. Signature verification and on-device testing are separate steps.

## Local signing and upgrades

`tools/android-release.ps1` runs Release unit tests, builds both APKs and runs Lint. It aligns and signs both APKs, then checks package IDs, versions, ABIs and signing certificates. JDK/SDK defaults point into the project's `work/` directory. Override them with `-Jdk` and `-Sdk`.

Prepare signing material first. Defaults are `quizcrate-release.p12` and `keystore-password.txt` in the ignored local `local-inputs/signing/` directory, with alias `quizcrate-release`. Override these with `-Keystore`, `-PasswordFile`, and `-KeyAlias`. Back up the private key and password securely; do not distribute them with source code or APKs.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tools/android-release.ps1
```

Use `-Online` to fetch missing dependencies or `-RerunTasks` for a forced rebuild. After both APKs pass verification, the script copies them and their `.apk.sha256` files to `outputs/releases/0.4.1/`. It refuses to overwrite any existing APK or checksum at those paths. It never uploads or publishes builds. Keep `work/release-build-<timestamp>/mapping.txt` private for retracing crashes from this build.

To upgrade an official release, export a backup first. Install the compatible APK with the same release signature and a higher version code over the existing app. Do not uninstall first. Debug keys and newly generated keys cannot update an official build.

## Tests

- `app/src/test/`: JVM logic, services, controllers, and session tests.
- `app/src/androidTest/` covers Room, migrations, transactions, backups, document import, OCR and practice progress on a device.
- `tools/pdf-probe/run-tests.ps1`: synthetic parser regression tests; private-sample checks are skipped when the sample is absent.

Run both unit test suites, build both variants, run Release Lint and compile the instrumentation APK from the repository root.

```powershell
& ./android/gradlew.bat --project-dir ./android :app:testDebugUnitTest :app:testReleaseUnitTest :app:assembleDebug :app:assembleRelease :app:lintRelease :app:assembleDebugAndroidTest
```

The default debug and release builds share an application ID but use different signing keys. Run instrumentation tests on a dedicated test device or emulator.

```powershell
& ./android/gradlew.bat --project-dir ./android :app:connectedDebugAndroidTest
```

## Architecture and licenses

See [architecture and data design](../docs/ARCHITECTURE.en.md) for module boundaries, compatibility, and grading rules, and [third-party notices](../THIRD_PARTY_NOTICES.en.md) for dependencies and resources.

Some duplicate `META-INF/LICENSE/NOTICE` files are excluded by the packaging configuration; dependency and resource license texts and copyright notices are retained under `assets/third_party/` in the APK.
