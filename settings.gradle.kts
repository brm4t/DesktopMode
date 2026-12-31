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
// Contratto (AIDL, Apache-2.0) fra il desktop e il plugin WeYou
include(":weyou-api")
// Plugin WeYou (emulatore Wii U, Cemu): APK separato con licenza MPL-2.0 sua (vedi wiiu/LICENSE).
// Il sorgente di Cemu sta fuori dal repository (weyou.cemu in local.properties, di solito la
// cartella ../WeYou-cemu): senza quella cartella il modulo non c'è (CI compresa) e l'app si
// compila come sempre.
val weyouCemu: String = java.util.Properties().apply {
    file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}.getProperty("weyou.cemu") ?: file("../WeYou-cemu").path
if (File(weyouCemu, "src/android/app/src/main/cpp").isDirectory) {
    include(":wiiu")
    gradle.rootProject { extra["weyou.cemu"] = weyouCemu }
}
 