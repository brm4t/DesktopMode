package it.brm4t.desktopmode.desktop

import android.view.Window
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Barre di sistema del telefono (stato in alto, navigazione in basso) per le nostre schermate a tutto
 * schermo: lucchetto, desktop sul telefono, auto, pad e festa. Nascoste tornano con uno scorrimento
 * dal bordo e poi se ne vanno da sole. Prima ogni schermata aveva la sua copia di queste righe.
 */
object SystemBars {
    /**
     * Comandi di un gioco a tutto schermo sul telefono (pad del browser, GamePad di WeYou). MainActivity
     * lo legge quando rifà luminosità e barre: prima, all'abbassarsi dello schermo inutilizzato (col
     * controller in mano il telefono non si tocca), le barre tornavano e lo schermo intero spariva.
     */
    var padFullscreen by mutableStateOf(false)

    fun apply(window: Window, hideStatus: Boolean, hideNav: Boolean = hideStatus) {
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val status = WindowInsetsCompat.Type.statusBars()
        val nav = WindowInsetsCompat.Type.navigationBars()
        if (hideStatus) insets.hide(status) else insets.show(status)
        if (hideNav) insets.hide(nav) else insets.show(nav)
    }
}
