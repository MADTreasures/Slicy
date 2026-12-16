package io.github.madtreasures.slicy.printerlink.camera

import io.github.madtreasures.slicy.printerlink.PrinterCertificateException
import io.github.madtreasures.slicy.printerlink.PrinterTrustManager
import io.github.madtreasures.slicy.printerlink.TrustFailure
import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Decides whether the TLS certificate of the printer's camera service is accepted: the
 * certificate the user accepted for the camera ([cameraPin]) or for the printer ([printerPin]),
 * or a certificate of Bambu Lab's authorities with the printer's serial number as common name,
 * checked exactly as [PrinterTrustManager] checks it.
 *
 * Unlike the MQTT connection, a pin for the printer does not shut out a certificate of the
 * authorities here: the camera service may present a certificate of its own, and one that the
 * authorities issued for this very printer is as trustworthy as for an unpinned printer.
 *
 * A refusal is reported in [lastFailure]: [TrustFailure.SERIAL_MISMATCH] for a certificate of
 * the authorities for another printer, [TrustFailure.PIN_MISMATCH] only if the user accepted a
 * camera certificate and it is another one now; a certificate that is neither accepted nor
 * issued by the authorities is [TrustFailure.UNKNOWN_ISSUER] (or [TrustFailure.EXPIRED]), also
 * when the printer's certificate was pinned: it is unknown, not changed.
 */
internal class CameraTrust(
    serial: String,
    private val cameraPin: String?,
    private val printerPin: String?,
    authorities: List<X509Certificate>,
) : X509ExtendedTrustManager() {
    private val certified = PrinterTrustManager(serial, null, authorities)

    /** The certificate seen in the most recent handshake. */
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

    private fun verify(chain: Array<out X509Certificate>?, authType: String?) {
        lastFailure = null
        if (chain == null || chain.isEmpty()) fail(TrustFailure.UNKNOWN_ISSUER, null, "The camera sent no certificate")
        val leaf = chain[0]
        lastCertificate = leaf
        val fingerprint = PrinterTrustManager.sha256(leaf)
        if (fingerprint.equals(cameraPin, ignoreCase = true) || fingerprint.equals(printerPin, ignoreCase = true)) return
        try {
            certified.checkServerTrusted(chain, authType)
        } catch (e: PrinterCertificateException) {
            when {
                e.failure == TrustFailure.SERIAL_MISMATCH -> fail(TrustFailure.SERIAL_MISMATCH, leaf, "The camera's certificate belongs to another printer")
                cameraPin != null -> fail(TrustFailure.PIN_MISMATCH, leaf, "The camera's certificate has changed")
                else -> fail(e.failure, leaf, "The camera's certificate is not known")
            }
        }
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = verify(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = verify(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = verify(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("Client certificates are not supported")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?): Unit =
        throw CertificateException("Client certificates are not supported")

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?): Unit =
        throw CertificateException("Client certificates are not supported")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    override fun toString(): String = "CameraTrust(cameraPin=${cameraPin != null}, printerPin=${printerPin != null})"
}
