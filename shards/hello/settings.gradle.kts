// SPDX-License-Identifier: MIT
// The hello shard: the template for shard authors (docs/shards-authoring.md). Copy this folder to start your own.
pluginManagement {
    repositories {
        // In the Glassworks repo, CI publishes the SDK, the package format and the plugin to Maven local first and builds
        // this against them (pr.yml, libs-publish): -Pglassworks.mavenLocal. A copy of this folder doesn't need it.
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

rootProject.name = "hello-shard"
