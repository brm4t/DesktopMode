// Plugin "Estensioni": APK separato dall'app (che va sul Play Store) con le funzioni che il Play non
// ammette o che richiedono dichiarazioni pesanti: servizio di accessibilità (cursore e clic nelle
// app esterne), accesso a tutti i file (gestore file e lettori), icona per Android Auto e
// installazione di APK. Parla con l'app solo tramite :extensions-api, protetto da un permesso
// "signature" (stessa chiave). Si distribuisce fuori dal Play: l'app non lo scarica né lo installa.
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Versione propria del plugin (non quella dell'app), calcolata nel build.gradle.kts della radice.
// La compatibilità con l'app la controlla ExtensionsApi.VERSION, non il numero di build.
val fdcVersionCode = rootProject.extra["fdc.versionCode.extensions"] as Int
val fdcVersionName = rootProject.extra["fdc.versionName.extensions"] as String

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
        versionCode = fdcVersionCode
        versionName = fdcVersionName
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
