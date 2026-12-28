// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Schermata dell'icona del plugin: spiega che si usa dal desktop e porta alle impostazioni dell'app,
 * dove su HyperOS va consentito l'avvio automatico (altrimenti il desktop non riesce ad avviarlo).
 */
class InfoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val info = TextView(this).apply {
            textSize = 17f
            text = "Plugin \"Gioco dal PC\" per DesktopMode.\n\n" +
                "Non si usa da qui: apri PC remoto sul desktop e premi 🎮 Gioco dal PC.\n\n" +
                "Su HyperOS consenti l'avvio automatico di questa app, altrimenti il desktop " +
                "non riesce ad avviarla.\n\n" +
                "Licenza: GNU GPL v3 (solo questo plugin)."
        }
        val settings = Button(this).apply {
            text = "Impostazioni dell'app"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
                )
            }
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad, pad, pad, pad)
                addView(info)
                addView(settings)
            },
        )
    }
}
