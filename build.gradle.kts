plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false

    alias(libs.plugins.kotlin.jvm) apply false

    alias(libs.plugins.android.library) apply false

}

// Builds FFmpeg 9, dav1d, libass and the JNI bridge for the "full" profile and
// packages them through :nextffmpeg:pack-full. Run it once before assembling:
//   ./gradlew nativeBuild                      every ABI (arm64-v8a, armeabi-v7a, x86_64)
//   ./gradlew nativeBuild -PabiOnly=arm64-v8a  the ABIs the app build packages
// Requirements: an Android SDK with the NDK from gradle/libs.versions.toml, and
// make, curl, tar, pkg-config, python3, meson and ninja (nextffmpeg/native/build.sh).
val nativeSdkDirectory = providers
    .environmentVariable("ANDROID_HOME")
    .orElse(providers.environmentVariable("ANDROID_SDK_ROOT"))
    .orElse(
        providers.fileContents(layout.projectDirectory.file("local.properties"))
            .asText.orElse("")
            .map { contents ->
                java.util.Properties().apply { load(contents.reader()) }.getProperty("sdk.dir", "")
            }
    )
val nativeAbis = providers.gradleProperty("abiOnly")
    .orElse(providers.environmentVariable("ABIS"))
    .orElse("arm64-v8a armeabi-v7a x86_64")

tasks.register<Exec>("nativeBuild") {
    group = "build"
    description = "Builds the NextFFmpeg native libraries (FFmpeg, dav1d, libass and the JNI bridge)."
    workingDir = file("nextffmpeg/native")
    environment("ANDROID_HOME", nativeSdkDirectory.get())
    // build.sh reads the NDK version from the environment, else from its own catalog.
    environment("ANDROID_NDK_VERSION", libs.versions.ndk.get())
    // Without these inputs a run for other ABIs would be reported UP-TO-DATE.
    environment("ABIS", nativeAbis.get().replace(',', ' '))
    inputs.files(fileTree("nextffmpeg/native") { include("build.sh", "profiles/*.conf") })
    inputs.property("abis", nativeAbis)
    inputs.property("ndkVersion", libs.versions.ndk.get())
    outputs.dir(file("nextffmpeg/native/ffmpeg/output/full"))
    commandLine("bash", "build.sh", "--profile=full")
}

// Fails on forbidden module dependencies / cycles; scope is documented in tools/check_architecture.py.
tasks.register<Exec>("checkArchitecture") {
    group = "verification"
    description = "Verifies the module dependency direction."
    commandLine("python3", "tools/check_architecture.py")
}
