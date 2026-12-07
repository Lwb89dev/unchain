pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "unchain"

include(
    ":app",
    ":core:common",
    ":core:model",
    ":core:network",
    ":core:database",
    ":core:security",
    ":core:design-system",
    ":core:ui",
    ":protocol:nostr",
    ":protocol:blossom",
    ":protocol:signer",
    ":engine:downloader",
    ":engine:ytdlp",
    ":engine:ffmpeg",
    ":feature:home",
    ":feature:transfers",
    ":feature:library",
    ":feature:player",
    ":feature:blossom",
    ":feature:publish",
    ":feature:onboarding",
    ":feature:settings",
)
