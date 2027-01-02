plugins {
    alias(libs.plugins.android.library)
}

// Vendored FFMedia3 module ffmedia3-extractor (io.ffmedia3, version 0.2.0), built with the
// app's toolchain instead of the library's own build-logic; see documents/ARCHITECTURE.md.
android {
    namespace = "io.ffmedia3.extractor"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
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
    api(project(":ffmedia3:ffmedia3-common"))
    api(libs.media3.extractor)
    api(libs.media3.datasource)
    implementation(libs.androidx.annotation)
}
