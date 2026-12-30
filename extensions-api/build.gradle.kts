// Contratto fra l'app e il plugin "Estensioni" (APK separato con le funzioni che il Play Store non
// ammette nell'app: accessibilità, accesso a tutti i file, Android Auto, installazione di APK).
// Solo interfacce AIDL e costanti, come :remote-api per Sunflower.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "it.brm4t.desktopmode.extensions.api"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        minSdk = 29
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        aidl = true
    }
}
