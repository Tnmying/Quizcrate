# Question import formats

[简体中文](IMPORT_FORMATS.md)

Choose a file or paste questions on the import page. Review the question count, check the answer key, and use “只看异常” to filter issues before saving. The app imports existing questions and leaves missing answers for review.

**New in v0.4.0**　Offline OCR for scanned PDFs and photos, DOCX, XLSX, tables, structured text, separate answer keys and quick proofreading. Try the [five-question CSV template](../examples/offlinequiz-table.csv) to import a table. Text-layer PDFs, TXT and pasted text still work as in v0.3.0. See the [five-question TXT template](../examples/offlinequiz-import-template.txt). The UI is in Chinese.

| Source | What v0.4.0 can read |
| --- | --- |
| PDF | Extractable text and underline marks take priority. Scanned pages use offline OCR. Two-column pages need a clear gutter and separate numbering. |
| Images | JPEG, PNG, WebP, BMP and static GIF. HEIC, HEIF and AVIF depend on the device decoder. |
| DOCX | Paragraphs, common automatic lists and simple tables. Bold and red formatting can suggest an answer for review. |
| XLSX | Visible worksheets in workbook order, with sheet names as default sections. Hidden sheets are skipped. Cached formula results require review. |
| CSV, TSV and pasted cells | Reordered named columns, tabs, commas, semicolons, simple pipe tables, escaped quotes and quoted CSV line breaks. |
| Text | TXT, simple Markdown, Aiken with an `ANSWER: B` line, and labeled `Front` / `Back` self-assessment cards. |
| JSON and JSONL | An array of question objects, an object with a `questions` array, or one object per line. See the [field examples](IMPORT_FORMATS.md#json). |

Use one row per question. Suggested columns are `number,section,type,question,A,B,C,D,answer,explanation`. The combined `options` column can contain `A. Red B. Blue` or `Red|Blue`. Prefer answer letters. An exact option or a one-based index also works when unambiguous. Personal responses are excluded from the key.

In JSON, use an array of option strings in A–Z order or an object keyed by letters. Mark types with `single_choice`, `multiple_choice`, `true_false`, `fill_blank`, or `short_answer`. Numeric indexes may use different conventions and require review. Complex grading rules, scripts and proprietary backups are unsupported.

## Scans and pictures

Choose one PDF or up to 50 images. OCR runs on the device and needs no additional download. The app creates a private PDF in the order returned by the picker. Each file and the resulting PDF must be at most 32 MiB. Convert animations to still images first.

- Keep the full question, number, options and answer in frame. The app reads long screenshots in overlapping sections. Very dense or long images may need splitting.
- Cancel while reading, or check question counts and page order in the preview. Tap a question, then tap its source crop to open the page. Double-tap or pinch to zoom. Add separate answer pictures using the answer-key action.
- Check uncertain text and proposed answers underlined on a scan before practice. Handwriting, diagrams, formulas and blurry images need manual checks. Diagrams remain on the source pages. Keep the original images.

## Question structure

A document can mix single choice, multiple choice, true/false, fill-in-the-blank and short answer questions. Automatic detection is the default. Number each question, put options on separate lines, and label reference answers. Type labels such as `[单选题]` are optional but help disambiguation. See the [Chinese guide](IMPORT_FORMATS.md) for all five annotated examples.

| Content | Recommended format |
| --- | --- |
| Question number | `1.`, `1、`, `（1）`, or `第1题`; globally unique numbers are safest |
| Options | `A.`, `B.`, etc.; answers use one letter or multiple letters such as `AC` |
| True/false | Reference answers `对 / 错` or `√ / ×` |
| Blanks | `____` or empty `()`; separate answers to different blanks with `\|\|`; numbered `(1)`, `(2)` answers are also supported |
| Alternative answers | Separate alternatives for the same blank with `\`, e.g. `7\七`; either is accepted |
| Reference answer | Label with `正确答案：`, `答案：`, or `参考答案：`; personal-answer records are excluded |

Underlined answers in existing PDFs can also be recognized. For material you prepare yourself, explicit blanks and separate answer lines are recommended. Short answers are self-assessed; text similarity is only an aid, not semantic grading.

An answer table headed `答案表` can contain several numbered answers on one line, e.g. `1.B 2.AC 3.对`. If numbering restarts by chapter or question type, repeat the matching chapter/type heading in the answer table. Ambiguous mappings are flagged for review. See the [sectioned example](../examples/offlinequiz-section-answers-example.txt).

## Separate answer keys

Choose “补充答案” in the paper preview, then select one file or paste the key. A worksheet with `number,answer` also works inside the same workbook. Use `section` and `type` to distinguish repeated numbers. A supplied question stem is checked against the paper. Mark the question types explicitly for short answers and blanks, and supply their keys as a table. Replacing or removing the supplement starts again from the original paper.

Use `4-8 BCADB` for consecutive single-choice keys. The number of letters must equal the range length. A missing question leaves a gap in the mapping. A horizontal grid may use `题号 9 10 11` and `答案 A BC 错` on adjacent lines.

## Quick review

1. Tap “开始校对” to review flagged questions or tap any question to edit it. Check the source crop or text. The answer key has its own page numbers, including blank pages.
2. Compare highlighted differences between readings. “采用备选” applies a suggestion only to the draft when the field is unambiguous. Check it before tapping “确认并继续” or “确认” on the last question.
3. If another flagged question follows, tap “稍后” before editing to skip ahead. Reopen a correction and tap “还原” to revert it. Replacing or removing the answer file retains corrections and asks for confirmation again if the key conflicts.
4. Tap “保存到本地” to save. Flagged questions stay out of practice until confirmed. The app keeps location marks in the primary document. Supplemental images are available during preview. Only the page-labelled transcript is saved.

## Limits and storage

Use UTF-8 or BOM-marked UTF-16. For files without a BOM, failed UTF-8 decoding can fall back to GB18030 for Chinese text. The advanced settings also allow manual GB18030. Each file can be up to 32 MiB. Text files and the combined archived text, including Office transcripts, JSON records and supplemental answers, are limited to 512 KiB and 20,000 lines.

Save legacy DOC / XLS or proprietary WPS files as DOCX, XLSX or a text-layer PDF. PPT and encrypted documents are unsupported. Verify complex columns, page breaks and merged cells against the original.

Uncertain questions remain editable after saving. The primary PDF is stored privately. Office documents, supplemental PDFs and answer images retain extracted text, and JSON records are stored one per line. Keep original files for formatting and media. Processing is offline. Backups are unencrypted and can include private source material. A bank with a PDF and supplemental text requires at least format 3. New practice data may require format 4. See [restore compatibility](ARCHITECTURE.en.md#backup-and-restore).
