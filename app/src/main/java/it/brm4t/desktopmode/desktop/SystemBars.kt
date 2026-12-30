package it.brm4t.desktopmode.desktop

import android.view.Window
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Barre di sistema del telefono (stato in alto, navigazione in basso) per le nostre schermate a tutto
 * schermo: lucchetto, desktop sul telefono, auto, pad e festa. Nascoste tornano con uno scorrimento
 * dal bordo e poi se ne vanno da sole. Prima ogni schermata aveva la sua copia di queste righe.
 */
object SystemBars {
    fun apply(window: Window, hideStatus: Boolean, hideNav: Boolean = hideStatus) {
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        val status = WindowInsetsCompat.Type.statusBars()
        val nav = WindowInsetsCompat.Type.navigationBars()
        if (hideStatus) insets.hide(status) else insets.show(status)
        if (hideNav) insets.hide(nav) else insets.show(nav)
    }
}
