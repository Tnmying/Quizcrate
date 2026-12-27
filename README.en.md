# Quizcrate（题匣）

[简体中文](README.md) | **English**

Quizcrate is an offline practice app for Android. Import PDFs, photos, Word documents or spreadsheets, or paste your questions. Check the recognized text, build custom practice sets, review your answers and revisit mistakes on a schedule.

Requires **Android 10 (API 29) or later**. The app needs no account and requests no network permission.

The project documentation is available in Chinese and English. **The app interface and bundled sample PDF are currently in Chinese.** The documentation language switch does not change the app's language.

## Download and install

**[Download the Android preview from GitHub Releases](https://github.com/Tnmying/Quizcrate/releases)** · [v0.4.1 release notes](docs/releases/0.4.1.md#english) · [v0.4.0 single APK](https://github.com/Tnmying/Quizcrate/releases/download/v0.4.0/Quizcrate-0.4.0.apk)

Starting with v0.4.1, download **one APK** from the release's Assets section. Choose the smaller **ARM64** build if your phone supports `arm64-v8a`. Choose **universal** if you're unsure. Both have the same features.

Open the signed APK on your Android phone and follow the installation prompts. If you already use a signed release, export a backup under “我的 → 备份与恢复” and install over the existing app. **Do not uninstall first.** The APK includes the OCR models and works offline from first use.

| Feature | v0.3.0 | New in v0.4.0 |
| --- | --- | --- |
| Import | Text-layer PDFs, TXT and pasted text with mixed question types | Offline OCR for scans and photos, DOCX, XLSX, CSV and separate answer keys |
| Proofreading | Edit questions, change types and inspect the source | Review flagged items in sequence and compare two readings with the source image |
| Practice | Sequential or random rounds, saved progress and mistake review | Custom sets, separate drafts, answer sheets, retries and spaced review |
| Backups | Reads formats 1 and 2 | Reads formats 1–4 and preserves the new practice data |

## Features

- **Import**　Choose a file or paste questions. Preview all five question types, filter issues, add an answer key and inspect the source before saving.
- **Quick review**　Open the review queue or tap any question in the preview. Compare the highlighted readings with the source crop or original text. Flagged questions can be saved for later and stay out of practice until confirmed.
- **Practice and selection**　Choose a full sequential or random round, or build a custom set by size, chapter, type, original question number, keyword and practice history. Smart mode mixes due items with new and older material. Option shuffling is off by default.
- **Resume practice**　Full rounds, custom sets, batch reviews and retries keep separate drafts. Home shows the latest round. Other rounds can be resumed from their bank. Edits only affect future sessions.
- **Skip or peek**　Skipping moves to the next question without affecting answered-question totals or accuracy. Peeking at an answer is recorded as incorrect and included in mistake review.
- **Grading and self-assessment**　Single choice and true/false use the reference answer. Multiple choice requires an exact option match. Fill-in questions accept alternatives. For fill-in and short answers, you can answer mentally and then rate your recall. Short-answer text similarity helps you compare your answer with the reference.
- **Spaced review**　See items due today, unresolved errors or all past mistakes. Search and practice just the matches. A same-day correction schedules a check tomorrow. Successful reviews on different days extend the interval. Marking an answer as uncertain schedules a check even when it is correct.
- **Answer sheet**　Inspect the original choices and answers, retry mistakes or return to skipped items after a round. Feedback distinguishes missed and extra choices and checks each blank. Reopen the latest full, custom or batch review result from the bank's statistics.
- **Statistics**　Correct answers and successful recall count together, as do incorrect answers and failed recall. Only completed full-bank rounds count as passes. Skipped items do not count toward answered-question totals.
- **Navigation for large banks**　Search by question or option text, drag the side slider and return from editing without losing the list position.
- **Local backup and restore**　Export banks, practice history, drafts and available sources. Restore as a separate copy. Backups using the new practice features require a reader supporting format 4.

## Supported files and question formats

| Input | Supported content |
| --- | --- |
| PDF | Extractable text, underlined answers, clearly separated columns and automatic offline OCR for scanned pages |
| Pictures | Select one or more JPEG, PNG or WebP files. Zoom into the source pages before or after saving. |
| Word / WPS | DOCX paragraphs, common automatic lists and tables |
| Spreadsheets | XLSX worksheets, CSV, TSV and pasted cells with combined or separate options |
| Text and paste | TXT, simple Markdown, Aiken, labeled front/back cards, basic JSON and JSONL |
| Answer keys | Add a second file or paste keys in the preview. Matching uses chapters, types and question numbers. |

A document can mix **single choice, multiple choice, true/false, fill-in-the-blank, and short answer**. Detection is automatic; no bank-wide type selection is required. Number questions, place options on separate lines, and label answers with `答案：` or `正确答案：`. Type labels are optional. Per-question answers and numbered answer tables are supported. Use `\` between alternatives for one blank and `||` between different blanks.

Each input file is limited to 32 MiB. Text records together can use **512 KiB and 20,000 lines**. The primary PDF is stored separately. Up to 50 photos can be combined into a source PDF of at most 32 MiB. Supply existing questions and add missing answers in the preview or editor.

Save legacy DOC / XLS files as DOCX / XLSX first. PPT and encrypted documents are unsupported. Check handwriting, diagrams, formulas and blurry photos against the originals.

See the [format guide](docs/IMPORT_FORMATS.en.md) and the five-question [text](examples/offlinequiz-import-template.txt) and [CSV](examples/offlinequiz-table.csv) templates.

## Getting started

1. Prepare a PDF, photos or another question file. Try the [five-question template](examples/offlinequiz-import-template.txt), or try the original [seven-question sample](examples/offlinequiz-example.pdf).
2. Open import from the Study tab and select a file or paste text. Check the question count, types and answers. Use “补充答案” to add a separate key.
3. Tap “开始校对” to review flagged questions and confirm corrections. Tap “保存到本地” to save the bank. You can finish reviewing questions in “题目管理” later.
4. Choose sequential, random or custom practice. Review the answer sheet after a round or open the mistake list to see what is due today.
5. Open “备份与恢复” (Backup and restore) under “我的” (Profile) to save your data to a location you choose. **Backups are not encrypted** and should be stored carefully.

The sample has seven questions, including one deliberately missing an answer to demonstrate editing. Its answers and expected parsing output are in the [sample guide](examples/README.en.md).

## Import and data limitations

- Photograph the entire page, including the numbers, options and answers. Check question counts and page order. Practice uses text. Diagrams remain visible on the source pages.
- Parsing relies on layout markers such as question numbers, options, answers in parentheses, true/false symbols, underlines, and the Chinese “参考答案” reference-answer marker. Uncertain content is flagged, not invented. An English README does not imply verified support for arbitrary English PDF layouts.
- Fill-in questions support PDF underlines and explicit blanks. Use `\` between alternatives for one blank and `||` between different blanks; see the [format guide](docs/IMPORT_FORMATS.en.md).
- Short-answer text similarity measures character 2/3-gram overlap. It does not understand meaning and is not an accuracy score.
- Selected PDFs are copied to private app storage; the original file is not deleted. There is no account synchronization, so export backups yourself.
- Backups are unencrypted ZIP files. A failing document provider may leave a partial export; the app reports the failure.
- Back up before upgrading. v0.3.0 cannot restore formats 3 or 4. Even format 2 requires a newer build if a text source exceeds 256 KiB or a session record exceeds 2 MiB. See [backup and restore](docs/ARCHITECTURE.en.md#backup-and-restore).

## Building from source

Download or check out the [tag matching your installed version](https://github.com/Tnmying/Quizcrate/tags). For v0.3.0, use the [matching snapshot](https://github.com/Tnmying/Quizcrate/archive/faa73d0b193d56c58e377edbe8b37770077d6b9a.zip) because the older tag points to an earlier commit.

v0.4.1 uses version code 36 and v0.4.0 uses 35. The default debug build uses the same application ID and a different signing key, so it cannot replace the signed release. Keep the official app installed and use an emulator or a separate test device.

Requires **JDK 21**, Android SDK **platform 36 / build-tools 36.0.0**. The repository includes the Gradle **8.13** wrapper and uses AGP **8.13.2** and Kotlin **2.2.21**. The first build downloads the build dependencies and two PP-OCRv6 archives. Gradle verifies their SHA-256 digests and bundles the models and labels in the APK for offline use.

Run the following in Windows PowerShell from the repository root, replacing the JDK and SDK paths with your own. These variables apply only to the current terminal process:

```powershell
$env:JAVA_HOME = 'Absolute path to your JDK 21'
$env:ANDROID_HOME = 'Absolute path to your Android SDK'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
# Keep build caches inside the project
$env:GRADLE_USER_HOME = Join-Path $PWD 'work/gradle-user-home'
$env:ANDROID_USER_HOME = Join-Path $PWD 'work/android-user-home'
& ./android/gradlew.bat --project-dir ./android --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

The debug build produces `android/app/build/outputs/apk/debug/app-universal-debug.apk`. If `android/local.properties` exists, make sure its SDK path matches your setup. See the [Android development guide](android/README.en.md) for dependencies, release builds and device tests.

The parser's regression tests use synthetic questions and can run on their own. The script downloads and verifies PDFBox dependencies on its first run:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tools/pdf-probe/run-tests.ps1 -Jdk $env:JAVA_HOME
```

See the [parser guide](tools/pdf-probe/README.en.md) for test prerequisites and font-related skips.

## License and third-party materials

Original project code and accompanying documentation are available under the [MIT License](LICENSE), with `Copyright (c) 2026 Tnmying`. Use, modification, redistribution, and commercial use are permitted subject to the license notice requirements. The software is provided without warranty; publishing modified source code is not required. See the [MIT overview](https://choosealicense.com/licenses/mit/) for a summary.

Third-party code, fonts, and resources retain their own licenses. The project license does not replace or relicense them.

See [third-party notices](THIRD_PARTY_NOTICES.en.md) and [original license texts](docs/licenses/). License and copyright notices are bundled under `assets/third_party/` in the APK.

## Repository layout

```text
android/           Kotlin + Jetpack Compose + Room app, tests, and schemas
tools/             Build scripts, shared PDF parser, and regression tests
examples/          Sample PDF, generator, expected results, TXT and CSV templates
docs/              Architecture, import formats, release notes, icon assets and licenses
```

[Architecture and data design](docs/ARCHITECTURE.en.md) covers the technical choices. [Development acknowledgments](ACKNOWLEDGMENTS.en.md) lists the tools used during development.
