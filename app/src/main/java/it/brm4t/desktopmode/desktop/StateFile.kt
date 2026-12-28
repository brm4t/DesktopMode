package it.brm4t.desktopmode.desktop

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream

/**
 * Un file di testo dell'app (stato della plancia, cronologia del browser…) scritto in sottofondo.
 *
 * Perché non le SharedPreferences: il file "desktop" pesa alcuni MB e ogni apply() lo riscrive intero
 * (e allo stop delle Activity Android aspetta la fine di quelle scritture sul thread principale).
 * Qui ogni dato ha il suo file e si riscrive solo quello.
 *
 * - [post]: il testo nuovo sostituisce quello in attesa; la scrittura avviene su Dispatchers.IO dopo
 *   [delayMs], e tutte le modifiche arrivate nel frattempo diventano una sola scrittura.
 * - [flush]: scrive subito, sul thread di chi chiama (prima che il processo venga chiuso).
 * - Scrittura atomica: file temporaneo + rename, così una chiusura a metà lascia il file vecchio intero.
 * - Con [DesktopSession.saveFrozen] (backup appena importato) non si scrive più niente: il file
 *   importato non deve essere sovrascritto dallo stato vecchio in memoria.
 */
class StateFile(val file: File, private val delayMs: Long = 0) {
    private val lock = Any()
    /** Serializza le scritture su disco (sottofondo e [flush]): mai due rename incrociati. */
    private val writeLock = Any()
    /**
     * Cosa scrivere (null = niente in attesa). Una funzione e non il testo: chi chiama può rimandare
     * la costruzione del JSON al thread di scrittura (es. cronologia, da una lista che non cambia). Protetto da [lock].
     */
    private var pending: (() -> String)? = null
    /** C'è già una scrittura programmata che raccoglierà [pending]. Protetto da [lock]. */
    private var scheduled = false

    /**
     * true se il file c'è (anche vuoto) o sta per essere scritto: serve a capire se i dati vecchi sono già
     * stati spostati qui (un valore nuovo in attesa non va coperto da quello vecchio).
     */
    fun exists(): Boolean = synchronized(lock) { pending != null } || file.exists()

    /** Contenuto del file, null se non c'è o non si legge. Il testo in attesa di scrittura ha la precedenza. */
    fun read(): String? {
        synchronized(lock) { pending }?.let { make -> return runCatching(make).getOrNull() }
        return runCatching { if (file.isFile) file.readText() else null }
            .onFailure { Log.w(TAG, "Lettura non riuscita: ${file.name}", it) }
            .getOrNull()
    }

    /** Programma la scrittura di [text] in sottofondo (l'ultimo testo vince). */
    fun post(text: String) = post { text }

    /**
     * Come [post], ma il testo lo costruisce [make] al momento di scrivere, sul thread di scrittura:
     * deve leggere solo dati che non cambiano (liste immutabili catturate da chi chiama).
     */
    fun post(make: () -> String) {
        val launch: Boolean
        synchronized(lock) {
            pending = make
            launch = !scheduled
            scheduled = true
        }
        if (launch) {
            scope.launch {
                if (delayMs > 0) delay(delayMs)
                synchronized(lock) { scheduled = false }
                writePending()
            }
        }
    }

    /** Scrive subito l'eventuale testo in attesa, sul thread di chi chiama. */
    fun flush() = writePending()

    /** Scrive l'eventuale testo in attesa senza aspettare [delayMs], ma in sottofondo (es. allo stop dell'app). */
    fun flushSoon() {
        if (synchronized(lock) { pending == null }) return
        scope.launch { writePending() }
    }

    /** Come [post] + [flush]: scrittura immediata e sincrona di [text]. */
    fun writeNow(text: String) {
        synchronized(lock) { pending = { text } }
        writePending()
    }

    private fun writePending() {
        synchronized(writeLock) {
            synchronized(ioLock) { writePendingLocked() }
        }
    }

    private fun writePendingLocked() {
        val make = synchronized(lock) { pending.also { pending = null } } ?: return
        if (DesktopSession.saveFrozen) return
        runCatching { writeAtomic(make()) }
            .onFailure { Log.w(TAG, "Scrittura non riuscita: ${file.name}", it) }
    }

    private fun writeAtomic(text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            // Su disco davvero prima del rename (come fa commit() delle SharedPreferences).
            runCatching { out.fd.sync() }
        }
        // Ultimo controllo: un'importazione partita mentre scrivevamo vince lei.
        if (DesktopSession.saveFrozen) {
            tmp.delete()
            return
        }
        if (!tmp.renameTo(file)) {
            tmp.delete()
            error("rename non riuscito")
        }
    }

    companion object {
        private const val TAG = "StateFile"
        /** Tenuto da ogni scrittura in corso, di qualunque file: vedi [awaitWrites]. */
        private val ioLock = Any()

        /**
         * Aspetta che finiscano le scritture in corso. Da chiamare dopo aver acceso [DesktopSession.saveFrozen]
         * (importazione di un backup): quelle che partono dopo lo vedono e non scrivono, e così nessuna può
         * più sovrascrivere un file appena importato.
         */
        fun awaitWrites() = synchronized(ioLock) { }

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
