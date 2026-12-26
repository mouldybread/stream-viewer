pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "StreamViewer"
include(":app")
// Media3 RTSP with fixes not yet released; see third_party/media3-exoplayer-rtsp/README.md.
include(":media3-exoplayer-rtsp")
project(":media3-exoplayer-rtsp").projectDir = file("third_party/media3-exoplayer-rtsp")