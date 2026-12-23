plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.islanddrop"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.islanddrop"
        minSdk = 29          // MediaStore Downloads, scoped storage
        targetSdk = 35
        versionCode = 15
        versionName = "1.4.6"
    }

    buildTypes {
        release {
            // R8 shrinks Compose to a fraction of its size. No reflection in Island's own code; OkHttp,
            // coroutines and the code scanner ship their own rules.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Left unsigned here: tools/sign-release.ps1 signs it with Island's release key and the rotation proof
            // from the old debug key (Gradle can't sign with a key-rotation lineage). See android/README.md.
            signingConfig = null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.all {
            // Interop / end-to-end tests talk to Node and a local relay; pass their settings through.
            it.environment("BASE", System.getenv("BASE") ?: "")
            it.environment("REPO_ROOT", rootProject.projectDir.parentFile.absolutePath)
            it.testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
        }
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // The UI (Jetpack Compose, Material 3).
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // The QR scanner pulls in an old Fragment; the activity-result API needs 1.3+ (lint InvalidFragmentVersionForActivityResult).
    implementation("androidx.fragment:fragment:1.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // QR scanning through Google Play services: no camera permission, the scanner UI is Google's.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    testImplementation("junit:junit:4.13.2")
}
