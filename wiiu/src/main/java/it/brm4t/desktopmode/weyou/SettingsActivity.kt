// SPDX-License-Identifier: MPL-2.0
package it.brm4t.desktopmode.weyou

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import info.cemu.cemu.nativeinterface.NativeSettings

/**
 * Impostazioni del plugin (icona "WeYou" del telefono e ⚙ della finestra sul desktop): le cartelle
 * dove stanno i giochi e il file keys.txt. Le cartelle si scelgono col selettore di Android (SAF):
 * Cemu legge i giochi attraverso il permesso dato qui, senza "accesso a tutti i file".
 * I giochi si avviano dal desktop (icona WeYou nel menu Start), non da qui.
 */
class SettingsActivity : Activity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(0x16, 0x18, 0x1E))
            addView(list)
        })
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onPause() {
        super.onPause()
        NativeSettings.saveSettings()
    }

    private fun render() {
        list.removeAllViews()
        text("WeYou", 26f, bold = true)
        text("Emulatore Wii U per il desktop, basato su Cemu (non ufficiale). I giochi si avviano dal desktop: icona WeYou nel menu Start del monitor.", 14f, dim = true)

        section("Cartelle dei giochi")
        val paths = runCatching { NativeSettings.getGamesPaths().toList() }.getOrDefault(emptyList())
        if (paths.isEmpty()) text("Nessuna cartella: aggiungi quella con i tuoi giochi (.wua, .wud, .wux, .rpx o cartelle code/content/meta).", 14f, dim = true)
        for (p in paths) {
            row(Uri.decode(p).substringAfterLast(':').ifEmpty { p }, "Togli") {
                NativeSettings.removeGamesPath(p)
                NativeSettings.saveSettings()
                runCatching {
                    contentResolver.releasePersistableUriPermission(Uri.parse(p), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                render()
            }
        }
        button("+ Aggiungi cartella") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER)
        }

        section("Chiavi (keys.txt)")
        val keys = WeYouApp.keysFile(this)
        text(
            if (keys.isFile) "keys.txt presente (${keys.length()} byte)." else "Nessun keys.txt: serve solo per i dump dei dischi criptati (.wud/.wux).",
            14f, dim = true,
        )
        button(if (keys.isFile) "Sostituisci keys.txt…" else "Importa keys.txt…") {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                REQ_KEYS,
            )
        }

        section("Grafica")
        val barriers = runCatching { NativeSettings.getAccurateBarriers() }.getOrDefault(true)
        text(
            "Barriere accurate: " + (if (barriers) "accese" else "spente") +
                ". Consigliate: senza, alcuni giochi (Mario Kart 8 a schermo diviso) fanno perdere la GPU e l'emulatore si chiude. Spente può andare un po' più veloce.",
            14f, dim = true,
        )
        button(if (barriers) "Spegni le barriere accurate" else "Accendi le barriere accurate") {
            NativeSettings.setAccurateBarriers(!barriers)
            NativeSettings.saveSettings()
            render()
        }

        section("Driver GPU")
        val selected = CustomDrivers.selected()
        val drivers = CustomDrivers.installed(this)
        text(
            "Il driver Turnip (zip per Adreno 7xx, lo stesso dell'app Cemu) evita i crash della GPU che il driver di serie ha in alcuni giochi (Mario Kart 8 a schermo diviso). " +
                "Vale dalla prossima partita.",
            14f, dim = true,
        )
        row("Driver di sistema" + if (selected == null) "  ✓" else "", if (selected == null) "In uso" else "Usa") {
            CustomDrivers.select(null)
            render()
        }
        for (d in drivers) {
            val inUse = selected == d.dir.path
            row("${d.name} ${d.version}" + if (inUse) "  ✓" else "", if (inUse) "Elimina" else "Usa") {
                if (inUse) CustomDrivers.delete(d) else CustomDrivers.select(d)
                render()
            }
        }
        button("Importa driver (zip)…") {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                REQ_DRIVER,
            )
        }

        section("Sistema")
        text("Su HyperOS conviene permettere l'avvio automatico e togliere le restrizioni della batteria: il desktop avvia il plugin quando apri un gioco.", 14f, dim = true)
        button("Impostazioni dell'app") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    @Deprecated("Activity semplice senza androidx: va bene il vecchio risultato")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_FOLDER -> {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }.onFailure {
                    runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                }
                // Come il port (DocumentFile.fromTreeUri(...).uri): l'uri del documento radice dell'albero.
                val doc = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)).toString()
                if (doc !in NativeSettings.getGamesPaths()) NativeSettings.addGamesPath(doc)
                // Cemu tiene le impostazioni in memoria: senza salvare, la cartella si perde alla
                // chiusura del processo (succede a ogni fine partita).
                NativeSettings.saveSettings()
                EmulatorService.gamesChanged()
            }
            REQ_KEYS -> {
                val ok = runCatching {
                    contentResolver.openInputStream(uri)!!.use { input ->
                        WeYouApp.keysFile(this).outputStream().use { input.copyTo(it) }
                    }
                }.isSuccess
                Toast.makeText(this, if (ok) "keys.txt importato" else "Non riesco a leggere il file", Toast.LENGTH_SHORT).show()
            }
            REQ_DRIVER -> {
                // Lo zip è piccolo (pochi MB): va bene qui; installato si sceglie subito, è il motivo dell'import.
                val why = CustomDrivers.install(this, uri)
                if (why == null) {
                    CustomDrivers.installed(this).maxByOrNull { it.dir.lastModified() }?.let { CustomDrivers.select(it) }
                }
                Toast.makeText(this, why ?: "Driver installato e scelto", Toast.LENGTH_LONG).show()
            }
        }
        render()
    }

    // --- Viste semplici (niente androidx nel plugin)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, bold: Boolean = false, dim: Boolean = false) {
        list.addView(TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(if (dim) Color.rgb(0xB8, 0xBC, 0xC8) else Color.WHITE)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
        })
    }

    private fun section(s: String) {
        list.addView(View(this), LinearLayout.LayoutParams(1, dp(18)))
        text(s, 17f, bold = true)
    }

    private fun button(label: String, onClick: () -> Unit) {
        list.addView(Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
    }

    private fun row(label: String, action: String, onClick: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        r.addView(TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(Button(this).apply {
            text = action
            isAllCaps = false
            setOnClickListener { onClick() }
        })
        list.addView(r)
    }

    private companion object {
        const val REQ_FOLDER = 1
        const val REQ_KEYS = 2
        const val REQ_DRIVER = 3
    }
}
