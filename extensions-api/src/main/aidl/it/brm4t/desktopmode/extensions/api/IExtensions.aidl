package it.brm4t.desktopmode.extensions.api;

import android.graphics.Bitmap;
import android.os.Bundle;
import it.brm4t.desktopmode.extensions.api.IExtensionsCallback;

/**
 * Servizio del plugin Estensioni (lo usa l'app). Coordinate in pixel del display indicato.
 * Le chiamate "oneway" non aspettano: servono per i movimenti, che arrivano a raffica.
 */
interface IExtensions {
    /** Versione del contratto (ExtensionsApi.VERSION del plugin). */
    int apiVersion();

    /** Chi avvisare quando cambia lo stato o le finestre (null = nessuno). */
    void setCallback(IExtensionsCallback callback);

    /** Bit ExtensionsApi.STATUS_*: accessibilità accesa, accesso a tutti i file concesso. */
    int status();

    // ---------------------------------------------------------------- Accessibilità: gesti

    oneway void tap(int displayId, float x, float y);
    oneway void longPress(int displayId, float x, float y);
    oneway void beginDrag(int displayId, float x, float y);
    oneway void dragTo(float x, float y);
    oneway void endDrag();

    /** AccessibilityService.GLOBAL_ACTION_* (indietro, recenti). true = eseguita. */
    boolean globalAction(int action);

    // ---------------------------------------------------------------- Accessibilità: finestre

    /** Finestre del display, dalla più in alto: array paralleli (vedi ExtensionsApi.WIN_*). */
    Bundle windows(int displayId);

    // ---------------------------------------------------------------- Accessibilità: campo di testo

    /** Campo di testo con il focus sul display: un numero per riferirlo, 0 = nessuno. */
    int focusedField(int displayId);
    /** Testo, selezione e tipo del campo (ExtensionsApi.FIELD_*), null se non c'è più. */
    Bundle fieldState(int handle);
    boolean fieldSetText(int handle, String text);
    boolean fieldSetSelection(int handle, int start, int end);
    boolean fieldImeEnter(int handle);

    // ---------------------------------------------------------------- Accessibilità: cursore

    /** Mostra il cursore (immagine disegnata dall'app, punta in hotX/hotY) sopra tutte le finestre. */
    oneway void cursorShow(int displayId, in Bitmap image, int hotX, int hotY);
    oneway void cursorMove(float x, float y);
    oneway void cursorPressed(boolean pressed);
    oneway void cursorHide();

    // ---------------------------------------------------------------- Android Auto

    /** Icona "Desktop Auto" del plugin (serve ad Android Auto per mostrare il desktop nell'auto). */
    boolean isCarLauncherEnabled();
    void setCarLauncherEnabled(boolean on);
}
