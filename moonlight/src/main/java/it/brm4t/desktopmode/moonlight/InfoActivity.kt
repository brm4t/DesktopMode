// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Schermata dell'icona del plugin: indirizzo del PC (se la ricerca in rete non lo trova, es. via
 * VPN), associazioni da rifare e impostazioni dell'app (su HyperOS va consentito l'avvio
 * automatico, altrimenti il desktop non riesce ad avviare il plugin).
 */
class InfoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val info = TextView(this).apply {
            textSize = 16f
            text = "Sunflower: plugin di DesktopMode per giocare col PC (Sunshine) sul monitor.\n" +
                "Basato su Moonlight (moonlight-common-c, GPL-3): non è un'app ufficiale di Moonlight.\n\n" +
                "Si usa dal desktop: icona Sunflower nel menu Start. La prima volta compare un PIN da scrivere " +
                "in Sunshine sul PC (https://localhost:47990 → PIN).\n\n" +
                "Il PC si cerca da solo nella rete. Se non lo trova (es. da fuori casa con la VPN) scrivi qui " +
                "il suo indirizzo; vuoto = ricerca automatica."
        }
        val host = EditText(this).apply {
            hint = "Indirizzo del PC (es. 192.168.1.20)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(Hosts.manual(this@InfoActivity).orEmpty())
        }
        val save = Button(this).apply {
            text = "Salva indirizzo"
            setOnClickListener {
                Hosts.setManual(this@InfoActivity, host.text.toString())
                Toast.makeText(this@InfoActivity, "Salvato", Toast.LENGTH_SHORT).show()
            }
        }
        val forget = Button(this).apply {
            text = "Dimentica le associazioni"
            setOnClickListener {
                Hosts.forgetPairings(this@InfoActivity)
                Toast.makeText(this@InfoActivity, "Al prossimo collegamento servirà di nuovo il PIN", Toast.LENGTH_LONG).show()
            }
        }
        val settings = Button(this).apply {
            text = "Impostazioni dell'app (avvio automatico)"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
                )
            }
        }
        val license = TextView(this).apply {
            textSize = 12f
            text = "\nLicenza: GNU GPL v3 (solo questo plugin). Usa moonlight-common-c, enet, nanors e Mbed TLS."
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad, pad, pad, pad)
                addView(info)
                addView(host)
                addView(save)
                addView(forget)
                addView(settings)
                addView(license)
            },
        )
    }
}
