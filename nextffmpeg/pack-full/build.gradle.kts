plugins {
    alias(libs.plugins.android.library)
}

// pack-full: every FFmpeg decoder, parser and demuxer, plus dav1d and libass.
// Depends on :nextffmpeg:core and packages one private copy of libavcodec.so,
// libavformat.so, libass.so and the JNI bridge built for the "full" profile.
//
// The native libraries come from `./gradlew nativeBuild` (nextffmpeg/native/
// build.sh). Until it has run, this module builds without native code: the
// app still installs and plays everything the platform decoders handle, and
// FfmpegLibrary.isAvailable() reports false at run time.
val packProfile = "full"
val packNativeLibraries = listOf(
    "libavcodec.so",
    "libavformat.so",
    "libavutil.so",
    "libswresample.so",
    "libswscale.so",
    "libass.so",
)
val packNativeOutput = rootProject.layout.projectDirectory.dir("nextffmpeg/native/ffmpeg/output/$packProfile")
val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
fun hasNativeLibraries(abi: String): Boolean =
    packNativeLibraries.all { packNativeOutput.dir(abi).file(it).asFile.exists() }
val detectedAbis = supportedAbis.filter(::hasNativeLibraries)

// `./gradlew nativeBuild :app:assembleDebug` runs both in one invocation, so
// configuration happens before build.sh has produced anything: the ABIs the
// native build is asked for are assumed to exist (a failure surfaces in CMake).
val nativeBuildRequested =
    gradle.startParameter.taskNames.any { it.substringAfterLast(':') == "nativeBuild" }
// Same ABIs as :app: -PabiOnly=a,b (comma or space separated), else the ABIS
// environment variable, else every supported ABI.
val requestedAbis = (providers.gradleProperty("abiOnly").orNull
    ?: System.getenv("ABIS")
    ?: supportedAbis.joinToString(" "))
    .split(',', ' ', '\t', '\n')
    .map { it.trim() }
    .filter { it.isNotEmpty() }
val unsupportedAbis = requestedAbis.filter { it !in supportedAbis }
require(unsupportedAbis.isEmpty()) {
    "Unsupported ABIs $unsupportedAbis; supported: ${supportedAbis.joinToString(" ")}"
}
val builtAbis = if (nativeBuildRequested) (detectedAbis + requestedAbis).distinct() else detectedAbis
val nativeLibrariesReady = builtAbis.isNotEmpty()

android {
    namespace = "dev.nextplayer.ffmpeg.pack.full"
    compileSdk = 37
    compileSdkMinor = 1
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        minSdk = 26
        ndk {
            // Package only ABIs that native/build.sh has produced for this profile.
            abiFilters += if (nativeLibrariesReady) builtAbis else supportedAbis
        }
        if (nativeLibrariesReady) {
            externalNativeBuild {
                cmake {
                    cppFlags += listOf("-std=c++17", "-Wall", "-Wextra")
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    if (nativeLibrariesReady) {
        externalNativeBuild {
            cmake {
                path = file("CMakeLists.txt")
                version = libs.versions.cmake.get()
            }
        }
        // One directory per ABI with the FFmpeg libraries build.sh installed.
        sourceSets.getByName("main").jniLibs.srcDir(packNativeOutput.asFile)
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

// In one invocation such as `./gradlew nativeBuild :app:assembleDebug`, the
// CMake tasks of this module must see the libraries nativeBuild produces.
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }
    .configureEach { mustRunAfter(rootProject.tasks.named("nativeBuild")) }

dependencies {
    api(project(":nextffmpeg:core"))
}
