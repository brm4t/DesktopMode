// Plugin "Estensioni": APK separato dall'app (che va sul Play Store) con le funzioni che il Play non
// ammette o che richiedono dichiarazioni pesanti: servizio di accessibilità (cursore e clic nelle
// app esterne), accesso a tutti i file (gestore file e lettori), icona per Android Auto e
// installazione di APK. Parla con l'app solo tramite :extensions-api, protetto da un permesso
// "signature" (stessa chiave). Si distribuisce fuori dal Play: l'app non lo scarica né lo installa.
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Stesso numero di build dell'app (106 + numero di commit, vedi app/build.gradle.kts).
val gitCommitCount: Int = runCatching {
    providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
        .standardOutput.asText.get().trim().toInt()
}.getOrDefault(0)
val buildNumber = 106 + gitCommitCount

android {
    namespace = "it.brm4t.desktopmode.extensions"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "it.brm4t.desktopmode.extensions"
        minSdk = 29
        // 36 e non oltre: "Accesso a tutti i file" e l'installer restano come li conosciamo.
        targetSdk = 36
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // Stessa chiave dell'app: il permesso "signature" vale solo fra app con la stessa firma.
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
    implementation(project(":extensions-api"))
    testImplementation(libs.junit)
}
