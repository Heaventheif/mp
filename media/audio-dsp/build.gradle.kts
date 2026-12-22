plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.player.media.audio"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 26
        ndk {

            abiFilters += (providers.gradleProperty("abiOnly").orNull
                ?.split(",")?.map { it.trim() }
                ?: listOf("arm64-v8a", "armeabi-v7a"))
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                )
            }
        }
    }

    buildTypes {
        debug {
            if (providers.gradleProperty("abiOnly").orNull == null) {
                ndk { abiFilters += "x86_64" }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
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

    api(libs.media3.common)
    api(libs.media3.exoplayer)

    implementation(libs.core.ktx)

}
