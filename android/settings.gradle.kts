rootProject.name = "unidrive-android"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        // Google's mirror of Maven Central first: CI runners share IP addresses, and Maven Central
        // sometimes answers them with "429 Too Many Requests", failing the build. Gradle doesn't
        // fall back to the next repository on that error, only when a file is missing.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        // Google's mirror of Maven Central first: CI runners share IP addresses, and Maven Central
        // sometimes answers them with "429 Too Many Requests", failing the build. Gradle doesn't
        // fall back to the next repository on that error, only when a file is missing.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

include(":engine")
include(":app")
