// Contratto fra il desktop e i plugin di streaming (APK separati, es. Moonlight): solo l'interfaccia
// AIDL e le costanti. Licenza Apache-2.0 (vedi LICENSE in questa cartella): così può stare sia
// nell'app principale sia in un plugin GPL, senza che una licenza si porti dietro l'altra.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "it.brm4t.desktopmode.remote.api"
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
