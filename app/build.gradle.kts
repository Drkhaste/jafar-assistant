plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ir.sitophil.jafar"
    compileSdk = 35

    defaultConfig {
        applicationId = "ir.sitophil.jafar"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "1.0.0"

        ndk {
            // MediaPipe LLM and Vosk ship native libraries. Keep the common phone ABIs
            // and x86_64 (emulator) while dropping the obsolete 32-bit x86 build.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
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
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/*.kotlin_module"
            )
        }
    }
}

dependencies {
    // Offline speech recognition + wake word engine (Apache-2.0)
    implementation("com.alphacephei:vosk-android:0.3.75")
    // On-device LLM inference for Gemma .task models (Apache-2.0)
    implementation("com.google.mediapipe:tasks-genai:0.10.35")
}
