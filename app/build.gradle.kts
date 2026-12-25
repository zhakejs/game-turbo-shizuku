plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.shizuku.gameturbo"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.shizuku.gameturbo"
        minSdk = 29
        targetSdk = 35
        versionCode = 10
        versionName = "1.8.0"
    }

    val envKeystorePath = System.getenv("KEYSTORE_PATH")
    val defaultKeystore = file("gameturbo-release.jks")
    val resolvedKeystore = when {
        !envKeystorePath.isNullOrBlank() && file(envKeystorePath).exists() -> file(envKeystorePath)
        defaultKeystore.exists() -> defaultKeystore
        else -> null
    }

    signingConfigs {
        create("release") {
            if (resolvedKeystore != null) {
                storeFile = resolvedKeystore
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "gameturbo2026"
                keyAlias = System.getenv("KEY_ALIAS") ?: "gameturbo"
                keyPassword = System.getenv("KEY_PASSWORD") ?: "gameturbo2026"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (resolvedKeystore != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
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

    buildFeatures {
        aidl = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.airbnb.android:lottie:6.4.0")
}
