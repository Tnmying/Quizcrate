# Android development guide

[简体中文](README.md) | **English**

Quizcrate uses Kotlin, Jetpack Compose, and Room. The application ID is `com.offlinequiz.app`; minimum Android version is 10 (API 29), with compileSdk/targetSdk 36.

The [v0.4.0 release](https://github.com/Tnmying/Quizcrate/releases/tag/v0.4.0) includes the signed APK (version code 35). Compared with v0.3.0, it adds [document import and offline OCR](../docs/IMPORT_FORMATS.en.md), quick proofreading, custom practice, answer sheets and spaced review.

Room stays at schema 4. v0.4.0 reads backup formats 1–4 and writes format 2, 3 or 4 based on the data. v0.3.0 reads only formats 1 and 2 and has lower limits for text sources and session records. See [backup and restore](../docs/ARCHITECTURE.en.md#backup-and-restore).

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

The APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`. An existing `android/local.properties` must point to the same SDK.

`tools/android-build.ps1` supports dependencies stored inside the project and copies the APK to `outputs/apk/`. Pass a new `-ApkName` explicitly to avoid overwriting an existing build.

## Release builds and signing

`tools/android-release.ps1` runs release unit tests, builds the APK, runs Lint, aligns the ZIP, signs it, and verifies the signature. It outputs an APK and SHA-256 file. JDK/SDK defaults point into the project's `work/` directory; override them with `-Jdk` and `-Sdk`.

Prepare signing material first. Defaults are `quizcrate-release.p12` and `keystore-password.txt` in the ignored local `local-inputs/signing/` directory, with alias `quizcrate-release`. Override these with `-Keystore`, `-PasswordFile`, and `-KeyAlias`. Back up the private key and password securely; do not distribute them with source code or APKs.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tools/android-release.ps1
```

Use `-Online` to fetch missing Gradle/Maven check dependencies, or `-RerunTasks` for a forced rebuild. Outputs go to `outputs/releases/<version>/`. The script stops if the final APK already exists, avoiding an overwrite.

Old debug builds and the release APK use different signing certificates. Export a backup before switching installations. Future release updates must continue using the same release key and increasing internal version codes.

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
