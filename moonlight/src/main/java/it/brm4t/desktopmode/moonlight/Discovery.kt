// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val TAG = "FDC-Moonlight"

/**
 * Cerca in rete i PC con Sunshine: si annunciano con mDNS come "_nvstream._tcp". Ritorna
 * l'indirizzo del primo trovato entro [timeoutMs], o null. Bloccante: non dal thread principale.
 */
object Discovery {
    private const val SERVICE = "_nvstream._tcp"

    @Suppress("DEPRECATION")
    fun findFirst(context: Context, timeoutMs: Long = 5_000): String? {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return null
        val done = CountDownLatch(1)
        val lock = Any()
        val found = java.util.concurrent.atomic.AtomicReference<String?>(null)
        var resolving = false

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Ricerca mDNS non partita ($errorCode)")
                done.countDown()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                // Si risolve un servizio per volta (limite di NsdManager): basta il primo.
                synchronized(lock) {
                    if (resolving || found.get() != null) return
                    resolving = true
                }
                Log.i(TAG, "Trovato in rete: ${serviceInfo.serviceName}")
                nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        Log.w(TAG, "Indirizzo di ${info.serviceName} non trovato ($errorCode)")
                        synchronized(lock) { resolving = false }
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        found.set(info.host?.hostAddress)
                        Log.i(TAG, "PC ${info.serviceName} su ${found.get()}")
                        done.countDown()
                    }
                })
            }
        }
        return try {
            nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
            found.get()
        } catch (e: Exception) {
            Log.w(TAG, "Ricerca mDNS non riuscita", e)
            null
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }
}
