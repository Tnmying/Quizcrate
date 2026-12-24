# Architecture and data design

[简体中文](ARCHITECTURE.md) | **English**

Quizcrate separates PDF parsing, question models, practice grading, persistence, and the UI to keep the offline app maintainable and extensible.

## Source build import flow

The picker creates one app-private draft shared by preview and save. `ImportFiles` checks file headers and sizes. Cancel, completion and process restart clean up temporary files. `QuestionDocument` tracks PDF pages and logical text lines (page 0), including the extracted text of a supplemental PDF. The combined text limit is 512 KiB and 20,000 lines.

Bounded ZIP and SAX readers extract selected Office XML parts. Word resolves paragraphs, list numbering and tables. Excel resolves visible worksheets, shared strings and sparse cells. JSON uses the platform decoder. `TableInput` maps all table sources and JSON records. The app never runs macros, formulas or scripts.

The shared parsers handle mixed types and numbered keys scoped by chapter and type. A supplement can only target existing questions. The preview reuses the same mapping and structural checks as practice. See the [format guide](IMPORT_FORMATS.en.md).

## PDF parsing

Images are decoded individually in picker order with orientation and pixel limits applied. A compressed private PDF preserves source views and existing backup behavior. Supplemental PDFs and photos have a separate temporary preview. Saving keeps their page-labelled text only.

`ScanSession` opens local ONNX Runtime sessions on demand. PP-OCRv6 tiny detects regions and small reads the text. Long screenshots use overlapping tiles. Region coordinates and recognition confidence guide orientation, deskewing, reading order and limited retries. If adjacent crops repeat a character at an overlap, the combined region is read again. Printed blank lines use pixel evidence. Underlined answer candidates and uncertain keys require review. Bitmaps are released after each page. The app requests no network permission. Desktop regression probes cover text layers and shared parsing. See [third-party notices](../THIRD_PARTY_NOTICES.en.md) for model sources.

PdfBox-Android reads text-based PDFs. Questions are identified using question numbers, options, answers in parentheses, true/false symbols, underlines, and reference-answer markers. Android renders pages without a usable text layer on demand using `PdfRenderer`. On mixed pages, a substantial image separate from the text layer can contribute additional questions or answer rows when structural cues are clear. Existing glyphs and underlines are retained. The original PDF and its page numbers stay intact.

Shared rules live in `Model`, `PageLayout`, `QuestionParser` and `AnswerTableParser` under `tools/pdf-probe/src/pdfprobe/`. Both extractors traverse the text layer once. A clear central gap and independent numbering evidence are required to reorder columns. Android builds stage the shared sources through `stageCoreSources`.

Fill-in answers are detected from separate underlines. Cross-line regions are merged only when supported by clear evidence, then split into study blanks only at the Chinese enumeration comma `、`.

## Quick review

- `ScanResult` uses line scores and individual character confidence to recheck sensitive text including numeric answers, decimals, signs and negation. Confidence determines which reading is shown. A substantive disagreement requires confirmation.
- `ReviewSources` maps parser references to the paper, a separate answer file or archived text. It keeps independent page numbers and multiple issues on one line, and combines adjacent underlined lines where appropriate.
- `ProofDraft` shares the saved question editor. Replacing a key checks for conflicts with manual corrections. At save time `ImportCorrections` validates the source, structure and size and keeps the original parse separate.
- Normalized page coordinates use the existing Room source-line field. Backups keep optional `sourceMarks` separate from legacy `sourceLinesJson`. Older backups without marks still work. Supplemental images and alternate OCR readings are temporary.

## Practice and grading

Each session stores a fixed question snapshot. Later edits to a bank do not rewrite existing sessions or history. Answer submission is idempotent, with saved drafts and protection against leaving during a write.

- Single choice and true/false use the reference answer; multiple choice requires an exact set match.
- Fill-in answers match acceptable alternatives with conservative whitespace and full-width/half-width normalization.
- Short answers provide character 2/3-gram Dice similarity only. It is not semantic grading or an automatic correctness threshold.
- Skipping does not affect answered-question totals, correctness counts, or accuracy. Peeking is recorded as incorrect.
- Each bank keeps one active session per source. The transaction checks the expected session ID before replacing a round. Only `normal` counts as a full-bank pass.
- `PracticePlanner` intersects filters with eligible items, samples without replacement and freezes the set. Shuffled options keep their grading keys and a separate presentation order for review.
- [Review scheduling](../android/app/src/main/java/com/offlinequiz/app/model/ReviewSchedule.kt) uses current-version submissions and local calendar days. Mistakes and peeks need correction. Same-day corrections and uncertain correct answers trigger a next-day check. Successful independent reviews extend the interval through 3, 7, 14, 30, 60 and 90 days. Self-ratings and repeated lapses shorten it. Skips and early correct repeats never postpone it. Smart selection temporarily lowers the priority of items skipped today.
- Statistics and smart selection share `PracticeStatsCalculator`. Room orders submissions by question, time and answer ID. The app consumes rows incrementally, reuses consecutive identical snapshot versions and keeps one result per question. Individual history still includes the original answers.
- While the screen holds the frozen question list, Room only reads and updates progress columns. Both cold starts and backup reads use `PracticeSnapshotReader` to read large snapshots in Unicode chunks inside one transaction. This preserves the existing JSON format.

## Local storage

Room stores data in `offlinequiz.db`, schema version 4. A primary PDF and `libraries.sourceText` can coexist. Explicit migrations preserve banks and history. Existing banks keep the original parsing results.

PDFs selected through the system picker are copied to private app storage. The app does not request INTERNET, broad storage access, or camera permissions.

## Backup and restore

The reader accepts backup formats 1–4. Unencrypted ZIP archives include banks, questions, sessions, answers, drafts, fixed snapshots and available sources. The writer picks the first matching format for the whole archive.

| Format | Condition |
| --- | --- |
| 4 | A bank has multiple active practice rounds, or the archive contains custom sets, retries, smart mode, saved option order or uncertainty flags |
| 3 | Format 4 is unnecessary and at least one bank has both a primary PDF source and supplemental text |
| 2 | All other exports |

Android allows up to 512 KiB per text source and 256 KiB per ordinary JSON string field. Question and answer records are limited to 2 MiB per line. A session line holds every question snapshot in the round and can use up to 8 MiB. Uncompressed ZIP entries are limited to 32 MiB each and 64 MiB in total.

Restore first validates the archive and shows a preview. After confirmation, it generates new IDs and imports a separate copy in a transaction without overwriting existing banks. PDF staging is coordinated with database commit, and a failed import rolls back its changes.

Room stays at schema 4 and is versioned separately. v0.3.0 reads only formats 1 and 2, with limits of 256 KiB per text source and 2 MiB per session line. Use a newer build to restore larger records.
