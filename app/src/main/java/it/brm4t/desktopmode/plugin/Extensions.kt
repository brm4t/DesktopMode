package it.brm4t.desktopmode.plugin

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import it.brm4t.desktopmode.extensions.api.IExtensions
import it.brm4t.desktopmode.extensions.api.IExtensionsCallback

/**
 * Collegamento al plugin "Estensioni" (APK separato, fuori dal Play Store): accessibilità per le
 * app esterne, accesso a tutti i file (gestore file e lettori), Android Auto e installazione di APK.
 *
 * L'app non lo scarica e non lo installa (regole del Play): se c'è lo usa, se manca quelle
 * funzioni non compaiono. Lo stato è in stati Compose: l'interfaccia si adegua da sola.
 */
object Extensions {
    private const val TAG = "FdcExtensions"
    // lazy: Zips (coi suoi test sul PC, senza Android) passa da qui per sapere se c'è il plugin.
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var appContext: Context? = null

    /** Plugin installato con la nostra firma (permesso signature concesso). */
    var installed by mutableStateOf(false)
        private set

    /** Plugin installato ma con un contratto diverso: va aggiornato (o va aggiornata l'app). */
    var incompatible by mutableStateOf(false)
        private set

    /** Bit ExtensionsApi.STATUS_* (0 se il plugin non è collegato). */
    var status by mutableIntStateOf(0)
        private set

    /** Servizio del plugin collegato (null = non installato, non compatibile o non ancora collegato). */
    @Volatile
    var service: IExtensions? = null
        private set

    /** Servizio di accessibilità del plugin acceso e collegato. */
    val accessibility: Boolean get() = service != null && status and ExtensionsApi.STATUS_ACCESSIBILITY != 0

    /** Gestore file e lettori: plugin collegato con "Accesso a tutti i file" concesso. */
    val files: Boolean get() = service != null && status and ExtensionsApi.STATUS_FILES != 0

    /** Plugin pronto per le funzioni che non chiedono permessi (Android Auto, installer). */
    val ready: Boolean get() = service != null

    private var bound = false
    private val listeners = mutableListOf<() -> Unit>()

    /** Chiamato quando cambia lo stato (accessibilità accesa/spenta, plugin collegato/scollegato). */
    fun addListener(l: () -> Unit) {
        listeners += l
    }

    /** Avvisato quando cambiano le finestre aperte (taskbar delle app esterne). */
    var onWindowsChanged: (() -> Unit)? = null

    // lazy anche questo: un Binder creato all'avvio dell'oggetto rompe i test sul PC (Zips).
    private val callback by lazy {
        object : IExtensionsCallback.Stub() {
            override fun onStatusChanged(s: Int) {
                main.post { applyStatus(s) }
            }

            override fun onWindowsChanged() {
                main.post { this@Extensions.onWindowsChanged?.invoke() }
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = IExtensions.Stub.asInterface(binder)
            val version = runCatching { s.apiVersion() }.getOrDefault(-1)
            if (version != ExtensionsApi.VERSION) {
                Log.w(TAG, "Plugin con contratto $version, l'app vuole ${ExtensionsApi.VERSION}")
                incompatible = true
                service = null
                applyStatus(0)
                return
            }
            incompatible = false
            service = s
            runCatching { s.setCallback(callback) }
            applyStatus(runCatching { s.status() }.getOrDefault(0))
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // Processo del plugin chiuso: Android lo ricollega da solo appena può.
            service = null
            applyStatus(0)
        }

        override fun onBindingDied(name: ComponentName?) {
            // Plugin aggiornato o reinstallato: il collegamento va rifatto da capo.
            service = null
            applyStatus(0)
            unbind()
            main.postDelayed({ connect() }, 500)
        }
    }

    private fun applyStatus(s: Int) {
        val changed = s != status
        status = s
        if (changed || service == null) listeners.toList().forEach { it() }
    }

    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        // Plugin installato, aggiornato o tolto mentre l'app è aperta.
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.data?.schemeSpecificPart != ExtensionsApi.PLUGIN_PACKAGE) return
                main.post { refresh() }
            }
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                app, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
        }
        refresh()
    }

    /** Ricontrolla se il plugin c'è e (ri)collega. Da chiamare anche tornando nell'app. */
    fun refresh() {
        val app = appContext ?: return
        installed = isInstalled(app)
        if (!installed) {
            unbind()
            service = null
            incompatible = false
            applyStatus(0)
            return
        }
        if (!bound) connect()
        else service?.let { s -> runCatching { s.status() }.getOrNull()?.let(::applyStatus) }
    }

    private fun isInstalled(context: Context): Boolean {
        val pm = context.packageManager
        val present = runCatching { pm.getPackageInfo(ExtensionsApi.PLUGIN_PACKAGE, 0) }.isSuccess
        // Stessa firma: altrimenti il permesso signature non c'è e il plugin non si può usare.
        return present && pm.checkSignatures(context.packageName, ExtensionsApi.PLUGIN_PACKAGE) >= 0
    }

    private fun connect() {
        val app = appContext ?: return
        val intent = Intent(ExtensionsApi.ACTION_BIND).setPackage(ExtensionsApi.PLUGIN_PACKAGE)
        bound = runCatching { app.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w(TAG, "Plugin non collegato", it) }
            .getOrDefault(false)
    }

    private fun unbind() {
        if (!bound) return
        bound = false
        runCatching { appContext?.unbindService(connection) }
    }

    /** Il plugin sa farlo? Altrimenti null (chiamata fallita o plugin assente). */
    inline fun <T> call(block: (IExtensions) -> T): T? {
        val s = service ?: return null
        return try {
            block(s)
        } catch (e: Exception) {
            Log.w("FdcExtensions", "Chiamata al plugin fallita", e)
            null
        }
    }

    /** Permesso signature verso il plugin (per i file): false se le firme non coincidono. */
    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(ExtensionsApi.PERMISSION) == PackageManager.PERMISSION_GRANTED
}
