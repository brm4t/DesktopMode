package it.brm4t.desktopmode.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.hardware.display.DisplayManager
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.translate
import it.brm4t.desktopmode.desktop.DisplaySettings
import it.brm4t.desktopmode.desktop.PointerShapes
import it.brm4t.desktopmode.ui.drawPointerShape
import it.brm4t.desktopmode.desktop.ScreenChoice
import kotlin.math.roundToInt
import it.brm4t.desktopmode.desktop.ScreenLayout
import it.brm4t.desktopmode.desktop.ScreenSide
import it.brm4t.desktopmode.shizuku.ResolutionControl
import it.brm4t.desktopmode.shizuku.ShizukuShell
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

private val Accent: Color get() = it.brm4t.desktopmode.ui.theme.Fdc.accentFill
private val ChipOff = Color(0xFF2E3138)
private val Muted = Color(0xFFB0B4BC)

/** Pagine delle Impostazioni (schede in alto, come in Attività). */
private val SETTINGS_TABS = listOf("Schermi", "Desktop", "Puntatore", "Assistente", "Avanzate")

/**
 * App "Impostazioni", in pagine: Schermi (disposizione dei monitor, risoluzione, pagine web),
 * Desktop (icone, sfondo, widget, barre, notifiche), Puntatore, Assistente e Avanzate.
 */
@Composable
fun ScreensApp(window: InternalWindow, controller: PresentationController) {
    SideEffect { window.title = "Impostazioni" }
    // Pagina scelta: resta finché la finestra è aperta.
    var tab by remember { mutableIntStateOf(0) }
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxSize().background(it.brm4t.desktopmode.ui.theme.Fdc.Bg),
    ) {
        // Finestra stretta (telefono in verticale, finestra affiancata): margini più piccoli.
        val compact = maxWidth < 560.dp
        Column(Modifier.fillMaxSize()) {
            TabBar(tab, compact, SETTINGS_TABS) { tab = it }
            // Ogni pagina ha il suo scorrimento: cambiando pagina si riparte dall'alto.
            androidx.compose.runtime.key(tab) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(if (compact) 10.dp else 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (tab) {
                        0 -> ScreensPage(controller)
                        1 -> DesktopPage(controller)
                        2 -> PointerSettings()
                        3 -> AssistantPage(controller)
                        else -> AdvancedPage()
                    }
                }
            }
        }
    }
}

/** Pagina Schermi: mappa e disposizione dei monitor, dove si aprono le app, risoluzione, pagine web. */
@Composable
private fun ScreensPage(controller: PresentationController) {
    val first = controller.primaryScreen
    val second = controller.secondaryScreen
    if (second == null) {
        Text(
            "Un solo monitor collegato.",
            color = Muted,
            fontSize = 14.sp,
        )
    }

    // Mini mappa: il 2 attaccato al lato scelto dell'1.
    if (first != null) {
        Box(Modifier.fillMaxWidth().height(170.dp), contentAlignment = Alignment.Center) {
            val side = ScreenLayout.secondSide
            val one: @Composable () -> Unit = { MonitorBox(1, first.size.width, first.size.height, active = true) }
            val two: @Composable () -> Unit = {
                if (second != null) MonitorBox(2, second.size.width, second.size.height, active = false)
            }
            when (side) {
                ScreenSide.LEFT -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { two(); one() }
                ScreenSide.RIGHT -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { one(); two() }
                ScreenSide.TOP -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { two(); one() }
                ScreenSide.BOTTOM -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { one(); two() }
            }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsChip("Identifica schermi", selected = false) { controller.identifyScreens() }
        if (second != null) {
            SettingsChip("Scambia 1 e 2", selected = false) {
                ScreenLayout.setPrimary(second.key)
                controller.identifyScreens()
            }
        }
    }

    // Scelte che contano solo con due monitor: con uno solo non avrebbero effetto e confondono.
    if (second != null) {
        SettingsSection("Lo schermo 2 si trova") {
            SettingsChip("A sinistra", ScreenLayout.secondSide == ScreenSide.LEFT) { ScreenLayout.updateSecondSide(ScreenSide.LEFT) }
            SettingsChip("A destra", ScreenLayout.secondSide == ScreenSide.RIGHT) { ScreenLayout.updateSecondSide(ScreenSide.RIGHT) }
            SettingsChip("Sopra", ScreenLayout.secondSide == ScreenSide.TOP) { ScreenLayout.updateSecondSide(ScreenSide.TOP) }
            SettingsChip("Sotto", ScreenLayout.secondSide == ScreenSide.BOTTOM) { ScreenLayout.updateSecondSide(ScreenSide.BOTTOM) }
        }

        SettingsSection("Le app nuove si aprono") {
            SettingsChip("Dove c'è il cursore", ScreenLayout.openOnCursor) { ScreenLayout.updateOpenOnCursor(true) }
            SettingsChip("Sempre sull'1", !ScreenLayout.openOnCursor) { ScreenLayout.updateOpenOnCursor(false) }
        }

        SettingsSection("Barra delle applicazioni") {
            SettingsChip("Su entrambi", ScreenLayout.taskbarOnBoth) { ScreenLayout.updateTaskbarOnBoth(true) }
            SettingsChip("Solo sull'1", !ScreenLayout.taskbarOnBoth) { ScreenLayout.updateTaskbarOnBoth(false) }
        }
    }

    // Risoluzione e dimensione dell'interfaccia di ogni monitor.
    listOfNotNull(first, second).forEach { screen ->
        MonitorSettings(screen, controller.screenNumber(screen.key), showNumber = second != null)
    }

    BrowserDensitySettings(controller)
}

/** Pagina Desktop: aspetto, icone, sfondo, widget, barra in basso e notifiche. */
@Composable
private fun DesktopPage(controller: PresentationController) {
    val second = controller.secondaryScreen

    AppearanceSettings()

    // Su quale schermo: solo con due monitor (con uno le icone stanno comunque lì).
    if (second != null) {
        SettingsSection("Icone del desktop") {
            SettingsChip("Schermo 1", ScreenLayout.iconsOn == ScreenChoice.FIRST) { ScreenLayout.updateIconsOn(ScreenChoice.FIRST) }
            SettingsChip("Schermo 2", ScreenLayout.iconsOn == ScreenChoice.SECOND) { ScreenLayout.updateIconsOn(ScreenChoice.SECOND) }
            SettingsChip("Entrambi", ScreenLayout.iconsOn == ScreenChoice.BOTH) { ScreenLayout.updateIconsOn(ScreenChoice.BOTH) }
        }
    }

    SettingsSection("Aprire le icone del desktop") {
        SettingsChip("Un clic apre", !ScreenLayout.iconDoubleClick) { ScreenLayout.updateIconDoubleClick(false) }
        SettingsChip("Un clic seleziona, doppio clic apre", ScreenLayout.iconDoubleClick) { ScreenLayout.updateIconDoubleClick(true) }
    }

    // Lo sfondo si sceglie aprendo una foto (File → Foto → "Usa come sfondo").
    SettingsSection(if (DesktopWallpaper.image == null) "Sfondo (scegli una foto in File → Foto)" else "Sfondo") {
        if (DesktopWallpaper.image != null) {
            val context = LocalContext.current
            if (second != null) {
                SettingsChip("Schermo 1", ScreenLayout.wallpaperOn == ScreenChoice.FIRST) { ScreenLayout.updateWallpaperOn(ScreenChoice.FIRST) }
                SettingsChip("Schermo 2", ScreenLayout.wallpaperOn == ScreenChoice.SECOND) { ScreenLayout.updateWallpaperOn(ScreenChoice.SECOND) }
                SettingsChip("Entrambi", ScreenLayout.wallpaperOn == ScreenChoice.BOTH) { ScreenLayout.updateWallpaperOn(ScreenChoice.BOTH) }
            }
            SettingsChip("Rimuovi la foto", selected = false) { DesktopWallpaper.clear(context) }
        } else {
            SettingsChip("Apri le foto", selected = false) {
                val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES)
                controller.open(APP_FILES, FilesState().apply { if (dir.isDirectory) this.dir = dir })
            }
        }
    }

    if (ScreenLayout.iconOrder.isNotEmpty()) {
        SettingsSection("Ordine delle icone (tasto destro su un'icona per spostarla)") {
            SettingsChip("Ripristina ordine", selected = false) { ScreenLayout.updateIconOrder(emptyList()) }
        }
    }

    // Popup delle notifiche in arrivo e notifica di prova (pulsanti + risposta rapida).
    SettingsSection("Notifiche") {
        val context = LocalContext.current
        SettingsChip("Popup per 3 s", ScreenLayout.notificationPopups) { ScreenLayout.updateNotificationPopups(true) }
        SettingsChip("Non disturbare", !ScreenLayout.notificationPopups) { ScreenLayout.updateNotificationPopups(false) }
        SettingsChip("Invia notifica di prova", selected = false) { TestNotification.send(context) }
    }

    if (second != null) {
        SettingsSection("Widget") {
            SettingsChip("Schermo 1", ScreenLayout.widgetsOn == ScreenChoice.FIRST) { ScreenLayout.updateWidgetsOn(ScreenChoice.FIRST) }
            SettingsChip("Schermo 2", ScreenLayout.widgetsOn == ScreenChoice.SECOND) { ScreenLayout.updateWidgetsOn(ScreenChoice.SECOND) }
        }
    }

    SettingsSection("Barra in basso") {
        SettingsChip("Si nasconde", !ScreenLayout.taskbarLocked) { ScreenLayout.updateTaskbarLocked(false) }
        SettingsChip("Sempre visibile", ScreenLayout.taskbarLocked) { ScreenLayout.updateTaskbarLocked(true) }
    }

    // Chi non usa un PC a distanza può togliere l'icona dal menu Start e dal desktop.
    SettingsSection("Remote Desktop (usa Chrome Remote Desktop) nel menu Start") {
        SettingsChip("Mostra", ScreenLayout.remotePcShown) { ScreenLayout.updateRemotePcShown(true) }
        SettingsChip("Nascondi", !ScreenLayout.remotePcShown) { ScreenLayout.updateRemotePcShown(false) }
    }
}

/**
 * Aspetto del desktop, le stesse scelte del ⚙ del telefono (prima solo lì: sul monitor chi cercava il
 * colore d'accento non lo trovava). Usa le stesse funzioni di DisplaySettings, quindi i due posti
 * restano sempre uguali.
 */
@Composable
private fun AppearanceSettings() {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(it.brm4t.desktopmode.ui.theme.Fdc.Surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Aspetto", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text("Colore d'accento", color = Color(0xFFD5D8DE), fontSize = 13.sp)
        Box(Modifier.widthIn(max = 420.dp)) { it.brm4t.desktopmode.ui.AccentPicker() }
        Text("Sfondo predefinito", color = Color(0xFFD5D8DE), fontSize = 13.sp)
        // Larghezza massima: le anteprime sono pensate per il dialogo del telefono.
        Box(Modifier.widthIn(max = 520.dp)) { it.brm4t.desktopmode.ui.WallpaperPicker() }
        SettingsSubsection("Effetto vetro (taskbar e menu)") {
            SettingsChip("Vetro smerigliato", DisplaySettings.desktopGlass) { DisplaySettings.chooseDesktopGlass(true) }
            SettingsChip("Tinta unita", !DisplaySettings.desktopGlass) { DisplaySettings.chooseDesktopGlass(false) }
        }
        if (DisplaySettings.glassOnDesktop) {
            SettingsSubsection("Barre del titolo delle finestre") {
                SettingsChip("Sfondo sfocato", DisplaySettings.micaOn) { DisplaySettings.chooseMicaOn(true) }
                SettingsChip("Tinta unita", !DisplaySettings.micaOn) { DisplaySettings.chooseMicaOn(false) }
            }
        }
        SettingsSubsection("Stile delle icone") {
            DisplaySettings.IconStyle.entries.forEach { s ->
                SettingsChip(s.label, DisplaySettings.iconStyle == s) { DisplaySettings.chooseIconStyle(s) }
            }
        }
        SettingsSubsection("Icone della taskbar") {
            SettingsChip("A sinistra", !DisplaySettings.taskbarCentered) { DisplaySettings.chooseTaskbarCentered(false) }
            SettingsChip("Al centro", DisplaySettings.taskbarCentered) { DisplaySettings.chooseTaskbarCentered(true) }
        }
        SettingsSubsection("Animazioni di finestre e menu") {
            SettingsChip("Sì", DisplaySettings.animations) { DisplaySettings.chooseAnimations(true) }
            SettingsChip("No", !DisplaySettings.animations) { DisplaySettings.chooseAnimations(false) }
        }
    }
}

/** Pagina Assistente (AI sul telefono): lo stesso pannello che c'è nella sua finestra. */
@Composable
private fun AssistantPage(controller: PresentationController) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(it.brm4t.desktopmode.ui.theme.Fdc.Surface),
    ) {
        Text(
            "Assistente (AI)",
            color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 14.dp, top = 14.dp),
        )
        AiSettingsPanel(controller, scroll = false)
    }
}

/** Pagina Avanzate: funzioni avanzate e, in fondo, versione e numero di build. */
@Composable
private fun AdvancedPage() {
    AdvancedSettings()

    // Versione e numero di build dell'app (propri dell'app, diversi da quelli dei plugin; lo sha nel
    // nome indica l'ultimo commit che l'ha cambiata): per capire quale APK è installato.
    val appContext = LocalContext.current
    val build = remember {
        runCatching {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            "DesktopMode ${info.versionName} · build ${info.longVersionCode}"
        }.getOrDefault("DesktopMode")
    }
    Text(build, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
}

/** Scelte della densità delle pagine di FireBrowser (valore, etichetta). 0 = automatica. */
private val BROWSER_DENSITIES = listOf(
    1.25f to "Piccole",
    it.brm4t.desktopmode.desktop.DesktopSession.BROWSER_DENSITY_1080P to "Normali",
    1.75f to "Grandi",
    2f to "Molto grandi",
    0f to "Automatica",
)

/** Sotto questa larghezza (px CSS) alcuni siti, come YouTube, passano al layout da tablet. */
private const val TABLET_LAYOUT_CSS_WIDTH = 1100

/**
 * Dimensione delle pagine web (densità di FireBrowser). Gecko la fissa all'avvio del motore,
 * quindi una scelta nuova vale dal riavvio dell'app (pulsante qui sotto).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowserDensitySettings(controller: PresentationController) {
    val context = LocalContext.current
    var chosen by remember { mutableFloatStateOf(it.brm4t.desktopmode.desktop.DesktopSession.browserDensity) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(it.brm4t.desktopmode.ui.theme.Fdc.Surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Pagine web (FireBrowser)", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "Dimensione di testo e pagine. \"Normali\" dà il layout PC su qualunque schermo; " +
                "\"Automatica\" la ricava dal monitor collegato all'avvio (passando a uno schermo più piccolo " +
                "i siti possono andare a layout da tablet). Vale dal riavvio dell'app.",
            color = Muted,
            fontSize = 12.sp,
        )
        SettingsSubsection("Dimensione") {
            BROWSER_DENSITIES.forEach { (value, label) ->
                SettingsChip(label, kotlin.math.abs(chosen - value) < 0.01f) {
                    chosen = value
                    it.brm4t.desktopmode.desktop.DesktopSession.browserDensity = value
                }
            }
        }
        // Larghezza delle pagine a schermo intero su ogni monitor collegato, con la scelta fatta.
        if (chosen > 0f) {
            val dm = remember { context.getSystemService(DisplayManager::class.java) }
            val screens = listOfNotNull(controller.primaryScreen, controller.secondaryScreen)
            screens.forEach { screen ->
                val display = dm?.getDisplay(screen.displayId) ?: return@forEach
                val css = FireEngine.pageCssWidth(display, chosen)
                val label = if (screens.size > 1) "Schermo ${controller.screenNumber(screen.key)}" else "Sul monitor"
                val note = if (css < TABLET_LAYOUT_CSS_WIDTH) " — stretta: alcuni siti useranno il layout da tablet" else ""
                Text("$label: pagine larghe $css px$note", color = Muted, fontSize = 12.sp)
            }
        }
        // Il motore è già partito con un'altra densità: serve riavviare. Per "Automatica" conta come è
        // partito (deciso dal motore, non da questa finestra: riaprendola l'avviso spariva).
        val active = FireEngine.activeDensity
        val needsRestart = active != null &&
            (if (chosen > 0f) kotlin.math.abs(chosen - active) > 0.01f else !FireEngine.startedAuto)
        if (needsRestart) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Il browser è già aperto: la scelta vale dal riavvio.", color = Color(0xFFE6E8EC), fontSize = 12.sp)
                SettingsChip("Riavvia ora", selected = true) { it.brm4t.desktopmode.RestartActivity.restart(context) }
            }
        }
    }
}

/**
 * Risoluzione dell'interfaccia (solo con Shizuku) e dimensione dell'interfaccia di un monitor.
 * La frequenza non si sceglie: HyperOS non applica cambi di modalità sui monitor esterni.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MonitorSettings(screen: DesktopScreen, number: Int, showNumber: Boolean) {
    val context = LocalContext.current
    // Letto per ricomporre quando la risoluzione cambia davvero.
    val size = screen.size
    val display = remember(screen.displayId, size) {
        context.getSystemService(DisplayManager::class.java)?.getDisplay(screen.displayId)
    } ?: return
    val key = screen.key
    val choice = DisplaySettings.mode(key)
    val current = remember(size) { display.mode }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(it.brm4t.desktopmode.ui.theme.Fdc.Surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            (if (showNumber) "Schermo $number — " else "Schermo — ") + display.name,
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
        // Segnale verso il monitor e, se diversa, la dimensione a cui disegniamo (wm size).
        val rendering = if (size.width != current.physicalWidth || size.height != current.physicalHeight)
            " — interfaccia a ${size.width}×${size.height}" else ""
        Text(
            "Monitor: ${current.physicalWidth}×${current.physicalHeight}, ${current.refreshRate.roundToInt()} Hz$rendering",
            color = Muted,
            fontSize = 12.sp,
        )
        // Risoluzione dell'interfaccia: con Shizuku (wm size), pochi valori con le proporzioni del monitor.
        val scope = rememberCoroutineScope()
        val presets = remember(display) { ResolutionControl.presets(display) }
        if (presets.size > 1) {
            val shizuku = ShizukuShell.ready
            SettingsSubsection(if (shizuku) "Risoluzione" else "Risoluzione (richiede Shizuku)") {
                presets.forEachIndexed { i, p ->
                    val selected = if (i == 0) choice.width == 0 || (choice.width == p.width && choice.height == p.height)
                    else choice.width == p.width && choice.height == p.height
                    SettingsChip(p.label, selected, enabled = shizuku) {
                        DisplaySettings.setMode(key, if (i == 0) DisplaySettings.ModeChoice() else DisplaySettings.ModeChoice(p.width, p.height))
                        scope.launch { ResolutionControl.apply(display) }
                    }
                }
            }
        }
        SettingsSubsection("Dimensione dell'interfaccia") {
            val scale = DisplaySettings.uiScale(key)
            DisplaySettings.UI_SCALES.forEach { (value, label) ->
                SettingsChip(label, scale == value) { DisplaySettings.setUiScale(key, value) }
            }
        }
    }
}

/** Dimensione, colore e velocità del puntatore (valgono ovunque: App interne ed esterne). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PointerSettings() {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(it.brm4t.desktopmode.ui.theme.Fdc.Surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Puntatore", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        SettingsSubsection("Stile") {
            DisplaySettings.PointerStyle.entries.forEach { style ->
                PointerStyleOption(style, DisplaySettings.pointerStyle == style) { DisplaySettings.setPointer(style = style) }
            }
        }
        SettingsSubsection("Dimensione") {
            DisplaySettings.POINTER_SIZES.forEach { (value, label) ->
                SettingsChip(label, DisplaySettings.pointerSize == value) { DisplaySettings.setPointer(size = value) }
            }
        }
        SettingsSubsection("Colore") {
            DisplaySettings.POINTER_COLORS.forEach { argb ->
                val selected = DisplaySettings.pointerColor == argb
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(if (selected) 3.dp else 1.dp, if (selected) it.brm4t.desktopmode.ui.theme.Fdc.accent else Color(0xFF55595F), CircleShape)
                        .clickable { DisplaySettings.setPointer(color = argb) },
                )
            }
        }
        SettingsSubsection("Velocità") {
            // La sensibilità si può scegliere anche col cursore nelle impostazioni ⚙ del telefono:
            // si evidenzia la scelta più vicina.
            val nearest = DisplaySettings.POINTER_SPEEDS.minByOrNull { kotlin.math.abs(it - DisplaySettings.pointerSpeed) }
            DisplaySettings.POINTER_SPEEDS.forEach { value ->
                SettingsChip("${(value * 100).roundToInt()}%", nearest == value) {
                    DisplaySettings.setPointer(speed = value)
                }
            }
        }
        // Come sul PC: fermo per 3 s sopra un video sparisce, al primo movimento ricompare.
        SettingsSubsection("Nascondi sopra i video") {
            SettingsChip("Sì", DisplaySettings.hideCursorOverVideo) { DisplaySettings.chooseHideCursorOverVideo(true) }
            SettingsChip("No", !DisplaySettings.hideCursorOverVideo) { DisplaySettings.chooseHideCursorOverVideo(false) }
        }
        Text("Solo nelle app interne: sopra un video sparisce dopo 3 s da fermo, ricompare muovendo, cliccando o con la rotella.", color = Muted, fontSize = 11.sp)
        Text("Scorrimento e PC (KDE): ⚙ sul telefono", color = Muted, fontSize = 11.sp)
    }
}

/** Anteprima di uno stile del puntatore, col colore scelto. */
@Composable
private fun PointerStyleOption(style: DisplaySettings.PointerStyle, selected: Boolean, onClick: () -> Unit) {
    val shape = remember(style) { PointerShapes.path(style).asComposePath() }
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Accent else ChipOff)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(40.dp)) {
            val unit = size.minDimension / 24f
            // Le frecce partono dall'alto a sinistra, il pallino sta al centro.
            val at = if (style == DisplaySettings.PointerStyle.DOT) center else androidx.compose.ui.geometry.Offset(unit * 6f, unit * 2f)
            translate(at.x, at.y) {
                drawPointerShape(
                    shape,
                    style,
                    Color(DisplaySettings.pointerColor),
                    Color(DisplaySettings.pointerOutline),
                    unit,
                )
            }
        }
        Text(style.label, color = Color.White, fontSize = 12.sp)
    }
}

/** Monitor nella mini mappa, proporzionato alla risoluzione. */
@Composable
private fun MonitorBox(number: Int, width: Int, height: Int, active: Boolean) {
    val h = 110f
    val w = if (height > 0) (h * width / height).coerceIn(80f, 260f) else 196f
    Box(
        Modifier
            .size(w.dp, h.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) Accent else Color(0xFF3B3F48))
            .border(2.dp, Color(0x55FFFFFF), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(number.toString(), color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold)
            if (width > 0) Text("$width×$height", color = Color(0xCCFFFFFF), fontSize = 11.sp)
        }
    }
}
