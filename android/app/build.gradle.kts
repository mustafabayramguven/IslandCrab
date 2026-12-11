plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.islandcrab"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.islandcrab"
        minSdk = 29
        targetSdk = 35
        // CI passes -Pbuild=<run number> so every release installs over the previous one
        val build = (project.findProperty("build") as String?)?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "0.1.$build"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Optional fixed key from CI secrets, so updates install over each other.
    val keystore = System.getenv("ISLAND_KEYSTORE")
    signingConfigs {
        if (keystore != null) {
            create("fixed") {
                storeFile = file(keystore)
                storePassword = System.getenv("ISLAND_KS_PASS")
                keyAlias = System.getenv("ISLAND_KEY_ALIAS") ?: "island"
                keyPassword = System.getenv("ISLAND_KS_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the secret, fall back to the debug key so the APK still installs.
            signingConfig = signingConfigs.findByName("fixed") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging { jniLibs { useLegacyPackaging = false } }

    // a lint warning should not block the first APK
    lint { checkReleaseBuilds = false; abortOnError = false }
}
