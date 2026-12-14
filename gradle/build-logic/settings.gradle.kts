pluginManagement {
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
            }
        }
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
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
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
    versionCatalogs {
        create("libs") {
            from(files("../libs.versions.toml"))
        }
        create("mihonx") {
            from(files("../mihon.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"
