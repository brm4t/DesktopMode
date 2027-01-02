# Da sapere: app + plugin "Estensioni" (preparazione al Play Store)

Data: 30/12/2026. Tutto compilato e con i test unitari passati, ma **non ancora provato sul telefono**
(l'utente era via). Va provato seguendo la lista in fondo.

## In breve

Ora ci sono due APK:

| APK | Pacchetto | Cosa contiene | Dove va |
|---|---|---|---|
| **App** (Forced Desktop Caster) | `it.brm4t.desktopmode` | tutto il desktop, come prima | Play Store (e GitHub) |
| **Estensioni FDC** (plugin) | `it.brm4t.desktopmode.extensions` | accessibilità (cursore nelle app esterne), accesso a tutti i file, icona Android Auto, installazione di APK | solo fuori dal Play |

Nella Release di GitHub c'è un file in più: `DesktopMode-estensioni-build-N.apk`.
In locale: `extensions\build\outputs\apk\release\extensions-release.apk`.

L'app **non scarica e non installa il plugin** e non ha link verso GitHub (regole del Play). Senza plugin,
le funzioni che dipendono da lui **non compaiono**: niente icona File, niente sezione Android Auto in ⚙,
niente invito ad attivare l'accessibilità.

App e plugin si parlano tramite il modulo `:extensions-api`, protetto da un permesso **signature**
(`it.brm4t.desktopmode.permission.EXTENSIONS`): funziona solo se i due APK hanno **la stessa firma**.

## Aggiornare app e plugin da un solo zip

- **Creare lo zip**: `.\gradlew.bat aggiornamentoZip` →
  `build\aggiornamento\DesktopMode-aggiornamento-build-N.zip` (app, Estensioni, Sunflower, orologio). La CI lo
  mette in ogni Release e, per gli altri branch, negli Artifacts del run.
- **Usarlo sul telefono**: ⚙ → **Aggiornamento** → *Aggiorna da zip…*, oppure dalla schermata di Estensioni FDC.
  Si vede versione installata e nuova di ogni parte, si sceglie cosa installare e parte tutto in fila; Estensioni
  FDC è l'ultima, perché aggiornandosi chiude la schermata.
- **La prima volta** il plugin con questa funzione va installato a mano. Android chiede anche di consentire
  l'installazione di app a Estensioni FDC, e una conferma per ogni APK. Dalla volta dopo, da Android 12, le
  conferme possono sparire (HyperOS potrebbe chiederle lo stesso: da verificare).
- L'APK dell'orologio è nello zip ma sul telefono non si installa mai (ha lo stesso pacchetto dell'app).
- **WeYou e FunCenter2** (emulatori Wii U e PS2): dal 2/1/2027 anche la CI li compila (job `emulatori`, sorgente
  scaricato al commit fissato + patch di `wiiu/patches`, `ps2/patches`) e sono nelle Release e nei loro zip.
  Sul PC servono i sorgenti accanto al repo (`../WeYou-cemu`, `../FunCenter2-armsx2`).
  Perché Estensioni FDC mostri la versione installata di un plugin, il suo pacchetto va nelle `<queries>` del suo
  manifest (FunCenter2 aggiunto il 1/1/2027: col plugin Estensioni vecchio risulta "non installato").
- **Play Store**: vieta alle sue app di aggiornarsi da sole. Per questo installa il plugin, e la voce in ⚙ non
  compare senza plugin. Se l'app è stata installata dal Play, dallo zip si aggiornano **solo i plugin**: l'app è
  mostrata ma non si può scegliere. Il testo della voce resta però nel codice dell'app.
- **App dal Play e plugin da zip**: se cambia `ExtensionsApi.VERSION`, plugin nuovo e app vecchia non si parlano.
  In quel caso pubblicare prima l'app sul Play e poi aggiornare i plugin.
- Log: `adb logcat -d -s FdcExtUpdate`

## Cosa cambia per le installazioni già presenti

Aggiornando l'app sopra quella attuale (stessa firma, numero di build più alto: si installa sopra senza
disinstallare):

1. **Accessibilità**: il servizio "Forced Desktop Caster – cursore" **sparisce**, perché non esiste più
   nell'app. Per il cursore e i clic nelle **app esterne** bisogna installare il plugin e attivare
   l'accessibilità **"Estensioni FDC – cursore nelle app"**.
   - Su Android 13 e successivi, per un APK installato a mano va prima consentito "Impostazioni con
     restrizioni" (menu ⋮ nella pagina Info app del plugin).
   - In alternativa, con Shizuku: Impostazioni → Funzioni avanzate → **Concedi tutto con Shizuku**, che ora
     dà i permessi anche al plugin e ne accende l'accessibilità.
   - La riattivazione automatica dell'accessibilità (WRITE_SECURE_SETTINGS) resta, ma ora riaccende quella
     del plugin.
2. **Gestore file**: "Accesso a tutti i file" non è più dell'app. Va dato **al plugin**. Senza plugin
   l'icona **File** sparisce dal menu Start e dal desktop. Con il plugin ma senza permesso, File mostra il
   pulsante "Concedi accesso", che apre la pagina del plugin.
   - Foto, Lettore video/audio, PDF e Archivio leggono i file tramite il plugin. Senza plugin si aprono
     comunque i **file creati dall'app** (download del browser, note, backup).
   - Il blocco note salva le note nuove in Documenti anche senza plugin. Per modificare file non creati
     dall'app serve il plugin.
   - Caricare un file in un sito (pulsante "scegli file" di FireBrowser): senza plugin si vedono solo i
     file dell'app (es. Download), con il plugin tutta la memoria.
   - L'accesso a tutti i file già concesso all'app non serve più: si può lasciare, Android lo toglie da solo
     perché il permesso non è più nel manifest.
3. **Installare APK** da File: senza Shizuku apre l'installer il plugin. La prima volta Android chiede di
   consentire "Installa app sconosciute" **al plugin**. Con Shizuku si installa come prima, senza conferme.
4. **Android Auto**: l'icona "Desktop Auto" dell'app **sparisce**. Ora è del plugin, che è l'app "gioco"
   per Android Auto: l'app non lo è più. Si riaccende da ⚙ → **Android Auto** (sezione visibile solo con il
   plugin) o dalla schermata del plugin. Poi va scollegata e ricollegata l'auto. Il desktop sull'auto lo
   disegna sempre l'app: il plugin le passa solo lo schermo dell'auto e i tocchi.
5. **Touchpad sopra le altre app** (quello piccolo sul telefono quando esci dall'app col monitor collegato):
   prima lo disegnava il servizio di accessibilità, ora è una finestra "sopra le altre app".
   - Serve il permesso **"Mostra sopra altre app"** per l'app: ⚙ → Touchpad sopra le altre app → *Consenti*,
     oppure Funzioni avanzate → Concedi tutto con Shizuku.
   - **Novità**: funziona anche **senza plugin**.
6. **Taskbar sopra le app esterne** (modalità App esterne con l'accessibilità del plugin): anche lei ora è
   una finestra "sopra le altre app" dell'app e richiede lo stesso permesso. Senza quel permesso il cursore e
   i clic funzionano lo stesso, ma la taskbar sopra le app non c'è: resta il desktop con le icone.
7. **Notifica "Desktop attivo sul monitor"**: è uguale, ma il servizio ora è di tipo `specialUse` (prima
   `mediaPlayback`). Il Play accetta `mediaPlayback` solo per chi riproduce davvero audio o video. Se HyperOS
   chiudesse il browser in background più di prima, è da qui che bisogna partire.
8. **Finestre salvate** (Foto, Lettore, PDF, Archivio, cartella di File) si riaprono come prima se il plugin
   c'è. Senza plugin si riaprono solo quelle su file dell'app.

## Cosa provare (log utili)

Installare **entrambi** (prima l'app, poi il plugin):
```
adb install -r app\build\outputs\apk\release\app-release.apk
adb install -r extensions\build\outputs\apk\release\extensions-release.apk
```
Log: `adb logcat -d -s FdcExtensions ExternalAppsDriver FdcExtCursor FdcExtCar FDC-Car CarDisplay`

1. **Senza plugin** (o prima di installarlo): l'app parte. Nel menu Start non c'è File e non c'è la sezione
   Android Auto in ⚙. Download del browser, note e backup funzionano.
2. **Icona del plugin "Estensioni FDC"**: la schermata mostra lo stato. Concedere "Accesso a tutti i file".
   Su HyperOS consentire anche l'avvio automatico.
3. **File** sul monitor: compare nel menu Start; navigazione, chiavetta USB, ordinamento.
4. Aprire una foto (◀ ▶ fra le foto della cartella), un video, un mp3, un PDF.
5. Archivio: aprire uno zip, aprirne un file, "Estrai tutto", "Comprimi in .zip" (tasto destro su un file).
6. Aprire un `.apk` da File: si apre l'installer (la prima volta il permesso per il plugin).
7. FireBrowser: caricare un file in un sito (es. un'immagine).
8. Riavviare l'app con finestre di Foto/PDF aperte: si riaprono.
9. **Touchpad sopra le altre app**: concedere "Mostra sopra altre app", uscire dall'app col monitor collegato.
10. **App esterne** (dove funzionano, es. Miracast o un altro telefono): accessibilità del plugin accesa.
    Controllare cursore sopra le app, clic, trascinamenti, Indietro, taskbar, scrittura nei campi dal telefono.
11. **Android Auto** (DHU): accendere l'icona da ⚙ → Android Auto, aprire "Desktop Auto" dall'auto. Deve
    aprirsi il desktop sull'auto e i tocchi devono funzionare.

## Rischi e punti deboli noti

- **Mai provato sul telefono.** Le parti più delicate sono il cursore delle app esterne (ora immagine
  disegnata dall'app e spostata dal plugin) e Android Auto (superficie passata da un'app all'altra).
- **HyperOS e "avvio associato"**: se l'app non riesce ad avviare il plugin (File dice che manca il permesso
  anche dopo averlo dato), consentire l'avvio automatico al plugin.
- **Archivi zip**: ora si leggono "a flusso" (ZipInputStream) invece che con ZipFile, perché il file lo legge
  il plugin. Pochi zip particolari potrebbero non aprirsi. L'elenco di uno zip molto grande è più lento
  (va letto tutto).
- **File grandi da caricare nei siti**: senza plugin non serve nulla; con il plugin si copia prima il file
  nella cache dell'app.
- Il plugin ha target SDK 36 (come Sunflower), l'app 37.

## Per arrivare al Play Store (cosa manca)

1. **Play App Signing con la NOSTRA chiave** (quella in `keystore/`): al primo caricamento scegliere di
   caricare la propria chiave, non farla generare a Google. Altrimenti la firma dell'app del Play cambia e il
   permesso signature con il plugin e con Sunflower non funziona più.
2. Pacchetto per il Play: `.\gradlew.bat :app:bundleRelease` (AAB).
3. **Privacy policy** (obbligatoria: notifiche, posizione/fotocamera/microfono per i siti, rete locale),
   modulo **Sicurezza dei dati**, classificazione dei contenuti (ci sono giochi).
4. **Dichiarazione del servizio in primo piano `specialUse`** nella Play Console, con un breve video.
5. Account sviluppatore personale nuovo: **test chiuso con almeno 12 tester per 14 giorni** prima della
   produzione.
6. Restano nell'app, da valutare in revisione: `SYSTEM_ALERT_WINDOW` (touchpad e taskbar),
   `WRITE_SECURE_SETTINGS` (concesso solo via adb/Shizuku), Shizuku, `QUERY` delle app con launcher.
7. Nella scheda dello Store non nominare il plugin né fare link verso dove scaricarlo.
