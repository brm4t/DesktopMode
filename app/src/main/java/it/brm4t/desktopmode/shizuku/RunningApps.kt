package it.brm4t.desktopmode.shizuku

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import it.brm4t.desktopmode.desktop.AppMemory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * App Android in esecuzione e memoria (punto 6 del piano).
 * Con Shizuku: elenco da `dumpsys meminfo` e chiusura forzata (`am force-stop`).
 * Senza: solo la memoria del sistema (API pubblica).
 */
object RunningApps {

    /** [processes] = nome del processo → KB (il browser della nostra app ne ha diversi). */
    data class Proc(val packageName: String, val memoryKb: Long, val processes: Map<String, Long> = emptyMap())

    data class Memory(val totalMb: Long, val availableMb: Long, val low: Boolean)

    fun systemMemory(context: Context): Memory {
        val am = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        return Memory(info.totalMem / 1_048_576, info.availMem / 1_048_576, info.lowMemory)
    }

    /** App in esecuzione (memoria sommata per pacchetto), dalla più pesante. null senza Shizuku. */
    suspend fun list(): List<Proc>? {
        val r = ShizukuShell.exec("dumpsys meminfo", 20_000) ?: return null
        if (!r.ok) return null
        // L'uscita è di decine di KB: le regex non sul thread della schermata (chi chiama è sul main).
        return withContext(Dispatchers.Default) { parseMeminfo(r.output) }
    }

    /** Parte pura di [list], separata per i test. */
    internal fun parseMeminfo(output: String): List<Proc> {
        // Solo la prima sezione per processo (PSS, se c'è; altrimenti RSS).
        val section = output.substringAfter("Total PSS by process:", output.substringAfter("Total RSS by process:", ""))
            .substringBefore("\n\n")
        val seenPids = HashSet<String>()
        val byPackage = LinkedHashMap<String, HashMap<String, Long>>()
        LINE.findAll(section).forEach { m ->
            val pid = m.groupValues[3]
            if (!seenPids.add(pid)) return@forEach
            val kb = m.groupValues[1].replace(",", "").replace(".", "").toLongOrNull() ?: return@forEach
            val name = m.groupValues[2]
            val processes = byPackage.getOrPut(name.substringBefore(':')) { HashMap() }
            processes[name] = (processes[name] ?: 0L) + kb
        }
        return byPackage.map { (pkg, p) -> Proc(pkg, p.values.sum(), p) }.sortedByDescending { it.memoryKb }
    }

    /**
     * Memoria del processo principale (questo), senza Shizuku. Letta da dentro ([Debug.getMemoryInfo]):
     * ActivityManager ad app normali ridà lo stesso valore per minuti. Costa qualche decina di ms: non sul
     * thread principale.
     */
    internal fun mainProcess(): AppMemory.Main {
        val m = Debug.MemoryInfo()
        Debug.getMemoryInfo(m)
        fun stat(name: String) = m.getMemoryStat("summary.$name")?.toLongOrNull() ?: 0L
        return AppMemory.Main(m.totalPss.toLong(), stat("java-heap"), stat("native-heap"), stat("graphics"))
    }

    /**
     * Gli altri nostri processi visibili senza Shizuku (nome → KB). Le pagine di Gecko possono girare in
     * processi isolati, che Android non elenca nemmeno a noi: per quelle serve [list].
     */
    fun otherProcesses(context: Context): Map<String, Long> {
        val am = context.getSystemService(ActivityManager::class.java) ?: return emptyMap()
        val own = am.runningAppProcesses.orEmpty().filter { it.processName.startsWith(context.packageName + ":") }
        if (own.isEmpty()) return emptyMap()
        val info = am.getProcessMemoryInfo(own.map { it.pid }.toIntArray())
        return own.zip(info.toList()).groupBy({ it.first.processName }, { it.second.totalPss.toLong() })
            .mapValues { it.value.sum() }
    }

    /**
     * CPU recente per pacchetto (% di un core, sommata sui processi), da `dumpsys cpuinfo`: è la media che il
     * sistema tiene degli ultimi minuti, non l'istante, ma costa una chiamata sola. null senza Shizuku.
     */
    suspend fun cpu(): Map<String, Float>? {
        val r = ShizukuShell.exec("dumpsys cpuinfo", 10_000) ?: return null
        if (!r.ok) return null
        return withContext(Dispatchers.Default) { parseCpuinfo(r.output) }
    }

    /** Parte pura di [cpu], separata per i test. Righe come "  12% 1234/com.app:servizio: 8% user + 4% kernel". */
    internal fun parseCpuinfo(output: String): Map<String, Float> {
        val byPackage = HashMap<String, Float>()
        CPU_LINE.findAll(output).forEach { m ->
            val pct = m.groupValues[1].replace(',', '.').toFloatOrNull() ?: return@forEach
            val pkg = m.groupValues[2].substringBefore(':')
            byPackage[pkg] = (byPackage[pkg] ?: 0f) + pct
        }
        return byPackage
    }

    suspend fun forceStop(packageName: String): Boolean =
        ShizukuShell.exec("am force-stop ${ShizukuShell.quote(packageName)}")?.ok == true

    private val CPU_LINE = Regex("""^\s*([\d.,]+)% \d+/(\S+?): """, RegexOption.MULTILINE)
    private val LINE = Regex("""^\s*([\d.,]+)K: (\S+) \(pid (\d+)""", RegexOption.MULTILINE)
}
