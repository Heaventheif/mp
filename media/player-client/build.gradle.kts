plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.player.media.player_client"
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
    api(project(":core:model"))
    api(project(":core:common"))

    implementation(project(":core:android"))
    api(project(":domain:playback"))

    implementation(project(":media:subtitle"))
    api(libs.media3.common)

    api(libs.media3.session)

    implementation(libs.media3.ui)

    implementation(libs.coroutines.android)

    implementation(libs.guava) {
        because("ListenableFuture used by the client session-command bridge")
    }

}
