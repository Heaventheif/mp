plugins {
    alias(libs.plugins.android.library)
}

// Vendored nextffmpeg core (com.nextffmpeg, version 0.1.0): the Kotlin API, the JNI sources
// and the Media3 integration. It packages no native library, so the app can run on MediaCodec
// alone before a pack's libraries are built; see documents/ARCHITECTURE.md.
android {
    namespace = "dev.nextplayer.ffmpeg"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(libs.media3.exoplayer)
    api(libs.media3.datasource)
    implementation(libs.androidx.annotation)
}
