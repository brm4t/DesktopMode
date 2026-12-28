// Plugin "Gioco dal PC" (Moonlight): APK separato dal desktop, con licenza GPL-3.0 sua (LICENSE in
// questa cartella), perché conterrà moonlight-common-c (GPL-3). Parla col desktop solo tramite
// l'interfaccia di :remote-api (Apache-2.0): due programmi distinti in due processi.
// Per ora è un prototipo: disegna una prova sulla Surface del desktop, senza Moonlight.
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Stesso numero di build del desktop (106 + numero di commit, vedi app/build.gradle.kts).
val gitCommitCount: Int = runCatching {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
        .standardOutput.asText.get().trim().toInt()
}.getOrDefault(0)
val buildNumber = 106 + gitCommitCount

android {
    namespace = "it.brm4t.desktopmode.moonlight"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "it.brm4t.desktopmode.moonlight"
        minSdk = 29
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    // Stessa chiave del desktop: il permesso "signature" del servizio vale solo fra app con la stessa firma.
    val keystoreDir = rootProject.file("keystore")
    val keystoreProps = Properties()
    File(keystoreDir, "keystore.properties").takeIf { it.exists() }?.inputStream()?.use { keystoreProps.load(it) }
    val fdcSigning = if (keystoreProps.isEmpty) null else signingConfigs.create("fdc") {
        storeFile = File(keystoreDir, keystoreProps.getProperty("storeFile"))
        storePassword = keystoreProps.getProperty("storePassword")
        keyAlias = keystoreProps.getProperty("keyAlias")
        keyPassword = keystoreProps.getProperty("keyPassword")
    }

    buildTypes {
        debug { fdcSigning?.let { signingConfig = it } }
        release { fdcSigning?.let { signingConfig = it } }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":remote-api"))
}
