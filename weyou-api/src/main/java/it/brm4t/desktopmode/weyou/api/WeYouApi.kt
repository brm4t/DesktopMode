package it.brm4t.desktopmode.weyou.api

/** Costanti del contratto fra desktop e plugin WeYou (vedi IWeYou). */
object WeYouApi {
    /** Da alzare a ogni cambio di IWeYou/IWeYouCallback: il desktop rifiuta un plugin diverso. */
    const val VERSION = 2

    const val PLUGIN_PACKAGE = "it.brm4t.desktopmode.weyou"
    const val ACTION_BIND = "it.brm4t.desktopmode.weyou.EMULATOR"

    /** Permesso "signature" del servizio: solo app con la nostra firma possono collegarsi. */
    const val PERMISSION = "it.brm4t.desktopmode.permission.WEYOU"

    /** Schermata di impostazioni del plugin (cartelle dei giochi, keys.txt). */
    const val ACTION_SETTINGS = "it.brm4t.desktopmode.weyou.SETTINGS"

    const val STATE_IDLE = 0
    const val STATE_LOADING = 1
    const val STATE_RUNNING = 2
    const val STATE_ERROR = 3
    const val STATE_CLOSED = 4

    // Chiavi dei Bundle di IWeYou.games().
    const val GAME_TITLE_ID = "titleId"
    const val GAME_PATH = "path"
    const val GAME_NAME = "name"
    const val GAME_MINUTES = "minutes"

    // Tasti del GamePad della Wii U (stessi numeri di Cemu, VPADButton).
    const val BTN_A = 1
    const val BTN_B = 2
    const val BTN_X = 3
    const val BTN_Y = 4
    const val BTN_L = 5
    const val BTN_R = 6
    const val BTN_ZL = 7
    const val BTN_ZR = 8
    const val BTN_PLUS = 9
    const val BTN_MINUS = 10
    const val BTN_UP = 11
    const val BTN_DOWN = 12
    const val BTN_LEFT = 13
    const val BTN_RIGHT = 14
    const val BTN_STICK_L = 15
    const val BTN_STICK_R = 16
    const val BTN_HOME = 27

    const val STICK_LEFT = 0
    const val STICK_RIGHT = 1

    /** Giocatori: 0 = GamePad, 1-3 = Pro Controller. */
    const val MAX_PLAYERS = 4

    /** Risoluzione dello schermo del GamePad (per l'aspetto della sua Surface). */
    const val PAD_WIDTH = 854
    const val PAD_HEIGHT = 480
}
