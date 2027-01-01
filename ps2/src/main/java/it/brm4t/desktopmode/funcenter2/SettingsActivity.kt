// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.funcenter2

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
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
import java.io.File

/**
 * Impostazioni del plugin (icona "FunCenter2" del telefono e ⚙ della finestra sul desktop): il BIOS
 * della console e le cartelle dove stanno i giochi. Le cartelle si scelgono col selettore di Android
 * (SAF): il nucleo legge i giochi attraverso il permesso dato qui, senza "accesso a tutti i file".
 * I giochi si avviano dal desktop (icona FunCenter2 nel menu Start), non da qui.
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

    private fun render() {
        list.removeAllViews()
        text("FunCenter2", 26f, bold = true)
        text(
            "Giochi PS2 per il desktop, basato su ARMSX2 (software libero, GPL-3.0; non ufficiale). È gratuito: come chiedono gli autori di ARMSX2, non va venduto né distribuito dentro altre app. " +
                "I giochi si avviano dal desktop: icona FunCenter2 nel menu Start del monitor.",
            14f, dim = true,
        )

        section("BIOS")
        val bios = Core.biosFile(this)
        text(
            if (bios != null) "In uso: ${bios.name} (${bios.length() / 1024} KB)."
            else "Serve il BIOS della tua PS2 (un file .bin da 4 MB, estratto dalla console). Non è incluso.",
            14f, dim = true,
        )
        button(if (bios != null) "Sostituisci il BIOS…" else "Importa il BIOS…") {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                REQ_BIOS,
            )
        }

        section("Cartelle dei giochi")
        val folders = Games.folders(this)
        if (folders.isEmpty()) text("Nessuna cartella: aggiungi quella con i tuoi giochi (.iso, .chd, .cso, .bin/.cue).", 14f, dim = true)
        for (f in folders) {
            row(Uri.decode(f).substringAfterLast(':').ifEmpty { f }, "Togli") {
                Games.removeFolder(this, f)
                runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(f), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                render()
            }
        }
        button("+ Aggiungi cartella") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER)
        }

        section("Driver GPU")
        val selected = Drivers.selected(this)
        text(
            "Il driver Turnip (zip per Adreno 7xx, lo stesso di WeYou, per esempio \"Turnip A6xx/A7xx\") evita i crash della GPU che il driver di serie ha in alcuni giochi. " +
                "Vale dalla prossima partita.",
            14f, dim = true,
        )
        row("Driver di sistema" + if (selected == null) "  ✓" else "", if (selected == null) "In uso" else "Usa") {
            Drivers.select(this, null)
            render()
        }
        for (d in Drivers.installed(this)) {
            val inUse = selected?.dir == d.dir
            row("${d.name} ${d.version}" + if (inUse) "  ✓" else "", if (inUse) "Elimina" else "Usa") {
                if (inUse) Drivers.delete(this, d) else Drivers.select(this, d)
                render()
            }
        }
        button("Importa driver (zip)…") {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                REQ_DRIVER,
            )
        }

        section("Dati")
        text(
            "Memory card e salvataggi istantanei stanno in ${Core.dataRoot(this).absolutePath} (memcards, sstates).",
            14f, dim = true,
        )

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
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                // Si tiene l'albero (serve per elencare i figli); i giochi diventano uri di documenti.
                Games.addFolder(this, uri.toString())
                // Verifica subito che si possa leggere.
                if (runCatching { DocumentsContract.getTreeDocumentId(uri) }.isFailure) {
                    Toast.makeText(this, "Cartella non leggibile", Toast.LENGTH_SHORT).show()
                }
            }
            REQ_BIOS -> importBios(uri)
            REQ_DRIVER -> {
                // Lo zip è piccolo (pochi MB): va bene qui; installato si sceglie subito, è il motivo dell'import.
                val why = Drivers.install(this, uri)
                Toast.makeText(this, why ?: "Driver installato e scelto", Toast.LENGTH_LONG).show()
            }
        }
        render()
    }

    /** Copia il BIOS nella cartella privata (il nucleo lo apre da lì) e lo sceglie. */
    private fun importBios(uri: Uri) {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }?.replace('/', '_')?.takeIf { it.isNotBlank() } ?: "bios.bin"
        val dir = Core.biosDir(this).apply { mkdirs() }
        val out = File(dir, name)
        val ok = runCatching {
            contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        }.isSuccess
        // Un BIOS PS2 è di 4 MB (qualche variante più grande); un file piccolo è sicuramente sbagliato.
        if (!ok || out.length() < 1024 * 1024) {
            out.delete()
            Toast.makeText(this, "Questo file non sembra un BIOS della PS2", Toast.LENGTH_LONG).show()
            return
        }
        // Il vecchio BIOS (se diverso) non serve più: nella cartella ne resta uno solo.
        dir.listFiles()?.filter { it.name != name && !it.name.endsWith(".nvm") }?.forEach { it.delete() }
        Core.setBios(this, name)
        Toast.makeText(this, "BIOS importato", Toast.LENGTH_SHORT).show()
    }

    // --- Viste semplici (niente androidx nel plugin), come le impostazioni di WeYou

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
        const val REQ_BIOS = 2
        const val REQ_DRIVER = 3
    }
}
