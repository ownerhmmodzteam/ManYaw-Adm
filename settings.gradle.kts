pluginManagement {
    repositories {
        // Repo lokal opsional (mis. untuk build offline): -PmanyawLocalMaven=/path
        val localMaven = providers.gradleProperty("manyawLocalMaven").orNull
        if (localMaven != null) {
            maven { url = uri(localMaven) }
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val localMaven = providers.gradleProperty("manyawLocalMaven").orNull
        if (localMaven != null) {
            maven { url = uri(localMaven) }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "ManYawAdmin"
include(":app")
