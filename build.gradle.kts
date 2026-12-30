// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// Zip di aggiornamento: tutti gli APK in un file solo, da scegliere sul telefono in ⚙ → Aggiornamento
// → "Aggiorna da zip…" (lo installa il plugin Estensioni, vedi UpdateActivity).
//   .\gradlew.bat aggiornamentoZip   →   build\aggiornamento\DesktopMode-aggiornamento-build-N.zip
// Il numero è lo stesso degli APK (106 + numero di commit, vedi app/build.gradle.kts).
val gitCommitCount: Int = runCatching {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
        .standardOutput.asText.get().trim().toInt()
}.getOrDefault(0)

listOf("release", "debug").forEach { type ->
    val suffix = if (type == "debug") "Debug" else ""
    tasks.register<Zip>("aggiornamentoZip$suffix") {
        group = "build"
        description = "Zip con gli APK $type di app, plugin e orologio, per aggiornare dal telefono."
        val end = if (type == "debug") "-debug" else ""
        archiveFileName.set("DesktopMode-aggiornamento-build-${106 + gitCommitCount}$end.zip")
        destinationDirectory.set(layout.buildDirectory.dir("aggiornamento"))
        // Solo l'ultimo zip nella cartella: quelli delle build precedenti pesano e confondono.
        val old = layout.buildDirectory.dir("aggiornamento")
        doFirst { old.get().asFile.listFiles()?.forEach { it.delete() } }
        mapOf("app" to "app", "extensions" to "estensioni", "moonlight" to "sunflower", "wear" to "orologio")
            .forEach { (module, apk) ->
                dependsOn(":$module:assemble${type.replaceFirstChar { it.uppercase() }}")
                from(layout.projectDirectory.dir("$module/build/outputs/apk/$type")) {
                    include("*.apk")
                    rename { "$apk.apk" }
                }
            }
    }
}
