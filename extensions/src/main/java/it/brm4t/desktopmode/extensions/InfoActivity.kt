package it.brm4t.desktopmode.extensions

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import it.brm4t.desktopmode.extensions.api.ExtensionsApi

/**
 * Schermata dell'icona del plugin: cos'è, stato dei permessi e pulsanti per concederli.
 * Su HyperOS va consentito anche l'avvio automatico, altrimenti l'app a volte non riesce ad
 * avviare il plugin quando le serve.
 */
class InfoActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var carButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val info = TextView(this).apply {
            textSize = 16f
            text = "Estensioni FDC: funzioni in più per Forced Desktop Caster.\n\n" +
                "• Gestore file e lettori video e audio sul monitor (accesso a tutti i file)\n" +
                "• Cursore e clic nelle app esterne (accessibilità)\n" +
                "• Desktop sullo schermo dell'auto (icona Desktop Auto per Android Auto)\n" +
                "• Installazione di APK dal gestore file\n" +
                "• Aggiornamento di app e plugin da un solo zip\n\n" +
                "Si usano dall'app: qui servono solo i permessi."
        }
        status = TextView(this).apply {
            textSize = 15f
            setPadding(0, pad / 2, 0, pad / 2)
        }
        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
        }
        val files = button("Accesso a tutti i file") {
            open(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                },
            )
        }
        val a11y = button("Accessibilità (cursore nelle app esterne)") {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        val details = button("Impostazioni dell'app (avvio automatico, impostazioni con restrizioni)") {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        carButton = button("") {
            CarLauncher.setEnabled(this, !CarLauncher.isEnabled(this))
            refresh()
        }
        val autoSettings = button("Impostazioni di Android Auto") { CarEntryActivity.openAndroidAutoSettings(this) }
        val update = button("Aggiorna app e plugin da zip…") {
            startActivity(Intent(this, UpdateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        val note = TextView(this).apply {
            textSize = 12f
            text = "\nL'accessibilità serve solo alla modalità App esterne. Su Android 13 e successivi, " +
                "per un'app installata a mano va prima consentito \"Impostazioni con restrizioni\" dal " +
                "menu ⋮ delle impostazioni dell'app.\nL'icona Desktop Auto compare nel launcher di " +
                "Android Auto con le Origini sconosciute attive; dopo averla accesa scollega e ricollega l'auto."
        }
        setContentView(
            ScrollView(this).apply {
                addView(
                    LinearLayout(this@InfoActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(pad, pad, pad, pad)
                        addView(info)
                        addView(status)
                        addView(update)
                        addView(files)
                        addView(a11y)
                        addView(details)
                        addView(carButton)
                        addView(autoSettings)
                        addView(note)
                    },
                )
            },
        )
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val appInstalled = runCatching { packageManager.getPackageInfo(ExtensionsApi.APP_PACKAGE, 0) }.isSuccess
        val s = PluginState.status(this)
        fun mark(on: Boolean) = if (on) "✅" else "⬜"
        val car = CarLauncher.isEnabled(this)
        status.text = buildString {
            append(mark(appInstalled)).append(" Forced Desktop Caster installata\n")
            append(mark(s and ExtensionsApi.STATUS_FILES != 0)).append(" Accesso a tutti i file\n")
            append(mark(s and ExtensionsApi.STATUS_ACCESSIBILITY != 0)).append(" Accessibilità\n")
            append(mark(packageManager.canRequestPackageInstalls())).append(" Installazione di app\n")
            append(mark(car)).append(" Icona Desktop Auto")
            if (appInstalled && checkSelfPermission(ExtensionsApi.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                append("\n\n⚠ L'app e il plugin hanno firme diverse: non possono parlarsi.")
            }
        }
        carButton.text = if (car) "Spegni l'icona Desktop Auto" else "Accendi l'icona Desktop Auto"
    }

    private fun open(intent: Intent) {
        runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
    }
}
