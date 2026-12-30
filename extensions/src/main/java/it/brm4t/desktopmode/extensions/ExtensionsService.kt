package it.brm4t.desktopmode.extensions

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.IBinder
import android.os.RemoteCallbackList
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import it.brm4t.desktopmode.extensions.api.IExtensions
import it.brm4t.desktopmode.extensions.api.IExtensionsCallback

/**
 * Servizio usato dall'app (protetto dal permesso signature nel manifest). Gira le richieste al
 * servizio di accessibilità, se è acceso; altrimenti le ignora (l'app lo sa da [IExtensions.status]).
 */
class ExtensionsService : Service() {

    private val binder = object : IExtensions.Stub() {
        override fun apiVersion(): Int = ExtensionsApi.VERSION

        override fun setCallback(callback: IExtensionsCallback?) = PluginState.setCallback(callback)

        override fun status(): Int = PluginState.status(this@ExtensionsService)

        private val a11y: AccessService? get() = AccessService.instance

        override fun tap(displayId: Int, x: Float, y: Float) {
            a11y?.tap(displayId, x, y)
        }

        override fun longPress(displayId: Int, x: Float, y: Float) {
            a11y?.longPress(displayId, x, y)
        }

        override fun beginDrag(displayId: Int, x: Float, y: Float) {
            a11y?.beginDrag(displayId, x, y)
        }

        override fun dragTo(x: Float, y: Float) {
            a11y?.dragTo(x, y)
        }

        override fun endDrag() {
            a11y?.endDrag()
        }

        override fun globalAction(action: Int): Boolean = a11y?.performGlobalAction(action) == true

        override fun windows(displayId: Int): Bundle = a11y?.windowsBundle(displayId) ?: Bundle()

        override fun focusedField(displayId: Int): Int = a11y?.focusedField(displayId) ?: 0

        override fun fieldState(handle: Int): Bundle? = a11y?.fieldState(handle)

        override fun fieldSetText(handle: Int, text: String?): Boolean = a11y?.fieldSetText(handle, text) == true

        override fun fieldSetSelection(handle: Int, start: Int, end: Int): Boolean =
            a11y?.fieldSetSelection(handle, start, end) == true

        override fun fieldImeEnter(handle: Int): Boolean = a11y?.fieldImeEnter(handle) == true

        override fun cursorShow(displayId: Int, image: Bitmap?, hotX: Int, hotY: Int) {
            a11y?.cursorShow(displayId, image, hotX, hotY)
        }

        override fun cursorMove(x: Float, y: Float) {
            a11y?.cursorMove(x, y)
        }

        override fun cursorPressed(pressed: Boolean) {
            a11y?.cursorPressed(pressed)
        }

        override fun cursorHide() {
            // Anche se il servizio si è appena spento: niente cursore orfano.
            AccessService.instance?.cursorHide()
        }

        override fun isCarLauncherEnabled(): Boolean = CarLauncher.isEnabled(this@ExtensionsService)

        override fun setCarLauncherEnabled(on: Boolean) {
            // L'app la chiama dal thread principale: il cambio di componente non deve bloccarla.
            val ctx = applicationContext
            Thread { CarLauncher.setEnabled(ctx, on) }.start()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder
}

/** Stato del plugin e avvisi all'app collegata. */
internal object PluginState {
    private val callbacks = RemoteCallbackList<IExtensionsCallback>()
    private var current: IExtensionsCallback? = null

    @Synchronized
    fun setCallback(cb: IExtensionsCallback?) {
        current?.let { callbacks.unregister(it) }
        current = cb
        cb?.let { callbacks.register(it) }
    }

    fun status(context: Context): Int {
        var s = 0
        if (AccessService.instance != null) s = s or ExtensionsApi.STATUS_ACCESSIBILITY
        if (hasFilesAccess(context)) s = s or ExtensionsApi.STATUS_FILES
        return s
    }

    fun hasFilesAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    fun notifyStatus(context: Context) {
        val s = status(context)
        broadcast { it.onStatusChanged(s) }
    }

    fun notifyWindows() = broadcast { it.onWindowsChanged() }

    @Synchronized
    private fun broadcast(block: (IExtensionsCallback) -> Unit) {
        val n = callbacks.beginBroadcast()
        try {
            for (i in 0 until n) runCatching { block(callbacks.getBroadcastItem(i)) }
        } finally {
            callbacks.finishBroadcast()
        }
    }
}

/** Icona "Desktop Auto" (alias .CarLauncher): accesa o spenta. */
internal object CarLauncher {
    private const val ALIAS = "it.brm4t.desktopmode.extensions.CarLauncher"

    private fun component(context: Context) = ComponentName(context.packageName, ALIAS)

    fun isEnabled(context: Context): Boolean =
        context.packageManager.getComponentEnabledSetting(component(context)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun setEnabled(context: Context, on: Boolean) {
        val state = if (on) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        }
        context.packageManager.setComponentEnabledSetting(component(context), state, PackageManager.DONT_KILL_APP)
    }
}
