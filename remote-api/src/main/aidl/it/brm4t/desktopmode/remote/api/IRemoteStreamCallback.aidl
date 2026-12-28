// SPDX-License-Identifier: Apache-2.0
package it.brm4t.desktopmode.remote.api;

/** Notizie dal plugin al desktop. oneway: il plugin non aspetta mai il desktop. */
oneway interface IRemoteStreamCallback {
    /** Stato della connessione (RemoteStreamApi.STATE_*) e un messaggio da mostrare (anche vuoto). */
    void onState(int state, String message);
}
