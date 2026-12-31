import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "fr.zappette.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.zappette.app"
        minSdk = 26
        // 33 is enough outside the Play Store and avoids the edge-to-edge display enforced from 35.
        targetSdk = 33
        versionCode = 61
        versionName = "2.24.1"
    }

    sourceSets["main"].java.srcDir("../commun")

    signingConfigs {
        // A debug.keystore at the root (never committed) signs every version, so each installs over the previous one.
        // Without it, Gradle uses this computer's own debug key.
        getByName("debug") {
            val shared = rootProject.file("debug.keystore")
            if (shared.isFile) {
                storeFile = shared
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_11 } }

dependencies { implementation(project(":core")) }
