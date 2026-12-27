# ONNX Runtime looks up Java classes and methods through JNI.
-keep class ai.onnxruntime.** { *; }

# PDFBox Android's optional JP2 codec isn't bundled. Do not suppress other missing classes.
-dontwarn com.gemalto.jp2.JP2Decoder
-dontwarn com.gemalto.jp2.JP2Encoder

# Enum names are part of archives, preferences or saved screen state.
-keep enum com.offlinequiz.app.backup.BackupEntryKind { *; }
-keep enum com.offlinequiz.app.ThemeMode { *; }
-keep enum com.offlinequiz.app.model.QuestionFilter { *; }
-keep enum com.offlinequiz.app.viewmodel.WrongbookFilter { *; }

# Keep the import entry point and output fields accessible to the release regression probe.
-keep class com.offlinequiz.app.importing.ScanOptions { public <init>(...); }
-keep class com.offlinequiz.app.importing.ImportFiles {
    public static *** INSTANCE;
    public *** read(...);
}
-keep class com.offlinequiz.app.importing.QuestionDocument {
    public *** getGeometry();
    public int getOcrPages();
    public *** parse(...);
}
-keep class com.offlinequiz.app.ImportedPdf { public *** getResult(); }
-keep class pdfprobe.Model$Geometry { public *** completeText(...); }
-keep class pdfprobe.Model$ParseResult { public *** questions; }
-keep class pdfprobe.Model$Question {
    public *** originalNumber;
    public *** type;
    public *** stem;
    public *** options;
    public *** answers;
    public *** sourcePages;
    public *** reviewReasons;
    public boolean needsReview;
}
-keep class pdfprobe.Model$Option { public *** text; }
