import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
}

// NextFFmpeg core: the Kotlin API, the Media3 integration (renderers factory,
// media source factory and the FFmpeg extractor) and the JNI sources. It
// packages no native library; :nextffmpeg:pack-full packages libavcodec and
// the JNI bridge that `./gradlew nativeBuild` produces. An app can therefore
// depend on core alone (MediaCodec decoders only) and add one pack.
android {
    namespace = "dev.nextplayer.ffmpeg"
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

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.withType<Test>().configureEach {
    // Media3CoverageMatrixTest runs against a generated media suite:
    // `gradle :nextffmpeg:core:testDebugUnitTest -PmediaSuiteDir=<dir>`
    // (nextffmpeg/native/README.md). Robolectric is needed to drive Media3's extractors.
    providers.gradleProperty("mediaSuiteDir").orNull?.let { systemProperty("nextffmpeg.mediaSuite", it) }
    System.getProperty("robolectric.dependency.repo.url")?.let { systemProperty("robolectric.dependency.repo.url", it) }
}

dependencies {
    api(libs.media3.exoplayer)
    api(libs.media3.datasource)
    // Media3's extractors run first; the FFmpeg extractor only handles what they reject.
    implementation(libs.media3.extractor)
    implementation(libs.androidx.annotation)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
