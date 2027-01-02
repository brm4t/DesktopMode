// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

fun git(vararg args: String): String? = runCatching {
    providers.exec { commandLine("git", *args) }.standardOutput.asText.get().trim()
}.getOrNull()

// Numero di build GLOBALE = 106 + numero di commit: dà il nome allo zip di aggiornamento e alle
// Release di GitHub ("Build N"). Non entra in nessun APK: se entrasse, a ogni commit cambierebbe il
// manifest di tutte le app e Gradle le ricompilerebbe tutte. (106: le vecchie build di GitHub usavano
// il numero del run, poi sei commit di prova riuniti in uno; il numero non deve mai scendere.)
val gitCommitCount: Int = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 0
val globalBuild = 106 + gitCommitCount

// Versione SEPARATA per ogni APK: sale solo coi commit che toccano le sue cartelle (o le librerie che
// usa, o i file di build comuni). Così una modifica al solo plugin non cambia l'app: niente
// ricompilazione inutile (qui e nella CI) e l'aggiornamento da zip installa solo ciò che è cambiato.
//   versionCode = 1000 + commit che toccano quei percorsi   (1000: le build col numero globale
//                 arrivavano a ~410; deve restare più alto, sennò bisogna disinstallare)
//   versionName = "<prefisso>.<versionCode> (<sha dell'ultimo commit su quei percorsi>)"
// Se un modulo comincia a usare una libreria o una cartella nuova, aggiungerla qui: sennò quando
// cambia solo lei la versione non sale e l'APK nuovo non si installa sopra.
val sharedPaths = listOf("gradle", "build.gradle.kts", "settings.gradle.kts", "gradle.properties")
val modulePaths = mapOf(
    // README e miniapp-esempi finiscono negli asset dell'app (MiniAppAssetsTask).
    "app" to listOf("app", "gyro", "remote-api", "weyou-api", "funcenter2-api", "extensions-api", "README.md", "miniapp-esempi"),
    "extensions" to listOf("extensions", "extensions-api"),
    "moonlight" to listOf("moonlight", "remote-api"),
    "wear" to listOf("wear", "gyro"),
    // Emulatori a plugin: la versione si calcola anche senza il loro sorgente (Cemu, ARMSX2 stanno fuori
    // dal repository), perché la CI decide da qui se ricompilarli prima di scaricarlo. Commit di partenza
    // e patch del sorgente sono in wiiu/patches e ps2/patches: cambiandoli la versione sale.
    "wiiu" to listOf("wiiu", "weyou-api"),
    "ps2" to listOf("ps2", "funcenter2-api"),
)
val namePrefix = mapOf("app" to "2.0", "extensions" to "2.0", "moonlight" to "0.2", "wear" to "2.0", "wiiu" to "0.1", "ps2" to "0.1")

// Per ogni modulo: versionCode, versionName e un'impronta del contenuto (hash git delle sue
// cartelle): la CI riusa l'APK della Release precedente se codice e impronta sono uguali.
val versionLines = modulePaths.map { (module, own) ->
    val paths = (own + sharedPaths).toTypedArray()
    val code = 1000 + (git("rev-list", "--count", "HEAD", "--", *paths)?.toIntOrNull() ?: 0)
    val sha = git("log", "-1", "--format=%h", "--abbrev=7", "HEAD", "--", *paths) ?: "?"
    // Se git non risponde l'impronta è unica: meglio ricompilare che riusare un APK sbagliato.
    val trees = git("rev-parse", *paths.map { "HEAD:$it" }.toTypedArray()) ?: "errore ${System.nanoTime()}"
    val fingerprint = java.security.MessageDigest.getInstance("SHA-1")
        .digest(trees.toByteArray()).joinToString("") { "%02x".format(it) }
    // Valori semplici (Int/String) e non una classe: le classi di questo script non si vedono
    // dagli script dei moduli.
    extra["fdc.versionCode.$module"] = code
    extra["fdc.versionName.$module"] = "${namePrefix.getValue(module)}.$code ($sha)"
    "$module $code $fingerprint"
}

// build/versioni.txt: "modulo versionCode impronta" per riga. Lo usa la CI per decidere cosa
// ricompilare e lo pubblica nella Release accanto agli APK.
tasks.register("versioniFdc") {
    group = "build"
    description = "Scrive build/versioni.txt con versione e impronta di ogni APK."
    val text = versionLines.joinToString("\n") + "\n"
    val out = layout.buildDirectory.file("versioni.txt")
    inputs.property("versioni", text)
    outputs.file(out)
    doLast { out.get().asFile.apply { parentFile.mkdirs(); writeText(text) } }
}

// Zip di aggiornamento: tutti gli APK in un file solo, da scegliere sul telefono in ⚙ → Aggiornamento
// → "Aggiorna da zip…" (lo installa il plugin Estensioni, vedi UpdateActivity).
//   .\gradlew.bat aggiornamentoZip   →   build\aggiornamento\DesktopMode-aggiornamento-build-N.zip
// Con -Pfdc.compila=app,extensions compila solo quei moduli e per gli altri prende l'APK che trova già
// nella cartella di uscita (la CI ci mette quello della Release precedente).
val onlyModules: Set<String>? = providers.gradleProperty("fdc.compila").orNull
    ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()

listOf("release", "debug").forEach { type ->
    val suffix = if (type == "debug") "Debug" else ""
    tasks.register<Zip>("aggiornamentoZip$suffix") {
        group = "build"
        description = "Zip con gli APK $type di app, plugin e orologio, per aggiornare dal telefono."
        val end = if (type == "debug") "-debug" else ""
        archiveFileName.set("DesktopMode-aggiornamento-build-$globalBuild$end.zip")
        destinationDirectory.set(layout.buildDirectory.dir("aggiornamento"))
        // Solo l'ultimo zip nella cartella: quelli delle build precedenti pesano e confondono.
        val old = layout.buildDirectory.dir("aggiornamento")
        doFirst { old.get().asFile.listFiles()?.forEach { it.delete() } }
        // WeYou e FunCenter2 si compilano solo se c'è il loro sorgente; altrimenti entra l'APK che c'è già
        // nella cartella di uscita (nella CI: quello del loro job o della Release precedente), se c'è.
        mapOf("app" to "app", "extensions" to "estensioni", "moonlight" to "sunflower", "wear" to "orologio",
            "wiiu" to "weyou", "ps2" to "funcenter2")
            .forEach { (module, apk) ->
                if ((onlyModules == null || module in onlyModules) && findProject(":$module") != null) {
                    dependsOn(":$module:assemble${type.replaceFirstChar { it.uppercase() }}")
                }
                from(layout.projectDirectory.dir("$module/build/outputs/apk/$type")) {
                    include("*.apk")
                    rename { "$apk.apk" }
                }
            }
    }
}
