package it.brm4t.desktopmode.extensions.api;

import android.view.MotionEvent;
import android.view.Surface;

/**
 * Servizio dell'APP usato dal plugin per Android Auto: la superficie dello schermo dell'auto
 * (activity del plugin) diventa uno schermo virtuale dell'app, come prima.
 */
interface ICarHost {
    /** Superficie nuova o cambiata. true se l'app sul telefono è già aperta (plancia agganciata). */
    boolean surfaceAvailable(in Surface surface, int width, int height);
    void surfaceDestroyed();
    /** Tocco sullo schermo dell'auto, in pixel della superficie. */
    oneway void touch(in MotionEvent event);
}
