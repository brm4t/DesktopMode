// Contratto fra il desktop e il plugin WeYou (emulatore Wii U basato su Cemu, APK separato con
// licenza MPL-2.0 sua): solo l'interfaccia AIDL e le costanti. Licenza Apache-2.0 (LICENSE in questa
// cartella), come :remote-api: può stare sia nell'app sia nel plugin senza mescolare le licenze.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "it.brm4t.desktopmode.weyou.api"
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
