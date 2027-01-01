package it.brm4t.desktopmode

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Point
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import it.brm4t.desktopmode.desktop.CursorController
import it.brm4t.desktopmode.desktop.DesktopSession
import it.brm4t.desktopmode.desktop.GamepadInput
import it.brm4t.desktopmode.desktop.TextTarget
import it.brm4t.desktopmode.desktop.ViewInputBackend
import it.brm4t.desktopmode.desktop.WidgetController
import it.brm4t.desktopmode.presentation.PresentationController
import it.brm4t.desktopmode.presentation.PresentationDesktop
import it.brm4t.desktopmode.ui.CursorOverlay
import it.brm4t.desktopmode.ui.KeyboardPanel
import it.brm4t.desktopmode.ui.ThreeFingerSwipe
import it.brm4t.desktopmode.ui.lightTick
import it.brm4t.desktopmode.ui.theme.DesktopModeTheme
import it.brm4t.desktopmode.ui.threeFingerSwipe
import it.brm4t.desktopmode.ui.trackpadGestures
import kotlinx.coroutines.launch

/**
 * "Lancia su telefono": la plancia della Presentazione direttamente sul telefono.
 * Due modalità (pulsante nella barra):
 * - Tocco: si usa con le dita;
 * - Touchpad: tutto lo schermo è un touchpad che muove un cursore, come sulla TV.
 */
class PhoneDesktopActivity : ComponentActivity() {

    private lateinit var widgets: WidgetController

    /** Cursore SOLO per questa schermata (non quello della TV/servizio di accessibilità). */
    private val cursor = CursorController()
    private var touchpadMode by mutableStateOf(false)
    private var keyboardTarget by mutableStateOf<TextTarget?>(null)

    private var immersiveVideo = false
    private var controller: PresentationController? = null

    /**
     * Controller su questa plancia: nei giochi (Curva, Tondino, browser in modalità gioco) come sui
     * monitor; fuori dai giochi muove il cursore di questa schermata (levetta destra, A = clic, RB =
     * clic destro, levetta sinistra = scorre). B = Indietro. Senza eventi non costa niente.
     */
    private val gamepad by lazy { GamepadInput(cursor, hostOf = { controller }, back = ::padBack) }

    /** Cursore mostrato perché lo sta usando il controller (sparisce al primo tocco dello schermo). */
    private var padCursor by mutableStateOf(false)

    /** Partita di WeYou in primo piano (anche mentre carica): il telefono va in orizzontale. */
    private var gameLandscape = false

    /** Orientamento bloccato in orizzontale (tasto ⟳ nella barra): è la stessa scelta di ⚙ → Orientamento. */
    private var landscapeLocked by mutableStateOf(false)

    /**
     * Orientamento scelto nelle impostazioni (⚙): vale anche qui. In partita con WeYou orizzontale
     * (col sensore, se non ne è già scelto uno orizzontale preciso).
     */
    private fun applyLandscapeChoice() {
        val wanted = DesktopSession.wantedOrientation
        requestedOrientation = if (gameLandscape && wanted != ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE &&
            wanted != ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        ) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else wanted
    }

    private fun isLandscapeChoice(o: Int) = o == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
        o == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE || o == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE

    /** Tasto ⟳: blocca in orizzontale o torna libero. */
    private fun toggleLandscapeLock() {
        val lock = !landscapeLocked
        DesktopSession.orientation =
            if (lock) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        landscapeLocked = lock
        applyLandscapeChoice()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        applySystemBars()
        DesktopSession.init(this)
        landscapeLocked = isLandscapeChoice(DesktopSession.orientation)
        applyLandscapeChoice()
        widgets = WidgetController(this)
        // Stessa plancia (finestre, schede del browser) della Presentazione sui monitor: resta in memoria
        // uscendo da qui, si salva da sola (anche se Android chiude l'app) e trasmettendo la si ritrova.
        val controller = DesktopSession.obtainPresentation(this).apply {
            touchMode = true
            phoneTouchpad = touchpadMode
            phoneCursor = cursor
        }
        this.controller = controller
        DesktopSession.registerPhoneDesktop(this)
        DesktopSession.phoneDesktopWanted = true
        if (DesktopSession.apps.isEmpty()) {
            lifecycleScope.launch { DesktopSession.refreshApps(this@PhoneDesktopActivity) }
        }

        // Livello 1: la plancia. Riceve anche i click simulati del cursore.
        val desktopView = ComposeView(this).apply {
            setContent {
                DesktopModeTheme {
                    val immersive = controller.topWindow?.immersive == true
                    LaunchedEffect(immersive) {
                        immersiveVideo = immersive
                        applySystemBars()
                    }
                    // WeYou: elenco dei giochi come si tiene il telefono, partita in orizzontale.
                    val weYou = controller.topWindow?.state as? it.brm4t.desktopmode.presentation.WeYouState
                    val emu = controller.topWindow?.state as? it.brm4t.desktopmode.presentation.emu.EmuState<*>
                    val inGame = (weYou != null && weYou.phase != it.brm4t.desktopmode.presentation.WeYouState.Phase.LIBRARY) ||
                        (emu != null && emu.phase != it.brm4t.desktopmode.presentation.emu.EmuState.Phase.LIBRARY)
                    LaunchedEffect(inGame) {
                        gameLandscape = inGame
                        applyLandscapeChoice()
                    }
                    Box(Modifier.fillMaxSize().background(Color.Black).navigationBarsPadding()) {
                        PresentationDesktop(
                            controller = controller,
                            cursor = cursor,
                            widgets = widgets,
                            touchMode = true,
                            trayExtras = { TrayButtons() },
                        )
                    }
                }
            }
        }
        cursor.viewBackend = ViewInputBackend(desktopView)

        // Livello 2 (sopra): touchpad a tutto schermo, cursore e pannello di scrittura.
        // Se non c'è niente sotto il dito i tocchi passano alla plancia.
        val overlayView = ComposeView(this).apply {
            setContent {
                DesktopModeTheme {
                    fun closeKeyboard() {
                        keyboardTarget?.onKeyboardClosed()
                        keyboardTarget = null
                    }
                    // Indietro: chiude/torna indietro; se non c'è niente aperto torna al launcher.
                    BackHandler {
                        when {
                            keyboardTarget != null -> closeKeyboard()
                            controller.isIdle -> leave()
                            else -> controller.back()
                        }
                    }
                    val request = DesktopSession.keyboardRequest
                    var handled by remember { mutableStateOf(request) }
                    LaunchedEffect(request) {
                        if (request != handled) {
                            handled = request
                            val next = controller.focusedTextField()
                            if (keyboardTarget !== next) keyboardTarget?.onKeyboardClosed()
                            keyboardTarget = next
                        }
                    }

                    Box(Modifier.fillMaxSize()) {
                        // Touchpad come quello dei monitor: tre dita (↑ Start, ↓ Home, ← Indietro), pinch per lo zoom
                        // della pagina o della foto, vibrazione al clic. Con Sunflower in onda le tre dita sono sue:
                        // ← / → = monitor del PC, ↓ = esce dallo schermo intero, ↑ = barra in alto (in finestra:
                        // torna a schermo intero).
                        if (touchpadMode) {
                            val view = androidx.compose.ui.platform.LocalView.current
                            Box(
                                Modifier.fillMaxSize().trackpadGestures(
                                    cursor,
                                    onThreeFingerSwipe = { dir ->
                                        val s = controller.remotePadTarget()
                                        val w = controller.weYouPadTarget()?.takeIf { it.running }
                                        val e = controller.emuPadTarget()?.takeIf { it.running }
                                        when {
                                            s != null -> streamSwipe(s, dir)
                                            // Gli altri emulatori a plugin (FunCenter2): come WeYou.
                                            e != null && dir == ThreeFingerSwipe.DOWN -> e.fullscreen = false
                                            e != null && dir == ThreeFingerSwipe.UP -> if (e.fullscreen) e.showTopBar() else e.fullscreen = true
                                            // WeYou in partita: ↓ esce dallo schermo intero, ↑ barra in alto (in finestra: schermo intero).
                                            w != null && dir == ThreeFingerSwipe.DOWN -> w.fullscreen = false
                                            w != null && dir == ThreeFingerSwipe.UP -> if (w.fullscreen) w.showTopBar() else w.fullscreen = true
                                            else -> controller.threeFingerSwipe(dir)
                                        }
                                    },
                                    onClickFeedback = { view.lightTick() },
                                    pinch = controller,
                                ),
                            )
                        }
                        // Sopra l'immagine del PC (e da fermo sopra i video) il nostro cursore sparisce come
                        // sui monitor: il PC disegna già il suo. Con un menu aperto sopra resta.
                        if (touchpadMode || padCursor) {
                            CursorOverlay(cursor) { p ->
                                !controller.panelsOpenOn(null) && controller.hidesCursorAt(null, p, cursor.idle)
                            }
                        }
                        keyboardTarget?.let { target ->
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .imePadding()
                                    .navigationBarsPadding()
                                    .padding(8.dp),
                            ) {
                                KeyboardPanel(target, onClose = ::closeKeyboard)
                            }
                        }
                    }
                }
            }
        }

        setContentView(
            FrameLayout(this).apply {
                addView(desktopView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(overlayView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            },
        )
        updateCursorBounds()
    }

    // Controller (tasti e levette): prima a GamepadInput, il resto come sempre.
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (gamepad.onKey(event)) {
            notePad()
            return true
        }
        // Tastiera fisica come sui monitor: zoom con Ctrl, Alt+Tab, Win+frecce, Ctrl+Esc, Alt+F4 e i tasti a
        // Sunflower. Il resto va alla finestra solo coi giochi interni (frecce/WASD, Invio, Esc, P…): il
        // browser qui ha il focus vero e i tasti gli arrivano già da Android.
        val c = controller
        if (c != null && it.brm4t.desktopmode.desktop.PhysicalKeys.toDesktop(
                // Anche col menu Start aperto (le lettere vanno nella sua ricerca) e sul desktop senza
                // finestre (frecce sulle icone, Invio apre).
                event, c, toWindow = c.topWindow?.state is it.brm4t.desktopmode.presentation.InternalGame ||
                    c.drawerOpen || c.topWindow == null,
            )
        ) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (gamepad.onMotion(ev)) {
            notePad()
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Si torna alle dita: il cursore del controller si nasconde.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && padCursor) padCursor = false
        return super.dispatchTouchEvent(ev)
    }

    private fun streamSwipe(s: it.brm4t.desktopmode.presentation.RemoteStreamState, dir: ThreeFingerSwipe) {
        when (dir) {
            ThreeFingerSwipe.LEFT -> s.stepPcMonitor(forward = false)
            ThreeFingerSwipe.RIGHT -> s.stepPcMonitor(forward = true)
            ThreeFingerSwipe.DOWN -> s.fullscreen = false
            ThreeFingerSwipe.UP -> if (s.fullscreen) s.phoneBar = true else s.fullscreen = true
        }
    }

    /** Controller usato fuori da un gioco: si mostra il cursore che sta muovendo. */
    private fun notePad() {
        if (controller?.activeGame == null && !padCursor) padCursor = true
    }

    /** B del controller: come Indietro, ma senza uscire dalla plancia (per quello c'è ⌂ Launcher). */
    private fun padBack() {
        val c = controller ?: return
        when {
            keyboardTarget != null -> {
                keyboardTarget?.onKeyboardClosed()
                keyboardTarget = null
            }
            !c.isIdle -> c.back()
        }
    }

    /** Il cursore si muove su tutto lo schermo del telefono. */
    private fun updateCursorBounds() {
        val size = Point()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealSize(size)
        // Id fittizio (-1): questo cursore non è legato a nessuno schermo esterno.
        cursor.setDisplay(-1, IntSize(size.x, size.y))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
    }

    /** Nasconde sempre la barra di stato sopra; nei video a schermo intero nasconde anche quella sotto. */
    private fun applySystemBars() =
        it.brm4t.desktopmode.desktop.SystemBars.apply(window, hideStatus = true, hideNav = immersiveVideo)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        updateCursorBounds()
    }

    /**
     * Tastini nella barra (solo icona, tenuti premuti dicono cosa fanno): modalità tocco/touchpad,
     * ▾ nasconde la barra anche fuori dallo schermo intero (▴ la rimette fissa), ritorno al launcher.
     */
    @Composable
    private fun TrayButtons() {
        val barHidden = DesktopSession.phoneTaskbarHidden
        Row {
            TrayTiny(if (touchpadMode) "🖱" else "✋", if (touchpadMode) "Touchpad (tocca per Tocco)" else "Tocco (tocca per Touchpad)", highlighted = touchpadMode) {
                touchpadMode = !touchpadMode
                controller?.phoneTouchpad = touchpadMode
            }
            Box(Modifier.padding(start = 5.dp)) {
                TrayTiny("⟳", if (landscapeLocked) "Orizzontale bloccato (tocca per sbloccare la rotazione)" else "Blocca in orizzontale", highlighted = landscapeLocked) {
                    toggleLandscapeLock()
                }
            }
            Box(Modifier.padding(start = 5.dp)) {
                TrayTiny(if (barHidden) "▴" else "▾", if (barHidden) "Barra sempre visibile" else "Nascondi la barra (torna dalla tacca in basso)", highlighted = barHidden) {
                    DesktopSession.changePhoneTaskbarHidden(!barHidden)
                }
            }
            Box(Modifier.padding(start = 5.dp)) {
                TrayTiny("⌂", "Torna al launcher", highlighted = false) { leave() }
            }
        }
    }

    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Composable
    private fun TrayTiny(icon: String, description: String, highlighted: Boolean, onClick: () -> Unit) {
        Box(
            Modifier
                // 31 dp (erano 24): più facili da prendere col dito.
                .size(31.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(if (highlighted) it.brm4t.desktopmode.ui.theme.Fdc.accentFill else Color.White.copy(alpha = 0.1f))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { android.widget.Toast.makeText(this, description, android.widget.Toast.LENGTH_SHORT).show() },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(icon, color = Color.White, fontSize = 16.sp)
        }
    }

    override fun onResume() {
        super.onResume()
        // L'orientamento si può cambiare anche dal trackpad (⚙): il tasto ⟳ lo segue.
        landscapeLocked = isLandscapeChoice(DesktopSession.orientation)
        applyLandscapeChoice()
    }

    override fun onStart() {
        super.onStart()
        DesktopSession.phoneDesktopVisible = true
        widgets.start()
    }

    override fun onStop() {
        widgets.stop()
        DesktopSession.savePresentation()
        // Plancia non più a schermo (Home, altra app, schermo spento, uscita): se non ce n'è
        // un'altra visibile i player si fermano.
        DesktopSession.phoneDesktopVisible = false
        super.onStop()
    }

    /** Uscita scelta dall'utente: riaprendo l'app si torna alla pagina iniziale (la plancia resta in memoria). */
    private fun leave() {
        DesktopSession.phoneDesktopWanted = false
        finish()
    }

    override fun onDestroy() {
        DesktopSession.savePresentation()
        // Se la plancia passa sul monitor, lì si usa col cursore e la tastiera del telefono.
        controller?.touchMode = false
        controller?.phoneTouchpad = false
        controller?.let { c -> if (c.phoneCursor === cursor) c.phoneCursor = null }
        controller = null
        super.onDestroy()
        DesktopSession.unregisterPhoneDesktop(this)
    }

    @Deprecated("Necessario per la configurazione dei widget")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        widgets.handleActivityResult(requestCode, resultCode)
    }
}
