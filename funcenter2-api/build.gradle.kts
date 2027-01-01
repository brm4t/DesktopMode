// Contratto fra il desktop e il plugin FunCenter2 (giochi PS2, basato su ARMSX2, APK separato con
// licenza GPL-3.0 sua): solo l'interfaccia AIDL e le costanti. Licenza Apache-2.0 (LICENSE in questa
// cartella), come :weyou-api: può stare sia nell'app sia nel plugin senza mescolare le licenze.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "it.brm4t.desktopmode.funcenter2.api"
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
