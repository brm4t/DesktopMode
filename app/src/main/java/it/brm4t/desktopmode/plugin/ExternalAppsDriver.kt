package it.brm4t.desktopmode.plugin

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import it.brm4t.desktopmode.DesktopActivity
import it.brm4t.desktopmode.data.AppLauncher
import it.brm4t.desktopmode.desktop.CastMode
import it.brm4t.desktopmode.desktop.CursorController
import it.brm4t.desktopmode.desktop.DesktopSession
import it.brm4t.desktopmode.desktop.DesktopShellOverlay
import it.brm4t.desktopmode.desktop.DisplayScale
import it.brm4t.desktopmode.desktop.DisplaySettings
import it.brm4t.desktopmode.desktop.InputBackend
import it.brm4t.desktopmode.desktop.OpenWindow
import it.brm4t.desktopmode.desktop.PhoneTouchpad
import it.brm4t.desktopmode.desktop.PointerShapes
import it.brm4t.desktopmode.desktop.SystemControl
import it.brm4t.desktopmode.desktop.TextTarget
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import it.brm4t.desktopmode.ui.WordSuggestions

/**
 * Modalità App esterne col servizio di accessibilità del plugin Estensioni (prima era il servizio
 * CursorAccessibilityService dentro l'app; il Play Store non vuole l'accessibilità per questo uso).
 *
 * Qui resta tutta la logica di prima; il plugin esegue solo quello che senza accessibilità non si
 * può: gesti su qualsiasi finestra, Indietro/Recenti, elenco delle finestre, scrittura nei campi
 * delle altre app e il cursore sopra tutte le finestre (l'immagine la disegniamo noi).
 * La taskbar sopra le app ora è una finestra "sopra le altre app" dell'app (permesso da concedere).
 */
// La taskbar (DesktopShellOverlay, Android 11+) esiste solo se attachShell l'ha creata su Android 11+.
@android.annotation.SuppressLint("NewApi")
object ExternalAppsDriver : CursorController.Listener {
    private const val TAG = "ExternalAppsDriver"
    private const val FOCUS_DELAY_MS = 300L
    /** Dopo "Indietro" la TV tiene il focus ancora un po' (se l'Indietro rimbalza si riprova). */
    private const val LEND_AFTER_BACK_MS = 400L
    /** Un "Indietro" che arriva al telefono entro questo tempo è il nostro, rimbalzato. */
    private const val BACK_ECHO_MS = 1_000L
    /** Attesa massima del campo di testo dal plugin, dal thread principale. */
    private const val FIELD_TIMEOUT_MS = 600L

    private val handler = Handler(Looper.getMainLooper())
    private val cursor = DesktopSession.cursor
    private var app: Context? = null
    private var active = false
    private var backend: InputBackend? = null
    private var shell: DesktopShellOverlay? = null
    private var cursorShown = false
    private var lastBackAt = 0L
    private var backRetried = false

    /** Taskbar sopra le app mostrata sul monitor (serve "Mostra sopra altre app"). */
    var taskbarShown by mutableStateOf(false)
        private set

    /**
     * Elenco delle finestre su un thread a parte: è una chiamata al sistema che su Samsung, mentre
     * nasce uno schermo, resta ferma fino a 5 secondi ("wait for adding window timeout").
     */
    private val windowsExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * Campo di testo attivo: thread a parte anche questo (e non in coda all'elenco delle finestre).
     *
     * MAI chiamate al plugin che leggono le finestre dal thread principale: per rispondere il plugin
     * interroga con l'accessibilità anche le NOSTRE finestre (desktop, plancia, taskbar), e quelle
     * rispondono proprio dal nostro thread principale. Se è fermo ad aspettare il plugin si aspettano
     * a vicenda fino al timeout: ANR aprendo la tastiera (31/12). Col servizio dentro l'app non
     * succedeva perché Android, nello stesso thread, risponde direttamente.
     */
    private val fieldExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Modalità App esterne attiva con l'accessibilità del plugin (in Presentazione no). */
    private val inExternalApps: Boolean get() = active && backend != null

    private val refreshWindows = Runnable {
        // Le app aperte servono solo alla taskbar delle app esterne: in Presentazione niente.
        if (shell == null) return@Runnable
        windowsExecutor.execute {
            val list = runCatching { control.openWindows() }.getOrDefault(emptyList())
            handler.post { if (shell != null) DesktopSession.openWindows = list }
        }
    }

    /** Puntatore cambiato nell'app Schermi: il plugin riceve la nuova immagine. */
    private val settingsListener = object : DisplaySettings.Listener {
        override fun onPointerChanged() {
            if (cursorShown) cursor.displayId?.let(::showCursor)
        }
    }

    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        Extensions.addListener(::update)
        Extensions.onWindowsChanged = {
            if (shell != null) {
                handler.removeCallbacks(refreshWindows)
                handler.postDelayed(refreshWindows, 250)
            }
        }
        update()
    }

    /** Accessibilità del plugin accesa o spenta. */
    private fun update() {
        val want = Extensions.accessibility
        if (want == active) return
        active = want
        if (want) {
            DesktopSession.systemControl = control
            cursor.addListener(this)
            DisplaySettings.addListener(settingsListener)
            onDisplayChanged(cursor.displayId)
        } else {
            if (DesktopSession.systemControl === control) DesktopSession.systemControl = null
            cursor.removeListener(this)
            DisplaySettings.removeListener(settingsListener)
            teardown()
        }
    }

    // ---------------------------------------------------------------- Azioni di sistema

    private fun injectBack() {
        lastBackAt = SystemClock.uptimeMillis()
        Extensions.call { it.globalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
    }

    private val control = object : SystemControl {
        override fun back() {
            // GLOBAL_ACTION_BACK va al display che ha il focus: se non è lo schermo esterno
            // lo riportiamo lì e premiamo "Indietro" subito dopo.
            val mouse = DesktopSession.mouse
            if (mouse.active) {
                // Col mouse esterno il focus sta sul telefono (per tenerlo catturato):
                // lo prestiamo alla TV giusto il tempo di "Indietro", poi torna al telefono.
                mouse.lendFocusToTv(FOCUS_DELAY_MS + LEND_AFTER_BACK_MS)
                ensureExternalFocus(force = true) { handler.postDelayed({ injectBack() }, FOCUS_DELAY_MS) }
            } else {
                ensureExternalFocus(force = DesktopSession.externalFocusLost) { moved ->
                    if (moved) handler.postDelayed({ injectBack() }, FOCUS_DELAY_MS) else injectBack()
                }
            }
        }

        override fun backFromPhone() {
            val now = SystemClock.uptimeMillis()
            if (now - lastBackAt < BACK_ECHO_MS) {
                // Il nostro "Indietro" è finito sul telefono invece che sulla TV:
                // forziamo il focus sulla TV e riproviamo UNA sola volta (niente rimbalzi).
                if (!backRetried) {
                    backRetried = true
                    if (DesktopSession.mouse.active) {
                        DesktopSession.mouse.lendFocusToTv(FOCUS_DELAY_MS + LEND_AFTER_BACK_MS)
                    }
                    ensureExternalFocus(force = true) { handler.postDelayed({ injectBack() }, FOCUS_DELAY_MS) }
                }
                return
            }
            backRetried = false
            back()
        }

        override fun home() {
            // Il tasto Home di sistema porterebbe alla Home del TELEFONO:
            // mostriamo invece il nostro desktop sullo schermo esterno.
            val ctx = app ?: return
            val id = cursor.displayId ?: return
            DesktopActivity.start(ctx, id)
            DesktopSession.externalFocusLost = false
        }

        override fun focusExternalDisplay() {
            ensureExternalFocus(force = true) {}
        }

        override fun moveAppsToPhone() {
            val ctx = app ?: return
            windowsExecutor.execute {
                val list = runCatching { openWindows() }.getOrDefault(emptyList())
                handler.post {
                    // Dal basso verso l'alto, così la finestra che era in cima resta in cima.
                    list.asReversed().forEach { AppLauncher.bringToFront(ctx, it.packageName, Display.DEFAULT_DISPLAY) }
                }
            }
        }

        override fun systemRecents() {
            Extensions.call { it.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) }
        }

        override fun openWindows(): List<OpenWindow> {
            val me = app?.packageName
            return externalWindows()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .mapNotNull { w -> if (w.packageName.isEmpty() || w.packageName == me) null else OpenWindow(w.title, w.packageName) }
                .distinctBy { it.packageName }
        }

        override fun focusedTextField(): TextTarget? {
            // Menu app aperto: si scrive nella sua ricerca.
            if (DesktopSession.drawerOpen) shell?.let { return it.searchTarget }
            // Il plugin serve solo per i campi delle ALTRE app, cioè in App esterne.
            if (!inExternalApps) return null
            val id = cursor.displayId ?: return null
            // Dal thread principale si aspetta poco: vedi fieldExecutor.
            val handle = runCatching {
                fieldExecutor.submit<Int> { Extensions.call { it.focusedField(id) } ?: 0 }
                    .get(FIELD_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            }.getOrDefault(0)
            return if (handle != 0) RemoteTextTarget(handle) else null
        }
    }

    /** Una finestra del monitor come la vede il plugin. */
    private class Win(val title: String, val packageName: String, val type: Int, val focused: Boolean)

    /** Finestre del display esterno, dalla più in alto. */
    private fun externalWindows(): List<Win> {
        val id = cursor.displayId ?: return emptyList()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        // In Presentazione le finestre delle app non servono.
        if (!inExternalApps) return emptyList()
        val b = Extensions.call { it.windows(id) } ?: return emptyList()
        val titles = b.getStringArray(ExtensionsApi.WIN_TITLES) ?: return emptyList()
        val pkgs = b.getStringArray(ExtensionsApi.WIN_PACKAGES) ?: return emptyList()
        val types = b.getIntArray(ExtensionsApi.WIN_TYPES) ?: return emptyList()
        val focused = b.getBooleanArray(ExtensionsApi.WIN_FOCUSED) ?: return emptyList()
        val n = minOf(titles.size, pkgs.size, types.size, focused.size)
        return (0 until n).map { Win(titles[it], pkgs[it], types[it], focused[it]) }
    }

    /**
     * Porta il focus di input sullo schermo esterno riportando in primo piano la finestra più in
     * alto (o il desktop). [done] riceve true se ha dovuto farlo. Le finestre si chiedono al plugin
     * fuori dal thread principale (vedi fieldExecutor), il resto torna sul thread principale.
     */
    private fun ensureExternalFocus(force: Boolean, done: (Boolean) -> Unit) {
        val ctx = app ?: return done(false)
        val id = cursor.displayId ?: return done(false)
        windowsExecutor.execute {
            val windows = runCatching { externalWindows() }.getOrDefault(emptyList())
            handler.post {
                if (!force && windows.any { it.focused }) return@post done(false)
                val topPackage = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.packageName
                if (!topPackage.isNullOrEmpty() && topPackage != ctx.packageName) {
                    AppLauncher.bringToFront(ctx, topPackage, id)
                } else {
                    DesktopActivity.start(ctx, id)
                }
                DesktopSession.externalFocusLost = false
                done(true)
            }
        }
    }

    // ---------------------------------------------------------------- Cursore e taskbar

    override fun onDisplayChanged(displayId: Int?) {
        PhoneTouchpad.update()
        teardown()
        if (!active || displayId == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        // In Presentazione cursore, barra e click sono gestiti dalla Presentazione stessa.
        if (DesktopSession.effectiveMode == CastMode.PRESENTATION) return
        val gb = RemoteGestureBackend(displayId)
        backend = gb
        cursor.gestureBackend = gb
        attachShell(displayId)
        showCursor(displayId)
        onCursorMoved(cursor.position)
        handler.post(refreshWindows)
    }

    override fun onCursorMoved(position: Offset) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) shell?.onCursorMoved(position)
        if (cursorShown) Extensions.call { it.cursorMove(position.x, position.y) }
    }

    override fun onPressedChanged(pressed: Boolean) {
        if (cursorShown) Extensions.call { it.cursorPressed(pressed) }
    }

    /** Taskbar + menu app sopra le finestre delle app (finestra "sopra le altre app"). */
    private fun attachShell(displayId: Int) {
        val ctx = app ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (!Settings.canDrawOverlays(ctx)) {
            Log.i(TAG, "Senza \"Mostra sopra altre app\": niente taskbar sopra le app")
            return
        }
        val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(displayId) ?: return
        try {
            val wctx = ctx.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            val wm = wctx.getSystemService(WindowManager::class.java)
            // Interfaccia scalata in base alla risoluzione (in 4K non diventa minuscola).
            val scaled = DisplayScale.wrap(wctx, display)
            shell = DesktopShellOverlay(scaled, wm, displayId).also { it.attach() }
            taskbarShown = true
        } catch (e: Exception) {
            Log.w(TAG, "Taskbar non mostrata sul display $displayId", e)
        }
    }

    /** Disegna il cursore (stile, colore e dimensione dell'app Schermi) e lo passa al plugin. */
    private fun showCursor(displayId: Int) {
        val ctx = app ?: return
        val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(displayId) ?: return
        val density = runCatching { DisplayScale.wrap(ctx.createDisplayContext(display), display).resources.displayMetrics.density }
            .getOrDefault(ctx.resources.displayMetrics.density)
        val pointerStyle = DisplaySettings.pointerStyle
        val unit = 1.4f * density * DisplaySettings.pointerSize
        val size = ((PointerShapes.BOX_UNITS * 1.4f * density + 4) * DisplaySettings.pointerSize).toInt().coerceAtLeast(1)
        val o = PointerShapes.origin(pointerStyle)
        val hotX = (-o.x * unit).toInt()
        val hotY = (-o.y * unit).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val shape = PointerShapes.path(pointerStyle)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = DisplaySettings.pointerColor
            alpha = (255 * PointerShapes.fillAlpha(pointerStyle)).toInt()
        }
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = DisplaySettings.pointerOutline
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
            strokeJoin = Paint.Join.ROUND
        }
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(72, 0, 0, 0) }
        canvas.translate(-o.x * unit, -o.y * unit)
        canvas.scale(unit, unit)
        if (pointerStyle != DisplaySettings.PointerStyle.DOT) {
            canvas.save()
            canvas.translate(0.7f, 0.9f)
            canvas.drawPath(shape, shadow)
            canvas.restore()
        }
        canvas.drawPath(shape, fill)
        canvas.drawPath(shape, outline)
        Extensions.call { it.cursorShow(displayId, bmp, hotX, hotY) }
        Extensions.call { it.cursorMove(cursor.position.x, cursor.position.y) }
        cursorShown = true
        cursor.systemCursorVisible = true
    }

    private fun teardown() {
        handler.removeCallbacks(refreshWindows)
        shell?.detach()
        shell = null
        taskbarShown = false
        DesktopSession.openWindows = emptyList()
        if (cursorShown) Extensions.call { it.cursorHide() }
        cursorShown = false
        cursor.systemCursorVisible = false
        if (cursor.gestureBackend === backend) cursor.gestureBackend = null
        backend = null
    }

    /** Click e trascinamenti su qualsiasi finestra del monitor, eseguiti dal plugin. */
    private class RemoteGestureBackend(private val displayId: Int) : InputBackend {
        override fun tap(p: Offset) {
            Extensions.call { it.tap(displayId, p.x, p.y) }
        }

        override fun longPress(p: Offset) {
            Extensions.call { it.longPress(displayId, p.x, p.y) }
        }

        override fun beginDrag(p: Offset) {
            Extensions.call { it.beginDrag(displayId, p.x, p.y) }
        }

        override fun dragTo(p: Offset) {
            Extensions.call { it.dragTo(p.x, p.y) }
        }

        override fun endDrag() {
            Extensions.call { it.endDrag() }
        }
    }
}

/** Scrive nel campo di testo di un'altra app tramite il plugin (ACTION_SET_TEXT / ACTION_SET_SELECTION). */
private class RemoteTextTarget(private val handle: Int) : TextTarget {
    private fun state() = Extensions.call { it.fieldState(handle) }

    // Campi password, email e indirizzi delle altre app: niente suggerimenti di parole.
    override val wordSuggestions: Boolean
        get() {
            val s = state() ?: return false
            return !s.getBoolean(ExtensionsApi.FIELD_PASSWORD) &&
                WordSuggestions.inputTypeAllows(s.getInt(ExtensionsApi.FIELD_INPUT_TYPE), unknownAllowed = true)
        }

    override val text: String
        get() = state()?.getString(ExtensionsApi.FIELD_TEXT).orEmpty()

    override fun setText(text: String): Boolean = Extensions.call { it.fieldSetText(handle, text) } == true

    private fun setNodeSelection(start: Int, end: Int): Boolean =
        Extensions.call { it.fieldSetSelection(handle, start, end) } == true

    /** Testo e selezione letti insieme (una sola chiamata al plugin). */
    private fun textAndSelection(): Pair<String, Pair<Int, Int>?> {
        val s = state() ?: return "" to null
        val t = s.getString(ExtensionsApi.FIELD_TEXT).orEmpty()
        val rawStart = s.getInt(ExtensionsApi.FIELD_SEL_START, -1)
        val rawEnd = s.getInt(ExtensionsApi.FIELD_SEL_END, -1)
        if (rawStart < 0 || rawEnd < 0) return t to null
        val start = minOf(rawStart, rawEnd).coerceIn(0, t.length)
        val end = maxOf(rawStart, rawEnd).coerceIn(start, t.length)
        return t to (start to end)
    }

    override fun typeText(s: String) {
        val (t, sel) = textAndSelection()
        if (sel != null) {
            if (setText(t.substring(0, sel.first) + s + t.substring(sel.second))) {
                val pos = sel.first + s.length
                setNodeSelection(pos, pos)
            }
        } else {
            setText(t + s)
        }
    }

    override fun backspace() {
        val (t, sel) = textAndSelection()
        if (sel == null) {
            if (t.isNotEmpty()) setText(t.substring(0, t.offsetByCodePoints(t.length, -1)))
            return
        }
        val from = when {
            sel.first != sel.second -> sel.first
            sel.first > 0 -> Character.offsetByCodePoints(t, sel.first, -1)
            else -> return
        }
        if (setText(t.removeRange(from, sel.second))) {
            setNodeSelection(from, from)
        }
    }

    override fun submit(): Boolean = Extensions.call { it.fieldImeEnter(handle) } == true

    override val hasCursor: Boolean get() = true

    override fun selectAll() {
        setNodeSelection(0, text.length)
    }

    override fun moveCursor(forward: Boolean) {
        val (t, sel) = textAndSelection()
        if (sel == null) return
        val next = when {
            sel.first != sel.second -> if (forward) sel.second else sel.first
            forward -> if (sel.second < t.length) Character.offsetByCodePoints(t, sel.second, 1) else sel.second
            else -> if (sel.first > 0) Character.offsetByCodePoints(t, sel.first, -1) else sel.first
        }
        setNodeSelection(next, next)
    }

    // Se nell'app c'è del testo selezionato copiamo solo quello, altrimenti tutto il campo.
    override fun copy(cut: Boolean): String? {
        val (t, sel) = textAndSelection()
        if (sel == null || sel.first == sel.second) {
            if (cut) setText("")
            return t
        }
        if (cut && setText(t.removeRange(sel.first, sel.second))) {
            setNodeSelection(sel.first, sel.first)
        }
        return t.substring(sel.first, sel.second)
    }

    override fun paste(s: String) = typeText(s)
}
