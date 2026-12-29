// SPDX-License-Identifier: Apache-2.0
package it.brm4t.desktopmode.remote.api;

/** Notizie dal plugin al desktop. oneway: il plugin non aspetta mai il desktop. */
oneway interface IRemoteStreamCallback {
    /** Stato della connessione (RemoteStreamApi.STATE_*) e un messaggio da mostrare (anche vuoto). */
    void onState(int state, String message);

    /**
     * Il gioco sul PC fa vibrare il controller [controller] (0 = giocatore 1): motore a bassa e ad
     * alta frequenza, 0..65535. 0 e 0 = ferma. Resta così finché non arriva il valore successivo.
     */
    void onRumble(int controller, int lowFreq, int highFreq);

    /**
     * App che il PC sa avviare ([titles], nell'ordine del PC) e quella già aperta sul PC
     * ([running], vuoto = nessuna). Arriva a ogni collegamento, prima dell'avvio.
     */
    void onApps(in String[] titles, String running);
}
