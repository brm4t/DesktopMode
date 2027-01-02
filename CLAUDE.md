# DesktopMode (Forced Desktop Caster)

App Android che trasforma il telefono in un PC: con uno o due monitor collegati (cavo/hub o Miracast) mostra
sul monitor un desktop con finestre, browser, file, giochi, e il telefono diventa trackpad + tastiera.
Pacchetto `it.brm4t.desktopmode`, Kotlin + Jetpack Compose, minSdk 29, target 37, GeckoView (solo arm64),
Shizuku opzionale, KDE Connect integrato. ~30k righe.

## Regole di lavoro (importanti)

- **Lingua:** commenti nel codice, testi dell'interfaccia, messaggi di commit e risposte all'utente in **italiano**.
  Commenti che spiegano il *perché* (il codice ne è pieno: mantenerne lo stile).
- **Deploy dopo ogni modifica, sempre in RELEASE** (mai il "Run"/deploy dell'IDE, che installa la debug TEST_ONLY):
  1. **commit prima**. Ogni APK ha la **sua versione** (`build.gradle.kts` della radice): `versionCode` =
     1000 + commit che toccano le sue cartelle, le librerie che usa e i file di build comuni; `versionName` =
     `2.0.<code> (<sha>)`. Una modifica al solo plugin non cambia l'app (e non la fa ricompilare).
     Se un modulo usa una cartella nuova va aggiunta in `modulePaths`. Il numero non deve mai scendere:
     niente riunire/riscrivere commit già pubblicati. Il numero globale (106 + commit) resta solo nel nome
     dello zip e delle Release;
  2. `.\gradlew.bat :app:assembleRelease --console=plain` (in background, ~1 min);
  3. `adb install -r app\build\outputs\apk\release\app-release.apk` (niente copia dell'APK in Download).
     Se si tocca il plugin Estensioni: anche `:extensions:assembleRelease` e
     `adb install -r extensions\build\outputs\apk\release\extensions-release.apk`.
  In alternativa, tutto insieme: `.\gradlew.bat aggiornamentoZip` → zip in `build\aggiornamento\`, da scegliere sul
  telefono in ⚙ → Aggiornamento (lo installa il plugin: `UpdateActivity`, parte pura e testata in `UpdateZip`;
  le app non cambiate risultano "già installata" e si saltano).
  Debug e release hanno la stessa firma (`keystore/`). Push su `main` solo quando l'utente conferma che va:
  la CI (`.github/workflows/build-apk.yml`) ricompila solo le app cambiate (le altre le riprende uguali dalle
  ultime Release, confrontando `build/versioni.txt`) e pubblica la Release "Build N" con tutti gli APK.
- **Commit con accenti da PowerShell:** usare `git commit -F file.txt` (file UTF-8); `-m` rovina le lettere accentate.
- **Comandi shell/adb:** un antivirus aziendale segnala alcuni comandi. NON usare `adb shell input` (tap/swipe/keyevent),
  `uiautomator`, `run-as`, `screencap`, né script lunghi con sleep/variabili/if. OK: comandi brevi in sola lettura
  (`adb devices`, `adb logcat -d ...`, `adb shell dumpsys ...`, `pidof`) e le build gradle.
- **Test dell'interfaccia li fa l'utente** sul telefono: installare, dire cosa provare, poi leggere il log.
- **Test unitari** (logica pura, sul PC, pochi secondi): `.\gradlew.bat :app:testDebugUnitTest --console=plain`,
  in `app/src/test/`. Lanciarli prima del commit quando si tocca codice coperto (WordEngine, SnapZone, KdeCert,
  WebShareAuth, DesktopBackup, Zips, mappa di Tondino). Niente Robolectric: le classi Android non vanno chiamate;
  per testare una funzione si stacca la parte pura (`internal`), come `DesktopBackup.isAllowedFile`.
- **Diagnosi:** log temporanei con tag `FDC-...` (es. `FDC-Kbd`), da togliere prima del commit finale.
- Lavorare un problema alla volta; per lavori grossi proporre prima il piano.

## Dispositivo di test

Xiaomi con HyperOS (Android 16/17), hub USB-C con due monitor esterni indipendenti (identificarli per `uniqueId`,
non per displayId che cambia a ogni collegamento). Tastiera Bluetooth + mouse 2.4G, SwiftKey come tastiera di sistema.

**Limiti di HyperOS (non riproporre soluzioni):**
- Modalità "External Apps" (app vere sul monitor) non va via cavo: Xiaomi blocca gli intent. Si usa **Internal Apps**
  (`CastMode.PRESENTATION`): tutto il desktop è disegnato dall'app.
- Con Shizuku: niente `am start --display`, niente spegnimento vero dello schermo, niente cambio Hz,
  niente `pm disable-user`/`pm uninstall --user 0` di app di sistema. Mai `wm size reset -d <id>`.
- Il **tasto Win fisico premuto da solo non arriva alle app** (lo consuma il sistema): Start = Ctrl+Esc.

## Mappa del codice (`app/src/main/java/it/brm4t/desktopmode/`)

- **Activity:** `MainActivity` (telefono: launcher, o trackpad quando c'è un monitor; focus sink, tasti fisici),
  `PhoneDesktopActivity` (plancia sul telefono), `DesktopActivity` (External Apps), `ShareReceiverActivity`.
- **desktop/**: `DesktopSession` (stato condiviso + TUTTE le preferenze), `CursorController` (+ backend di input),
  `ExternalMouse` (cattura del mouse, stack di viste), `GamepadInput`, `MediaKeys`/`MediaHub`, `ScreenLayout`,
  `DisplaySettings`, notifiche, `PresentationHost` (interfaccia plancia, `ZoomShortcuts`).
- **presentation/** (Internal Apps): `PresentationController` (finestre, app interne `APP_*`, `windowKey` per
  Alt+Tab/Win+frecce/Esc/Ctrl+Esc), `PresentationDesktop` (plancia e `when(appId)` → composable), `WindowLayouts`,
  app interne: `FireBrowser*` (GeckoView), `FilesApp`, `NotesApp`, `PdfViewer`, `ArchiveApp`, `ViewerApps`,
  `Tondino*` e `Kart*` = Curva (giochi, `InternalGame`), `BrowserGamePad`/`BrowserPadUi` (modalità gioco), `NavPad`,
  `ScreensApp` (impostazioni), `TerminalApp`, `MiniApps`/`MiniAppBridge` (mini-app HTML su 127.0.0.1).
- **ui/**: `TrackpadScreen` (schermata del telefono col monitor), `DirectKeyboard` (`DirectInputView`: scrittura nei
  campi del monitor), `PcKeyboard` (tastiera PC integrata), `NotificationsUi`, `PhoneLauncherScreen`, `KdeUi`.
- **kde/**: `KdeCore` (protocollo KDE Connect), `KdeConnect` (mouse, tastiera, MPRIS verso il PC).
- **car/** (Android Auto): `CarDisplay` (Surface dell'auto → schermo virtuale "Android Auto" che MainActivity
  tratta come monitor), `CarHostService` (riceve Surface e tocchi dal plugin). Nel plugin (:extensions):
  `CarDesktopActivity` (superficie sull'auto), `CarEntryActivity` (icona "Desktop Auto" = alias `.CarLauncher` con
  LAUNCHER+CAR_LAUNCHER: dall'auto apre CarDesktopActivity, dal telefono le impostazioni di Android Auto; spenta di
  default, si accende da ⚙ → Android Auto); è il plugin a essere `isGame`, l'app no.
  Come navigatore (Car App Library) Android Auto non la mostra.
- **shizuku/**: `ShizukuShell` + `ShellService` (uid 2000; se cambia aumentare `SERVICE_VERSION`), `AdvancedFeatures`.
- **plugin/** (app) + moduli **:extensions-api** e **:extensions** (APK "Estensioni FDC", fuori dal Play):
  l'app per il Play non ha accessibilità, "tutti i file", installer APK né isGame/Android Auto: li ha il plugin
  (permesso signature `…permission.EXTENSIONS`, contratto `IExtensions`/`ICarHost`, alzare `ExtensionsApi.VERSION`
  se cambia). `Extensions` = collegamento e stato; `ExternalAppsDriver` = logica delle app esterne (ex servizio di
  accessibilità; il plugin esegue gesti, finestre, campi e cursore); `PluginFs` = file della memoria via provider
  del plugin (senza plugin solo i file dell'app). File si vede solo col plugin. Android Auto: activity del plugin
  sull'auto → Surface a `car/CarHostService` → `CarDisplay`. Touchpad sopra le app e taskbar delle app esterne =
  finestre "sopra le altre app" (SYSTEM_ALERT_WINDOW). Dettagli e cosa cambia per chi aggiorna: `dasapere.md`.
- **WeYou** (emulatore Wii U, Cemu): modulo **:wiiu** (APK `it.brm4t.desktopmode.weyou`, MPL-2.0) + contratto
  **:weyou-api** (`IWeYou`, alzare `WeYouApi.VERSION` se cambia). Il sorgente di Cemu NON è nel repo: cartella
  `../WeYou-cemu` (ramo `weyou` del port di SSimco; `weyou.cemu` in local.properties per cambiarla); senza quella
  cartella `:wiiu` non c'è. **CI:** `tools/ci/sorgenti-emulatori.sh` scarica Cemu al commit di
  `wiiu/patches/sorgente.env` e applica `wiiu/patches/*.patch` (= i commit del ramo `weyou`). **Dopo ogni commit nel
  ramo weyou rigenerare le patch** (`git -C ..\WeYou-cemu format-patch --zero-commit --no-signature -o
  <repo>\wiiu\patches <COMMIT>..weyou`, dopo aver tolto le vecchie) e committarle; aggiornandosi a un Cemu nuovo,
  rebase del ramo e nuovo COMMIT in sorgente.env. La parte nativa la compila Gradle con CMake+vcpkg (la prima volta ~1 ora;
  su Windows niente Visual Studio grazie al triplet host `x64-mingw-nocc` del ramo). Una partita per processo: a
  fine partita il plugin chiude il processo e l'app si ricollega. App: `presentation/WeYou.kt` (`WeYouState`,
  finestra con elenco giochi e TV, GamePad sul telefono come comandi del gioco), `WeYouControls.kt` (pannello
  🎮 Comandi), `APP_WEYOU`. Plugin: `EmulatorService` (Surface, comandi, vibrazione), `SettingsActivity`
  (cartelle dei giochi, keys.txt, barriere accurate, driver GPU), `CustomDrivers` (zip Turnip).
  Deploy: `.\gradlew.bat :wiiu:assembleRelease` e `adb install -r wiiu\build\outputs\apk\release\wiiu-release.apk`
  (cambiando `IWeYou` alzare `WeYouApi.VERSION` e installare plugin E app). Log di Cemu:
  `adb shell cat /sdcard/Android/data/it.brm4t.desktopmode.weyou/files/log.txt`.
  Build della parte nativa su Windows: llvm-mingw va in `../WeYou-cemu/dependencies/` (CMake non riesce a
  scaricarlo per il proxy: farlo a mano); non cambiare il triplet `x64-mingw-nocc` (perderebbe la cache vcpkg).
  Cemu tiene settings.xml in memoria: dopo ogni modifica `NativeSettings.saveSettings()`.
- **FunCenter2** (giochi PS2, ARMSX2): modulo **:ps2** (APK `it.brm4t.desktopmode.funcenter2`, GPL-3.0) + contratto
  **:funcenter2-api** (`IFunCenter2`, alzare `FunCenter2Api.VERSION` se cambia e installare plugin E app). Sorgente
  di ARMSX2 fuori dal repo: `../FunCenter2-armsx2` ramo `funcenter2` (`funcenter2.armsx2` in local.properties);
  senza, `:ps2` non c'è. CI: ARMSX2 al commit di `ps2/patches/sorgente.env` (nessuna patch) + le dipendenze di
  shaderc di `ps2/patches/shaderc-deps.txt`. Nella CI i due emulatori hanno il job `emulatori` (in parallelo,
  ricompilati solo se cambiano: la prima volta Cemu anche 1-2 ore), e finiscono nella Release e nello zip. Piano, sequenza di avvio del nucleo e diario: `funcenter2.md`. Nome mai
  "PlayStation"/"PS2", niente simboli dei tasti della console. A differenza di Cemu, più partite nello stesso processo.
  WeYou e FunCenter2 condividono `presentation/emu/` (`EmuState`, `EmuWindow`, `EmuControls` + pannello Comandi,
  `EmuPauseNotice`, `EmuGuests` = 👥 Amici); in `FunCenter2.kt` solo le differenze (DualShock 2, F1/F2/F3 salvataggi,
  F6 16:9, F7 risoluzione, grilletti analogici). Niente copertine scaricate (tolte per il Play Store). Plugin: `EmulatorService`, `Core`, `Games`,
  `SettingsActivity` (BIOS, cartelle, Turnip), `NativeApp.java` nostra (solo i metodi che usiamo: aggiungerli lì).
  Deploy: `.\gradlew.bat :ps2:assembleRelease` (nativo in cache, la prima volta ~30 min) e
  `adb install -r ps2\build\outputs\apk\release\ps2-release.apk`. Log: tag `FunCenter2`.

**Aggiungere un'app interna:** costante `APP_X` in `PresentationController` → voce in `builtInApps` (o
`viewerApps`) con icona `R.drawable.ic_app_*` → ramo nel `when` di `PresentationDesktop` → stato `XState` in
`InternalWindow.state`; per ricevere testo implementare `TextTarget`; i giochi implementano `InternalGame`.

## Trappole note

- **Tastiera fisica e SwiftKey:** SwiftKey si prende tasti (Canc, lettere, Esc) nella sua fase anche senza campo.
  Per questo: `DirectInputView` senza tastiera di Android non dà InputConnection e intercetta in `onKeyPreIme`;
  la focus sink ha `FLAG_ALT_FOCUSABLE_IM` e usa `KeyCatcherView.onKeyPreIme`.
- Tastiere BT che si dichiarano anche gamepad: `GamepadInput.isGamepad` scarta i dispositivi con tasti alfabetici.
- **GeckoView + TextureView:** GeckoView 162 ricrea la Surface a ogni fotogramma; `skipPerFrameSurfaces()` in
  `FireBrowserApp` lo evita. Verificare se si aggiorna GeckoView. La TextureView serve (finestre sovrapposte).
- Log utili: `MiuiInputKeyEventLog` = tasto visto dal sistema; `MIUIInput [KeyEvent] ViewRootImpl` = tasto
  consegnato alla nostra finestra.
