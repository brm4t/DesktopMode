package it.brm4t.desktopmode.desktop

import android.app.Activity
import android.os.Build
import android.view.Display

/**
 * Schermo su cui sta la finestra dell'Activity (DEFAULT_DISPLAY = il telefono). Serve alle Activity che
 * possono aprirsi sul monitor o sull'auto (External Apps, Android Auto) per capire dove sono finite.
 */
val Activity.windowDisplayId: Int
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display?.displayId ?: Display.DEFAULT_DISPLAY
    } else {
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.displayId
    }
