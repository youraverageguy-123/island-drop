plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.islanddrop"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.islanddrop"
        minSdk = 29          // MediaStore Downloads, scoped storage
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // QR scanning through Google Play services: no camera permission, the scanner UI is Google's.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    testImplementation("junit:junit:4.13.2")
}
