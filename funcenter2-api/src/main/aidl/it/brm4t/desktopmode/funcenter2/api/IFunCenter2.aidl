package it.brm4t.desktopmode.funcenter2.api;

import android.os.Bundle;
import android.view.Surface;
import it.brm4t.desktopmode.funcenter2.api.IFunCenter2Callback;

/**
 * Plugin FunCenter2 visto dal desktop. L'emulatore (ARMSX2) gira nel processo del plugin e disegna
 * nella Surface che gli passa il desktop: la "TV" nella finestra sul monitor. Stessa forma di IWeYou
 * (il desktop usa la stessa finestra per entrambi), senza il GamePad della Wii U.
 * All'inizio una partita per processo, come WeYou: dopo stop() il plugin chiude il suo processo e il
 * desktop si ricollega per la partita successiva.
 */
interface IFunCenter2 {
    int apiVersion();

    /** Problema che impedisce di giocare (manca il BIOS, nessuna cartella dei giochi…), null = tutto a posto. */
    String setupProblem();

    /** Giochi trovati nelle cartelle scelte nel plugin: Bundle con FunCenter2Api.GAME_*. Aspetta la ricerca. */
    List<Bundle> games();

    /** Copertina del gioco in PNG o JPEG (null = nessuna). */
    byte[] icon(long id);

    /** Avvia il gioco [path] (FunCenter2Api.GAME_PATH) disegnando in [tv]. Lo stato arriva a [callback]. */
    void start(String path, in Surface tv, int width, int height, IFunCenter2Callback callback);

    /** Nuova Surface della TV (finestra spostata o ridimensionata); null = non visibile: gioco in pausa. */
    void tvSurface(in Surface surface, int width, int height);

    /** Chiude il gioco: poi il processo del plugin termina (onState(STATE_CLOSED)). */
    void stop();

    /**
     * Tasto di un giocatore (0-1): FunCenter2Api.BTN_*. [pressure] da 0 a 1 per i tasti sensibili alla
     * pressione del DualShock 2 (1 = premuto a fondo); ignorata col tasto rilasciato.
     */
    oneway void button(int player, int button, boolean down, float pressure);

    /** Levetta FunCenter2Api.STICK_LEFT/RIGHT: x e y da -1 a 1, y positiva in basso (come Android). */
    oneway void stick(int player, int stick, float x, float y);

    /** Salvataggio istantaneo nello slot [slot] (1-10): true = fatto. Sincrono (qualche istante). */
    boolean saveState(int slot);

    /** Carica lo slot [slot]: true = caricato. */
    boolean loadState(int slot);

    /**
     * Immagine 16:9 per il gioco in corso: proporzioni 16:9 e patch widescreen (i giochi che le hanno
     * disegnano davvero più largo, gli altri vengono allargati). false = proporzioni del gioco (4:3).
     * La scelta resta legata al gioco e vale anche alle partite successive.
     */
    boolean widescreen();

    oneway void setWidescreen(boolean on);

    /**
     * Risoluzione interna del gioco in corso: moltiplicatore di quella della PS2 (1 = nativa, 2, 3).
     * Come [widescreen] la scelta resta legata al gioco; si applica subito, a partita avviata.
     */
    int resolution();

    oneway void setResolution(int scale);

    /** Consumi del processo del plugin: [pid, ms di CPU]. */
    long[] usage();
}
