package it.brm4t.desktopmode.extensions.api

/** Costanti comuni all'app e al plugin Estensioni. */
object ExtensionsApi {
    /** Versione del contratto: si alza quando cambia IExtensions, ICarHost o il protocollo dei file. */
    const val VERSION = 1

    /** Pacchetto dell'app e del plugin. */
    const val APP_PACKAGE = "it.brm4t.desktopmode"
    const val PLUGIN_PACKAGE = "it.brm4t.desktopmode.extensions"

    /**
     * Permesso "signature" che protegge servizi, provider e activity di entrambi: lo ottiene solo
     * un'app firmata con la stessa chiave. Dichiarato in tutte e due, così vale qualunque sia
     * stata installata per prima. (Per il Play: Play App Signing con la NOSTRA chiave caricata.)
     */
    const val PERMISSION = "it.brm4t.desktopmode.permission.EXTENSIONS"

    /** Servizio del plugin (IExtensions): bind con intent esplicito verso [PLUGIN_PACKAGE]. */
    const val ACTION_BIND = "it.brm4t.desktopmode.extensions.BIND"

    /** Servizio dell'app per Android Auto (ICarHost). */
    const val ACTION_CAR_HOST = "it.brm4t.desktopmode.CAR_HOST"

    /** Activity principale dell'app (la apre il plugin dall'auto) e il suo extra. */
    const val APP_MAIN_ACTIVITY = "it.brm4t.desktopmode.MainActivity"
    const val EXTRA_FROM_CAR = "it.brm4t.desktopmode.FROM_CAR"

    /** Activity del plugin che apre l'installer di Android su un APK ([EXTRA_PATH]). */
    const val PLUGIN_INSTALL_ACTIVITY = "it.brm4t.desktopmode.extensions.InstallActivity"
    const val EXTRA_PATH = "path"

    /** Activity del plugin che aggiorna app e plugin da uno zip (manca nei plugin fino alla build 402). */
    const val PLUGIN_UPDATE_ACTIVITY = "it.brm4t.desktopmode.extensions.UpdateActivity"

    /** Servizio di accessibilità del plugin (per riattivarlo con Shizuku o WRITE_SECURE_SETTINGS). */
    const val PLUGIN_ACCESSIBILITY_SERVICE = "it.brm4t.desktopmode.extensions.AccessService"

    // ---------------------------------------------------------------- Stato

    const val STATUS_ACCESSIBILITY = 1
    const val STATUS_FILES = 2

    // ---------------------------------------------------------------- Finestre (IExtensions.windows)

    /** String[] titoli, String[] pacchetti, int[] tipi (AccessibilityWindowInfo.TYPE_*), boolean[] focus. */
    const val WIN_TITLES = "titles"
    const val WIN_PACKAGES = "packages"
    const val WIN_TYPES = "types"
    const val WIN_FOCUSED = "focused"

    // ---------------------------------------------------------------- Campo di testo (fieldState)

    const val FIELD_TEXT = "text"
    const val FIELD_SHOWING_HINT = "hint"
    const val FIELD_SEL_START = "selStart"
    const val FIELD_SEL_END = "selEnd"
    const val FIELD_PASSWORD = "password"
    const val FIELD_INPUT_TYPE = "inputType"

    // ---------------------------------------------------------------- File (provider del plugin)

    /**
     * Provider dei file: content://[FILES_AUTHORITY]/percorso/assoluto. openFile per leggere e
     * scrivere, call() per elenco e operazioni sulle cartelle (argomento = percorso).
     */
    const val FILES_AUTHORITY = "it.brm4t.desktopmode.extensions.files"

    const val CALL_LIST = "list"
    const val CALL_STAT = "stat"
    const val CALL_MKDIRS = "mkdirs"
    const val CALL_DELETE = "delete"
    const val CALL_RENAME = "rename"

    /** Risultato di list: array paralleli, uno per file. */
    const val KEY_NAMES = "names"
    const val KEY_DIRS = "dirs"
    const val KEY_SIZES = "sizes"
    const val KEY_DATES = "dates"
    const val KEY_HIDDEN = "hidden"

    /** Risultato di stat (per un solo file) e delle operazioni. */
    const val KEY_EXISTS = "exists"
    const val KEY_IS_DIR = "isDir"
    const val KEY_SIZE = "size"
    const val KEY_DATE = "date"
    const val KEY_OK = "ok"
    /** Argomento di rename: percorso nuovo. Di delete: cancellare anche il contenuto delle cartelle. */
    const val KEY_TARGET = "target"
    const val KEY_RECURSIVE = "recursive"
}
