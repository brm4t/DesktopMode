package it.brm4t.desktopmode.extensions

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import java.io.File

/**
 * Aperta dall'app (che è in primo piano: può aprire activity) su un APK del gestore file:
 * passa il file all'installer di Android sul telefono e si chiude. Il permesso di installare
 * app ce l'ha il plugin, non l'app del Play.
 */
class InstallActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent?.getStringExtra(ExtensionsApi.EXTRA_PATH)
        val file = path?.let(::File)?.takeIf { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
        when {
            file == null -> Toast.makeText(this, "APK non trovato", Toast.LENGTH_SHORT).show()
            !packageManager.canRequestPackageInstalls() -> {
                // Prima volta: "Installa app sconosciute" per il plugin. Poi si riprova dall'app.
                Toast.makeText(this, "Consenti l'installazione di app a Estensioni FDC, poi riprova", Toast.LENGTH_LONG).show()
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
            else -> {
                val uri = Uri.Builder().scheme("content").authority(AUTHORITY).path(file.absolutePath).build()
                runCatching {
                    startActivity(
                        Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure { Toast.makeText(this, "Installer non disponibile", Toast.LENGTH_SHORT).show() }
            }
        }
        finish()
    }

    private companion object {
        const val AUTHORITY = "it.brm4t.desktopmode.extensions.apk"
    }
}
