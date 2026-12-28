// SPDX-License-Identifier: Apache-2.0
package it.brm4t.desktopmode.remote.api

/** Costanti comuni a desktop e plugin di streaming. */
object RemoteStreamApi {
    /** Versione del contratto: si alza quando cambia IRemoteStream (il desktop controlla apiVersion()). */
    const val VERSION = 1

    /** Azione del servizio del plugin (bind con intent esplicito verso [PLUGIN_PACKAGE]). */
    const val ACTION_BIND = "it.brm4t.desktopmode.remote.STREAM"

    /** Pacchetto del plugin Moonlight. */
    const val PLUGIN_PACKAGE = "it.brm4t.desktopmode.moonlight"

    /**
     * Permesso "signature" che protegge il servizio: lo ottiene solo un'app firmata con la stessa
     * chiave. Dichiarato in entrambe le app, così vale qualunque sia stata installata per prima.
     */
    const val PERMISSION = "it.brm4t.desktopmode.permission.REMOTE_STREAM"

    const val STATE_IDLE = 0
    const val STATE_CONNECTING = 1
    const val STATE_STREAMING = 2
    const val STATE_ERROR = 3

    const val BUTTON_LEFT = 1
    const val BUTTON_MIDDLE = 2
    const val BUTTON_RIGHT = 3

    /** Opzione: indirizzo del PC (vuoto = il plugin usa l'ultimo o lo cerca in rete). */
    const val OPT_HOST = "host"
}
