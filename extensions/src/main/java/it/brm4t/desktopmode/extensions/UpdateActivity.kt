package it.brm4t.desktopmode.extensions

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import java.io.File
import kotlin.concurrent.thread

/**
 * Aggiornamento di app e plugin da un solo zip (vedi [UpdateZip]): si sceglie il file, si vede cosa
 * contiene e si installa tutto in fila. Sta nel plugin e non nell'app perché il Play Store vieta
 * alle sue app di aggiornarsi da sole; l'app ha solo la voce in ⚙ che apre questa schermata.
 *
 * Si usa PackageInstaller e non l'installer con ACTION_VIEW: dice com'è andata e, da quando è stato
 * questo plugin a installare la versione precedente, Android 12+ può aggiornare senza chiedere conferma.
 */
class UpdateActivity : Activity() {

    private class Item(
        val file: File,
        val packageName: String,
        val label: String,
        val versionText: String,
        val verdict: UpdateZip.Verdict,
    ) {
        var checked = verdict.preselected
        var result: String? = null
        var installed = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val dir by lazy { File(cacheDir, "aggiornamento") }

    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var pick: Button
    private lateinit var install: Button
    private lateinit var openApp: Button

    private var items = emptyList<Item>()
    private var queue = emptyList<Item>()
    private var current: Item? = null
    private var reading = false

    /** Sessione di PackageInstaller in corso; -1 = nessuna (gli esiti di sessioni vecchie si ignorano). */
    private var session = NO_SESSION

    /** Conferma di Android arrivata mentre la schermata non era davanti: si apre al ritorno. */
    private var confirm: Intent? = null
    private var resumed = false
    private val resultListener: (Intent) -> Unit = { onResult(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Una copia da 230 MB non va fermata dallo schermo che si spegne.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val title = TextView(this).apply {
            textSize = 20f
            text = "Aggiorna da zip"
        }
        val info = TextView(this).apply {
            textSize = 14f
            setPadding(0, pad / 3, 0, pad / 2)
            text = "Scegli lo zip di una build (DesktopMode-aggiornamento-build-N.zip): contiene l'app e i " +
                "plugin. Se l'app viene dal Play Store si aggiornano solo i plugin. Mentre si aggiorna l'app, il " +
                "desktop sul monitor si chiude."
        }
        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }
        pick = button("Scegli lo zip…") { pickZip() }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        install = button("") { if (current != null) cancelInstall() else startInstall() }
        openApp = button("Apri Forced Desktop Caster") {
            packageManager.getLaunchIntentForPackage(ExtensionsApi.APP_PACKAGE)?.let { runCatching { startActivity(it) } }
        }
        status = TextView(this).apply {
            textSize = 14f
            setPadding(0, pad / 2, 0, 0)
        }
        setContentView(
            ScrollView(this).apply {
                // Con target 36 la finestra va fin sotto le barre di sistema.
                fitsSystemWindows = true
                addView(
                    LinearLayout(this@UpdateActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(pad, pad, pad, pad)
                        listOf(title, info, pick, list, install, openApp, status).forEach(::addView)
                    },
                )
            },
        )
        // Resti di un aggiornamento precedente (dopo aver aggiornato il plugin nessuno li cancella).
        dir.deleteRecursively()
        abandonOldSessions()
        UpdateResultReceiver.listener = resultListener
        render()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        confirm?.let(::showConfirm)
        render()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onDestroy() {
        // Riaprendola subito, la schermata nuova può essersi già registrata.
        if (UpdateResultReceiver.listener === resultListener) UpdateResultReceiver.listener = null
        if (isFinishing && !reading) dir.deleteRecursively()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Scelta e lettura dello zip

    private fun pickZip() {
        // Il permesso si chiede prima dello zip: quando lo si concede Android può chiudere il plugin,
        // e si perderebbe quello che è già stato estratto.
        if (!packageManager.canRequestPackageInstalls()) {
            status.text = "Consenti l'installazione di app a Estensioni FDC, poi torna qui e riprova."
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            }
            return
        }
        // Selettore di sistema: legge solo il file scelto, senza "Accesso a tutti i file".
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_ZIP)
        }.onFailure { status.text = "Selettore dei file non disponibile" }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (requestCode == REQUEST_ZIP && resultCode == RESULT_OK && uri != null) read(uri)
    }

    private fun read(uri: Uri) {
        reading = true
        items = emptyList()
        status.text = "Lettura dello zip…"
        render()
        thread(name = "aggiornamento-zip") {
            var shown = 0L
            val result = runCatching {
                dir.deleteRecursively()
                check(dir.mkdirs()) { "cartella temporanea non disponibile" }
                val apks = contentResolver.openInputStream(uri).use { input ->
                    checkNotNull(input) { "file non leggibile" }
                    UpdateZip.extractApks(input.buffered(), dir) { bytes ->
                        // Un avviso ogni 5 MB: a ogni blocco intaserebbe il thread dell'interfaccia.
                        if (bytes - shown > 5_000_000) {
                            shown = bytes
                            main.post { if (reading) status.text = "Lettura dello zip… ${bytes / 1_000_000} MB" }
                        }
                    }
                }
                val own = signatures(packageManager.getPackageInfo(packageName, ARCHIVE_FLAGS))
                apks.mapNotNull { inspect(it, own) }
                    .sortedBy { UpdateZip.order(it.packageName, ExtensionsApi.APP_PACKAGE, packageName) }
            }
            main.post {
                reading = false
                if (isDestroyed) {
                    dir.deleteRecursively()
                    return@post
                }
                result.onSuccess { found ->
                    items = found
                    status.text = when {
                        found.isEmpty() -> "In questo zip non ci sono APK."
                        found.none { it.verdict.preselected } -> "Niente di nuovo da aggiornare."
                        else -> ""
                    }
                }.onFailure { e ->
                    Log.w(TAG, "Zip non letto", e)
                    dir.deleteRecursively()
                    status.text = "Zip non letto: ${e.message ?: e.javaClass.simpleName}"
                }
                render()
            }
        }
    }

    private fun inspect(file: File, own: Set<Signature>?): Item? {
        val pm = packageManager
        val info = pm.getPackageArchiveInfo(file.absolutePath, ARCHIVE_FLAGS)
        val app = info?.applicationInfo
        if (info == null || app == null) {
            file.delete()
            return null
        }
        app.sourceDir = file.absolutePath
        app.publicSourceDir = file.absolutePath
        val installed = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull()
        val signed = signatures(info)
        val verdict = UpdateZip.verdict(
            UpdateZip.Candidate(
                packageName = info.packageName,
                version = info.longVersionCode,
                installed = installed?.longVersionCode,
                watch = info.reqFeatures.orEmpty().any { it.name == PackageManager.FEATURE_WATCH },
                sameSignature = if (signed == null || own == null) null else signed == own,
                fromPlay = installed != null && installedFromPlay(info.packageName),
            ),
            ExtensionsApi.APP_PACKAGE,
        )
        // Non si potrà installare: inutile tenerne la copia.
        if (!verdict.installable) file.delete()
        val new = info.longVersionCode
        val old = installed?.longVersionCode
        return Item(
            file = file,
            packageName = info.packageName,
            label = runCatching { app.loadLabel(pm).toString() }.getOrDefault(info.packageName),
            versionText = when (verdict) {
                UpdateZip.Verdict.UPDATE -> "build $old → $new"
                UpdateZip.Verdict.SAME -> "build $new, già installata"
                UpdateZip.Verdict.NEW -> "build $new, non installata sul telefono"
                UpdateZip.Verdict.OLDER -> "build $new, più vecchia di quella installata ($old)"
                UpdateZip.Verdict.FROM_PLAY -> "installata dal Play Store (build $old): si aggiorna da lì"
                UpdateZip.Verdict.WATCH -> "build $new per l'orologio, si installa a parte"
                UpdateZip.Verdict.WRONG_SIGNATURE -> "build $new, firma diversa: non si può installare"
                UpdateZip.Verdict.FOREIGN -> "non fa parte di Forced Desktop Caster"
            },
            verdict = verdict,
        )
    }

    private fun installedFromPlay(pkg: String): Boolean = runCatching {
        val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            packageManager.getInstallSourceInfo(pkg).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstallerPackageName(pkg)
        }
        installer == "com.android.vending"
    }.getOrDefault(false)

    /** Firme di un APK o di un'app installata; null se Android non le ha lette. */
    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo): Set<Signature>? =
        (info.signingInfo?.apkContentsSigners ?: info.signatures)?.filterNotNull()?.toSet()?.takeIf { it.isNotEmpty() }

    // ---------------------------------------------------------------- Installazione

    private fun startInstall() {
        queue = items.filter { it.checked && it.verdict.installable && !it.installed }
        queue.forEach { it.result = null }
        next()
    }

    private fun next() {
        session = NO_SESSION
        confirm = null
        val item = queue.firstOrNull()
        current = item
        if (item == null) {
            status.text = "Fatto."
            render()
            return
        }
        queue = queue.drop(1)
        item.result = "installazione…"
        status.text = if (item.packageName == packageName) {
            "Per ultimo si aggiorna Estensioni FDC, cioè questa schermata: quando si chiude da sola è tutto finito."
        } else {
            "Installazione di ${item.label}…"
        }
        render()
        val installer = packageManager.packageInstaller
        thread(name = "aggiornamento-apk") {
            var id = NO_SESSION
            try {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(item.packageName)
                params.setSize(item.file.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                id = installer.createSession(params)
                installer.openSession(id).use { s ->
                    s.openWrite("base.apk", 0, item.file.length()).use { out ->
                        item.file.inputStream().use { it.copyTo(out, 256 * 1024) }
                        s.fsync(out)
                    }
                }
                main.post { if (current === item && !isDestroyed) commit(item, id) else installer.abandonQuietly(id) }
            } catch (e: Exception) {
                if (id != NO_SESSION) installer.abandonQuietly(id)
                main.post { if (current === item && !isDestroyed) failed(item, e) }
            }
        }
    }

    private fun commit(item: Item, id: Int) {
        // Prima del commit: da lì in poi l'esito può arrivare subito.
        session = id
        runCatching { packageManager.packageInstaller.openSession(id).use { it.commit(resultSender(id)) } }
            .onFailure { failed(item, it) }
    }

    private fun PackageInstaller.abandonQuietly(id: Int) {
        runCatching { abandonSession(id) }
    }

    /** Dove Android manda l'esito. MUTABLE: è il sistema ad aggiungerci lo stato. */
    private fun resultSender(id: Int) = PendingIntent.getBroadcast(
        this,
        id,
        Intent(this, UpdateResultReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
    ).intentSender

    private fun onResult(intent: Intent) {
        val item = current ?: return
        if (session == NO_SESSION || intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, NO_SESSION) != session) return
        when (val code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                // Android lascia aprire activity solo a chi è davanti.
                if (resumed) showConfirm(ask) else confirm = ask
            }
            PackageInstaller.STATUS_SUCCESS -> {
                item.installed = true
                item.result = "✅ aggiornata"
                item.file.delete()
                next()
            }
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Log.w(TAG, "${item.packageName}: esito $code, $message")
                stop(item, readable(code, message))
            }
        }
    }

    private fun showConfirm(ask: Intent) {
        confirm = null
        runCatching { startActivity(ask) }.onFailure { e -> current?.let { failed(it, e) } }
    }

    private fun failed(item: Item, e: Throwable) {
        Log.w(TAG, "${item.packageName}: installazione non riuscita", e)
        stop(item, e.message ?: e.javaClass.simpleName)
    }

    /** Al primo errore ci si ferma: app e plugin di versioni diverse potrebbero non parlarsi. */
    private fun stop(item: Item, reason: String) {
        item.result = "❌ $reason"
        session = NO_SESSION
        confirm = null
        current = null
        queue = emptyList()
        status.text = "Aggiornamento interrotto. Puoi riprovare con lo stesso pulsante."
        render()
    }

    /** Anche per quando la finestra di conferma è stata chiusa senza che Android abbia detto niente. */
    private fun cancelInstall() {
        val item = current ?: return
        val id = session
        stop(item, "annullata")
        if (id != NO_SESSION) packageManager.packageInstaller.abandonQuietly(id)
    }

    /** Sessioni lasciate a metà (schermata chiusa durante la copia): occupano spazio finché restano. */
    private fun abandonOldSessions() {
        val installer = packageManager.packageInstaller
        runCatching { installer.mySessions.forEach { installer.abandonQuietly(it.sessionId) } }
    }

    private fun readable(code: Int, message: String?): String = when (code) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "annullata"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "bloccata dal telefono"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "firma o versione non compatibile con quella installata"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "non compatibile con questo telefono"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "spazio insufficiente"
        else -> message ?: "errore $code"
    }

    // ---------------------------------------------------------------- Interfaccia

    private fun render() {
        val busy = reading || current != null
        pick.isEnabled = !busy
        list.removeAllViews()
        items.forEach { item ->
            list.addView(
                CheckBox(this).apply {
                    text = buildString {
                        append(item.label).append('\n').append(item.versionText)
                        item.result?.let { append('\n').append(it) }
                    }
                    isChecked = item.checked && item.verdict.installable
                    isEnabled = !busy && item.verdict.installable && !item.installed
                    setOnCheckedChangeListener { _, on ->
                        item.checked = on
                        renderInstall()
                    }
                },
            )
        }
        renderInstall()
        fun visible(on: Boolean) = if (on) android.view.View.VISIBLE else android.view.View.GONE
        install.visibility = visible(items.any { it.verdict.installable && !it.installed })
        openApp.visibility = visible(!busy && items.any { it.installed && it.packageName == ExtensionsApi.APP_PACKAGE })
    }

    private fun renderInstall() {
        val installing = current != null
        install.text = if (installing) "Annulla" else "Aggiorna"
        install.isEnabled = installing ||
            (!reading && items.any { it.checked && it.verdict.installable && !it.installed })
    }

    private companion object {
        const val TAG = "FdcExtUpdate"
        const val REQUEST_ZIP = 1
        const val NO_SESSION = -1

        // Tutte e due le richieste di firma: su Android 10 quella nuova non vale per i file APK.
        @Suppress("DEPRECATION")
        const val ARCHIVE_FLAGS = PackageManager.GET_CONFIGURATIONS or
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
    }
}

/**
 * Esito di PackageInstaller. Ricevitore nel manifest e non esportato (invece di uno registrato
 * dall'activity) perché l'esito contiene un Intent da aprire: nessun'altra app deve poterlo mandare.
 */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        listener?.invoke(intent)
    }

    internal companion object {
        /** La schermata aperta (thread principale, come onReceive). */
        var listener: ((Intent) -> Unit)? = null
    }
}
