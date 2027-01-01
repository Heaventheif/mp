plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false

    alias(libs.plugins.kotlin.jvm) apply false

    alias(libs.plugins.android.library) apply false

}

// Fails on forbidden module dependencies / cycles; scope is documented in tools/check_architecture.py.
tasks.register<Exec>("checkArchitecture") {
    group = "verification"
    description = "Verifies the module dependency direction (see documents/ARCHITECTURE.md)."
    commandLine("python3", "tools/check_architecture.py")
}

// Builds the FFmpeg, dav1d and libass libraries of one nextffmpeg profile (default full) for
// the ABIs of the ABIS environment variable, into nextffmpeg/native/ffmpeg/output. Run it
// once per profile before assembling a pack with native code; the packs' CMake steps then
// compile the JNI bridge against those libraries:
//   ./gradlew nativeBuild -PnextffmpegProfile=full        (ABIS=arm64-v8a to limit the ABIs)
val nativeProfiles = listOf("lite", "hevc", "av1", "full", "ass")
val nativeProfile = providers.gradleProperty("nextffmpegProfile").orNull
    ?: System.getenv("PROFILE")
    ?: "full"
require(nativeProfile == "all" || nativeProfile in nativeProfiles) {
    "nextffmpegProfile must be one of ${nativeProfiles.joinToString(", ")} or all; got '$nativeProfile'"
}
val nativeAbis = providers.environmentVariable("ABIS").orElse("arm64-v8a armeabi-v7a x86_64").get()
tasks.register<Exec>("nativeBuild") {
    group = "build"
    description = "Builds the nextffmpeg native libraries for profile '$nativeProfile' (override with -PnextffmpegProfile=<name>)."
    workingDir = file("nextffmpeg/native")

    val sdkFromLocalProperties = providers.fileContents(layout.projectDirectory.file("local.properties"))
        .asText.orElse("")
        .map { contents ->
            java.util.Properties().apply { load(contents.reader()) }.getProperty("sdk.dir", "")
        }
    val sdkDirectory = sdkFromLocalProperties.get().ifBlank {
        providers.environmentVariable("ANDROID_HOME")
            .orElse(providers.environmentVariable("ANDROID_SDK_ROOT"))
            .orElse("")
            .get()
    }
    environment("ANDROID_HOME", sdkDirectory)
    // The script reads both values. Without them as inputs, a run with a
    // different profile or ABIs list would be reported UP-TO-DATE.
    environment("ABIS", nativeAbis)
    environment("ANDROID_NDK_VERSION", libs.versions.ndk.get())
    commandLine("bash", "build.sh", "--profile=$nativeProfile")
    inputs.files(fileTree("nextffmpeg/native") { include("build.sh", "profiles/*.conf") })
    inputs.property("profile", nativeProfile)
    inputs.property("abis", nativeAbis)
    inputs.property("ndkVersion", libs.versions.ndk.get())
    if (nativeProfile == "all") {
        outputs.dir(file("nextffmpeg/native/ffmpeg/output"))
    } else {
        outputs.dir(file("nextffmpeg/native/ffmpeg/output/$nativeProfile"))
    }
}
