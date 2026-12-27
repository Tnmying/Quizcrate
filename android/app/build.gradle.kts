import com.android.build.api.variant.FilterConfiguration
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

ksp {
    // Room schema snapshots are checked in so future migrations have a reference.
    arg("room.schemaLocation", "$projectDir/schemas")
}

val stageCoreSources = tasks.register<Copy>("stageCoreSources") {
    from(project.file("../../tools/pdf-probe/src/pdfprobe")) {
        include("Model.java", "QuestionParser.java", "AnswerTableParser.java", "PageLayout.java")
    }
    into(layout.buildDirectory.dir("generated/core-java/pdfprobe"))
}

// Fetch once into Gradle's dependency cache. Only verified models and their ordered labels go in the APK.
val ocrModels by configurations.creating { isCanBeConsumed = false }
val ocrAssets = layout.buildDirectory.dir("generated/ocr-assets")
val stageOcrModels = tasks.register("stageOcrModels") {
    inputs.files(ocrModels)
    outputs.dir(ocrAssets)
    doLast {
        val out = ocrAssets.get().dir("ocr").asFile.apply { mkdirs() }
        for (archive in ocrModels.files) {
            val detector = archive.name.contains("_det_")
            val expected = if (detector) "ff6ab415b0a6e0c488550f2fb5d5046f1719848df220b2dc21b56402a65bc05d"
                else "d267ab077a44a0eedb1ea8f8c542d263f211de8e9d7a029bf9fcfff7e5a88fb1"
            val digest = MessageDigest.getInstance("SHA-256").digest(archive.readBytes())
            check(digest.joinToString("") { "%02x".format(it) } == expected) { "Unexpected PaddleOCR archive: ${archive.name}" }
            val files = tarTree(archive)
            files.matching { include("*/inference.onnx") }.singleFile
                .copyTo(out.resolve(if (detector) "det.onnx" else "rec.onnx"), overwrite = true)
            if (!detector) {
                // The pinned YAML ends in one character per entry, plain or single-quoted.
                val lines = files.matching { include("*/inference.yml") }.singleFile.readLines()
                val labels = lines.drop(lines.indexOf("  character_dict:") + 1).map { entry ->
                    check(entry.startsWith("  - "))
                    entry.drop(4).removeSurrounding("'").replace("''", "'")
                }
                check(labels.size == 18708 && labels.all { it.codePointCount(0, it.length) == 1 })
                out.resolve("labels.txt").writeText(labels.joinToString("\n", postfix = "\n"))
            }
        }
    }
}

android {
    namespace = "com.offlinequiz.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.offlinequiz.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 36
        versionName = "0.4.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Keep every supported ABI in the universal APK, even when standalone outputs are disabled.
    splits.abi {
        isEnable = true
        reset()
        include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
        isUniversalApk = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources { noCompress += "onnx" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("main") {
            // Single source of truth for pure parser rules; desktop-only classes stay out.
            java.srcDir(layout.buildDirectory.dir("generated/core-java"))
            assets.srcDir(ocrAssets)
        }
        getByName("androidTest") {
            // MigrationTestHelper needs the exported schema history.
            assets.srcDir("$projectDir/schemas")
        }
    }

    packaging {
        // Compress code and native libraries. Keep ONNX assets uncompressed for AssetManager.openFd.
        jniLibs.useLegacyPackaging = true
        dex.useLegacyPackaging = true
        resources.excludes += setOf(
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE",
            "META-INF/LICENSE.txt",
            "META-INF/NOTICE",
            "META-INF/NOTICE.txt"
        )
    }
}

androidComponents.onVariants { variant ->
    variant.outputs.forEach { output ->
        val abi = output.filters.singleOrNull { it.filterType == FilterConfiguration.FilterType.ABI }
        if (abi != null && (variant.buildType != "release" || abi.identifier != "arm64-v8a")) {
            output.enabled.set(false)
        }
    }
}

tasks.named("preBuild").configure { dependsOn(stageCoreSources, stageOcrModels) }
tasks.withType<JavaCompile>().configureEach { dependsOn(stageCoreSources) }

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    ocrModels("paddleocr.models:PP-OCRv6_tiny_det_onnx_infer:6@tar")
    ocrModels("paddleocr.models:PP-OCRv6_small_rec_onnx_infer:6@tar")

    // Room 2.8.5 is the current stable release; KSP matches Kotlin 2.2.21.
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")

    debugImplementation("androidx.compose.ui:ui-tooling")
    // Instrumentation loads serialization-core from the target app first.
    debugRuntimeOnly("org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.room:room-testing:2.8.5")
    // Room's schema serializers need the default interface method introduced in 1.8.
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
}
