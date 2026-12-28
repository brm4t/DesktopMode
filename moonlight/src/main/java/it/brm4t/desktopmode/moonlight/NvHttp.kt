// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

private const val TAG = "FDC-Moonlight"

/** Risposta di /serverinfo (solo i campi che servono). */
data class ServerInfo(
    val hostname: String,
    val uniqueId: String,
    val appVersion: String,
    val gfeVersion: String?,
    val httpsPort: Int,
    val codecModeSupport: Int,
    val currentGame: Int,
    /** Vero solo se letto in https col nostro certificato già accettato. */
    val paired: Boolean,
)

data class NvApp(val id: Int, val title: String)

/** Errore da mostrare all'utente così com'è. */
class StreamError(message: String, val unauthorized: Boolean = false) : IOException(message)

/**
 * Solo TLS 1.2 verso Sunshine. Con TLS 1.3 Android 16 manda un primo messaggio grande (chiave
 * post-quantistica) e Sunshine non risponde: l'handshake resta appeso fino al timeout. La 1.2 è
 * quella delle GameStream di NVIDIA e Sunshine la accetta.
 */
private class Tls12Only(private val base: javax.net.ssl.SSLSocketFactory) : javax.net.ssl.SSLSocketFactory() {
    private fun fix(s: java.net.Socket) = s.also {
        (it as? javax.net.ssl.SSLSocket)?.enabledProtocols = arrayOf("TLSv1.2")
    }
    override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
    override fun createSocket(s: java.net.Socket?, host: String?, port: Int, autoClose: Boolean) = fix(base.createSocket(s, host, port, autoClose))
    override fun createSocket(host: String?, port: Int) = fix(base.createSocket(host, port))
    override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int) =
        fix(base.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: java.net.InetAddress?, port: Int) = fix(base.createSocket(host, port))
    override fun createSocket(address: java.net.InetAddress?, port: Int, localAddress: java.net.InetAddress?, localPort: Int) =
        fix(base.createSocket(address, port, localAddress, localPort))
}

/**
 * Le richieste HTTP/HTTPS a Sunshine (protocollo GameStream): informazioni sul PC, associazione col
 * PIN, elenco delle app, avvio o ripresa della sessione. La parte di streaming vero la fa
 * moonlight-common-c. [serverCert] = certificato del PC salvato all'associazione: in https si
 * accetta solo lui (niente autorità di certificazione: Sunshine ha un certificato suo).
 */
class NvHttp(
    private val host: String,
    private val identity: ClientIdentity,
    var serverCert: X509Certificate?,
) {
    private val httpBase = "http://${hostForUrl(host)}:47989"
    private var httpsPort = 47984
    private val random = SecureRandom()

    /** Richiesta in corso (per interromperla da [cancel], es. l'attesa del PIN). */
    @Volatile private var current: HttpURLConnection? = null

    private fun common() = "uniqueid=${identity.uniqueId}&uuid=${UUID.randomUUID()}"

    fun cancel() {
        runCatching { current?.disconnect() }
    }

    // --- Informazioni sul PC

    /**
     * In https se il PC è già associato (dice anche PairStatus), altrimenti in http. Se l'https
     * non risponde si dà errore e NON si ricade sull'http: si chiederebbe di nuovo il PIN a ogni
     * apertura senza risolvere niente. Solo il 401 (PC che non ci riconosce più) porta al PIN.
     */
    fun serverInfo(): ServerInfo {
        if (serverCert != null) {
            try {
                return parseServerInfo(getHttps("/serverinfo?${common()}"))
            } catch (e: StreamError) {
                Log.w(TAG, "serverinfo https: ${e.message}")
                if (!e.unauthorized) throw e
            } catch (e: IOException) {
                Log.w(TAG, "serverinfo https non riuscito", e)
                throw StreamError("Il PC non risponde sulla porta protetta $httpsPort (${e.message}). Riprova; se continua, riavvia Sunshine")
            }
            return parseServerInfo(getHttp("/serverinfo?${common()}")).copy(paired = false)
        }
        return parseServerInfo(getHttp("/serverinfo?${common()}"))
    }

    private fun parseServerInfo(xml: String): ServerInfo {
        checkStatus(xml)
        val info = ServerInfo(
            hostname = Xml.tag(xml, "hostname") ?: host,
            uniqueId = Xml.tag(xml, "uniqueid").orEmpty(),
            appVersion = Xml.tag(xml, "appversion") ?: throw StreamError("Risposta del PC non valida"),
            gfeVersion = Xml.tag(xml, "GfeVersion"),
            httpsPort = Xml.tag(xml, "HttpsPort")?.toIntOrNull() ?: 47984,
            codecModeSupport = Xml.tag(xml, "ServerCodecModeSupport")?.toLongOrNull()?.toInt() ?: 1,
            currentGame = Xml.tag(xml, "currentgame")?.toIntOrNull() ?: 0,
            paired = Xml.tag(xml, "PairStatus") == "1",
        )
        httpsPort = info.httpsPort
        return info
    }

    // --- Associazione col PIN (come Moonlight per i server versione 7 e successive, cioè Sunshine)

    /**
     * Associa il plugin al PC col [pin] che l'utente scrive in Sunshine. Il primo passo aspetta
     * finché l'utente non scrive il PIN sul PC. Ritorna il certificato del PC (da salvare).
     */
    fun pair(pin: String): X509Certificate {
        val salt = randomBytes(16)
        val aesKey = sha256(salt + pin.toByteArray(Charsets.UTF_8)).copyOf(16)
        val pairBase = "/pair?${common()}&devicename=DesktopMode&updateState=1"

        // 1. Scambio dei certificati: resta in attesa del PIN sul PC.
        val r1 = getHttp("$pairBase&phrase=getservercert&salt=${hex(salt)}&clientcert=${hex(identity.certPem.toByteArray())}", readTimeoutMs = 0)
        if (Xml.tag(r1, "paired") != "1") throw StreamError("Associazione rifiutata dal PC")
        val plainCert = Xml.tag(r1, "plaincert")
        if (plainCert.isNullOrEmpty()) throw StreamError("Il PC sta già associando un altro dispositivo: riprova fra poco")
        val serverCert = CertificateFactory.getInstance("X.509")
            .generateCertificate(unhex(plainCert).inputStream()) as X509Certificate

        try {
            // 2. Nostra sfida, cifrata con la chiave derivata dal PIN.
            val randomChallenge = randomBytes(16)
            val r2 = getHttp("$pairBase&clientchallenge=${hex(aes(aesKey, randomChallenge, Cipher.ENCRYPT_MODE))}")
            if (Xml.tag(r2, "paired") != "1") throw StreamError("Associazione interrotta dal PC")
            val response = aes(aesKey, unhex(Xml.tag(r2, "challengeresponse").orEmpty()), Cipher.DECRYPT_MODE)
            if (response.size < 48) throw StreamError("Risposta del PC non valida")
            val serverResponse = response.copyOfRange(0, 32)
            val serverChallenge = response.copyOfRange(32, 48)

            // 3. Risposta alla sfida del PC.
            val clientSecret = randomBytes(16)
            val challengeHash = sha256(serverChallenge + identity.cert.signature + clientSecret)
            val r3 = getHttp("$pairBase&serverchallengeresp=${hex(aes(aesKey, challengeHash, Cipher.ENCRYPT_MODE))}")
            if (Xml.tag(r3, "paired") != "1") throw StreamError("Associazione interrotta dal PC")
            val pairingSecret = unhex(Xml.tag(r3, "pairingsecret").orEmpty())
            if (pairingSecret.size <= 16) throw StreamError("Risposta del PC non valida")
            val serverSecret = pairingSecret.copyOfRange(0, 16)
            val serverSignature = pairingSecret.copyOfRange(16, pairingSecret.size)
            val signatureOk = Signature.getInstance("SHA256withRSA").run {
                initVerify(serverCert.publicKey)
                update(serverSecret)
                verify(serverSignature)
            }
            if (!signatureOk) throw StreamError("Il PC non ha firmato correttamente: associazione annullata")
            // Il PC conosceva il PIN giusto? (se no le due impronte non coincidono)
            val expected = sha256(randomChallenge + serverCert.signature + serverSecret)
            if (!MessageDigest.isEqual(expected, serverResponse)) throw StreamError("PIN sbagliato: riprova")

            // 4. Il nostro segreto, firmato.
            val r4 = getHttp("$pairBase&clientpairingsecret=${hex(clientSecret + identity.sign(clientSecret))}")
            if (Xml.tag(r4, "paired") != "1") throw StreamError("PIN sbagliato: riprova")

            // 5. Prova finale in https col certificato appena scambiato.
            this.serverCert = serverCert
            val r5 = getHttps("/pair?${common()}&devicename=DesktopMode&updateState=1&phrase=pairchallenge")
            if (Xml.tag(r5, "paired") != "1") throw StreamError("Associazione non confermata dal PC")
            return serverCert
        } catch (e: Exception) {
            this.serverCert = null
            runCatching { getHttp("/unpair?${common()}") }
            throw e
        }
    }

    // --- App e sessione

    fun appList(): List<NvApp> {
        val xml = getHttps("/applist?${common()}")
        checkStatus(xml)
        return Xml.blocks(xml, "App").mapNotNull { app ->
            val id = Xml.tag(app, "ID")?.toIntOrNull() ?: return@mapNotNull null
            NvApp(id, Xml.tag(app, "AppTitle").orEmpty())
        }
    }

    /**
     * Avvia [appId] (o riprende la sessione già aperta sul PC) e ritorna l'indirizzo RTSP della
     * sessione. [riKey]/[riKeyId] cifrano l'input (gli stessi vanno a moonlight-common-c).
     */
    fun launchOrResume(
        appId: Int, resume: Boolean, width: Int, height: Int, fps: Int,
        riKey: ByteArray, riKeyId: Int, surroundInfo: Int, extraQuery: String,
    ): String? {
        val q = "${common()}&rikey=${hex(riKey)}&rikeyid=$riKeyId&surroundAudioInfo=$surroundInfo$extraQuery"
        val xml = if (resume) {
            getHttps("/resume?$q")
        } else {
            getHttps("/launch?$q&appid=$appId&mode=${width}x${height}x$fps&additionalStates=1&sops=0" +
                "&localAudioPlayMode=0&remoteControllersBitmap=0&gcmap=0&gcpersist=0")
        }
        checkStatus(xml)
        val ok = if (resume) Xml.tag(xml, "resume") else Xml.tag(xml, "gamesession")
        if (ok == null || ok == "0") throw StreamError(if (resume) "Il PC non riprende la sessione" else "Il PC non ha avviato il desktop")
        return Xml.tag(xml, "sessionUrl0")
    }

    // --- Trasporto

    private fun checkStatus(xml: String) {
        val code = Regex("""status_code="(-?\d+)"""").find(xml)?.groupValues?.get(1)?.toLongOrNull() ?: return
        if (code != 200L) {
            val msg = Regex("""status_message="([^"]*)"""").find(xml)?.groupValues?.get(1).orEmpty()
            if (code == 401L) throw StreamError("Il PC non riconosce più questo telefono: associalo di nuovo", unauthorized = true)
            throw StreamError("Errore del PC ($code) $msg")
        }
    }

    private fun getHttp(path: String, readTimeoutMs: Int = 10_000): String =
        read(URL(httpBase + path).openConnection() as HttpURLConnection, readTimeoutMs)

    private fun getHttps(path: String, readTimeoutMs: Int = 15_000): String {
        val pinned = serverCert ?: throw StreamError("PC non associato")
        val conn = URL("https://${hostForUrl(host)}:$httpsPort$path").openConnection() as HttpsURLConnection
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                // Solo il certificato salvato all'associazione: un altro PC sullo stesso indirizzo non passa.
                if (chain.isNullOrEmpty() || !chain[0].encoded.contentEquals(pinned.encoded)) {
                    throw java.security.cert.CertificateException("Certificato del PC cambiato")
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        conn.sslSocketFactory = Tls12Only(SSLContext.getInstance("TLS").apply {
            init(identity.keyManagers(), arrayOf(trust), random)
        }.socketFactory)
        // Indirizzo IP e certificato autofirmato: il nome non si controlla (lo fa il "pin" qui sopra).
        conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        return read(conn, readTimeoutMs)
    }

    private fun read(conn: HttpURLConnection, readTimeoutMs: Int): String {
        current = conn
        try {
            conn.connectTimeout = 5_000
            conn.readTimeout = readTimeoutMs
            conn.useCaches = false
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() }
            if (code == 401) throw StreamError("Il PC non riconosce più questo telefono: associalo di nuovo", unauthorized = true)
            if (code !in 200..299) throw StreamError("Il PC ha risposto con l'errore $code")
            return body?.toString(Charsets.UTF_8).orEmpty()
        } finally {
            current = null
            conn.disconnect()
        }
    }

    private fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    companion object {
        fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

        fun aes(key: ByteArray, data: ByteArray, mode: Int): ByteArray =
            Cipher.getInstance("AES/ECB/NoPadding").run {
                init(mode, SecretKeySpec(key, "AES"))
                doFinal(data)
            }

        fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

        fun unhex(s: String): ByteArray {
            val clean = s.trim()
            return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }

        /** IPv6 tra parentesi quadre negli indirizzi web. */
        fun hostForUrl(host: String) = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

        /** PIN di 4 cifre, come in Moonlight. */
        fun newPin(): String = "%04d".format(SecureRandom().nextInt(10_000))
    }
}

/** Lettura minima delle risposte XML di Sunshine (piatte e piccole: bastano le espressioni regolari). */
object Xml {
    fun tag(xml: String, name: String): String? =
        Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.let(::unescape)

    fun blocks(xml: String, name: String): List<String> =
        Regex("<$name>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.groupValues[1] }.toList()

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&").trim()
}
