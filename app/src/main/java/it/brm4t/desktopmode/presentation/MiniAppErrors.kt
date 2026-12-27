package it.brm4t.desktopmode.presentation

import android.util.Log
import androidx.compose.runtime.mutableStateMapOf

/**
 * Gli ultimi errori JavaScript di ogni mini-app installata (id → messaggi), solo in memoria.
 * Li manda la pagina stessa ([MiniAppBridge.inject]); l'Assistente li mostra sotto la mini-app
 * che ha scritto e li passa al modello con «Fai correggere». Stato Compose: chi li mostra si
 * aggiorna da solo (le scritture arrivano dai thread del server, va bene per lo stato snapshot).
 */
object MiniAppErrors {
    private const val TAG = "MiniAppErrors"
    private const val MAX = 10

    private val errors = mutableStateMapOf<String, List<String>>()

    fun add(appId: String, message: String, line: Int) {
        if (message.isBlank()) return
        val text = if (line > 0) "$message (riga $line)" else message
        Log.i(TAG, "Errore nella mini-app $appId: $text")
        synchronized(this) {
            val old = errors[appId].orEmpty()
            // Lo stesso errore ripetuto (es. in un ciclo di gioco) conta una volta sola.
            if (text !in old) errors[appId] = (old + text).takeLast(MAX)
        }
    }

    fun of(appId: String): List<String> = errors[appId].orEmpty()

    fun clear(appId: String) {
        synchronized(this) { errors.remove(appId) }
    }
}
