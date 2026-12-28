// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.content.Context
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManager
import javax.net.ssl.X509KeyManager

/**
 * Identità del plugin verso Sunshine: chiave RSA 2048 e certificato autofirmato, creati una volta e
 * salvati. Sunshine ricorda il certificato all'associazione (PIN) e poi lo chiede in ogni
 * richiesta https: cambiarlo vuol dire rifare l'associazione. [uniqueId] = nome fisso del client.
 */
class ClientIdentity private constructor(
    val key: PrivateKey,
    val cert: X509Certificate,
    val uniqueId: String,
) {
    /** Certificato in PEM, come lo vuole Sunshine nella richiesta "getservercert". */
    val certPem: String
        get() = "-----BEGIN CERTIFICATE-----\n" +
            Base64.encodeToString(cert.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n") +
            "\n-----END CERTIFICATE-----\n"

    fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withRSA").run {
        initSign(key)
        update(data)
        sign()
    }

    /**
     * Per l'https con Sunshine: presentiamo sempre il nostro certificato, qualunque cosa chieda il
     * PC (come Moonlight). Quello di sistema sceglie in base agli emittenti richiesti e, col nostro
     * autofirmato, potrebbe non mandare niente.
     */
    fun keyManagers(): Array<KeyManager> = arrayOf(object : X509KeyManager {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getCertificateChain(alias: String?) = arrayOf(cert)
        override fun getPrivateKey(alias: String?) = key
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    })

    companion object {
        private const val PREFS = "identity"
        private const val ALIAS = "client"

        @Volatile private var cached: ClientIdentity? = null

        /** Carica o crea l'identità (la prima volta ~1 s: non dal thread principale). */
        @Synchronized
        fun get(context: Context): ClientIdentity {
            cached?.let { return it }
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val loaded = runCatching {
                val key = KeyFactory.getInstance("RSA").generatePrivate(
                    PKCS8EncodedKeySpec(Base64.decode(p.getString("key", null)!!, Base64.DEFAULT)),
                )
                val cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(Base64.decode(p.getString("cert", null)!!, Base64.DEFAULT).inputStream()) as X509Certificate
                ClientIdentity(key, cert, p.getString("uid", null)!!)
            }.getOrNull()
            val id = loaded ?: create().also {
                p.edit()
                    .putString("key", Base64.encodeToString(it.key.encoded, Base64.NO_WRAP))
                    .putString("cert", Base64.encodeToString(it.cert.encoded, Base64.NO_WRAP))
                    .putString("uid", it.uniqueId)
                    .apply()
            }
            cached = id
            return id
        }

        private fun create(): ClientIdentity {
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val now = System.currentTimeMillis()
            val day = 24L * 3600 * 1000
            val der = selfSignedCertificate(
                commonName = "NVIDIA GameStream Client",
                publicKeyInfo = kp.public.encoded,
                privateKey = kp.private,
                notBefore = Date(now - day),
                notAfter = Date(now + 20 * 365 * day),
                serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE),
            )
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
            val uid = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02X".format(it) }
            return ClientIdentity(kp.private, cert, uid)
        }
    }
}

/**
 * Certificato X.509 autofirmato scritto a mano in DER (niente BouncyCastle). Stesso codice del
 * desktop (web/SelfSignedCert.kt), copiato qui perché il plugin è un programma a parte.
 */
private fun selfSignedCertificate(
    commonName: String,
    publicKeyInfo: ByteArray,
    privateKey: PrivateKey,
    notBefore: Date,
    notAfter: Date,
    serial: BigInteger,
): ByteArray {
    val sha256WithRsa = Der.seq(Der.oid("1.2.840.113549.1.1.11"), Der.NULL)
    val name = Der.seq(Der.set(Der.seq(Der.oid("2.5.4.3"), Der.utf8(commonName))))
    val tbs = Der.seq(
        Der.explicit(0, Der.integer(BigInteger.valueOf(2))),
        Der.integer(serial),
        sha256WithRsa,
        name,
        Der.seq(Der.utcTime(notBefore), Der.utcTime(notAfter)),
        name,
        publicKeyInfo,
    )
    val sig = Signature.getInstance("SHA256withRSA").run {
        initSign(privateKey)
        update(tbs)
        sign()
    }
    return Der.seq(tbs, sha256WithRsa, Der.bitString(sig))
}

private object Der {
    val NULL = byteArrayOf(0x05, 0x00)

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val n = content.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> { out.write(0x81); out.write(n) }
            n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
            else -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xFF); out.write(n and 0xFF) }
        }
        out.write(content)
        return out.toByteArray()
    }

    fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { acc, p -> acc + p })
    fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { acc, p -> acc + p })
    fun integer(v: BigInteger) = tlv(0x02, v.toByteArray())
    fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    fun bitString(b: ByteArray) = tlv(0x03, byteArrayOf(0) + b)
    fun explicit(n: Int, content: ByteArray) = tlv(0xA0 + n, content)

    fun utcTime(d: Date): ByteArray {
        val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return tlv(0x17, f.format(d).toByteArray(Charsets.US_ASCII))
    }

    fun oid(dotted: String): ByteArray {
        val parts = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        out.write((parts[0] * 40 + parts[1]).toInt())
        for (p in parts.drop(2)) {
            var v = p
            val stack = ArrayList<Int>()
            stack.add((v and 0x7F).toInt())
            v = v shr 7
            while (v > 0) {
                stack.add(((v and 0x7F) or 0x80).toInt())
                v = v shr 7
            }
            stack.reversed().forEach { out.write(it) }
        }
        return tlv(0x06, out.toByteArray())
    }
}
