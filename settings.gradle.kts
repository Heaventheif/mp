pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()

        if (File(settingsDir, "mirrors.local").exists()) {
            maven("https://maven.aliyun.com/repository/public")
            maven("https://mirrors.cloud.tencent.com/nexus/repository/maven-public")
            maven("https://repo.huaweicloud.com/repository/maven")
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()

        if (File(settingsDir, "mirrors.local").exists()) {
            maven("https://maven.aliyun.com/repository/public")
            maven("https://mirrors.cloud.tencent.com/nexus/repository/maven-public")
            maven("https://repo.huaweicloud.com/repository/maven")
        }
        mavenCentral()

        maven(url = uri("file://$rootDir/local-maven"))
    }
}

rootProject.name = "player"

include(":app")

include(":core:model")
include(":core:common")
include(":core:android")
include(":core:database")
include(":core:design")
include(":core:ui")
include(":feature:player-video")
include(":feature:player-audio")
include(":feature:library")
include(":feature:history")
include(":feature:settings")
include(":feature:about")
include(":data:prefs")
include(":data:online")
include(":data:library")
include(":media:audio-dsp")
include(":media:subtitle")
include(":media:player-client")
include(":media:player")
include(":domain:library")
include(":domain:playback")
include(":domain:subtitles")
include(":domain:settings")

// Vendored FFMedia3 modules under ffmedia3/: FFmpeg's audio and video decoders and the
// demuxer fallback of :media:player. They depend on no app module; see documents/ARCHITECTURE.md.
include(":ffmedia3:ffmedia3-common")
include(":ffmedia3:ffmedia3-extractor")
include(":ffmedia3:ffmedia3-audio")
include(":ffmedia3:ffmedia3-video")
