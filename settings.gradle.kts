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
        gradlePluginPortal()
        google()
        exclusiveContent {
            forRepository {
                maven {
                    name = "MavenCentralMirror"
                    url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
                }
            }
            filter {
                includeGroupByRegex("org\\.jetbrains\\.kotlin.*")
                includeGroupByRegex("com\\.diffplug\\.durian.*")
                includeGroup("com.diffplug.spotless")
                includeGroup("org.eclipse.jgit")
                includeGroup("commons-codec")
                includeGroupByRegex("com\\.googlecode\\..*")
                includeGroup("org.slf4j")
                includeGroup("org.junit")
                includeGroup("com.google.code.gson")
                includeGroup("org.tukaani")
                includeGroupByRegex("com\\.squareup\\.okhttp3(\\..*)?")
                includeGroupByRegex("com\\.squareup\\.okio(\\..*)?")
                includeGroupByRegex("org\\.sonatype\\.oss.*")
                includeGroupByRegex("org\\.apache(\\..*)?")
                includeGroupByRegex("org\\.eclipse\\.platform.*")
                includeGroupByRegex("dev\\.equo\\.ide.*")
            }
        }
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
        exclusiveContent {
            forRepository {
                maven {
                    name = "MavenCentralMirror"
                    url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
                }
            }
            filter {
                includeGroupByRegex("org\\.jetbrains\\.kotlin.*")
                includeGroupByRegex("com\\.diffplug\\.durian.*")
                includeGroup("com.diffplug.spotless")
                includeGroup("org.eclipse.jgit")
                includeGroup("commons-codec")
                includeGroupByRegex("com\\.googlecode\\..*")
                includeGroup("org.slf4j")
                includeGroup("org.junit")
                includeGroup("com.google.code.gson")
                includeGroup("org.tukaani")
                includeGroupByRegex("com\\.squareup\\.okhttp3(\\..*)?")
                includeGroupByRegex("com\\.squareup\\.okio(\\..*)?")
                includeGroupByRegex("org\\.sonatype\\.oss.*")
                includeGroupByRegex("org\\.apache(\\..*)?")
                includeGroupByRegex("org\\.eclipse\\.platform.*")
                includeGroupByRegex("dev\\.equo\\.ide.*")
            }
        }
        mavenCentral()
        maven(url = "https://www.jitpack.io")
        maven(url = "https://dl.frostwire.com/maven") {
            content {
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
