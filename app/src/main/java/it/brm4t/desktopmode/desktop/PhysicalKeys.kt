package it.brm4t.desktopmode.desktop

import android.view.InputDevice
import android.view.KeyEvent

/**
 * Tastiera fisica verso la plancia, uguale su monitor e desktop sul telefono. Prima ogni punto d'ingresso
 * (attività del trackpad, focus sink, campo di scrittura, desktop sul telefono) aveva la sua catena, e sul
 * telefono mancavano Alt+Tab, Win+frecce, Ctrl+Esc, Alt+F4, lo zoom con Ctrl e i tasti a Sunflower.
 */
object PhysicalKeys {
    /** Tastiera vera (Bluetooth/USB): la croce di un controller la gestisce GamepadInput. */
    fun isRealKeyboard(event: KeyEvent): Boolean {
        val d = event.device ?: return false
        return !d.isVirtual && d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
    }

    /**
     * Zoom (Ctrl + / Ctrl − / Ctrl 0), scorciatoie delle finestre (Alt+Tab, Win+frecce, Ctrl+Esc, Alt+F4,
     * tasti a Sunflower) e, con [toWindow], il resto alla finestra in primo piano (pagina del browser,
     * giochi interni) se il tasto viene da una tastiera vera. [host] di solito è la plancia in uso.
     * true = tasto usato.
     */
    fun toDesktop(event: KeyEvent, host: PresentationHost? = DesktopSession.activeController, toWindow: Boolean = true): Boolean {
        val h = host ?: return false
        return ZoomShortcuts.onKey(event) || h.windowKey(event) ||
            (toWindow && isRealKeyboard(event) && h.keyboardKey(event))
    }
}
