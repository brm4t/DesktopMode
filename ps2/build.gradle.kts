// Plugin FunCenter2: giochi PS2 sul desktop, basato su ARMSX2 (fork di PCSX2 con ricompilatore ARM64).
// APK separato dal desktop, con licenza GPL-3.0 sua (LICENSE in questa cartella), come il codice di
// ARMSX2. Parla col desktop solo tramite l'interfaccia di :funcenter2-api (Apache-2.0): due programmi
// distinti in due processi, come WeYou.
//
// Il sorgente di ARMSX2 NON sta in questo repository: è una cartella a parte (ramo "funcenter2" del
// fork), indicata in settings.gradle.kts (funcenter2.armsx2 in local.properties, di solito
// ../FunCenter2-armsx2). Da lì si compila la parte nativa (libemucore.so, CMake; le dipendenze C/C++
// sono nel repository di ARMSX2, tranne tre di shaderc: vedi funcenter2.md) e si prendono le classi
// Java che il codice C++ cerca per nome (SDL, HttpClient, BiosInfo). NativeApp è nostra (src/main/java),
// con gli stessi nomi di quella di ARMSX2: non va spostata né offuscata (proguard-rules.pro).
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

// Versione propria del plugin, calcolata nel build.gradle.kts della radice.
val fdcVersionCode = rootProject.extra["fdc.versionCode.ps2"] as Int
val fdcVersionName = rootProject.extra["fdc.versionName.ps2"] as String
val armsx2Dir = file(rootProject.extra["funcenter2.armsx2"] as String)
val armsx2Android = File(armsx2Dir, "platforms/android/app/src/main")

// Classi Java/Kotlin di ARMSX2 cercate dal codice nativo, copiate così come sono (i nomi sono fissati nel C++).
val copyArmsx2Classes = tasks.register<Sync>("copyArmsx2Classes") {
    from(File(armsx2Android, "java")) {
        include("org/libsdl/app/**")
        include("kr/co/iefriends/pcsx2/HttpClient.java")
        // Dischi CHD divisi in più file nelle cartelle scelte col selettore (NativeApp.findSiblingChds).
        include("kr/co/iefriends/pcsx2/ContentChdFiles.java")
        include("com/armsx2/BiosInfo.kt")
    }
    into(layout.buildDirectory.dir("generated/armsx2/java"))
}

// Risorse del nucleo (caratteri, icone, database dei controller) da <armsx2>/bin/resources, come fa
// l'app di ARMSX2 (generateSharedResources): il plugin le copia nella cartella dei dati al primo avvio.
// Shader, GameDB e patch sono già dentro libemucore.
val copyArmsx2Resources = tasks.register<Sync>("copyArmsx2Resources") {
    from(File(armsx2Dir, "bin/resources")) {
        exclude("shaders/**")
        exclude("GameIndex.yaml")
        exclude("fonts/Twemoji*")
        into("resources")
    }
    into(layout.buildDirectory.dir("generated/armsx2/assets"))
}

tasks.matching { t -> t.name == "preBuild" || t.name.endsWith("Assets") || t.name.contains("Lint") }.configureEach {
    dependsOn(copyArmsx2Classes, copyArmsx2Resources)
}

android {
    namespace = "it.brm4t.desktopmode.funcenter2"
    compileSdk {
        version = release(36)
    }
    // Lo stesso NDK di ARMSX2 (e di WeYou): il codice C++ è provato con questo.
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "it.brm4t.desktopmode.funcenter2"
        // Da Android 10 in su il nucleo usa il TLS nativo (sotto servirebbe quello emulato, vedi il
        // CMakeLists di ARMSX2); 30 come WeYou.
        minSdk = 30
        targetSdk = 36
        versionCode = fdcVersionCode
        versionName = fdcVersionName

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                // Come la build Android di ARMSX2 (platforms/android/app/build.gradle.kts), senza le parti
                // facoltative che qui non servono o non si compilano su Windows.
                arguments(
                    "-DANDROID=true",
                    "-DANDROID_STL=c++_static",
                    "-DARMSX2_ENABLE_LSFG=ON",
                    "-DARMSX2_DISABLE_FFMPEG=ON",
                    "-DARMSX2_DISABLE_LIBRASHADER=ON",
                    "-DLTO_PCSX2_CORE=ON",
                    "-DCMAKE_C_FLAGS=-O3 -g",
                    "-DCMAKE_CXX_FLAGS=-O3 -g",
                )
                // Il nucleo più le librerie "hook" di adrenotools (driver Turnip): lezione di WeYou, senza
                // quelle il driver personalizzato non si carica. Niente salvaschermi, lettori CD/DVD ecc.
                targets("emucore", "hook_impl", "main_hook", "file_redirect_hook", "gsl_alloc_hook")
            }
        }
    }

    externalNativeBuild {
        cmake {
            // 3.22 (quello predefinito) non configura SPIRV-Tools; è installato il 3.31.1.
            version = "3.31.1"
            path = File(armsx2Android, "cpp/CMakeLists.txt")
        }
    }

    sourceSets.getByName("main") {
        java.directories.add(layout.buildDirectory.dir("generated/armsx2/java").get().asFile.path)
        kotlin.directories.add(layout.buildDirectory.dir("generated/armsx2/java").get().asFile.path)
        assets.directories.add(layout.buildDirectory.dir("generated/armsx2/assets").get().asFile.path)
    }

    packaging {
        // Le librerie hook devono stare estratte su disco: adrenotools le cerca in nativeLibraryDir.
        jniLibs.useLegacyPackaging = true
        // Salvaschermi dell'elenco dei giochi di ARMSX2: il CMake li compila insieme al nucleo
        // (add_dependencies), ma li carica solo la sua interfaccia. Qui sono 5 MB inutili.
        jniLibs.excludes += setOf("**/libsavers.so", "**/libflurry.so")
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
            // Il nucleo compilato in Debug è troppo lento per giocare e rifarebbe tutta la build nativa.
            externalNativeBuild { cmake { arguments("-DCMAKE_BUILD_TYPE=Release") } }
        }
        release {
            fdcSigning?.let { signingConfig = it }
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            externalNativeBuild { cmake { arguments("-DCMAKE_BUILD_TYPE=Release") } }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":funcenter2-api"))
    implementation(libs.androidx.core.ktx)
}
