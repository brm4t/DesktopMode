// SPDX-License-Identifier: GPL-3.0-or-later
// Plugin "Sunflower" (gioco dal PC) per DesktopMode, basato su Moonlight. Questo modulo è distribuito con licenza GNU GPL v3 o
// successiva (vedi LICENSE in questa cartella); il resto dell'app no.
package it.brm4t.desktopmode.moonlight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
    private val main = Handler(Looper.getMainLooper())

    /** Sessione sospesa senza plancia: se non arriva un nuovo start() la si chiude sul PC. */
    private var orphan: MoonlightSession? = null

    /** Chiusure sul PC in corso (il servizio resta vivo finché non finiscono). */
    private var quitting = 0

    private val quitOrphan = Runnable {
        val s = synchronized(lock) { orphan.also { orphan = null } } ?: return@Runnable
        Log.i(TAG, "Nessuna plancia da un minuto: chiudo l'app sul PC")
        quitOnPc(s)
    }

    private val binder = object : IRemoteStream.Stub() {
        override fun apiVersion(): Int = RemoteStreamApi.VERSION

        // Per i Consumi del desktop: la rete del video e la CPU del plugin stanno sul nostro uid,
        // che il desktop non può leggere. Il video lo decodifica il sistema (mediaserver): non è qui.
        override fun usage(): LongArray {
            val uid = android.os.Process.myUid()
            return longArrayOf(
                android.os.Process.myPid().toLong(),
                android.os.Process.getElapsedCpuTime(),
                android.net.TrafficStats.getUidRxBytes(uid).coerceAtLeast(0),
                android.net.TrafficStats.getUidTxBytes(uid).coerceAtLeast(0),
            )
        }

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
                // Si ricollega: la sessione sospesa sul PC si riprende, niente chiusura.
                orphan = null
            }
            main.removeCallbacks(quitOrphan)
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

        override fun pause(quitAfterMs: Long) {
            val s = synchronized(lock) {
                session.also {
                    session = null
                    callback = null
                }
            } ?: return finishIfIdle()
            val launched = s.launched
            s.stop()
            if (!launched) return finishIfIdle()
            synchronized(lock) { orphan = s }
            main.removeCallbacks(quitOrphan)
            main.postDelayed(quitOrphan, quitAfterMs.coerceIn(0, 10 * 60_000L))
            notifyText("In pausa: se non torni chiudo l'app sul PC")
        }

        override fun quitApp() {
            // La sessione esce da [session] (lo stop() e l'unbind che seguono non la toccano) ma
            // il callback resta: STATE_CLOSED deve arrivare al desktop.
            val s = synchronized(lock) { session.also { session = null } }
            if (s != null) {
                quitOnPc(s)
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

    /**
     * Nessun desktop collegato. Se c'è ancora una sessione il desktop non ha chiamato né stop()
     * né pause(): è morto (app uccisa), quindi si chiude tutto anche sul PC. Una sessione
     * sospesa invece aspetta il suo minuto.
     */
    override fun onUnbind(intent: Intent?): Boolean {
        val s = synchronized(lock) {
            session.also {
                session = null
                callback = null
            }
        }
        if (s != null && s.launched) {
            Log.i(TAG, "Desktop sparito durante lo streaming: chiudo l'app sul PC")
            quitOnPc(s)
        } else {
            s?.stop()
            finishIfIdle()
        }
        return false
    }

    /** Chiude [s] sul PC tenendo vivo il servizio fino alla risposta. */
    private fun quitOnPc(s: MoonlightSession) {
        synchronized(lock) { quitting++ }
        notifyText("Chiudo l'app sul PC…", disconnectButton = false)
        s.quitOnPc {
            main.post {
                synchronized(lock) { quitting-- }
                finishIfIdle()
            }
        }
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
        finishIfIdle()
    }

    /** Niente sessione, niente sospesa da chiudere, niente chiusura in corso: il servizio finisce. */
    private fun finishIfIdle() {
        val idle = synchronized(lock) { session == null && orphan == null && quitting == 0 }
        if (!idle) return
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun notifyText(text: String, disconnectButton: Boolean = true) {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text, disconnectButton))
        }
    }

    /** Notifica del servizio, col tasto «Scollega» (come quello nella barra di Sunflower). */
    private fun notification(text: String, disconnectButton: Boolean = true): Notification {
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify_sunflower)
            .setContentTitle("Sunflower")
            .setContentText(text)
            .setOngoing(true)
        if (disconnectButton) {
            val pi = PendingIntent.getService(
                this, 0, Intent(this, StreamService::class.java).setAction(ACTION_DISCONNECT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notify_sunflower), "Scollega", pi).build())
        }
        return b.build()
    }

    /**
     * «Scollega» dalla notifica: come quello della barra, chiude lo streaming e l'app sul PC (anche
     * quella in pausa senza plancia). Il desktop lo sa da STATE_CLOSED e torna alla scelta del PC.
     * Se lo streaming non era ancora partito sul PC non si chiude niente: solo il collegamento.
     */
    private fun disconnectFromNotification() {
        val (s, o) = synchronized(lock) {
            (session to orphan).also {
                session = null
                orphan = null
            }
        }
        main.removeCallbacks(quitOrphan)
        o?.let { quitOnPc(it) }
        when {
            s == null -> Unit
            s.launched -> quitOnPc(s)
            else -> {
                s.stop()
                val c = synchronized(lock) { callback }
                if (c != null) runCatching { c.onState(RemoteStreamApi.STATE_CLOSED, "") }
            }
        }
        finishIfIdle()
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
            startForeground(NOTIFICATION_ID, notification("Collegato al desktop"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }.onFailure { Log.w(TAG, "Servizio in primo piano non concesso: ${it.javaClass.simpleName}") }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) disconnectFromNotification()
        return START_NOT_STICKY
    }

    private companion object {
        const val ACTION_DISCONNECT = "it.brm4t.desktopmode.moonlight.DISCONNECT"
        const val CHANNEL = "stream"
        const val NOTIFICATION_ID = 1
    }
}
