plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.player.media.player"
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

    implementation(project(":media:player-client"))

    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:android"))
    implementation(project(":domain:playback"))
    implementation(project(":domain:library"))
    implementation(project(":domain:subtitles"))
    implementation(project(":media:audio-dsp"))
    implementation(project(":media:subtitle"))

    api(libs.media3.common)
    api(libs.media3.exoplayer)
    api(libs.media3.session)
    api(libs.media3.extractor)
    api(libs.media3.transformer)

    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)

    // FFMedia3's FFmpeg decoders and demuxer fallback. Their native libraries are packaged
    // through these modules once ffmedia3/scripts/build-native.sh has run; until then the
    // player stays on the platform decoders.
    // Use the prebuilt AARs (see .github/workflows/ffmedia3-aar.yml) when present, else the sources.
    val prebuilt = rootProject.file("local-maven/io/ffmedia3").isDirectory
    if (prebuilt) {
        implementation("io.ffmedia3:ffmedia3-extractor:0.2.0-local")
        implementation("io.ffmedia3:ffmedia3-audio:0.2.0-local")
        implementation("io.ffmedia3:ffmedia3-video:0.2.0-local")
    } else {
        implementation(project(":ffmedia3:ffmedia3-extractor"))
        implementation(project(":ffmedia3:ffmedia3-audio"))
        implementation(project(":ffmedia3:ffmedia3-video"))
    }

    api(libs.guava) {
        because("ListenableFuture/SettableFuture used by the service wiring")
    }

}
