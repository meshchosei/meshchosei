pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = java.net.URI("https://jitpack.io") }
    }
}

rootProject.name = "RepeaterConfigurator"
include(":app")

// meshchōsei v2.0: Linux-Desktop-App (Compose for Desktop). Quellcode in linux/, teilt Protokoll/Parser/Theme mit :app
include(":desktop")
project(":desktop").projectDir = file("linux")
