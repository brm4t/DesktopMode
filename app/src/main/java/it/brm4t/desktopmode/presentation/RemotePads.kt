package it.brm4t.desktopmode.presentation

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.CombinedVibration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import it.brm4t.desktopmode.desktop.DesktopSession
import it.brm4t.desktopmode.desktop.PadDevices
import it.brm4t.desktopmode.remote.api.RemoteStreamApi
import kotlin.math.abs

/** Stato di un controller come lo vuole il PC (pad Xbox): tasti, grilletti 0..255, levette ±32767 (Y in alto). */
internal class PadState {
    var buttons = 0
    var hat = 0
    var lt = 0
    var rt = 0
    var lsx = 0
    var lsy = 0
    var rsx = 0
    var rsy = 0

    fun clear() {
        buttons = 0
        hat = 0
        lt = 0
        rt = 0
        lsx = 0
        lsy = 0
        rsx = 0
        rsy = 0
    }
}

/** Dove vanno i comandi dei controller (lo implementa RemoteStreamState verso il plugin). */
internal interface PadSink {
    fun sendPad(controller: Int, activeMask: Int, s: PadState)
    fun removePad(controller: Int, activeMask: Int)
    /** Modo Mouse: tasti del mouse (RemoteStreamApi.BUTTON_*), rotella in scatti (positivo = in alto / a destra), tasti. */
    fun mouseButton(button: Int, down: Boolean)
    fun mouseScroll(dx: Float, dy: Float)
    /** Modo Mouse: levetta destra, spostamento in pixel del cursore della plancia della finestra. */
    fun mouseMove(d: Offset)
    /** Modo Mouse: LB = monitor del PC successivo, Start premuto e rilasciato = schermo intero sì/no. */
    fun nextPcMonitor()
    fun toggleFullscreen()
    fun pcKey(code: Int, down: Boolean)
    fun hint(text: String)
    /** View premuto e rilasciato: il nostro menu Start (aperto = i controller tornano alla plancia). */
    fun startMenu()
}

/**
 * Controller verso il PC in Gioco dal PC: fisici interni (giocatore 1), fisici esterni
 * (giocatori 2-4, impostazione Interno/Esterno del telefono) e pad Xbox del telefono (giocatore 1
 * insieme ai fisici, o giocatore a parte). Più controller sullo stesso giocatore si sommano.
 *
 * Ogni controller ha due modi, cambiati tenendo premuto Start per un secondo (come in Moonlight):
 * - Gioco: va al PC come un pad Xbox;
 * - Mouse: levetta destra = cursore (assoluto o relativo come il mouse), sinistra = rotella,
 *   A/RT = clic, B/RB = clic destro, X = tasto centrale, croce = frecce, View = Win (Start del
 *   PC), View tenuto = il nostro menu Start.
 *
 * La vibrazione chiesta dal PC va ai controller fisici di quel giocatore (se Android lo permette)
 * e al telefono se quel giocatore usa il pad del telefono.
 */
internal class RemotePads(
    context: Context,
    private val sink: PadSink,
    /**
     * false = niente modo Mouse (WeYou): Start è un tasto come gli altri, premuto e rilasciato
     * quando lo si preme e rilascia, senza l'impulso breve né la pressione lunga.
     */
    private val mouseMode: Boolean = true,
    /**
     * Giocatore di un controller fisico deciso da chi usa i pad (WeYou: scelto nel pannello Comandi);
     * null = come Sunflower (interni = 0, esterni = 1..3). Il risultato null = controller ignorato.
     */
    private val slotFor: ((InputDevice?) -> Int?)? = null,
    /** Zona morta delle levette dei controller fisici (0..1). */
    private val deadzone: () -> Float = { STICK_DEADZONE },
    /**
     * true = vale almeno la zona morta dichiarata dal controller ("flat" di Android). false = solo
     * [deadzone], anche 0 (WeYou: levette TMR senza deriva, scelta dell'utente).
     */
    private val deviceFlat: Boolean = true,
    /** Tasto di un controller fisico come va letto (WeYou: A↔B e X↔Y scambiati per i pad scelti "per nome"). */
    private val keyMap: (InputDevice?, Int) -> Int = { _, code -> code },
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    private class Source(val key: Any) {
        val pad = PadState()
        var slot = 0
        var mouse = false
        var left = Offset.Zero
        var right = Offset.Zero
        var rtHeld = false
        var hatKeys = 0
        var startDown = false
        var startLong = false
        var startTask: Runnable? = null
        var selectDown = false
        var selectLong = false
        var selectTask: Runnable? = null
    }

    private val sources = HashMap<Any, Source>()

    /** Giocatori annunciati al PC (bit 0 = giocatore 1). */
    private var activeMask = 0
    private val lastSent = arrayOfNulls<List<Int>>(RemoteStreamApi.MAX_PADS)

    /** Pad del telefono come giocatore a parte (salvato). */
    var phoneSeparate by mutableStateOf(RemotePcs.phonePadSeparate(appContext))
        private set

    /** Pad del telefono in modo Mouse (per il pulsante sul pad). */
    var phoneMouse by mutableStateOf(false)
        private set

    fun changePhoneSeparate(on: Boolean) {
        val src = sources[PHONE]
        phoneSeparate = on
        RemotePcs.setPhonePadSeparate(appContext, on)
        if (src != null) {
            val old = src.slot
            src.pad.clear()
            push(old)
            src.slot = phoneSlot()
        }
        sink.hint(if (on) "Pad del telefono: giocatore ${phoneSlot() + 1}" else "Pad del telefono: giocatore 1")
    }

    // --- Controller collegati e scollegati

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = Unit
        override fun onInputDeviceChanged(deviceId: Int) = Unit
        override fun onInputDeviceRemoved(deviceId: Int) {
            val src = sources.remove(deviceId) ?: return
            release(src)
            push(src.slot)
        }
    }

    init {
        runCatching { appContext.getSystemService(InputManager::class.java)?.registerInputDeviceListener(deviceListener, main) }
    }

    fun dispose() {
        allGone()
        runCatching { appContext.getSystemService(InputManager::class.java)?.unregisterInputDeviceListener(deviceListener) }
    }

    // --- Controller fisici (da GamepadInput)

    /** Giocatore di un controller fisico: interno = 0, esterno = 1..3; null = esterno oltre il terzo (ignorato). */
    private fun slotOf(d: InputDevice?): Int? =
        if (slotFor != null) slotFor(d)?.takeIf { it in 0 until RemoteStreamApi.MAX_PADS }
        else if (PadDevices.isExternal(d)) PadDevices.slotOf(d).takeIf { it in 1 until RemoteStreamApi.MAX_PADS } else 0

    private fun deviceSource(e: android.view.InputEvent, slot: Int): Source =
        sources.getOrPut(e.deviceId) { Source(e.deviceId) }.also { it.slot = slot }

    fun key(e: KeyEvent): Boolean {
        val slot = slotOf(e.device) ?: return true
        return button(deviceSource(e, slot), keyMap(e.device, e.keyCode), e.action == KeyEvent.ACTION_DOWN, e.repeatCount)
    }

    fun motion(e: MotionEvent) {
        val slot = slotOf(e.device) ?: return
        val src = deviceSource(e, slot)
        val dev = e.device
        fun axis(a: Int): Float {
            val v = e.getAxisValue(a)
            val flat = dev?.getMotionRange(a, e.source)?.flat ?: 0f
            val dead = if (deviceFlat) maxOf(flat, deadzone()) else deadzone()
            return if (abs(v) < dead) 0f else v
        }
        val hasTriggers = dev?.let { d ->
            d.getMotionRange(MotionEvent.AXIS_LTRIGGER) != null || d.getMotionRange(MotionEvent.AXIS_BRAKE) != null
        } == true
        val lt = if (hasTriggers) maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)) else -1f
        val rt = if (hasTriggers) maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)) else -1f
        val hx = e.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val hat = (if (hx < -0.5f) RemoteStreamApi.PAD_LEFT else 0) or (if (hx > 0.5f) RemoteStreamApi.PAD_RIGHT else 0) or
            (if (hy < -0.5f) RemoteStreamApi.PAD_UP else 0) or (if (hy > 0.5f) RemoteStreamApi.PAD_DOWN else 0)
        sticks(
            src,
            Offset(axis(MotionEvent.AXIS_X), axis(MotionEvent.AXIS_Y)),
            Offset(axis(MotionEvent.AXIS_Z), axis(MotionEvent.AXIS_RZ)),
            lt, rt, hat,
        )
    }

    // --- Pad del telefono

    private fun phoneSource(): Source = sources.getOrPut(PHONE) { Source(PHONE) }.also { it.slot = phoneSlot() }

    /** Giocatore del pad del telefono: 1 insieme ai fisici, o il primo dopo i controller esterni. */
    private fun phoneSlot(): Int {
        if (!phoneSeparate) return 0
        val externals = PadDevices.connected().count { it.descriptor in DesktopSession.externalPads }
        return (externals + 1).coerceAtMost(RemoteStreamApi.MAX_PADS - 1)
    }

    fun phoneKey(code: Int, down: Boolean) {
        button(phoneSource(), code, down, 0)
    }

    /** Levette del pad del telefono (-1..1, Y in basso positiva come sullo schermo). */
    fun phoneSticks(left: Offset, right: Offset) {
        fun dz(o: Offset) = if (o.getDistance() < PHONE_DEADZONE) Offset.Zero else o
        sticks(phoneSource(), dz(left), dz(right), -1f, -1f, -1)
    }

    /** Pad del telefono chiuso: il PC rilascia quello che teneva premuto. */
    fun phoneClosed() {
        val src = sources.remove(PHONE) ?: return
        release(src)
        push(src.slot)
    }

    fun togglePhoneMode() = toggleMode(phoneSource())

    // --- Logica comune

    private fun button(src: Source, code: Int, down: Boolean, repeat: Int): Boolean {
        if (down && repeat > 0) return true
        if (code == KeyEvent.KEYCODE_BUTTON_START && mouseMode) {
            start(src, down)
            return true
        }
        // Modo Gioco: View è il View del pad Xbox. Modo Mouse: Start del PC, tenuto il nostro.
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT && src.mouse) {
            select(src, down)
            return true
        }
        if (src.mouse) return mouseKey(code, down)
        when (code) {
            // Grilletti digitali (controller senza asse analogico, pad del telefono).
            KeyEvent.KEYCODE_BUTTON_L2 -> src.pad.lt = if (down) 255 else 0
            KeyEvent.KEYCODE_BUTTON_R2 -> src.pad.rt = if (down) 255 else 0
            else -> {
                val flag = padFlag(code) ?: return false
                src.pad.buttons = if (down) src.pad.buttons or flag else src.pad.buttons and flag.inv()
            }
        }
        push(src.slot)
        return true
    }

    /** [lt]/[rt] < 0 = il controller non ha grilletti analogici; [hat] < 0 = niente croce a cappello. */
    private fun sticks(src: Source, left: Offset, right: Offset, lt: Float, rt: Float, hat: Int) {
        if (src.mouse) {
            src.left = left
            src.right = right
            if (rt >= 0f) {
                val held = if (src.rtHeld) rt > TRIGGER_RELEASE else rt > TRIGGER_PRESS
                if (held != src.rtHeld) {
                    src.rtHeld = held
                    sink.mouseButton(RemoteStreamApi.BUTTON_LEFT, held)
                }
            }
            if (hat >= 0) hatArrows(src, hat)
            ensureTicker()
            return
        }
        val p = src.pad
        p.lsx = stick(left.x)
        p.lsy = -stick(left.y)
        p.rsx = stick(right.x)
        p.rsy = -stick(right.y)
        if (lt >= 0f) p.lt = (lt * 255f).toInt().coerceIn(0, 255)
        if (rt >= 0f) p.rt = (rt * 255f).toInt().coerceIn(0, 255)
        if (hat >= 0) p.hat = hat
        push(src.slot)
    }

    private fun stick(v: Float) = (v * 32767f).toInt().coerceIn(-32768, 32767)

    // Start: premuto e rilasciato = Start al PC; tenuto 1 s = cambia modo (Gioco ↔ Mouse).
    private fun start(src: Source, down: Boolean) {
        if (down) {
            if (src.startDown) return
            src.startDown = true
            src.startLong = false
            val task = Runnable {
                if (src.startDown) {
                    src.startLong = true
                    toggleMode(src)
                }
            }
            src.startTask = task
            main.postDelayed(task, START_HOLD_MS)
        } else {
            src.startTask?.let { main.removeCallbacks(it) }
            src.startTask = null
            val tap = src.startDown && !src.startLong
            src.startDown = false
            // Modo Mouse: Start breve entra/esce dallo schermo intero (al PC non serve).
            if (tap && src.mouse) sink.toggleFullscreen()
            if (tap && !src.mouse) {
                src.pad.buttons = src.pad.buttons or RemoteStreamApi.PAD_START
                push(src.slot)
                main.postDelayed({
                    src.pad.buttons = src.pad.buttons and RemoteStreamApi.PAD_START.inv()
                    push(src.slot)
                }, 80)
            }
        }
    }

    /**
     * Modo Mouse, View premuto e rilasciato = Win al PC (il suo menu Start). Tenuto = il nostro
     * menu Start, solo per i controller del desktop (interni e pad del telefono): gli esterni sono
     * giocatori e il desktop non lo toccano.
     */
    private fun select(src: Source, down: Boolean) {
        if (down) {
            if (src.selectDown) return
            src.selectDown = true
            src.selectLong = false
            if (src.key != PHONE && src.slot != 0) return
            val task = Runnable {
                if (src.selectDown) {
                    src.selectLong = true
                    sink.startMenu()
                }
            }
            src.selectTask = task
            main.postDelayed(task, SELECT_HOLD_MS)
        } else {
            src.selectTask?.let { main.removeCallbacks(it) }
            src.selectTask = null
            if (!src.selectDown) return
            src.selectDown = false
            if (!src.selectLong) {
                sink.pcKey(KeyEvent.KEYCODE_META_LEFT, true)
                sink.pcKey(KeyEvent.KEYCODE_META_LEFT, false)
            }
        }
    }

    private fun toggleMode(src: Source) {
        release(src)
        src.mouse = !src.mouse
        push(src.slot)
        if (src.key == PHONE) phoneMouse = src.mouse
        sink.hint(
            if (src.mouse) "Controller in modo Mouse: levetta destra = cursore, A = clic, LB = monitor del PC, Start = schermo intero, View = Start del PC (tenuto: il nostro) · Start tenuto per tornare al Gioco"
            else "Controller in modo Gioco · Start tenuto per il modo Mouse",
        )
    }

    /** Rilascia tutto quello che [src] teneva premuto (pad e mouse). */
    private fun release(src: Source) {
        src.pad.clear()
        if (src.rtHeld) sink.mouseButton(RemoteStreamApi.BUTTON_LEFT, false)
        src.rtHeld = false
        hatArrows(src, 0)
        src.left = Offset.Zero
        src.right = Offset.Zero
    }

    /** Stato di un giocatore: somma dei suoi controller in modo Gioco. Niente controller = tolto dal PC. */
    private fun push(slot: Int) {
        if (slot !in 0 until RemoteStreamApi.MAX_PADS) return
        val bit = 1 shl slot
        val members = sources.values.filter { !it.mouse && it.slot == slot }
        if (members.isEmpty()) {
            if (activeMask and bit != 0) {
                activeMask = activeMask and bit.inv()
                lastSent[slot] = null
                sink.removePad(slot, activeMask)
            }
            return
        }
        val c = PadState()
        for (m in members) {
            val p = m.pad
            c.buttons = c.buttons or p.buttons or p.hat
            c.lt = maxOf(c.lt, p.lt)
            c.rt = maxOf(c.rt, p.rt)
            if (abs(p.lsx) + abs(p.lsy) > abs(c.lsx) + abs(c.lsy)) {
                c.lsx = p.lsx
                c.lsy = p.lsy
            }
            if (abs(p.rsx) + abs(p.rsy) > abs(c.rsx) + abs(c.rsy)) {
                c.rsx = p.rsx
                c.rsy = p.rsy
            }
        }
        val now = listOf(c.buttons, c.lt, c.rt, c.lsx, c.lsy, c.rsx, c.rsy)
        if (activeMask and bit != 0 && now == lastSent[slot]) return
        activeMask = activeMask or bit
        lastSent[slot] = now
        sink.sendPad(slot, activeMask, c)
    }

    /** La finestra non riceve più i controller (in secondo piano, Start aperto, chiusa): il PC rilascia tutto. */
    fun allGone() {
        main.removeCallbacksAndMessages(null)
        ticking = false
        sources.values.forEach {
            it.startDown = false
            it.startTask = null
            it.selectDown = false
            it.selectTask = null
            release(it)
        }
        for (slot in 0 until RemoteStreamApi.MAX_PADS) {
            val bit = 1 shl slot
            if (activeMask and bit != 0) {
                activeMask = activeMask and bit.inv()
                sink.removePad(slot, activeMask)
            }
            lastSent[slot] = null
        }
        stopAllRumble()
    }

    // --- Modo Mouse

    private fun mouseKey(code: Int, down: Boolean): Boolean {
        when (code) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_R2 -> sink.mouseButton(RemoteStreamApi.BUTTON_LEFT, down)
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_R1 -> sink.mouseButton(RemoteStreamApi.BUTTON_RIGHT, down)
            KeyEvent.KEYCODE_BUTTON_X -> sink.mouseButton(RemoteStreamApi.BUTTON_MIDDLE, down)
            KeyEvent.KEYCODE_BUTTON_L1 -> if (down) sink.nextPcMonitor()
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> sink.pcKey(code, down)
            KeyEvent.KEYCODE_BACK -> sink.pcKey(KeyEvent.KEYCODE_ESCAPE, down)
            KeyEvent.KEYCODE_BUTTON_Y -> sink.pcKey(KeyEvent.KEYCODE_ENTER, down)
            else -> Unit
        }
        return true
    }

    private fun hatArrows(src: Source, hat: Int) {
        val changed = src.hatKeys xor hat
        if (changed == 0) return
        for ((flag, code) in HAT_KEYS) {
            if (changed and flag != 0) sink.pcKey(code, hat and flag != 0)
        }
        src.hatKeys = hat
    }

    private var ticking = false
    private var lastTick = 0L

    private fun ensureTicker() {
        if (ticking) return
        if (sources.values.none { it.mouse && (it.left != Offset.Zero || it.right != Offset.Zero) }) return
        ticking = true
        lastTick = SystemClock.uptimeMillis()
        main.postDelayed(tick, TICK_MS)
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastTick).coerceIn(1, 50) / 1000f
            lastTick = now
            val movers = sources.values.filter { it.mouse && (it.left != Offset.Zero || it.right != Offset.Zero) }
            if (movers.isEmpty()) {
                ticking = false
                return
            }
            for (m in movers) {
                if (m.right != Offset.Zero) {
                    // Curva quadratica: precisi da piano, veloci a fondo corsa.
                    val d = Offset(curve(m.right.x), curve(m.right.y)) * (STICK_SPEED * dt)
                    sink.mouseMove(d)
                }
                if (m.left != Offset.Zero) sink.mouseScroll(curve(m.left.x) * SCROLL_NOTCHES * dt, -curve(m.left.y) * SCROLL_NOTCHES * dt)
            }
            main.postDelayed(this, TICK_MS)
        }
    }

    private fun curve(v: Float) = Math.copySign(v * v, v)

    // --- Vibrazione

    private val vibrating = HashSet<Any>()

    /** [phone]/[devices] = false: niente vibrazione sul telefono / sui controller (impostazioni di WeYou). */
    fun rumble(slot: Int, lowFreq: Int, highFreq: Int, phone: Boolean = true, devices: Boolean = true) {
        for (src in sources.values.filter { it.slot == slot }) {
            if (src.key == PHONE) {
                if (phone) phoneVibrate(src.key, lowFreq, highFreq)
            } else if (devices) {
                (src.key as? Int)?.let { deviceVibrate(it, lowFreq, highFreq) }
            }
        }
    }

    private fun amp(v: Int) = (v.toLong() * 255 / 65535).toInt().coerceIn(0, 255)

    private fun deviceVibrate(id: Int, low: Int, high: Int) {
        val d = InputDevice.getDevice(id) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = d.vibratorManager
                val ids = vm.vibratorIds
                if (ids.isEmpty()) return
                if (low == 0 && high == 0) {
                    vm.cancel()
                    vibrating.remove(id)
                    return
                }
                // Due motori: il primo a bassa frequenza (pesante), il secondo ad alta (leggero).
                val levels = if (ids.size >= 2) listOf(amp(low), amp(high)) else listOf(maxOf(amp(low), amp(high)))
                val combo = CombinedVibration.startParallel()
                var any = false
                ids.take(levels.size).forEachIndexed { i, vid ->
                    if (levels[i] > 0) {
                        combo.addVibrator(vid, VibrationEffect.createOneShot(RUMBLE_MS, levels[i]))
                        any = true
                    }
                }
                if (any) vm.vibrate(combo.combine()) else vm.cancel()
            } else {
                @Suppress("DEPRECATION")
                val v = d.vibrator
                if (!v.hasVibrator()) return
                val a = maxOf(amp(low), amp(high))
                if (a == 0) v.cancel() else v.vibrate(VibrationEffect.createOneShot(RUMBLE_MS, a))
            }
            vibrating.add(id)
        }
    }

    private fun phoneVibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Vibrator::class.java)
        }

    private fun phoneVibrate(key: Any, low: Int, high: Int) {
        val v = phoneVibrator() ?: return
        runCatching {
            val a = maxOf(amp(low), amp(high))
            if (a == 0) {
                v.cancel()
                vibrating.remove(key)
            } else {
                v.vibrate(VibrationEffect.createOneShot(RUMBLE_MS, if (v.hasAmplitudeControl()) a else VibrationEffect.DEFAULT_AMPLITUDE))
                vibrating.add(key)
            }
        }
    }

    private fun stopAllRumble() {
        for (k in vibrating.toList()) {
            if (k == PHONE) phoneVibrate(k, 0, 0) else (k as? Int)?.let { deviceVibrate(it, 0, 0) }
        }
        vibrating.clear()
    }

    private fun padFlag(code: Int): Int? = when (code) {
        KeyEvent.KEYCODE_BUTTON_A -> RemoteStreamApi.PAD_A
        KeyEvent.KEYCODE_BUTTON_B -> RemoteStreamApi.PAD_B
        KeyEvent.KEYCODE_BUTTON_X -> RemoteStreamApi.PAD_X
        KeyEvent.KEYCODE_BUTTON_Y -> RemoteStreamApi.PAD_Y
        KeyEvent.KEYCODE_BUTTON_L1 -> RemoteStreamApi.PAD_LB
        KeyEvent.KEYCODE_BUTTON_R1 -> RemoteStreamApi.PAD_RB
        KeyEvent.KEYCODE_BUTTON_THUMBL -> RemoteStreamApi.PAD_LS_CLICK
        KeyEvent.KEYCODE_BUTTON_THUMBR -> RemoteStreamApi.PAD_RS_CLICK
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BACK -> RemoteStreamApi.PAD_BACK
        KeyEvent.KEYCODE_BUTTON_MODE -> RemoteStreamApi.PAD_GUIDE
        // Arriva qui solo senza modo Mouse (con il modo Mouse lo gestisce start()).
        KeyEvent.KEYCODE_BUTTON_START -> RemoteStreamApi.PAD_START
        KeyEvent.KEYCODE_DPAD_UP -> RemoteStreamApi.PAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> RemoteStreamApi.PAD_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> RemoteStreamApi.PAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> RemoteStreamApi.PAD_RIGHT
        else -> null
    }

    private companion object {
        const val PHONE = "phone"
        const val START_HOLD_MS = 1_000L
        /** Modo Mouse: View tenuto oltre questo tempo apre il nostro menu Start invece di quello del PC. */
        const val SELECT_HOLD_MS = 500L
        const val TICK_MS = 16L
        const val STICK_DEADZONE = 0.15f
        const val PHONE_DEADZONE = 0.08f
        const val TRIGGER_PRESS = 0.5f
        const val TRIGGER_RELEASE = 0.3f
        /** Cursore a levetta tutta spinta: come il controller sul desktop. */
        const val STICK_SPEED = 900f
        /** Rotella a levetta tutta spinta: scatti al secondo. */
        const val SCROLL_NOTCHES = 12f
        /** La vibrazione resta finché il PC non manda lo stop (o un nuovo valore). */
        const val RUMBLE_MS = 60_000L
        val HAT_KEYS = listOf(
            RemoteStreamApi.PAD_UP to KeyEvent.KEYCODE_DPAD_UP,
            RemoteStreamApi.PAD_DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
            RemoteStreamApi.PAD_LEFT to KeyEvent.KEYCODE_DPAD_LEFT,
            RemoteStreamApi.PAD_RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
        )
    }
}

/**
 * Pad Xbox sul telefono per Gioco dal PC: un controller vero per il PC (giocatore 1 insieme ai
 * controller fisici, o giocatore a parte), con il modo Mouse per il desktop del PC.
 */
@Composable
fun RemoteStreamPad(state: RemoteStreamState, onClose: () -> Unit) {
    LandscapeFullscreenEffect()
    val pads = state.pads
    var left by remember { mutableStateOf(Offset.Zero) }
    var right by remember { mutableStateOf(Offset.Zero) }
    DisposableEffect(state) { onDispose { pads.phoneClosed() } }
    val gray = Color(0xFF8A8F99)
    val mouse = pads.phoneMouse

    @Composable
    fun key(label: String, code: Int, color: Color, modifier: Modifier, size: Float = 15f) {
        GamePadButton(label, color, modifier, fontSize = size, onRelease = { pads.phoneKey(code, false) }) { pads.phoneKey(code, true) }
    }

    Column(
        Modifier.fillMaxSize().background(Color(0xFF0B0D14)).safeDrawingPadding().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(40.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GameSmallButton(if (mouse) "🖱 Modo Mouse (tocca per Gioco)" else "🎮 Modo Gioco (tocca per Mouse)", Modifier.weight(1.6f)) {
                pads.togglePhoneMode()
            }
            GameSmallButton(if (pads.phoneSeparate) "👥 Giocatore a parte" else "👤 Giocatore 1", Modifier.weight(1.2f)) {
                pads.changePhoneSeparate(!pads.phoneSeparate)
            }
            GameSmallButton("Touchpad", Modifier.weight(0.8f), onClick = onClose)
        }
        Row(Modifier.fillMaxWidth().height(46.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            key(if (mouse) "LT" else "LT", KeyEvent.KEYCODE_BUTTON_L2, gray, Modifier.weight(1f), 12f)
            key(if (mouse) "LB\nMonitor" else "LB", KeyEvent.KEYCODE_BUTTON_L1, gray, Modifier.weight(1f), 12f)
            Spacer(Modifier.weight(0.2f))
            key(if (mouse) "View\nStart PC" else "View", KeyEvent.KEYCODE_BUTTON_SELECT, gray, Modifier.weight(0.8f), 11f)
            key("Guida", KeyEvent.KEYCODE_BUTTON_MODE, gray, Modifier.weight(0.8f), 11f)
            key(if (mouse) "Menu\n⛶" else "Menu", KeyEvent.KEYCODE_BUTTON_START, gray, Modifier.weight(0.8f), 11f)
            Spacer(Modifier.weight(0.2f))
            key(if (mouse) "RB\nClic dx" else "RB", KeyEvent.KEYCODE_BUTTON_R1, gray, Modifier.weight(1f), 12f)
            key(if (mouse) "RT\nClic" else "RT", KeyEvent.KEYCODE_BUTTON_R2, gray, Modifier.weight(1f), 12f)
        }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GameJoystick("rsL", Color(0xFF6EA8FE), if (mouse) "Rotella" else "Levetta", Modifier.weight(1.2f).fillMaxWidth()) {
                    left = it
                    pads.phoneSticks(left, right)
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Croce.
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val c = Color(0xFF6B7180)
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            key("▲", KeyEvent.KEYCODE_DPAD_UP, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 16f)
                        }
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                            key("◀", KeyEvent.KEYCODE_DPAD_LEFT, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 16f)
                            Spacer(Modifier.fillMaxHeight().aspectRatio(0.8f))
                            key("▶", KeyEvent.KEYCODE_DPAD_RIGHT, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 16f)
                        }
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            key("▼", KeyEvent.KEYCODE_DPAD_DOWN, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 16f)
                        }
                    }
                    key("L3", KeyEvent.KEYCODE_BUTTON_THUMBL, gray, Modifier.weight(0.35f).fillMaxHeight(), 12f)
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1.2f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        key(if (mouse) "Y\nInvio" else "Y", KeyEvent.KEYCODE_BUTTON_Y, Color(0xFFF1C40F), Modifier.fillMaxHeight().aspectRatio(1.4f), 14f)
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                        key(if (mouse) "X\nCentrale" else "X", KeyEvent.KEYCODE_BUTTON_X, Color(0xFF3498DB), Modifier.fillMaxHeight().aspectRatio(1.4f), 14f)
                        Spacer(Modifier.fillMaxHeight().aspectRatio(0.6f))
                        key(if (mouse) "B\nClic dx" else "B", KeyEvent.KEYCODE_BUTTON_B, Color(0xFFE74C3C), Modifier.fillMaxHeight().aspectRatio(1.4f), 14f)
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        key(if (mouse) "A\nClic" else "A", KeyEvent.KEYCODE_BUTTON_A, Color(0xFF5CB85C), Modifier.fillMaxHeight().aspectRatio(1.4f), 14f)
                    }
                }
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    key("R3", KeyEvent.KEYCODE_BUTTON_THUMBR, gray, Modifier.weight(0.35f).fillMaxHeight(), 12f)
                    GameJoystick("rsR", Color(0xFFB9AEF0), if (mouse) "Cursore" else "Levetta", Modifier.weight(1f).fillMaxHeight()) {
                        right = it
                        pads.phoneSticks(left, right)
                    }
                }
            }
        }
    }
}
