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
            Log.i(TAG, "start ${width}x$height")
            if (surface == null) return
            val s = MoonlightSession(this@StreamService, surface, options?.getString(RemoteStreamApi.OPT_HOST)) { state, message ->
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
            Log.i(TAG, "surfaceChanged ${width}x$height")
            if (surface != null) synchronized(lock) { session }?.changeSurface(surface)
        }

        override fun stop() {
            Log.i(TAG, "stop")
            stopStream()
        }

        override fun pointerMove(x: Float, y: Float) {
            synchronized(lock) { session }?.pointer(x, y)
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

        override fun gamepad(buttons: Int, leftTrigger: Int, rightTrigger: Int, lsX: Int, lsY: Int, rsX: Int, rsY: Int) {
            synchronized(lock) { session }?.gamepad(buttons, leftTrigger, rightTrigger, lsX, lsY, rsX, rsY)
        }

        override fun gamepadGone() {
            synchronized(lock) { session }?.gamepadGone()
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
