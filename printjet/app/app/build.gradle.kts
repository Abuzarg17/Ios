import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The AI key, only when asked for (-PwithAi) and only from local.properties, which git ignores.
// An APK built with it must never go on the public download page: the key can be read out of it.
val aiKey: String = if (project.hasProperty("withAi")) {
    val local = Properties().apply { rootProject.file("local.properties").inputStream().use { load(it) } }
    local.getProperty("anthropic.key") ?: error("-PwithAi needs anthropic.key in local.properties")
} else ""

android {
    namespace = "app.printjet"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.printjet"
        minSdk = 26
        targetSdk = 34
        versionCode = 25
        versionName = "0.11.4"
        buildConfigField("String", "ANTHROPIC_KEY", "\"$aiKey\"")
        // Whether other apps offer "Ask AI" (the manifest's alias).
        resValue("bool", "with_ai", "${aiKey.isNotEmpty()}")
    }

    // The key that signed every build installed so far. Updates only install over an app
    // signed with the same key, so it lives with the project instead of in ~/.android.
    signingConfigs {
        getByName("debug") {
            storeFile = file("../signing/printjet-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        // The build that ships: without this Android runs it without compiling it, and everything is slower.
        getByName("debug") { isDebuggable = false }
        getByName("release") {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    // android.util.Log is a stub in JVM unit tests; return defaults instead of throwing.
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }

    // 4 MB of post-quantum crypto tables PdfBox brings along; PDF passwords don't use them.
    packaging {
        resources.excludes += "org/bouncycastle/pqc/**"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Foldables (Galaxy Z Fold): the hinge's place and posture, for two panes either side of it.
    implementation("androidx.window:window:1.3.0")
    // Passport photo maker: face landmarks for Auto-fit, the person matte for Remove background.
    // The Google Play services builds: their models come with Play services, not in the APK. The
    // bundled ML Kit builds (face-detection, segmentation-selfie) put ~100 MB of native code in it.
    implementation("com.google.android.gms:play-services-mlkit-face-detection:17.1.0")
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")
    // Home Screen widgets (printer status and ink, quick actions).
    implementation("androidx.glance:glance-appwidget:1.1.1")
    // Camera document scan: Google's scanner UI, delivered by Play services (no camera permission).
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    // On-device text recognition for searchable PDFs and Copy text; the model comes from Play services.
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-chinese:16.0.1")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-devanagari:16.0.1")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-japanese:16.0.1")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-korean:16.0.1")
    // Merge, split and password-protect PDFs on the phone (Apache licence).
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // QR codes and barcodes: CameraX shows the camera, ZXing reads the code. Both work on the
    // phone only and send nothing (Apache licence).
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    // ZIP files with a password, which Java's own ZIP code can't make or open (Apache licence).
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    // Opens RAR archives; plain Java, sends nothing (UnRar licence: not to be used for making RAR archives).
    implementation("com.github.junrar:junrar:8.1.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.work:work-testing:2.9.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
