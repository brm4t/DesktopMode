// Plugin "Gioco dal PC" (Moonlight): APK separato dal desktop, con licenza GPL-3.0 sua (LICENSE in
// questa cartella), perché conterrà moonlight-common-c (GPL-3). Parla col desktop solo tramite
// l'interfaccia di :remote-api (Apache-2.0): due programmi distinti in due processi.
// La parte nativa (src/main/cpp) usa i submodule git moonlight-common-c e mbedtls:
// `git submodule update --init --recursive`. NDK e CMake li scarica Gradle.
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Versione propria del plugin, calcolata nel build.gradle.kts della radice: sale solo coi commit
// che toccano moonlight/ o remote-api/ (così la parte nativa non si ricompila per nulla).
val fdcVersionCode = rootProject.extra["fdc.versionCode.moonlight"] as Int
val fdcVersionName = rootProject.extra["fdc.versionName.moonlight"] as String

android {
    namespace = "it.brm4t.desktopmode.moonlight"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "it.brm4t.desktopmode.moonlight"
        minSdk = 29
        targetSdk = 36
        versionCode = fdcVersionCode
        versionName = fdcVersionName

        // Come il desktop: solo arm64.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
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
    testImplementation(libs.junit)
}
