package it.brm4t.desktopmode.funcenter2.api;

/** Notizie dal plugin FunCenter2 al desktop. */
oneway interface IFunCenter2Callback {
    /** FunCenter2Api.STATE_* con un messaggio da mostrare (errori, caricamento). */
    void onState(int state, String message);

    /**
     * Vibrazione del DualShock 2 del giocatore [player]: motore grande e piccolo, 0-255 ciascuno
     * (0 e 0 = ferma). Resta così finché non arriva un altro valore.
     */
    void onRumble(int player, int large, int small);
}
