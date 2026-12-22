plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.player.data.prefs"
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
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    api(libs.coroutines.android)
    api(libs.datastore)

    implementation(project(":domain:settings"))
    implementation(project(":domain:playback"))
    implementation(project(":domain:subtitles"))

}
