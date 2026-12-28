// SPDX-License-Identifier: GPL-3.0-or-later
// Plugin "Gioco dal PC" per DesktopMode. Questo modulo è distribuito con licenza GNU GPL v3 o
// successiva (vedi LICENSE in questa cartella); il resto dell'app no.
package it.brm4t.desktopmode.moonlight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.KeyEvent
import android.view.Surface
import it.brm4t.desktopmode.remote.api.IRemoteStream
import it.brm4t.desktopmode.remote.api.IRemoteStreamCallback
import it.brm4t.desktopmode.remote.api.RemoteStreamApi

private const val TAG = "FDC-Remote"

/**
 * Servizio del plugin: il desktop si collega (bindService) e gli dà una Surface.
 * PROTOTIPO: al posto del video di Moonlight disegna un colore che cambia, il puntatore e l'ultimo
 * tasto, per provare il collegamento fra i due processi, la Surface sul monitor e la durata del
 * processo su HyperOS. Le chiamate arrivano su thread binder diversi: lo stato è sotto [lock].
 */
class StreamService : Service() {
    private val lock = Any()
    private var renderer: DemoRenderer? = null
    private var callback: IRemoteStreamCallback? = null

    private val binder = object : IRemoteStream.Stub() {
        override fun apiVersion(): Int = RemoteStreamApi.VERSION

        override fun start(options: Bundle?, surface: Surface?, width: Int, height: Int, cb: IRemoteStreamCallback?) {
            Log.i(TAG, "start ${width}x$height")
            synchronized(lock) {
                renderer?.stop()
                callback = cb
                renderer = surface?.let { DemoRenderer(it, width, height).also(DemoRenderer::start) }
            }
            goForeground()
            notify(RemoteStreamApi.STATE_STREAMING, "Prototipo collegato")
        }

        override fun surfaceChanged(surface: Surface?, width: Int, height: Int) {
            Log.i(TAG, "surfaceChanged ${width}x$height")
            synchronized(lock) {
                val old = renderer
                old?.stop()
                renderer = surface?.let { s ->
                    DemoRenderer(s, width, height).also {
                        old?.copyInputTo(it)
                        it.start()
                    }
                }
            }
        }

        override fun stop() {
            Log.i(TAG, "stop")
            stopStream()
        }

        override fun pointerMove(x: Float, y: Float) {
            synchronized(lock) { renderer?.pointer(x, y) }
        }

        override fun pointerButton(button: Int, down: Boolean) {
            synchronized(lock) { renderer?.button(button, down) }
        }

        override fun scroll(dx: Float, dy: Float) {
            synchronized(lock) { renderer?.text("Rotellina ${"%+.1f".format(dy)}") }
        }

        override fun key(keyCode: Int, metaState: Int, down: Boolean) {
            if (!down) return
            synchronized(lock) { renderer?.text("Tasto ${KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")}") }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        Log.i(TAG, "Desktop scollegato")
        stopStream()
        return false
    }

    override fun onDestroy() {
        stopStream()
        super.onDestroy()
    }

    private fun stopStream() {
        synchronized(lock) {
            renderer?.stop()
            renderer = null
            callback = null
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun notify(state: Int, message: String) {
        val cb = synchronized(lock) { callback } ?: return
        runCatching { cb.onState(state, message) }
    }

    /**
     * Servizio in primo piano mentre si gioca. Il servizio è solo "collegato": prima lo si avvia
     * (startService), poi startForeground. Se il sistema non lo permette (avvio dallo sfondo)
     * si va avanti lo stesso: il collegamento col desktop in primo piano tiene già vivo il processo.
     * Il risultato va nel log: è una delle cose da scoprire su HyperOS.
     */
    private fun goForeground() {
        runCatching {
            startService(Intent(this, StreamService::class.java))
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Gioco dal PC", NotificationManager.IMPORTANCE_LOW))
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_plugin)
                .setContentTitle("Gioco dal PC")
                .setContentText("Collegato al desktop")
                .setOngoing(true)
                .build()
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }.onSuccess { Log.i(TAG, "Servizio in primo piano: sì") }
            .onFailure { Log.w(TAG, "Servizio in primo piano: no (${it.javaClass.simpleName}: ${it.message})") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private companion object {
        const val CHANNEL = "stream"
        const val NOTIFICATION_ID = 1
    }
}

/**
 * Disegno di prova sulla Surface, ~30 fotogrammi al secondo su un thread suo: sfondo che cambia
 * colore lentamente, quadrato dove sta il puntatore (pieno = tasto premuto), testo con l'ultimo
 * evento e i fotogrammi al secondo. Serve a vedere a occhio latenza del mouse e fluidità.
 */
private class DemoRenderer(private val surface: Surface, private val width: Int, private val height: Int) {
    @Volatile private var running = false
    @Volatile private var px = 0.5f
    @Volatile private var py = 0.5f
    @Volatile private var pressed = 0
    @Volatile private var last = "Muovi il mouse, clicca, premi un tasto"
    private var thread: Thread? = null

    fun pointer(x: Float, y: Float) {
        px = x
        py = y
    }

    fun button(button: Int, down: Boolean) {
        pressed = if (down) button else 0
        val name = when (button) {
            RemoteStreamApi.BUTTON_LEFT -> "sinistro"
            RemoteStreamApi.BUTTON_RIGHT -> "destro"
            else -> "centrale"
        }
        last = "Tasto $name ${if (down) "premuto" else "rilasciato"}"
    }

    fun text(t: String) {
        last = t
    }

    fun copyInputTo(other: DemoRenderer) {
        other.px = px
        other.py = py
        other.last = last
    }

    fun start() {
        running = true
        thread = Thread({ loop() }, "FDC-RemoteDemo").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.let { if (it !== Thread.currentThread()) runCatching { it.join(500) } }
        thread = null
    }

    private fun loop() {
        val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = height / 18f
        }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = height / 30f
        }
        val box = Paint(Paint.ANTI_ALIAS_FLAG)
        val hsv = floatArrayOf(0f, 0.55f, 0.35f)
        var frames = 0
        var fps = 0
        var since = System.nanoTime()
        while (running) {
            val t0 = System.nanoTime()
            val canvas = runCatching { surface.lockHardwareCanvas() }.getOrNull()
            if (canvas == null) {
                // Surface non più valida (il desktop l'ha lasciata): ci si ferma.
                Log.w(TAG, "Surface non disponibile")
                break
            }
            try {
                hsv[0] = (hsv[0] + 0.6f) % 360f
                canvas.drawColor(Color.HSVToColor(hsv))
                canvas.drawText("Gioco dal PC — prototipo del plugin", width * 0.05f, height * 0.12f, big)
                canvas.drawText(last, width * 0.05f, height * 0.2f, small)
                canvas.drawText("$fps fotogrammi/s  ·  ${width}x$height", width * 0.05f, height * 0.26f, small)
                val s = height / 14f
                val x = px * width
                val y = py * height
                box.color = Color.WHITE
                box.style = if (pressed != 0) Paint.Style.FILL else Paint.Style.STROKE
                box.strokeWidth = 4f
                canvas.drawRect(x - s / 2, y - s / 2, x + s / 2, y + s / 2, box)
            } finally {
                runCatching { surface.unlockCanvasAndPost(canvas) }
            }
            frames++
            val now = System.nanoTime()
            if (now - since >= 1_000_000_000L) {
                fps = frames
                frames = 0
                since = now
            }
            val sleepMs = 33L - (now - t0) / 1_000_000L
            if (sleepMs > 0) runCatching { Thread.sleep(sleepMs) }
        }
    }
}
