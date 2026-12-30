package it.brm4t.desktopmode.car

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.MotionEvent
import android.view.Surface
import it.brm4t.desktopmode.desktop.DesktopSession
import it.brm4t.desktopmode.extensions.api.ICarHost

/**
 * Android Auto col plugin Estensioni: l'activity sull'auto (nel plugin, che per Android Auto
 * deve essere un "gioco") ci passa la sua superficie e i tocchi; qui li giriamo a [CarDisplay],
 * che crea il monitor virtuale come prima. Protetto dal permesso signature nel manifest.
 */
class CarHostService : Service() {
    private val main = Handler(Looper.getMainLooper())

    private val binder = object : ICarHost.Stub() {
        override fun surfaceAvailable(surface: Surface?, width: Int, height: Int): Boolean {
            if (surface == null) return CarDisplay.hostAttached
            // Preferenze (dimensione dell'interfaccia dei monitor) anche se l'app parte dall'auto.
            main.post { DesktopSession.init(this@CarHostService) }
            CarDisplay.onSurfaceAvailable(this@CarHostService, surface, width, height)
            return CarDisplay.hostAttached
        }

        override fun surfaceDestroyed() {
            CarDisplay.onSurfaceDestroyed()
        }

        override fun touch(event: MotionEvent?) {
            val e = event ?: return
            main.post {
                CarDisplay.onCarTouch(e)
                e.recycle()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        // Il plugin si è staccato (activity sull'auto chiusa): niente più schermo dell'auto.
        CarDisplay.onSurfaceDestroyed()
        return super.onUnbind(intent)
    }
}
