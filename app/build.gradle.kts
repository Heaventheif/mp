plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The release workflow reads these two lines and passes -PreleaseRevision=N.
val baseVersionName = "1.8.4"
val baseVersionCode = 41
val releaseRevision = providers.gradleProperty("releaseRevision").orNull?.toInt() ?: 0
require(releaseRevision in 0..99) { "releaseRevision must be between 0 and 99" }

android {
    namespace = "app.player"

    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "app.player"
        minSdk = 26
        targetSdk = 37
        versionCode = baseVersionCode * 100 + releaseRevision
        versionName = if (releaseRevision == 0) baseVersionName else "$baseVersionName.$releaseRevision"

        // Match :media:audio-dsp packaging so debug APKs keep ARM native libs
        // (libpitchshift.so + the AV1 decoder) on physical devices.
        val abiOnly = providers.gradleProperty("abiOnly").orNull
            ?.split(",")?.map { it.trim() }
        ndk {
            abiFilters += (abiOnly ?: listOf("arm64-v8a", "armeabi-v7a"))
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = false }
    }

    androidResources {
        localeFilters += listOf("ar", "en")
    }

    val ksPath = System.getenv("KEYSTORE_PATH")
    val hasSigning = ksPath != null && System.getenv("KEYSTORE_PASSWORD") != null &&
        System.getenv("KEY_ALIAS") != null && System.getenv("KEY_PASSWORD") != null
    if (hasSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(ksPath!!)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {

            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"

            // Only add the emulator ABI when no explicit abiOnly filter is requested.
            if (providers.gradleProperty("abiOnly").orNull == null) {
                ndk { abiFilters += "x86_64" }
            }
        }
        release {

            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {

        abortOnError = true
        baseline = file("lint-baseline.xml")
        checkReleaseBuilds = true
    }
}

dependencies {

    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:android"))
    implementation(project(":core:design"))
    implementation(project(":core:ui"))
    implementation(project(":core:database"))

    implementation(project(":data:prefs"))
    implementation(project(":data:online"))
    implementation(project(":data:library"))

    implementation(project(":media:audio-dsp"))

    implementation(project(":media:player-client"))
    implementation(project(":media:subtitle"))
    implementation(project(":media:player"))

    implementation(project(":feature:player-video"))
    implementation(project(":feature:about"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:history"))
    implementation(project(":feature:library"))
    implementation(project(":feature:player-audio"))
    implementation(project(":domain:library"))
    implementation(project(":domain:playback"))
    implementation(project(":domain:subtitles"))
    implementation(project(":domain:settings"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.appcompat)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.coroutines.android)

    implementation(libs.media3.decoder.av1)

    // Packages nextffmpeg's FFmpeg libraries of the full profile (every decoder) and the JNI
    // bridge; the Kotlin API reaches the player through :media:player.
    implementation(project(":nextffmpeg:pack-full"))

    implementation(libs.profileinstaller)

    constraints {
        implementation(libs.guava) {
            because("GHSA-xxph-c9ww-hj94: uncontrolled memory allocation in " +
                    "CompactHashMap deserialization; fixed in 33.8.0-android")
        }
    }

}

composeCompiler {
    stabilityConfigurationFiles.add(
        rootProject.layout.projectDirectory.file("gradle/compose_stability.conf")
    )

    if (project.hasProperty("composeCompilerReports")) {
        metricsDestination = layout.buildDirectory.dir("compose_metrics")
        reportsDestination = layout.buildDirectory.dir("compose_metrics")
    }
}
