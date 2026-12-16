plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.musecompanion.muse_companion"
    compileSdk = 36

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    defaultConfig {
        applicationId = "dev.musecompanion.muse_companion"
        minSdk = 24
        targetSdk = 36
        versionCode = 15
        versionName = "0.3.2-native.1"
    }

    buildTypes {
        debug {
            // Test builds install BESIDE the shipping Flutter app on the
            // phone (different signature), never over it.
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
        }
        release {
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-service:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("androidx.lifecycle:lifecycle-process:2.9.4")
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    // Networking: gateway WebSocket + REST (Home Assistant, OpenRouter, images).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // X25519 for the Noise XX link handshake (JCE has no raw X25519
    // key agreement on all API levels this app targets).
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    // MQTT (mqtt.* actions + status).
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    // Images in chat/stage.
    implementation("io.coil-kt:coil-compose:2.7.0")
    // QR payloads on display cards.
    implementation("com.google.zxing:core:3.5.3")
    // Vision: OCR + barcode for vision.analyze.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // Camera for camera.capture / vision.capture.
    val cameraxVersion = "1.4.2"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    // Wake word (openWakeWord TFLite models bundled as assets).
    implementation("org.tensorflow:tensorflow-lite:2.17.0")
    // USB serial drivers: CDC-ACM, FTDI, CP210x, CH340, PL2303 (same as Flutter build).
    implementation("com.github.mik3y:usb-serial-for-android:3.7.0")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
}
