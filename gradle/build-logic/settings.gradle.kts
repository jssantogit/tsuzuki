pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.diffplug.spotless") {
                useModule("com.diffplug.spotless:spotless-plugin-gradle:${requested.version}")
            }
        }
    }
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
                includeGroup("com.googlecode.javaewah")
                includeGroup("org.slf4j")
            }
        }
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
                includeGroup("com.diffplug.spotless")
                includeGroup("org.eclipse.jgit")
                includeGroup("commons-codec")
                includeGroup("com.googlecode.javaewah")
                includeGroup("org.slf4j")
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
