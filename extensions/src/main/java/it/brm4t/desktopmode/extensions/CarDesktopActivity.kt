package it.brm4t.desktopmode.extensions

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import it.brm4t.desktopmode.extensions.api.ICarHost

/**
 * Android Auto, a macchina ferma: il desktop sullo schermo dell'auto. La apre [CarEntryActivity]
 * (icona "Desktop Auto" aperta da Android Auto). Qui c'è solo una superficie a tutto schermo: la
 * passiamo all'app (servizio ICarHost), che ci crea il SUO schermo virtuale e lo tratta come un
 * monitor (plancia sull'auto, telefono come trackpad). I tocchi sull'auto vanno all'app così come sono.
 */
class CarDesktopActivity : Activity() {

    private var host: ICarHost? = null
    private var bound = false
    private var surface: Surface? = null
    private var surfaceW = 0
    private var surfaceH = 0

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            host = ICarHost.Stub.asInterface(service)
            sendSurface()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // L'app si è chiusa: Android ricollega da solo quando riparte.
            host = null
        }
    }

    @SuppressLint("ClickableViewAccessibility") // i tocchi non sono clic: vanno girati alla plancia
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Sul telefono non ha senso.
        if (CarEntryActivity.windowDisplayId(this) == Display.DEFAULT_DISPLAY) {
            openPhoneApp(fromCar = false)
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        val view = SurfaceView(this)
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surface = holder.surface
                surfaceW = width
                surfaceH = height
                if (bound) sendSurface() else drawMessage("Installa Forced Desktop Caster sul telefono")
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surface = null
                runCatching { host?.surfaceDestroyed() }
            }
        })
        view.setOnTouchListener { _, e ->
            runCatching { host?.touch(e) }
            true
        }
        setContentView(view)
        bindHost()
    }

    private fun bindHost() {
        val intent = Intent(ExtensionsApi.ACTION_CAR_HOST).setPackage(ExtensionsApi.APP_PACKAGE)
        bound = runCatching { bindService(intent, connection, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w(TAG, "Servizio dell'app non raggiungibile", it) }
            .getOrDefault(false)
        if (!bound) drawMessage("Installa Forced Desktop Caster sul telefono")
    }

    /** Superficie all'app; se l'app sul telefono non è aperta la apriamo (noi siamo in primo piano). */
    private fun sendSurface() {
        val h = host ?: return
        val s = surface ?: return
        if (surfaceW <= 0 || surfaceH <= 0) return
        val attached = runCatching { h.surfaceAvailable(s, surfaceW, surfaceH) }
            .onFailure { Log.w(TAG, "Superficie non passata all'app", it) }
            .getOrDefault(true)
        if (!attached) openPhoneApp()
    }

    /** Messaggio disegnato sulla superficie quando l'app non c'è. */
    private fun drawMessage(text: String) {
        val s = surface ?: return
        if (!s.isValid) return
        runCatching {
            val canvas = s.lockCanvas(null)
            try {
                canvas.drawColor(Color.rgb(0x12, 0x14, 0x18))
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textAlign = Paint.Align.CENTER
                    textSize = canvas.height / 16f
                }
                canvas.drawText(text, canvas.width / 2f, canvas.height / 2f, paint)
            } finally {
                s.unlockCanvasAndPost(canvas)
            }
        }
    }

    /**
     * Già aperta sull'auto (singleTask) e riaperta da Android Auto: l'app sul telefono (il
     * trackpad) torna davanti, se Android lo permette.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openPhoneApp()
    }

    /** L'app sul telefono (non sull'auto, dove andrebbe di default perché la chiediamo da qui). */
    private fun openPhoneApp(fromCar: Boolean = true) {
        runCatching {
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            startActivity(
                Intent().setClassName(ExtensionsApi.APP_PACKAGE, ExtensionsApi.APP_MAIN_ACTIVITY)
                    .putExtra(ExtensionsApi.EXTRA_FROM_CAR, fromCar)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                options.toBundle(),
            )
        }.onFailure { Log.w(TAG, "App sul telefono non aperta", it) }
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun onDestroy() {
        if (bound) {
            runCatching { host?.surfaceDestroyed() }
            runCatching { unbindService(connection) }
            bound = false
        }
        host = null
        super.onDestroy()
    }

    private companion object {
        const val TAG = "FdcExtCar"
    }
}
