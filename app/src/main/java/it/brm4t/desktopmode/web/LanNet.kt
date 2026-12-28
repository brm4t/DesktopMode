package it.brm4t.desktopmode.web

import android.content.Context
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

/** Rete locale: indirizzo del telefono e Wi‑Fi senza risparmio energetico. */
object LanNet {
    /** Interfacce e IPv4 "locali" (rete di casa, hotspot o VPN) del telefono, accese. */
    private fun localAddresses(): List<Pair<String, String>> {
        val all = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        return all.filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { nif ->
                nif.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { isLanOrVpn(it.address) && !it.isLoopbackAddress }
                    .mapNotNull { a -> a.hostAddress?.let { nif.name to it } }
            }
    }

    /** IPv4 del telefono nella rete locale: prima il Wi‑Fi, poi l'hotspot. */
    fun localIp(): String? {
        fun rank(name: String, ip: String): Int = when {
            // Alcuni telefoni (HyperOS) chiamano wlanN anche l'hotspot: il suo indirizzo è quello del
            // "router" (finisce con .1), che un telefono collegato a un Wi‑Fi non ha mai. Con Wi‑Fi e
            // hotspot accesi insieme vince il Wi‑Fi (la rete di casa); con solo l'hotspot si usa quello.
            name.startsWith("wlan") && !ip.endsWith(".1") -> 0
            name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("wlan") -> 1
            name.startsWith("eth") -> 2
            // Rete mobile e VPN: non sono "la rete di casa" (la VPN ha il suo indirizzo, vpnIp).
            name.startsWith("rmnet") || name.startsWith("ccmni") || isVpnInterface(name) -> 9
            else -> 5
        }
        return localAddresses().filter { rank(it.first, it.second) < 9 }.minByOrNull { rank(it.first, it.second) }?.second
    }

    /**
     * IPv4 del telefono nella VPN (Tailscale, WireGuard, ZeroTier…): da lì lo raggiungono i
     * dispositivi della stessa VPN anche fuori casa. null = nessuna VPN accesa.
     */
    fun vpnIp(): String? = localAddresses().firstOrNull { isVpnInterface(it.first) }?.second

    private fun isVpnInterface(name: String): Boolean =
        name.startsWith("tun") || name.startsWith("wg") || name.startsWith("tailscale") ||
            name.startsWith("zt") || name.startsWith("ppp") || name.startsWith("ipsec")

    /** "IP" o "IP:porta" (la 80 non si scrive). */
    fun address(port: Int): String? = localIp()?.let { withPort(it, port) }

    /** Come [address], ma l'indirizzo nella VPN. */
    fun vpnAddress(port: Int): String? = vpnIp()?.let { withPort(it, port) }

    private fun withPort(ip: String, port: Int) = if (port == 80) ip else "$ip:$port"

    /**
     * Indirizzo di rete locale o di VPN (byte di un IPv4 o IPv6): chi può entrare nei nostri server
     * (desktop nel browser, festa). Fuori restano gli indirizzi pubblici di Internet.
     * - IPv4 privati (10/8, 172.16/12, 192.168/16), link-local (169.254/16), loopback (127/8);
     * - 100.64/10 (CGNAT): lo usano Tailscale e altre VPN "mesh". Prima veniva rifiutato e dalla VPN
     *   il desktop nel browser non si apriva. Un operatore che lo usa per la rete mobile non conta:
     *   dalla rete mobile non si arriva comunque al telefono.
     * - IPv6 locali (fc00::/7, anche Tailscale), link-local (fe80::/10), loopback (::1).
     */
    internal fun isLanOrVpn(a: ByteArray): Boolean {
        fun b(i: Int) = a[i].toInt() and 0xFF
        return when (a.size) {
            4 -> b(0) == 10 ||
                (b(0) == 172 && b(1) in 16..31) ||
                (b(0) == 192 && b(1) == 168) ||
                (b(0) == 169 && b(1) == 254) ||
                b(0) == 127 ||
                (b(0) == 100 && b(1) in 64..127)
            16 -> (b(0) and 0xFE) == 0xFC ||
                (b(0) == 0xFE && (b(1) and 0xC0) == 0x80) ||
                (a.take(15).all { it.toInt() == 0 } && b(15) == 1)
            else -> false
        }
    }

    /**
     * Wi‑Fi senza risparmio energetico (già acceso): altrimenti video e comandi vanno a scatti.
     * Da rilasciare con `release()` quando il server si ferma.
     */
    fun lowLatencyLock(context: Context, tag: String): WifiManager.WifiLock? = runCatching {
        context.applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, tag)
            ?.apply {
                setReferenceCounted(false)
                acquire()
            }
    }.getOrNull()
}
