plugins {
    id("com.android.application")
}

// AGP 9 build file — this is the file the phone builds with. Do NOT
// replace it with an AGP 8 file: AGP 9 compiles Kotlin itself and
// refuses the org.jetbrains.kotlin.android plugin, and AGP 8 files
// fail on this phone (guava cannot be resolved). The Kotlin compiler
// comes from the kotlin-gradle-plugin jar on the root classpath
// (see ../build.gradle.kts, 2.3.21).

// Public room keys (0.5.3): the room's onion address, hidden-service
// keys and passphrase live ONLY in PublicRoomSecrets.kt (a plain
// gitignored Kotlin file — see .gitignore and README). No Gradle
// wiring is needed for them: just drop in the files and build.
// That file is never committed to GitHub.

android {
    namespace = "com.bitzlink"
    compileSdk = 34
    // Pin the build tools to 36.0.0: its aapt2 runs on this ARM phone,
    // while 34.0.0's aapt2 is x86-64 only ("Exec format error").
    buildToolsVersion = "36.0.0"

    // libtor.so must be extracted at install time or Tor cannot load
    // it — do not put android:extractNativeLibs in the manifest.
    packagingOptions {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    defaultConfig {
        applicationId = "com.bitzlink"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.5.4-beta1"
        // libtor.so is supplied for arm64-v8a only (see jniLibs/).
        // Only build that ABI, otherwise the APK would ship without
        // Tor on other architectures and TorManager would fail.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        // R8 (full mode) for RELEASE builds only: it shrinks and
        // obfuscates the release APK, so a repackaged copy is
        // harder to read. Debug builds (what Code On The Go runs)
        // stay unminified, so day-to-day builds are unaffected.
        // proguard-rules.pro keeps the app's own classes, the
        // Tor JNI entry points and zxing, so R8 cannot strip
        // something the app needs at runtime.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
