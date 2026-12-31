import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Firma stabile propria, fuori dal sorgente: keystore + proprietà fuori dal repository
val signingProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.davide.videolibera"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.davide.videolibera"
        minSdk = 26
        targetSdk = 35
        // Solo arm64: motori AI nativi sherpa-onnx/ONNX Runtime.
        ndk { abiFilters += "arm64-v8a" }
        versionCode = 27
        versionName = "2.5.2"
    }
    signingConfigs {
        create("stable") {
            storeFile = rootProject.file(signingProps.getProperty("storeFile", "keystore.jks"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("stable") }
        release {
            isDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("stable")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipeExtractor usa java.nio: con minSdk < 33 serve il
        // desugaring NIO (indicazione ufficiale del progetto).
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = false }
    lint { checkReleaseBuilds = false; abortOnError = false }
    packaging {
        jniLibs {
            // sherpa-onnx e ONNX Runtime portano entrambi
            // libonnxruntime.so: una sola copia (quella sherpa).
            pickFirsts += "lib/*/libonnxruntime.so"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    // Encoder MP3: jump3r, port Java di LAME (LGPL-2.1). Vedi NOTICE.
    implementation("de.sciss:jump3r:1.0.5")
    // Download YouTube: NewPipeExtractor (GPL-3.0, come l'app) +
    // OkHttp per trasporto/download. Vedi NOTICE.
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")
    // nanojson: parsing risposta VisionOS grezza per recuperare gli
    // itag HDR scartati dalla tabella itag di NewPipeExtractor (MIT).
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")
    // Analisi semantica AI locale v2.1: sherpa-onnx (Apache-2.0) per
    // ASR Whisper/Parakeet, ONNX Runtime (MIT) per YAMNet/CLIP.
    implementation("com.k2fsa:sherpa-onnx:2.0.4")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    // QR locale Condividi app (v2.1.5): ZXing core (Apache-2.0). Vedi NOTICE.
    implementation("com.google.zxing:core:3.5.3")
    // Test unitari logica pura client Server casa (mapping/URL/QR).
    testImplementation("junit:junit:4.13.2")
    // org.json reale nei test JVM (parser progetto karaoke IA).
    testImplementation("org.json:json:20240303")
}
