package it.brm4t.desktopmode.desktop

import android.content.SharedPreferences

/*
 * Aiuti per le preferenze, usati da DisplaySettings (e da usare man mano negli altri oggetti di impostazioni).
 * Prima ogni scelta ripeteva `prefs?.edit()?.putX(KEY, value)?.apply()` e ogni lettura di un elenco
 * `runCatching { X.valueOf(p.getString(KEY, null) ?: "") }.getOrDefault(D)`: righe uguali a decine, e
 * qualcuno salvava gli elenchi per posizione (ordinal) invece che per nome.
 */

internal fun SharedPreferences?.save(key: String, value: Boolean) {
    this?.edit()?.putBoolean(key, value)?.apply()
}

internal fun SharedPreferences?.save(key: String, value: Float) {
    this?.edit()?.putFloat(key, value)?.apply()
}

internal fun SharedPreferences?.save(key: String, value: Int) {
    this?.edit()?.putInt(key, value)?.apply()
}

internal fun SharedPreferences?.save(key: String, value: String) {
    this?.edit()?.putString(key, value)?.apply()
}

/** Gli elenchi si salvano per nome: aggiungendo o riordinando le voci la scelta resta quella. */
internal fun SharedPreferences?.save(key: String, value: Enum<*>) {
    this?.edit()?.putString(key, value.name)?.apply()
}

/** Voce di un elenco salvata per nome; [default] se manca o non esiste più. */
internal inline fun <reified E : Enum<E>> SharedPreferences.getEnum(key: String, default: E): E {
    val name = getString(key, null) ?: return default
    return enumValues<E>().firstOrNull { it.name == name } ?: default
}
