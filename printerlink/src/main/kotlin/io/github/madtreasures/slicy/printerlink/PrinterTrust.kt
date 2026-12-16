package io.github.madtreasures.slicy.printerlink

import java.io.ByteArrayOutputStream
import java.net.Socket
import java.security.MessageDigest
import java.security.Provider
import java.security.SecureRandom
import java.security.cert.CertPathBuilder
import java.security.cert.CertStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.CollectionCertStoreParameters
import java.security.cert.PKIXBuilderParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509CertSelector
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedTrustManager

/** The certificate authorities that sign the certificates of Bambu Lab printers (bundled with the app). */
object BblCa {
    val certificates: List<X509Certificate> by lazy {
        val stream = BblCa::class.java.getResourceAsStream("bbl_ca.pem")
            ?: throw IllegalStateException("bbl_ca.pem is missing")
        val text = stream.use { it.readBytes().toString(Charsets.US_ASCII) }
        parsePem(text)
    }

    fun parsePem(text: String): List<X509Certificate> {
        val factory = CertificateFactory.getInstance("X.509")
        val pattern = Regex("-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", RegexOption.DOT_MATCHES_ALL)
        return pattern.findAll(text).map { match ->
            factory.generateCertificate(match.value.byteInputStream(Charsets.US_ASCII)) as X509Certificate
        }.toList()
    }
}

enum class TrustFailure {
    /** The certificate is not signed by a known Bambu Lab certificate authority. */
    UNKNOWN_ISSUER,

    /** The certificate is valid but belongs to a printer with a different serial number. */
    SERIAL_MISMATCH,

    /** The certificate is not the one the user confirmed earlier for this printer. */
    PIN_MISMATCH,

    /** The certificate is outside its validity period. */
    EXPIRED,
}

class PrinterCertificateException(val failure: TrustFailure, val certificate: X509Certificate?, message: String) :
    CertificateException(message)

/**
 * Decides whether the TLS certificate presented by a printer is accepted.
 *
 * Printers identify themselves with a certificate whose common name is their serial number,
 * issued by Bambu Lab's own certificate authority. The connection goes to an IP address, so
 * instead of a host name check the common name is compared with the expected serial number.
 *
 * @param serial expected serial number; null accepts any printer certified by Bambu Lab
 *               (used once, when a printer is added, to read its serial number)
 * @param pinnedSha256 fingerprint of a certificate the user accepted explicitly although its
 *               issuer is unknown; when set, exactly this certificate is accepted
 */
class PrinterTrustManager internal constructor(
    private val serial: String?,
    private val pinnedSha256: String?,
    private val authorities: List<X509Certificate>,
) : X509ExtendedTrustManager() {
    constructor(serial: String?, pinnedSha256: String?) : this(serial, pinnedSha256, BblCa.certificates)

    /** The certificate of the printer seen in the most recent handshake. */
    @Volatile
    var lastCertificate: X509Certificate? = null
        private set

    /** Why the most recent handshake was refused, or null. */
    @Volatile
    var lastFailure: TrustFailure? = null
        private set

    private fun fail(failure: TrustFailure, certificate: X509Certificate?, message: String): Nothing {
        lastFailure = failure
        throw PrinterCertificateException(failure, certificate, message)
    }

    private fun verify(chain: Array<out X509Certificate>?) {
        lastFailure = null
        if (chain == null || chain.isEmpty()) fail(TrustFailure.UNKNOWN_ISSUER, null, "The printer sent no certificate")
        val leaf = chain[0]
        lastCertificate = leaf

        if (pinnedSha256 != null) {
            if (!sha256(leaf).equals(pinnedSha256, ignoreCase = true)) {
                fail(TrustFailure.PIN_MISMATCH, leaf, "The printer's certificate has changed")
            }
            return
        }

        try {
            leaf.checkValidity()
        } catch (e: CertificateException) {
            fail(TrustFailure.EXPIRED, leaf, "The printer's certificate is not valid at this time")
        }
        try {
            val anchors = authorities.map { TrustAnchor(it, null) }.toSet()
            val selector = X509CertSelector().apply { certificate = leaf }
            val parameters = PKIXBuilderParameters(anchors, selector).apply {
                isRevocationEnabled = false
                addCertStore(
                    CertStore.getInstance("Collection", CollectionCertStoreParameters(chain.toList() + authorities)),
                )
            }
            CertPathBuilder.getInstance("PKIX").build(parameters)
        } catch (e: Exception) {
            fail(TrustFailure.UNKNOWN_ISSUER, leaf, "The printer's certificate is not signed by a known Bambu Lab authority")
        }
        if (serial != null && !commonName(leaf).equals(serial, ignoreCase = true)) {
            fail(TrustFailure.SERIAL_MISMATCH, leaf, "The certificate belongs to another printer (${commonName(leaf)})")
        }
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = verify(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = verify(chain)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = verify(chain)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("Client certificates are not supported")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?): Unit =
        throw CertificateException("Client certificates are not supported")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?): Unit =
        throw CertificateException("Client certificates are not supported")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        /** SHA-256 fingerprint as lower case hex digits. */
        fun sha256(certificate: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }

        /** Common name of the certificate's subject (the serial number for printers), or "". */
        fun commonName(certificate: X509Certificate): String = try {
            DistinguishedName.commonName(certificate.subjectX500Principal.name)
        } catch (e: Exception) {
            ""
        }
    }
}

/**
 * Reads the attributes from the text form of an X.500 name (RFC 2253), such as
 * "CN=01P00A123456789,O=BBL Technologies Co.\, Ltd,C=CN". The JDK has javax.naming for this,
 * Android has not.
 */
internal object DistinguishedName {
    /** Type and value of every attribute, in the order of the text: the most specific one first. */
    fun attributes(name: String): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        val type = StringBuilder()
        val value = ByteArrayOutputStream()
        var inValue = false
        var quoted = false
        var keep = 0 // length of the value up to its last escaped or quoted character: not to be trimmed

        fun put(text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            value.write(bytes, 0, bytes.size)
        }

        fun flush() {
            val bytes = value.toByteArray()
            var end = bytes.size
            while (end > keep && bytes[end - 1] == ' '.code.toByte()) end--
            val key = type.toString().trim()
            if (inValue && key.isNotEmpty()) result.add(key to String(bytes, 0, end, Charsets.UTF_8))
            type.setLength(0)
            value.reset()
            inValue = false
            quoted = false
            keep = 0
        }

        var i = 0
        while (i < name.length) {
            val c = name[i]
            when {
                !inValue -> when (c) {
                    '=' -> inValue = true
                    ',', ';', '+' -> flush()
                    else -> type.append(c)
                }
                c == '\\' && i + 1 < name.length -> {
                    // either two hex digits for one byte of UTF-8, or one character taken literally
                    val high = Character.digit(name[i + 1], 16)
                    val low = if (i + 2 < name.length) Character.digit(name[i + 2], 16) else -1
                    if (high >= 0 && low >= 0) {
                        value.write(high * 16 + low)
                        i += 2
                    } else {
                        put(name[i + 1].toString())
                        i += 1
                    }
                    keep = value.size()
                }
                c == '"' -> {
                    quoted = !quoted
                    keep = value.size()
                }
                !quoted && (c == ',' || c == ';' || c == '+') -> flush()
                !quoted && c == ' ' && value.size() == 0 -> {} // spaces before the value do not belong to it
                else -> {
                    if (Character.isHighSurrogate(c) && i + 1 < name.length && Character.isLowSurrogate(name[i + 1])) {
                        put(name.substring(i, i + 2))
                        i += 1
                    } else {
                        put(c.toString())
                    }
                    if (quoted) keep = value.size()
                }
            }
            i++
        }
        flush()
        return result
    }

    /** The common name of the most specific part of the name, or "". */
    fun commonName(name: String): String = attributes(name).firstOrNull { it.first.equals("CN", ignoreCase = true) }?.second.orEmpty()
}

/** TLS settings for printer connections: the printers only speak TLS 1.2. */
internal object PrinterTls {
    val protocols = arrayOf("TLSv1.2")

    /** Lets the tests run this module with another TLS implementation than the platform's default. */
    @Volatile
    var provider: Provider? = null

    fun context(trust: X509ExtendedTrustManager): SSLContext {
        val context = provider?.let { SSLContext.getInstance("TLSv1.2", it) } ?: SSLContext.getInstance("TLSv1.2")
        context.init(null, arrayOf<TrustManager>(trust), SecureRandom())
        return context
    }
}
