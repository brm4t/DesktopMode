package it.brm4t.desktopmode.extensions

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import it.brm4t.desktopmode.extensions.api.ExtensionsApi

/**
 * Servizio di accessibilità del plugin. Fa solo quello che all'app serve e che senza accessibilità
 * non si può: gesti su QUALSIASI finestra del monitor, Indietro/Recenti, elenco delle finestre,
 * scrittura nei campi di testo delle altre app e il cursore sopra tutte le finestre.
 * Cosa fare e quando lo decide l'app (ExternalAppsDriver), tramite [ExtensionsService].
 */
class AccessService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val gestures = GestureEngine(this)
    private val cursor = CursorOverlay(this)

    /** Campi di testo dati all'app: numero → nodo (gli ultimi pochi, i vecchi non servono più). */
    private val fields = LinkedHashMap<Int, AccessibilityNodeInfo>()
    private var nextField = 1

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        PluginState.notifyStatus(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        shutdown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        if (instance !== this) return
        instance = null
        handler.post { cursor.hide() }
        synchronized(fields) { fields.clear() }
        PluginState.notifyStatus(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> PluginState.notifyWindows()
        }
    }

    override fun onInterrupt() = Unit

    // ---------------------------------------------------------------- Gesti (dal thread del binder)

    fun tap(displayId: Int, x: Float, y: Float) = handler.post { gestures.tap(displayId, x, y) }
    fun longPress(displayId: Int, x: Float, y: Float) = handler.post { gestures.longPress(displayId, x, y) }
    fun beginDrag(displayId: Int, x: Float, y: Float) = handler.post { gestures.beginDrag(displayId, x, y) }
    fun dragTo(x: Float, y: Float) = handler.post { gestures.dragTo(x, y) }
    fun endDrag() = handler.post { gestures.endDrag() }

    // ---------------------------------------------------------------- Cursore

    fun cursorShow(displayId: Int, image: Bitmap?, hotX: Int, hotY: Int) =
        handler.post { cursor.show(displayId, image, hotX, hotY) }

    fun cursorMove(x: Float, y: Float) = handler.post { cursor.move(x, y) }
    fun cursorPressed(pressed: Boolean) = handler.post { cursor.pressed(pressed) }
    fun cursorHide() = handler.post { cursor.hide() }

    // ---------------------------------------------------------------- Finestre

    /** Finestre del display, dalla più in alto. Vuoto prima di Android 11. */
    private fun windowsOf(displayId: Int): List<AccessibilityWindowInfo> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return runCatching { windowsOnAllDisplays.get(displayId) }.getOrNull().orEmpty()
    }

    fun windowsBundle(displayId: Int): Bundle {
        val list = windowsOf(displayId)
        return Bundle().apply {
            putStringArray(ExtensionsApi.WIN_TITLES, list.map { it.title?.toString().orEmpty() }.toTypedArray())
            putStringArray(
                ExtensionsApi.WIN_PACKAGES,
                list.map { runCatching { it.root?.packageName?.toString() }.getOrNull().orEmpty() }.toTypedArray(),
            )
            putIntArray(ExtensionsApi.WIN_TYPES, list.map { it.type }.toIntArray())
            putBooleanArray(ExtensionsApi.WIN_FOCUSED, list.map { it.isFocused }.toBooleanArray())
        }
    }

    // ---------------------------------------------------------------- Campi di testo

    fun focusedField(displayId: Int): Int {
        // Solo campi delle ALTRE app: nei campi dell'app (desktop, plancia) scrive già lei, e
        // chiedere a un suo campo testo e selezione la fermerebbe (risponde dal thread principale).
        val node = windowsOf(displayId).firstNotNullOfOrNull { w ->
            val root = runCatching { w.root }.getOrNull() ?: return@firstNotNullOfOrNull null
            if (root.packageName?.toString() == ExtensionsApi.APP_PACKAGE) return@firstNotNullOfOrNull null
            runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.takeIf { it.isEditable }
        } ?: return 0
        synchronized(fields) {
            // Stesso campo di prima: stesso numero (l'app lo chiede spesso).
            fields.entries.firstOrNull { it.value == node }?.let { return it.key }
            val id = nextField++
            fields[id] = node
            while (fields.size > MAX_FIELDS) fields.remove(fields.keys.first())
            return id
        }
    }

    private fun field(handle: Int): AccessibilityNodeInfo? = synchronized(fields) { fields[handle] }

    fun fieldState(handle: Int): Bundle? {
        val node = field(handle) ?: return null
        if (!node.refresh()) return null
        val hint = node.isShowingHintText
        return Bundle().apply {
            putString(ExtensionsApi.FIELD_TEXT, if (hint) "" else node.text?.toString().orEmpty())
            putBoolean(ExtensionsApi.FIELD_SHOWING_HINT, hint)
            putInt(ExtensionsApi.FIELD_SEL_START, node.textSelectionStart)
            putInt(ExtensionsApi.FIELD_SEL_END, node.textSelectionEnd)
            putBoolean(ExtensionsApi.FIELD_PASSWORD, node.isPassword)
            putInt(ExtensionsApi.FIELD_INPUT_TYPE, node.inputType)
        }
    }

    fun fieldSetText(handle: Int, text: String?): Boolean = field(handle)?.performAction(
        AccessibilityNodeInfo.ACTION_SET_TEXT,
        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text.orEmpty()) },
    ) == true

    fun fieldSetSelection(handle: Int, start: Int, end: Int): Boolean = field(handle)?.performAction(
        AccessibilityNodeInfo.ACTION_SET_SELECTION,
        Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        },
    ) == true

    fun fieldImeEnter(handle: Int): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            field(handle)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true

    companion object {
        private const val MAX_FIELDS = 6

        /** Servizio acceso (null = accessibilità spenta per il plugin). */
        @Volatile
        var instance: AccessService? = null
            private set
    }
}

/**
 * Click e trascinamenti su qualsiasi finestra del display, con i gesti dell'accessibilità.
 * I trascinamenti sono "in streaming": ogni segmento continua il precedente (continueStroke).
 * Solo dal thread principale.
 */
private class GestureEngine(private val service: AccessibilityService) {
    private var stroke: StrokeDescription? = null
    private var displayId = 0
    private var lastX = 0f
    private var lastY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var active = false
    private var inFlight = false
    private var ending = false

    private val callback = object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
            inFlight = false
            if (stroke?.willContinue() == false) resetDrag() else pump()
        }

        override fun onCancelled(gestureDescription: GestureDescription?) {
            resetDrag()
        }
    }

    fun tap(display: Int, x: Float, y: Float) {
        dispatchSingle(display, StrokeDescription(pointPath(x, y), 0, 40))
    }

    fun longPress(display: Int, x: Float, y: Float) {
        dispatchSingle(display, StrokeDescription(pointPath(x, y), 0, ViewConfiguration.getLongPressTimeout() + 200L))
    }

    fun beginDrag(display: Int, x: Float, y: Float) {
        resetDrag()
        displayId = display
        active = true
        lastX = x
        lastY = y
        targetX = x
        targetY = y
        pump()
    }

    fun dragTo(x: Float, y: Float) {
        if (!active) return
        targetX = x
        targetY = y
        pump()
    }

    fun endDrag() {
        if (!active) return
        ending = true
        pump()
    }

    private fun pump() {
        if (!active || inFlight) return
        val prev = stroke
        if (prev != null && targetX == lastX && targetY == lastY && !ending) return
        val path = Path().apply {
            moveTo(lastX, lastY)
            lineTo(targetX, targetY)
        }
        val willContinue = !ending
        val next = prev?.continueStroke(path, 0, SEGMENT_MS, willContinue)
            ?: StrokeDescription(path, 0, SEGMENT_MS, willContinue)
        lastX = targetX
        lastY = targetY
        stroke = next
        inFlight = true
        val ok = runCatching { service.dispatchGesture(build(displayId, next), callback, null) }.getOrDefault(false)
        if (!ok) resetDrag()
    }

    private fun resetDrag() {
        stroke = null
        active = false
        inFlight = false
        ending = false
    }

    private fun dispatchSingle(display: Int, s: StrokeDescription) {
        resetDrag()
        runCatching { service.dispatchGesture(build(display, s), null, null) }
    }

    private fun build(display: Int, s: StrokeDescription): GestureDescription {
        val b = GestureDescription.Builder().addStroke(s)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) b.setDisplayId(display)
        return b.build()
    }

    private fun pointPath(x: Float, y: Float) = Path().apply {
        moveTo(x, y)
        lineTo(x, y)
    }

    private companion object {
        const val SEGMENT_MS = 16L
    }
}
