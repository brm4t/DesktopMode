// Plugin WeYou: emulatore Wii U basato su Cemu (port Android di SSimco). APK separato dal desktop,
// con licenza MPL-2.0 sua (LICENSE in questa cartella), come il codice di Cemu. Parla col desktop
// solo tramite l'interfaccia di :weyou-api (Apache-2.0): due programmi distinti in due processi.
//
// Il sorgente di Cemu NON sta in questo repository: è una cartella a parte (ramo "weyou" del fork),
// indicata in settings.gradle.kts (weyou.cemu in local.properties, di solito ../WeYou-cemu). Da lì
// si compilano la parte nativa (libCemuAndroid.so, CMake + vcpkg: la prima volta ~1 ora, poi le
// dipendenze vengono dalla cache di vcpkg) e le classi JNI info.cemu.cemu.nativeinterface (i nomi
// sono fissati nel codice C++: non vanno spostate né offuscate, vedi proguard-rules.pro).
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Versione propria del plugin, calcolata nel build.gradle.kts della radice.
val fdcVersionCode = rootProject.extra["fdc.versionCode.wiiu"] as Int
val fdcVersionName = rootProject.extra["fdc.versionName.wiiu"] as String
val cemuDir = file(rootProject.extra["weyou.cemu"] as String)

android {
    namespace = "it.brm4t.desktopmode.weyou"
    compileSdk {
        version = release(36)
    }
    // Lo stesso NDK del port di Cemu (il codice C++ è provato con questo).
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "it.brm4t.desktopmode.weyou"
        // Cemu per Android vuole Android 11 (accesso ai file e Vulkan 1.1).
        minSdk = 30
        targetSdk = 36
        versionCode = fdcVersionCode
        versionName = fdcVersionName

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                // Stessi parametri del port (src/android/app/build.gradle.kts di Cemu).
                arguments(
                    "-DANDROID_STL=c++_shared",
                    "-DENABLE_VCPKG=ON",
                    "-DVCPKG_TARGET_ANDROID=ON",
                    "-DENABLE_SDL=OFF",
                    "-DENABLE_WXWIDGETS=OFF",
                    "-DENABLE_OPENGL=OFF",
                    "-DENABLE_BLUEZ=OFF",
                    "-DBUNDLE_SPEEX=ON",
                    "-DENABLE_DISCORD_RPC=OFF",
                    "-DENABLE_NSYSHID_LIBUSB=OFF",
                    "-DENABLE_WAYLAND=OFF",
                    "-DENABLE_HIDAPI=OFF",
                )
                // Oltre a Cemu servono le librerie "hook" di adrenotools: senza, il driver GPU
                // personalizzato (Turnip) non si carica ("Failed to load custom driver") e resta quello
                // di sistema. Sono EXCLUDE_FROM_ALL e non dipendenze di CemuAndroid: vanno chieste a mano.
                targets("CemuAndroid", "main_hook", "hook_impl", "file_redirect_hook", "gsl_alloc_hook")
            }
        }
    }

    externalNativeBuild {
        cmake {
            version = "3.25.0+"
            path = File(cemuDir, "CMakeLists.txt")
        }
    }

    sourceSets.getByName("main") {
        // Classi JNI del port, così come sono (devono combaciare col codice C++ della stessa cartella).
        kotlin.directories.add(File(cemuDir, "src/android/app/src/main/java/info/cemu/cemu/nativeinterface").path)
        // gameProfiles/ e resources/ di Cemu: copiati nella cartella dei dati al primo avvio.
        assets.directories.add(File(cemuDir, "bin").path)
    }

    androidResources {
        // Traduzioni dell'interfaccia di Cemu per PC: qui non servono.
        ignoreAssetsPattern = "!*.mo:!Cemu_*"
    }

    packaging {
        // Le librerie devono stare estratte su disco: Cemu passa la cartella al caricatore dei driver.
        jniLibs.useLegacyPackaging = true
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
        debug {
            fdcSigning?.let { signingConfig = it }
            // Cemu compilato in Debug è troppo lento per giocare e rifarebbe tutta la build nativa.
            externalNativeBuild { cmake { arguments("-DCMAKE_BUILD_TYPE=RelWithDebInfo") } }
        }
        release {
            fdcSigning?.let { signingConfig = it }
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":weyou-api"))
    implementation(libs.androidx.core.ktx)
    // Le classi JNI del port usano Keep, toUri, ImageBitmap (icone dei giochi) e i Flow di coroutines.
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui.graphics)
    // Coroutines (StateFlow della tastiera del gioco) arrivano col runtime di Compose.
    implementation(libs.androidx.compose.runtime)
}
