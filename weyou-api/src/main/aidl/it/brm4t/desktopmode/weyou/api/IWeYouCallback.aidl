package it.brm4t.desktopmode.weyou.api;

/** Notizie dal plugin WeYou al desktop. */
oneway interface IWeYouCallback {
    /** WeYouApi.STATE_* con un messaggio da mostrare (errori, caricamento). */
    void onState(int state, String message);

    /** Vibrazione del GamePad: intensità 0-255 per [durationMs]; 0 = ferma. */
    void onRumble(int player, int amplitude, long durationMs);

    /** Il gioco chiede di scrivere un testo (tastiera della Wii U): [text] iniziale, [maxLength] (0 = libero). */
    void onKeyboard(String text, int maxLength);

    /** Tastiera del gioco chiusa. */
    void onKeyboardClosed();
}
