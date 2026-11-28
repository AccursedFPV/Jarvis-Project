plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI passes the run number so every build installs as an update.
val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

android {
    namespace = "com.jarvisproject.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jarvisproject.app"
        minSdk = 29
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    // One fixed key, committed on purpose: every build must be signed the
    // same way or Android refuses to install it over the previous one. It
    // is public, so it only proves "built from this repo", nothing more.
    signingConfigs {
        create("shared") {
            storeFile = file("jarvis-shared.keystore")
            storePassword = "jarvis-public"
            keyAlias = "jarvis"
            keyPassword = "jarvis-public"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
