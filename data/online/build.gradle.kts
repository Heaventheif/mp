plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.player.data.online"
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
    implementation(project(":core:android"))
    api(libs.coroutines.android)
    implementation(libs.core.ktx)

    implementation(project(":domain:settings"))
    implementation(project(":domain:subtitles"))

    implementation(project(":domain:library"))

}
