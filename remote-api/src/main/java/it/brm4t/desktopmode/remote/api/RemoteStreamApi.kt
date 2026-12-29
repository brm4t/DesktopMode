// SPDX-License-Identifier: Apache-2.0
package it.brm4t.desktopmode.remote.api

/** Costanti comuni a desktop e plugin di streaming. */
object RemoteStreamApi {
    /** Versione del contratto: si alza quando cambia IRemoteStream (il desktop controlla apiVersion()). */
    const val VERSION = 8

    /** Posizioni nell'array di IRemoteStream.usage(). */
    const val USAGE_PID = 0
    const val USAGE_CPU_MS = 1
    const val USAGE_RX_BYTES = 2
    const val USAGE_TX_BYTES = 3

    /** Controller al massimo (giocatori 1..4). */
    const val MAX_PADS = 4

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

    /**
     * Sul PC è aperta un'altra app (non quella chiesta) e [OPT_ON_CONFLICT] = [CONFLICT_ASK]: il
     * plugin si ferma e il desktop chiede se chiuderla o riprenderla (il titolo è in onApps).
     */
    const val STATE_CONFLICT = 4

    /** Dopo quitApp: la sessione sul PC è chiusa (messaggio vuoto) o non si è riusciti (messaggio). */
    const val STATE_CLOSED = 5

    const val BUTTON_LEFT = 1
    const val BUTTON_MIDDLE = 2
    const val BUTTON_RIGHT = 3

    /** Opzione: indirizzo del PC (vuoto = il plugin usa l'ultimo o lo cerca in rete). */
    const val OPT_HOST = "host"

    /** Opzioni di qualità: risoluzione chiesta al PC, fotogrammi al secondo, bitrate in kbit/s. */
    const val OPT_WIDTH = "width"
    const val OPT_HEIGHT = "height"
    const val OPT_FPS = "fps"
    const val OPT_BITRATE_KBPS = "bitrate"

    /**
     * App del PC da avviare (titolo, es. "Desktop", "Steam Big Picture"). Assente = il plugin si
     * collega, associa se serve, manda l'elenco con onApps e si ferma senza avviare niente.
     */
    const val OPT_APP = "app"

    /** Chiede al PC uno schermo virtuale della risoluzione scelta (lo fa Apollo; Sunshine lo ignora). */
    const val OPT_VIRTUAL_DISPLAY = "virtualDisplay"

    /** Se sul PC è aperta un'altra app: CONFLICT_ASK (default), CONFLICT_QUIT, CONFLICT_RESUME. */
    const val OPT_ON_CONFLICT = "onConflict"
    const val CONFLICT_ASK = 0
    /** Chiude l'app aperta sul PC e avvia quella chiesta. */
    const val CONFLICT_QUIT = 1
    /** Riprende l'app già aperta sul PC. */
    const val CONFLICT_RESUME = 2

    // Tasti del controller per IRemoteStream.gamepad (stessi valori del protocollo GameStream).
    const val PAD_UP = 0x0001
    const val PAD_DOWN = 0x0002
    const val PAD_LEFT = 0x0004
    const val PAD_RIGHT = 0x0008
    const val PAD_START = 0x0010
    const val PAD_BACK = 0x0020
    const val PAD_LS_CLICK = 0x0040
    const val PAD_RS_CLICK = 0x0080
    const val PAD_LB = 0x0100
    const val PAD_RB = 0x0200
    const val PAD_GUIDE = 0x0400
    const val PAD_A = 0x1000
    const val PAD_B = 0x2000
    const val PAD_X = 0x4000
    const val PAD_Y = 0x8000
}
