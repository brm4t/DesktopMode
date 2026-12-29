// SPDX-License-Identifier: Apache-2.0
package it.brm4t.desktopmode.remote.api;

import android.os.Bundle;
import android.view.Surface;
import it.brm4t.desktopmode.remote.api.IRemoteStreamCallback;

/**
 * Plugin di streaming di un PC remoto. Il desktop dà una Surface (la TextureView della finestra):
 * il plugin ci decodifica dentro il video, senza copie fra i due processi. Mouse e tastiera arrivano
 * dal desktop; l'audio lo suona il plugin. Interfaccia generica: non dipende da Moonlight.
 */
interface IRemoteStream {
    /** Versione del contratto del plugin (RemoteStreamApi.VERSION). */
    int apiVersion();

    /**
     * Collega (o ricollega) e comincia a disegnare su [surface], grande [width] x [height] pixel.
     * [options] = scelte del desktop (RemoteStreamApi.OPT_*), anche vuoto.
     */
    void start(in Bundle options, in Surface surface, int width, int height, IRemoteStreamCallback callback);

    /** La finestra ha cambiato dimensione o Surface. */
    void surfaceChanged(in Surface surface, int width, int height);

    /**
     * La finestra non ha più una Surface (spostata sull'altro monitor, ridotta a icona): il
     * collegamento resta aperto e il video ricomincia su quella che arriverà con surfaceChanged.
     */
    void surfaceDetached();

    /** Chiude la connessione e lascia la Surface. */
    void stop();

    /**
     * Chiude la sessione anche sul PC (l'app avviata e, con Apollo, il suo schermo virtuale): a
     * lavoro finito arriva onState(STATE_CLOSED). Dopo si chiama comunque stop().
     */
    oneway void quitApp();

    /**
     * Come stop() (l'app resta aperta sul PC), ma se entro [quitAfterMs] non arriva un nuovo
     * start() il plugin la chiude anche sul PC. Per la finestra rimasta senza plancia.
     * Se invece il desktop muore (app uccisa) il plugin la chiude subito.
     */
    void pause(long quitAfterMs);

    /** Puntatore in posizione assoluta: 0..1 sulla larghezza e sull'altezza dell'immagine. */
    oneway void pointerMove(float x, float y);

    /** Mouse relativo (giochi in prima persona): spostamento in conteggi, come un mouse collegato al PC. */
    oneway void pointerMoveRelative(int dx, int dy);

    /** Tasto del mouse (RemoteStreamApi.BUTTON_*) premuto o rilasciato. */
    oneway void pointerButton(int button, boolean down);

    /** Rotellina: scatti (positivo = in alto / a destra). */
    oneway void scroll(float dx, float dy);

    /** Tasto della tastiera, con i codici di Android (KeyEvent.KEYCODE_*) e i modificatori (metaState). */
    oneway void key(int keyCode, int metaState, boolean down);

    /**
     * Stato completo del controller [controller] (0 = giocatore 1, fino a 3), come un pad Xbox,
     * mandato a ogni cambiamento. [activeMask] = bit dei controller presenti (bit 0 = giocatore 1).
     * [buttons] = RemoteStreamApi.PAD_*; grilletti 0..255; levette -32768..32767 (Y positiva = in alto).
     */
    oneway void gamepad(int controller, int activeMask, int buttons, int leftTrigger, int rightTrigger,
            int lsX, int lsY, int rsX, int rsY);

    /** Controller [controller] scollegato (o non più al PC): il PC lo toglie e rilascia i suoi tasti. */
    oneway void gamepadRemoved(int controller, int activeMask);

    /**
     * Risorse usate dal plugin, contatori che crescono (RemoteStreamApi.USAGE_*): pid del suo
     * processo, CPU del processo in ms, byte ricevuti e inviati dal suo uid. Per Attività → Consumi
     * del desktop, che non può leggerli da sé (altro uid).
     */
    long[] usage();
}
