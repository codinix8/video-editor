plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    // android.util.Log in plain unit tests: do nothing instead of throwing
    testOptions { unitTests.isReturnDefaultValues = true }
    namespace = "de.codinix.videoeditor"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "de.codinix.babacut"
        minSdk = 26
        targetSdk = 36
        versionCode = 94
        versionName = "1.4.0"
        ndk { abiFilters += listOf("arm64-v8a") }
        manifestPlaceholders["appLabel"] = "@string/app_name"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Fester Signaturschlüssel, damit jeder Build als Update über den vorherigen
    // installierbar ist. Ein neuer Zufallsschlüssel pro Build würde Android zur
    // Meldung "Paket in Konflikt mit bestehendem Paket" veranlassen.
    signingConfigs {
        create("fixed") {
            storeFile = rootProject.file("keystore/videoeditor.jks")
            storePassword = "videoeditor"
            keyAlias = "videoeditor"
            keyPassword = "videoeditor"
        }
        // Upload-Schlüssel für den Play Store – kommt aus GitHub-Secrets (Umgebungsvariablen im CI).
        create("upload") {
            val path = System.getenv("UPLOAD_KEYSTORE_PATH")
            if (path != null) {
                storeFile = file(path)
                storePassword = System.getenv("UPLOAD_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("UPLOAD_KEY_ALIAS")
                keyPassword = System.getenv("UPLOAD_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // Own package and name: the test app installs next to the Play Store version, which keeps Pro and drafts.
            applicationIdSuffix = ".test"
            manifestPlaceholders["appLabel"] = "BabaCut Test"
            signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            // Bewusst ohne Code-Verkleinerung: der native Whisper-Teil und JNI bleiben so garantiert intakt.
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (System.getenv("UPLOAD_KEYSTORE_PATH") != null) signingConfigs.getByName("upload") else signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        // 15 pre-existing lint errors (2026-11-10) are frozen here so CI lint can block on NEW errors.
        // Fix them one by one and remove the entries (see docs/KNOWN_ISSUES.md). Warnings are not baselined.
        baseline = file("lint-baseline.xml")
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    defaultConfig {
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
                cppFlags += listOf("-O3")
            }
        }
    }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("com.android.billingclient:billing-ktx:8.0.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    val media3 = "1.5.1"
    implementation("androidx.media3:media3-transformer:$media3")
    implementation("androidx.media3:media3-effect:$media3")
    implementation("androidx.media3:media3-common:$media3")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-ui:$media3")

    // JVM unit tests (app/src/test) for pure logic; run with ./gradlew testDebugUnitTest
    testImplementation("junit:junit:4.13.2")

    // Device tests (app/src/androidTest): real export on an emulator, see .github/workflows/device-tests.yml
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
