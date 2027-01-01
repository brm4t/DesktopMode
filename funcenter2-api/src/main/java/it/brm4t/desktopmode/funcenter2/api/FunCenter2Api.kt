package it.brm4t.desktopmode.funcenter2.api

/** Costanti del contratto fra desktop e plugin FunCenter2 (vedi IFunCenter2). */
object FunCenter2Api {
    /** Da alzare a ogni cambio di IFunCenter2/IFunCenter2Callback: il desktop rifiuta un plugin diverso. */
    const val VERSION = 3

    const val PLUGIN_PACKAGE = "it.brm4t.desktopmode.funcenter2"
    const val ACTION_BIND = "it.brm4t.desktopmode.funcenter2.EMULATOR"

    /** Permesso "signature" del servizio: solo app con la nostra firma possono collegarsi. */
    const val PERMISSION = "it.brm4t.desktopmode.permission.FUNCENTER2"

    /** Schermata di impostazioni del plugin (BIOS, cartelle dei giochi, driver GPU). */
    const val ACTION_SETTINGS = "it.brm4t.desktopmode.funcenter2.SETTINGS"

    const val STATE_IDLE = 0
    const val STATE_LOADING = 1
    const val STATE_RUNNING = 2
    const val STATE_ERROR = 3
    const val STATE_CLOSED = 4

    // Chiavi dei Bundle di IFunCenter2.games().
    /** Identificativo stabile del gioco (dal percorso): per icon() e per l'elenco. */
    const val GAME_ID = "id"
    const val GAME_PATH = "path"
    const val GAME_NAME = "name"
    /** Seriale del disco (es. SLES-50330), "" se non letto. */
    const val GAME_SERIAL = "serial"

    // Tasti del DualShock 2: gli stessi codici che vuole ARMSX2 (NativeApp.setPadButtonForPort), cioè
    // i KEYCODE di Android del tasto nella stessa posizione.
    const val BTN_CROSS = 96
    const val BTN_CIRCLE = 97
    const val BTN_SQUARE = 99
    const val BTN_TRIANGLE = 100
    const val BTN_L1 = 102
    const val BTN_R1 = 103
    const val BTN_L2 = 104
    const val BTN_R2 = 105
    const val BTN_L3 = 106
    const val BTN_R3 = 107
    const val BTN_START = 108
    const val BTN_SELECT = 109
    const val BTN_UP = 19
    const val BTN_DOWN = 20
    const val BTN_LEFT = 21
    const val BTN_RIGHT = 22
    /** Tasto "Analog" (accende la modalità analogica: alcuni giochi vecchi lo vogliono). */
    const val BTN_ANALOG = 200

    const val STICK_LEFT = 0
    const val STICK_RIGHT = 1

    /** Risoluzioni interne proposte (IFunCenter2.setResolution): nativa, doppia, tripla. */
    const val RESOLUTION_MAX = 3

    /** Giocatori: le due porte della PS2. */
    const val MAX_PLAYERS = 2
}
