package it.brm4t.desktopmode.extensions.api;

/** Avvisi dal plugin Estensioni all'app. */
oneway interface IExtensionsCallback {
    /** Bit ExtensionsApi.STATUS_* cambiati (es. accessibilità accesa o spenta). */
    void onStatusChanged(int status);
    /** Finestre aperte cambiate (per la taskbar delle app esterne). */
    void onWindowsChanged();
}
