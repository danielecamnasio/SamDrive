pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        listOf("sesl-androidx", "sesl-material-components-android").forEach { registry ->
            maven {
                url = uri("https://maven.pkg.github.com/tribalfs/$registry")
                credentials {
                    username = System.getenv("GH_USERNAME") ?: providers.gradleProperty("ghUsername").orNull
                    password = System.getenv("GH_ACCESS_TOKEN") ?: providers.gradleProperty("ghAccessToken").orNull
                }
                content { includeGroupByRegex("sesl[.].*") }
            }
        }
    }
}
rootProject.name = "Drive"
include(":app")
