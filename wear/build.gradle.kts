import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Versione propria dell'orologio, calcolata nel build.gradle.kts della radice: sale solo coi commit
// che toccano wear/ o gyro/. Lo stesso applicationId del telefono non obbliga a numeri uguali
// (sono APK installati su dispositivi diversi).
val fdcVersionCode = rootProject.extra["fdc.versionCode.wear"] as Int
val fdcVersionName = rootProject.extra["fdc.versionName.wear"] as String

android {
    namespace = "it.brm4t.desktopmode.wear"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        // Stesso applicationId e stessa firma del telefono: il Data Layer di Google
        // collega le due app solo se coincidono.
        applicationId = "it.brm4t.desktopmode"
        minSdk = 30
        targetSdk = 36
        versionCode = fdcVersionCode
        versionName = fdcVersionName
    }

    // Stessa chiave dell'app telefono (cartella /keystore alla radice)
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
    buildFeatures {
        compose = true
    }
}

dependencies {
    // Puntatore col giroscopio (lo stesso del telefono)
    implementation(project(":gyro"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.core.ktx)
    implementation(libs.play.services.wearable)
    // Tessera (Tile): apre il touchpad o il puntatore col giroscopio
    implementation(libs.androidx.wear.tiles)
    implementation(libs.androidx.wear.protolayout)
    implementation(libs.androidx.concurrent.futures.ktx)
}
