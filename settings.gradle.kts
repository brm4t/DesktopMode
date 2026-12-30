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
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // GeckoView (motore di Firefox) per FireBrowser
        maven("https://maven.mozilla.org/maven2/") {
            content { includeGroup("org.mozilla.geckoview") }
        }
    }
}

rootProject.name = "DesktopMode"
include(":app")
// Orologio Wear OS: touchpad che comanda il cursore del desktop
include(":wear")
// Puntatore col giroscopio, comune a orologio e telefono
include(":gyro")
// Contratto (AIDL, Apache-2.0) fra il desktop e i plugin di streaming
include(":remote-api")
// Plugin "Gioco dal PC" (Moonlight): APK separato con licenza GPL-3 sua (vedi moonlight/LICENSE)
include(":moonlight")
// Plugin "Estensioni" (APK separato, fuori dal Play): accessibilità, tutti i file, Android Auto,
// installazione di APK. Contratto con l'app in :extensions-api.
include(":extensions-api")
include(":extensions")
 