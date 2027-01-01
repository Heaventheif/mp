plugins {
    alias(libs.plugins.android.library)
}

// Vendored nextffmpeg pack-full. It packages the FFmpeg libraries that
// nextffmpeg/native/build.sh built for this profile plus libnextffmpeg.so, the JNI
// bridge compiled from core/src/main/cpp by CMake. Depends on core; see documents/ARCHITECTURE.md.
val packProfile = "full"
val packArtifactId = "pack-full"
val packNativeLibraries = listOf(
    "libavcodec.so",
    "libavformat.so",
    "libavutil.so",
    "libswresample.so",
    "libswscale.so",
)
val packNativeOutput = rootProject.layout.projectDirectory.dir("nextffmpeg/native/ffmpeg/output/$packProfile")
val supportedAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
fun hasNativeLibraries(abi: String): Boolean =
    packNativeLibraries.all { packNativeOutput.dir(abi).file(it).asFile.exists() }
val detectedAbis = supportedAbis.filter(::hasNativeLibraries)

val activeProfile = providers.gradleProperty("nextffmpegProfile").orNull ?: System.getenv("PROFILE") ?: "full"
val nativeBuildRequested = activeProfile in listOf("all", packProfile) &&
    gradle.startParameter.taskNames.any { it.substringAfterLast(':') == "nativeBuild" }
val requestedAbis = (System.getenv("ABIS") ?: supportedAbis.joinToString(" "))
    .split(' ', '\t', '\n')
    .map { it.trim() }
    .filter { it.isNotEmpty() }
val unsupportedAbis = requestedAbis.filter { it !in supportedAbis }
require(unsupportedAbis.isEmpty()) {
    "ABIS lists unsupported ABIs $unsupportedAbis; supported: ${supportedAbis.joinToString(" ")}"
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
            // Package only ABIs that nextffmpeg/native/build.sh has produced for this profile.
            abiFilters += if (nativeLibrariesReady) builtAbis else listOf("arm64-v8a")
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
                path("CMakeLists.txt")
                version = libs.versions.cmake.get()
            }
        }
        sourceSets.getByName("main").jniLibs.srcDir(packNativeOutput.asFile)
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

// In one invocation such as `./gradlew nativeBuild :nextffmpeg:pack-full:assembleRelease`,
// the CMake tasks of this module must see the libraries nativeBuild produces.
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }
    .configureEach { mustRunAfter(rootProject.tasks.named("nativeBuild")) }

dependencies {
    api(project(":nextffmpeg:core"))
}
