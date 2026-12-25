// SPDX-License-Identifier: MIT
// The Sleep sounds shard, built on its own like any author's (docs/shards-authoring.md).
pluginManagement {
    repositories {
        // Until the SDK, the package format and the plugin are on Maven Central, publish them to Maven local from a
        // Glassworks checkout first (./gradlew publishToMavenLocal) and build with -Pglassworks.mavenLocal, as CI does
        // (pr.yml, libs-publish). Once they're published, a copy of this folder doesn't need it.
        if (providers.gradleProperty("glassworks.mavenLocal").isPresent) {
            mavenLocal { content { includeGroupByRegex("dev\\.glassworks(\\..*)?") } }
        }
        google()
        // Google's mirror of Maven Central first: Central answers bursts of requests with 429s.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (providers.gradleProperty("glassworks.mavenLocal").isPresent) {
            mavenLocal { content { includeGroupByRegex("dev\\.glassworks(\\..*)?") } }
        }
        // D8, which the shard plugin runs, comes from Google's repository.
        google()
        // Google's mirror of Maven Central first: Central answers bursts of requests with 429s.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "sleepsounds-shard"
