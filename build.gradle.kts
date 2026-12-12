// AGP 9 build file — this is the file the phone builds with. Do NOT
// replace it with an AGP 8 file: the AGP 8 plugin classpath cannot be
// resolved on the phone (guava missing from the local repo) and AGP 8
// cannot run on Gradle 9.6. AGP 9 compiles Kotlin itself and refuses
// the org.jetbrains.kotlin.android plugin; the compiler comes from the
// kotlin-gradle-plugin jar on the classpath below. Code On The Go
// injects the on-device Maven repository so it resolves offline.
// The AGP versions live in gradle/libs.versions.toml on the phone
// (that file is not in this repo copy).

buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.21")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
}

tasks.register<Delete>("clean") {
    delete(rootProject.layout.buildDirectory)
}
