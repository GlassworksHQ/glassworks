pluginManagement {
    repositories {
        // -Pglassworks.mavenLocal builds against a Glassworks checkout's own libraries (./gradlew publishToMavenLocal there).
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
        google()
        // Google's mirror of Maven Central first: Central answers bursts of requests with 429s.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "@@ID@@-shard"
