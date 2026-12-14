pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.diffplug.spotless") {
                useModule("com.diffplug.spotless:spotless-plugin-gradle:${requested.version}")
            }
        }
    }
    includeBuild("gradle/build-logic")
    repositories {
        google()
        // Resolve Maven Central artifacts directly before the plugin portal's redirects.
        maven {
            name = "MavenCentralMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        gradlePluginPortal()
        mavenCentral()
        maven(url = "https://www.jitpack.io")
    }
}

dependencyResolutionManagement {
    versionCatalogs {
        create("mihonx") {
            from(files("gradle/mihon.versions.toml"))
        }
    }

    @Suppress("UnstableApiUsage")
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

    @Suppress("UnstableApiUsage")
    repositories {
        google()
        // Resolve Maven Central artifacts directly before the plugin portal's redirects.
        maven {
            name = "MavenCentralMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        // These artifacts are published outside Central; do not probe Central for them.
        exclusiveContent {
            forRepository {
                maven(url = "https://www.jitpack.io")
            }
            filter {
                includeModule("com.github.mihon", "unifile")
                includeModule("com.github.mihonapp", "subsampling-scale-image-view")
                includeModule("com.github.chrisbanes", "PhotoView")
                includeModule("com.github.tachiyomiorg", "DirectionalViewPager")
                includeModule("com.github.gpanther", "java-nat-sort")
            }
        }
        exclusiveContent {
            forRepository {
                maven(url = "https://dl.frostwire.com/maven")
            }
            filter {
                includeGroup("com.frostwire")
            }
        }
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "Tsuzuki"
include(":app")
include(":baseline-profile")
include(":core-metadata")
include(":core:archive")
include(":core:common")
include(":core:metro")
include(":data")
include(":domain")
include(":i18n")
include(":icons:material-symbols")
include(":icons:simple-icons")
include(":presentation-core")
include(":presentation-widget")
include(":source-api")
include(":source-local")
include(":telemetry")
