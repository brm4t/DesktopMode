package it.brm4t.desktopmode.desktop

import android.content.Context
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import android.util.Log
import it.brm4t.desktopmode.shizuku.ShizukuShell

/**
 * Scelta dell'uscita audio (altoparlante, cuffie Bluetooth, monitor HDMI/USB...).
 *
 * Un'app normale non può spostare da sola l'audio di tutto il telefono (serve un permesso di
 * sistema), ma può aprire il selettore di uscita di Android: lo stesso pannello delle impostazioni,
 * con un tocco e senza uscire dall'app.
 */
object AudioOutput {
    private const val TAG = "AudioOutput"

    fun showPicker(context: Context) {
        // Android 14+: il selettore ufficiale di sistema.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val shown = runCatching { MediaRouter2.getInstance(context).showSystemOutputSwitcher() }
                .onFailure { Log.w(TAG, "Selettore di sistema non disponibile", it) }
                .getOrDefault(false)
            if (shown) return
        }
        // Android 11-13: pannello "Uscita multimediale" delle impostazioni.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && start(
                context,
                Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
                    .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", context.packageName),
            )
        ) return
        // Ultima spiaggia: impostazioni audio.
        start(context, Intent(Settings.ACTION_SOUND_SETTINGS))
    }

    /**
     * Riporta l'audio multimediale in automatico (segue TV, monitor, cuffie collegati) togliendo
     * l'uscita fissata dal selettore di sistema: se lì si è scelto "altoparlante" con l'hub
     * collegato, Android continua a usarlo anche con la TV. Solo con Shizuku (permesso di sistema).
     */
    suspend fun resetAutomatic(): Outcome = outcome(ShizukuShell.resetMediaRouting())

    /**
     * Fissa l'altoparlante del telefono (il contrario di [resetAutomatic]) senza aprire il selettore
     * di sistema, che su HyperOS cerca le TV wireless e fa cadere il Miracast. Solo con Shizuku.
     */
    suspend fun forceSpeaker(): Outcome = outcome(ShizukuShell.setMediaSpeaker())

    sealed interface Outcome {
        data object Done : Outcome
        data object NoShizuku : Outcome
        data class Failed(val error: String) : Outcome
    }

    // AudioSystem.SUCCESS = 0; altrimenti codice di errore o eccezione (scritta nella finestra).
    private fun outcome(out: String?): Outcome = when {
        out == null -> Outcome.NoShizuku
        out.trim() == "0" -> Outcome.Done
        else -> Outcome.Failed(out.trim()).also { Log.w(TAG, "Uscita audio: $out") }
    }

    private fun start(context: Context, intent: Intent): Boolean = runCatching {
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
