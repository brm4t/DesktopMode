// SPDX-License-Identifier: GPL-3.0-or-later
// Plugin "Sunflower" (gioco dal PC) per DesktopMode, basato su Moonlight. Questo modulo è distribuito con licenza GNU GPL v3 o
// successiva (vedi LICENSE in questa cartella); il resto dell'app no.
package it.brm4t.desktopmode.moonlight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.Surface
import it.brm4t.desktopmode.remote.api.IRemoteStream
import it.brm4t.desktopmode.remote.api.IRemoteStreamCallback
import it.brm4t.desktopmode.remote.api.RemoteStreamApi

private const val TAG = "FDC-Remote"

/**
 * Servizio del plugin: il desktop si collega (bindService), gli dà la Surface della sua finestra e
 * gli manda mouse e tastiera; qui una [MoonlightSession] fa il resto (Sunshine sul PC → video e
 * audio). Le chiamate arrivano su thread binder diversi: lo stato è sotto [lock].
 */
class StreamService : Service() {
    private val lock = Any()
    private var session: MoonlightSession? = null
    private var callback: IRemoteStreamCallback? = null

    private val binder = object : IRemoteStream.Stub() {
        override fun apiVersion(): Int = RemoteStreamApi.VERSION

        override fun start(options: Bundle?, surface: Surface?, width: Int, height: Int, cb: IRemoteStreamCallback?) {
            if (surface == null) return
            val o = options ?: Bundle()
            // Qualità: quella scelta nel desktop, altrimenti 1080p a 60 fps e 20 Mbit/s.
            val s = MoonlightSession(
                this@StreamService, surface, o.getString(RemoteStreamApi.OPT_HOST),
                width = o.getInt(RemoteStreamApi.OPT_WIDTH, 1920).coerceIn(640, 7680),
                height = o.getInt(RemoteStreamApi.OPT_HEIGHT, 1080).coerceIn(360, 4320),
                fps = o.getInt(RemoteStreamApi.OPT_FPS, 60).coerceIn(30, 240),
                bitrateKbps = o.getInt(RemoteStreamApi.OPT_BITRATE_KBPS, 20_000).coerceIn(1_000, 300_000),
                appTitle = o.getString(RemoteStreamApi.OPT_APP),
                virtualDisplay = o.getBoolean(RemoteStreamApi.OPT_VIRTUAL_DISPLAY, false),
                onConflict = o.getInt(RemoteStreamApi.OPT_ON_CONFLICT, RemoteStreamApi.CONFLICT_ASK),
                onApps = { titles, running ->
                    val c = synchronized(lock) { callback }
                    if (c != null) runCatching { c.onApps(titles, running) }
                },
                onRumble = { controller, low, high ->
                    val c = synchronized(lock) { callback }
                    if (c != null) runCatching { c.onRumble(controller, low, high) }
                },
            ) { state, message ->
                val c = synchronized(lock) { callback } ?: return@MoonlightSession
                runCatching { c.onState(state, message) }
            }
            synchronized(lock) {
                session?.stop()
                callback = cb
                session = s
            }
            goForeground()
            s.start()
        }

        override fun surfaceChanged(surface: Surface?, width: Int, height: Int) {
            if (surface != null) synchronized(lock) { session }?.changeSurface(surface)
        }

        override fun surfaceDetached() {
            synchronized(lock) { session }?.detachSurface()
        }

        override fun stop() {
            stopStream()
        }

        override fun quitApp() {
            val s = synchronized(lock) { session }
            if (s != null) {
                s.quitOnPc()
            } else {
                val c = synchronized(lock) { callback }
                if (c != null) runCatching { c.onState(RemoteStreamApi.STATE_CLOSED, "Non collegato al PC: niente da chiudere") }
            }
        }

        override fun pointerMove(x: Float, y: Float) {
            synchronized(lock) { session }?.pointer(x, y)
        }

        override fun pointerMoveRelative(dx: Int, dy: Int) {
            synchronized(lock) { session }?.mouseMove(dx, dy)
        }

        override fun pointerButton(button: Int, down: Boolean) {
            synchronized(lock) { session }?.button(button, down)
        }

        override fun scroll(dx: Float, dy: Float) {
            synchronized(lock) { session }?.scroll(dx, dy)
        }

        override fun key(keyCode: Int, metaState: Int, down: Boolean) {
            synchronized(lock) { session }?.key(keyCode, metaState, down)
        }

        override fun gamepad(
            controller: Int, activeMask: Int, buttons: Int, leftTrigger: Int, rightTrigger: Int,
            lsX: Int, lsY: Int, rsX: Int, rsY: Int,
        ) {
            synchronized(lock) { session }?.gamepad(controller, activeMask, buttons, leftTrigger, rightTrigger, lsX, lsY, rsX, rsY)
        }

        override fun gamepadRemoved(controller: Int, activeMask: Int) {
            synchronized(lock) { session }?.gamepadRemoved(controller, activeMask)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        stopStream()
        return false
    }

    override fun onDestroy() {
        stopStream()
        super.onDestroy()
    }

    private fun stopStream() {
        synchronized(lock) {
            session?.stop()
            session = null
            callback = null
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    /**
     * Servizio in primo piano mentre si gioca. Il servizio è solo "collegato": prima lo si avvia
     * (startService), poi startForeground. Se il sistema non lo permette (avvio dallo sfondo)
     * si va avanti lo stesso: il collegamento col desktop in primo piano tiene già vivo il processo.
     */
    private fun goForeground() {
        runCatching {
            startService(Intent(this, StreamService::class.java))
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sunflower", NotificationManager.IMPORTANCE_LOW))
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notify_sunflower)
                .setContentTitle("Sunflower")
                .setContentText("Collegato al desktop")
                .setOngoing(true)
                .build()
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }.onFailure { Log.w(TAG, "Servizio in primo piano non concesso: ${it.javaClass.simpleName}") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private companion object {
        const val CHANNEL = "stream"
        const val NOTIFICATION_ID = 1
    }
}
