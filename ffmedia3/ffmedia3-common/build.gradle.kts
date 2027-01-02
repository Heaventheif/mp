plugins {
    alias(libs.plugins.android.library)
}

// Vendored FFMedia3 module ffmedia3-common (io.ffmedia3, version 0.2.0), built with the
// app's toolchain instead of the library's own build-logic; see documents/ARCHITECTURE.md.
android {
    namespace = "io.ffmedia3.common"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(libs.media3.common)
    implementation(libs.androidx.annotation)
}
