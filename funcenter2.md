# FunCenter2 — plugin per giochi PS2

Plugin separato (come WeYou) che fa girare i giochi PS2 dentro il desktop: l'emulatore sta nel processo del
plugin e disegna nelle Surface che gli passa l'app (la "TV" nella finestra sul monitor). Nome mostrato:
**FunCenter2** — "compatibile con i giochi PS2, basato su ARMSX2, non ufficiale" (mai "PlayStation"/"PS2" come
nome). Niente BIOS né giochi inclusi.

## Scelte (1/1/2027)

- **Motore: ARMSX2** (https://github.com/ARMSX2/ARMSX2, GPL-3.0, fork di PCSX2 con ricompilatore ARM64).
  NetherSX2 scartato: non ha sorgente compilabile (è l'APK chiuso di AetherSX2 4248 spacchettato, modificato e
  rifirmato), non si può incorporare come abbiamo fatto con Cemu.
- **Parti comuni estratte da WeYou**, non copiate: libreria, schermo di gioco, barra in alto, notifica di pausa,
  pannello Comandi diventano generici e li usano sia WeYou sia FunCenter2. WeYou va riprovato dopo l'estrazione.

## Architettura (stessa di WeYou)

| | WeYou | FunCenter2 |
|---|---|---|
| Sorgente emulatore (fuori dal repo) | `../WeYou-cemu`, ramo `weyou` | `../FunCenter2-armsx2`, ramo `funcenter2` |
| Proprietà in local.properties | `weyou.cemu` | `funcenter2.armsx2` |
| Contratto AIDL (Apache-2.0) | `:weyou-api` (`IWeYou`) | `:funcenter2-api` (`IFunCenter2`) |
| Plugin (APK, licenza propria) | `:wiiu` → `it.brm4t.desktopmode.weyou` (MPL-2.0) | `:ps2` → `it.brm4t.desktopmode.funcenter2` (GPL-3.0) |
| App | `presentation/WeYou.kt`, `WeYouControls.kt` | parti comuni `presentation/emu/…` + `presentation/FunCenter2.kt` |

Senza la cartella del sorgente il modulo del plugin non c'è (CI compresa), come `:wiiu`.

## Cosa si riusa

**App (estratto in comune):** libreria giochi (card, chip, messaggio "manca qualcosa" = `setupProblem`, ⚙ del
plugin), schermo di gioco (SurfaceView/TextureView con le lezioni di WeYou: niente cambio di vista durante il
caricamento, `tvSurface(null)` sincrono prima di liberare, niente Surface nuova ai soli ridimensionamenti), barra
in alto, notifica "in pausa", pannello 🎮 Comandi (giocatori, zona morta, Y invertita, riassegnazione, vibrazione,
disposizione dei tasti) con l'elenco dei tasti come parametro, `RemotePads`/`PadControl`/`PadDevices`, modo Mouse
(Start tenuto 1 s), tre dita, consumi (`EnergyRecorder`), ricollegamento al plugin.

**Plugin (copiato da `:wiiu` come scheletro):** `EmulatorService` (binder, worker, stato/callback, servizio in primo
piano, `Rumble` col filtro dei 90 ms, `usage()`), `SettingsActivity` (cartelle dei giochi, BIOS al posto di
keys.txt, driver GPU), `CustomDrivers` se compatibile.

**Non serve per la PS2:** schermo del GamePad, scambio schermi, tocco sulla TV, giroscopio, tastiera del gioco.

**Telefono:** senza controller = pad DualShock virtuale (partendo da `BrowserGamePad`/`BrowserPadUi`); con un
controller = touchpad + icone ai lati (come il GamePad centrato di WeYou).

## Solo PS2

- BIOS obbligatorio (scelto nelle impostazioni del plugin).
- Formati: ISO, CHD, CSO, BIN/CUE; nomi dal GameDB tramite il seriale; copertine: segnaposto + cartella facoltativa.
- Memory card automatiche per gioco; salvataggi istantanei (barra in alto, F1/F3 come PCSX2).
- Risoluzione interna, patch widescreen, finestra 4:3/16:9.
- Tasti sensibili alla pressione, 2 giocatori, vibrazione motore grande/piccolo, driver Turnip A7xx (verificare
  nel log che si carichi davvero: lezione di WeYou).

## Fasi

1. [ ] **Prova della build** (rischio maggiore): fork in `../FunCenter2-armsx2`, APK di ARMSX2 compilato su Windows
   senza Visual Studio né WSL; NDK, dipendenze, script shell; mappa delle funzioni JNI. Se non va: fermarsi e decidere.
2. [ ] **Contratto + scheletro del plugin**: un ISO avviato che disegna nella finestra del monitor, senza comandi.
   All'inizio "una partita per processo" come WeYou (poi forse si toglie: PCSX2 sa chiudere e riavviare).
3. [ ] **Estrazione delle parti comuni da WeYou** senza cambiarne il comportamento → prova di WeYou sul telefono.
4. [ ] **App FunCenter2**: `APP_FUNCENTER2` in `builtInApps`, libreria, schermo, pannello Comandi PS2, pad sul telefono.
5. [ ] **Salvataggi istantanei, memory card, vibrazione, driver Turnip.**
6. [ ] **Rifiniture**: `modulePaths` e versioni, `aggiornamentoZip`, CI (fork da pubblicare), `dasapere.md`, `CLAUDE.md`.

## ARMSX2: cosa c'è dentro (fase 1)

- Fork: `../FunCenter2-armsx2`, ramo `funcenter2` dal commit 962e9eb (nightly-20270101), clone superficiale.
- Android: `platforms/android` (Gradle, AGP 9.2.1, wrapper 9.4.1 → nel ramo 9.6.0 già in cache; CMake 3.31.6 → 3.31.1
  installato). NDK **29.0.14206865**, lo stesso di WeYou. Parte nativa: `platforms/android/app/src/main/cpp/CMakeLists.txt`
  → `libemucore.so`; le dipendenze C/C++ sono nel repo (niente vcpkg). Facoltativi e spenti da soli su Windows:
  ffmpeg (serve bash+make: solo lettore CD/DVD della "PS2 Mode"), librashader (serve cargo: shader RetroArch),
  patches.zip (scaricato se c'è rete).
- adrenotools già integrato (`setCustomVulkanDriver(dir, nome, redirect, hookLibDir)`, `useLegacyPackaging = true`
  per estrarre le librerie hook): niente da rifare come in WeYou.
- JNI = quella classica del port Android di PCSX2, classe fissa `kr.co.iefriends.pcsx2.NativeApp` (i nomi sono nel C++):
  - `initialize(dataRoot, biosFolder, privateDir, sdk)` una volta; `setSetting(sezione, chiave, tipo, valore)` + commit.
  - `onNativeSurfaceChanged(Surface?, w, h)`: cambia la finestra in qualunque momento (passa al thread della CPU da
    solo) → va bene per `tvSurface` del nostro contratto. `onNativeSurfaceCreated/Destroyed`.
  - `runVMThread(path)`: BLOCCA il thread che la chiama finché il gioco non finisce (lì gira la CPU emulata).
    `pause()`, `resume()`, `shutdown()`; `getLastBootError()`.
  - Tasti: `setPadButtonForPort(porta, codice, range, premuto)`; codice = KEYCODE di Android (96 = ✕, 97 = ○,
    99 = □, 100 = △, 102/103 = L1/R1, 104/105 = L2/R2, 106/107 = L3/R3, 108 Start, 109 Select, 19-22 croce,
    110-113 levetta sx su/dx/giù/sx, 120-123 levetta dx, 200 = tasto Analog); range 1..32767 = pressione o
    inclinazione (0 = piena). `enablePad2()`, `setMultitap()`.
  - Salvataggi: `saveStateToSlot/loadStateFromSlot(n)`, `getSaveStateImage(path)`, autosave.
  - Dal C++ verso Java (metodi statici che la NOSTRA `NativeApp` deve avere tutti, sennò eccezione JNI pendente):
    `vmSetPaused(Z)`, `onDiscProgramStarted(String)`, `onStateLoaded()`, `onPadRumble(III)`, `playSound(String)`,
    `onAutoTuneCommitted(4×String)`, `onAutoTuneDisplayScale(I)`, `onEyeToyCameraWanted()`, `openContentUri`,
    `createDirectoryPath`, `createFilePath`, `findSiblingChds`. Altre classi cercate dal C++: `com.armsx2.BiosInfo`,
    `kr.co.iefriends.pcsx2.HttpClient` (+`$Response`), le classi `org.libsdl.app.*` di SDL3.
  - La `NativeApp.java` originale dipende da tutta l'app (MainActivityRuntime…): nel plugin ne serve una nostra
    ridotta con gli stessi nomi (come le classi `nativeinterface` di Cemu in WeYou, ma scritta da noi).

### Sequenza di avvio (dal codice di ARMSX2, MainActivityRuntime/NativeApp/native-lib)

1. Copiare `assets/resources` in `<dataRoot>/resources` (senza, `SetResourcesDirectory` fallisce). GameDB, shader e
   patch sono già dentro la libreria.
2. `System.loadLibrary("emucore")` (parte anche il `JNI_OnLoad` di SDL3: le classi `org.libsdl.app.*` devono esserci),
   poi `initialize(dataRoot, biosDir, privateDir, sdk)` **una volta per processo**.
3. `setSetting("Filenames","BIOS","string", nomeFile)` + `commitSettings()` (solo dopo initialize). SDL:
   `SDLControllerManager.nativeSetupJNI()` + `initialize()`, oppure `InputSources/SDL = false` (i tasti li mandiamo noi).
4. Prima di ogni partita: driver Turnip facoltativo (`setCustomVulkanDriver`), `renderVulkan()`, `Pad2/Type=DualShock2`
   se serve il giocatore 2 (a gioco avviato `enablePad2()` ferma il gioco ~3 s), zona morta 0.
5. **Surface prima**: `runVMThread` aspetta la finestra senza limite e `shutdown()` non lo sblocca.
   `onNativeSurfaceChanged(s, w, h)` per darla/ridimensionarla, `onNativeSurfaceDestroyed()` per toglierla (NON
   `Changed(null)`, che può bloccare il thread della GPU). Senza Surface il gioco NON si ferma da solo: `pause()`.
6. `runVMThread(path)` su un thread suo, blocca per tutta la partita; ritorna true anche se l'avvio fallisce:
   controllare `getLastBootError()`.
7. Fine: `shutdown()` da un altro thread (aspetta fino a ~5 s), poi si aspetta che `runVMThread` ritorni. **Un'altra
   partita nello stesso processo si può** (è il flusso normale di ARMSX2): niente exitProcess come in WeYou.
8. Titolo e seriale senza avviare: `getGameTitle(path)` → `"titolo|seriale|SERIALE (CRC)"`. Estensioni: iso, chd, cso,
   zso, gz, bin, mdf, img, nrg, dump, elf (+ m3u).
9. Callback: tutti no-op tranne `onPadRumble(porta, grande, piccolo)` (0-255) → `onRumble` del contratto; devono
   solo esistere e non lanciare eccezioni.

**Da sapere:** all'avvio di ogni gioco il nucleo mostra per 10 s un avviso "software libero, non va venduto né
 distribuito dentro un'altra app" (`setFreeSoftwareNotice`). Legalmente la GPL-3 permette il nostro plugin (gratuito,
sorgente pubblicato), ma è una richiesta degli autori. Scelta dell'utente (1/1/2027): **solo alla prima partita**
(pref `free_notice_shown` del plugin); la richiesta resta scritta in cima alle impostazioni del plugin.

## Diario

- 1/1/2027: piano approvato (ARMSX2, nome FunCenter2, estrazione delle parti comuni). Inizio fase 1.
- 1/1/2027 sera:
  - Fork clonato (superficiale, ~15 min di estrazione per l'antivirus). Prima configurazione fallita: a shaderc mancano
    i sorgenti che la CI di ARMSX2 scarica con `utils/git-sync-deps` (Python, qui solo il collegamento allo Store).
    Scaricati a mano nelle revisioni del suo `DEPS`, in `platforms/android/app/src/main/cpp/3rdparty/shaderc/third_party/`:
    `spirv-headers` 465055f, `spirv-tools` e4bceac, `glslang` 09c541e (`git init` + `fetch --depth 1 <url> <sha>` +
    `checkout FETCH_HEAD`). Da rifare a ogni clone nuovo (e nella CI).
  - Nel ramo `funcenter2` per ora solo: wrapper Gradle 9.6.0 e CMake 3.31.1 nell'app di ARMSX2 (non usata dal plugin).
  - Fase 2 scritta: `:funcenter2-api` (IFunCenter2 v1), `:ps2` (NativeApp nostra, Core, Games, EmulatorService,
    SettingsActivity; classi SDL/HttpClient/ContentChdFiles/BiosInfo copiate dal fork in build/generated). Configurazione
    CMake ~15 min la prima volta, poi la compilazione del nucleo.
  - Un'altra sessione stava facendo commit su WeYou.kt: l'estrazione NON tocca WeYou.kt per ora. Strato comune scritto in
    file nuovi (`presentation/emu/`: EmuState, EmuUi con EmuWindow e EmuPauseNotice, EmuControls col pannello) e usato
    da FunCenter2 (`presentation/FunCenter2.kt`); WeYou ci si sposterà dopo (fase 3), e allora spariranno i rami doppi
    `WeYouState`/`EmuState` in PresentationController, GamepadInput, PresentationDesktop, PhoneDesktopActivity.
  - f9ec0da installato e provato dall'utente: tutti i test a posto (BIOS, cartelle, elenco, partita, comandi, salvataggi).
  - 6c5ec8f: 16:9 per gioco (contratto v2, patch widescreen + AspectRatio 16:9, filmati 4:3; pulsante ▭ e F6) e
    driver Turnip importabile nelle impostazioni del plugin (files/drivers, setCustomVulkanDriver a ogni partita).
    APK senza libsavers/libflurry. Installato.
  - 👥 Amici (WeYou e FunCenter2): QR nel riquadro in alto a destra (e sul telefono) e gli amici, dal browser,
    diventano i giocatori liberi. `presentation/emu/EmuGuests.kt` (PartyHost, interfaccia `EmuGuestConsole` che
    implementano EmuState e, per ora a parte, WeYouState), `EmuGuestSeats.kt` (assegnazione, testata: giocatore 1 mai
    agli amici, vince il controller fisico, chi rientra entro un minuto ritrova il suo giocatore), `EmuGuestsUi.kt`,
    pagina `assets/party/emu-pad.html` (Pro Controller / DualShock 2, comandi in binario tipo 5 nella posizione del
    pad Xbox, tradotti con `buttonFor` come i controller). Corretto anche `phoneHasController`: ora segue il giocatore
    scelto nel pannello Comandi, non solo Interno/Esterno. Quando WeYou passa a EmuState: `guestPad = "wiiu"` nel suo
    EmuPadSpec e si tolgono da WeYouState i metodi guest*.
  - f072fed (fase 3 fatta): WeYou su EmuState/EmuWindow/EmuControls (WeYou.kt ~850 righe, guestPad = "wiiu", niente
    più guest* in WeYouState), tolti i rami doppi WeYouState/EmuState nel desktop e WeYouNotificationReceiver.
    Installato (app 2.0.1308): da riprovare WeYou.
  - Rimandati: consumi di FunCenter2 (EnergyRecorder/EnergyStats come WeYou), copertine, icona definitiva
    (ora provvisoria, da fare con tools/icons/icone.mjs dopo un'anteprima), grilletti a pressione, risoluzione interna, CI.
- 1/1/2027 notte (scelte dell'utente: risoluzione per gioco, copertine scaricate per codice, icona scelta da Claude
  dopo l'anteprima, avviso GPL una volta sola). Tutto compilato, NON installato (telefono scollegato), da provare:
  - f0319d0 consumi: CPU del plugin (`FunCenter2.usage()`) in cpu_app, etichetta `app:funcenter2` anche con la finestra
    dietro, valore di partenza 300 mA (stima per la GPU), righe di prima delle 23:00 del 1/1 escluse dalla stima.
  - 2ff808e grilletti analogici: `EmuState.analogTriggers` (solo FunCenter2): premuti da ~5% di corsa, pressione in 32
    gradini fino a `IFunCenter2.button` (range 1..32767 del nucleo; 0 = a fondo). Il pad del telefono e gli Amici
    restano digitali (a fondo).
  - 310a847 risoluzione 1x/2x/3x per gioco (contratto **v3**: `resolution()`/`setResolution()`; pref `scale:<percorso>`
    nel plugin; prima della partita `upscale_multiplier` nel livello base, durante `renderUpscalemultiplier`): F7,
    chip ▦ nella barra, tasto sul pad del telefono. Attenzione: l'auto-tune di ARMSX2, se si accende, può cambiarla.
    Avviso GPL solo alla prima partita.
  - 5ba7958 copertine: `Ps2Covers` (app, non plugin: il plugin resta senza rete) da
    `raw.githubusercontent.com/xlenore/ps2-covers/main/covers/default/<SERIALE>.jpg`, in `files/ps2_covers`, codice
    mancante (`.none`) riprovato dopo 7 giorni; riquadri dell'elenco alti 0,72 (`EmuState.coverAspect`).
  - ed77fc3 icona definitiva (proposta A di quattro, `build/fc2-icone/anteprima.html`): "funcenter2" in
    tools/icons/icone.mjs; `ps2/.../ic_plugin.xml` è una copia, la notifica è la sagoma con i fori.
  - Estensioni FDC: FunCenter2 nelle `<queries>` (lo zip di aggiornamento ne mostra la versione installata).
  - 2/1/2027: l'utente ha provato tutto, ok. Copertine **tolte** (revert di 5ba7958): immagini di terzi scaricate
    dall'app, rischio per il Play Store; non riproporle. Misura in partita (top -H, giocando): thread della CPU
    emulata 24-37% di un core, GS 18-26%, MTVU 11-19%, audio ~10%: ampio margine (CPU del telefono ~80% libera).
    Trovata e corretta una perdita di thread: ogni collegamento creava un servizio nuovo nello stesso processo e i
    suoi due executor restavano vivi (7 "FunCenter2-ctl" dopo qualche partita); ora si chiudono in onDestroy.
  - Dopo: finestra unica, barra a schermo intero su una riga, consumi (sessioni in parte in carica, partita in pausa
    non contata): provati ok. Consumo in partita sul telefono 7-9 mAh/min (~500 mA), CPU del plugin 36-74 s/min.
  - CI (scelta dell'utente: patch nel repo, non fork pubblici): `ps2/patches/sorgente.env` (ARMSX2 962e9eb, nessuna
    patch) + `shaderc-deps.txt`; `tools/ci/sorgenti-emulatori.sh`; job `emulatori` in build-apk.yml (anche WeYou).
  - Da fare (vecchio): misura delle prestazioni in partita (top -H sul plugin mentre l'utente gioca); CI del plugin (serve il
    fork di ARMSX2 pubblicato, le tre dipendenze di shaderc e ~30 min di nativo: da decidere con l'utente).
