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
// MESHCHOSEI_DESKTOP_ONLY=1 (CI ohne Android-SDK, z. B. ARM64-Runner): nur der Desktop-Build. Dessen geteilte Quellen
// kommen als Dateien aus app/src/main/java und brauchen das Android-Modul nicht.
if (System.getenv("MESHCHOSEI_DESKTOP_ONLY") != "1") include(":app")

// meshchōsei v2.0: Linux-Desktop-App (Compose for Desktop). Quellcode in linux/, teilt Protokoll/Parser/Theme mit :app
include(":desktop")
project(":desktop").projectDir = file("linux")
