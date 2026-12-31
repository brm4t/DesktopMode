package it.brm4t.desktopmode.weyou.api;

import android.os.Bundle;
import android.view.Surface;
import it.brm4t.desktopmode.weyou.api.IWeYouCallback;

/**
 * Plugin WeYou visto dal desktop. L'emulatore gira nel processo del plugin e disegna nelle Surface
 * che gli passa il desktop: la TV nella finestra sul monitor, il GamePad sullo schermo del telefono.
 * Un processo = una partita: dopo stop() il plugin chiude il suo processo (Cemu non sa fermare un
 * gioco e avviarne un altro), il desktop si ricollega per la partita successiva.
 */
interface IWeYou {
    int apiVersion();

    /** Problema che impedisce di giocare (nessuna cartella dei giochi…), null = tutto a posto. */
    String setupProblem();

    /** Giochi trovati nelle cartelle scelte nel plugin: Bundle con WeYouApi.GAME_*. Aspetta la ricerca (pochi secondi). */
    List<Bundle> games();

    /** Icona del gioco in PNG (null = nessuna). */
    byte[] icon(long titleId);

    /** Avvia il gioco [path] (WeYouApi.GAME_PATH) disegnando la TV in [tv]. Lo stato arriva a [callback]. */
    void start(String path, in Surface tv, int width, int height, IWeYouCallback callback);

    /** Nuova Surface della TV (finestra spostata o ridimensionata); null = non visibile: gioco in pausa. */
    void tvSurface(in Surface surface, int width, int height);

    /** Surface del GamePad (schermo del telefono); null = GamePad non mostrato. */
    void padSurface(in Surface surface, int width, int height);

    /** Chiude il gioco: poi il processo del plugin termina (onState(STATE_CLOSED)). */
    void stop();

    /** Tasto di un giocatore (0 = il GamePad, 1-3 = Pro Controller): WeYouApi.BTN_*. */
    oneway void button(int player, int button, boolean down);

    /** Levetta WeYouApi.STICK_LEFT/RIGHT: x e y da -1 a 1, y positiva in basso (come Android). */
    oneway void stick(int player, int stick, float x, float y);

    /** Tocco sullo schermo del GamePad, in pixel della sua Surface. */
    oneway void touch(boolean down, int x, int y);

    /**
     * Clic/tocco sull'immagine della TV, in pixel della sua Surface: Cemu lo usa come touchscreen del
     * GamePad sull'immagine mostrata (come il mouse sulla finestra di Cemu per PC).
     */
    oneway void touchTv(boolean down, int x, int y);

    /**
     * Giroscopio (rad/s) e accelerometro (in g) del telefono per i sensori del GamePad, con x e y già
     * ruotate come lo schermo (come fa il port di Cemu, DeviceMotionHandler).
     */
    oneway void motion(long timestampNanos, float gyroX, float gyroY, float gyroZ, float accelX, float accelY, float accelZ);

    /** true = l'immagine del GamePad sulla TV e viceversa. */
    oneway void swapScreens(boolean swapped);

    /** Tastiera del gioco (IWeYouCallback.onKeyboard): testo scritto finora. */
    oneway void keyboardText(String text);

    /** Tastiera del gioco: Invio (testo confermato). */
    oneway void keyboardDone();

    /** Consumi del processo del plugin: [pid, ms di CPU]. */
    long[] usage();
}
