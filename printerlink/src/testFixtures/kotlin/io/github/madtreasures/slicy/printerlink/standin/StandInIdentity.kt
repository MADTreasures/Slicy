package io.github.madtreasures.slicy.printerlink.standin

import io.github.madtreasures.slicy.printerlink.PrinterTrustManager
import java.io.File
import java.net.BindException
import java.net.InetAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Key and certificate of a stand-in printer with the serial number [serial]: self-signed, so a
 * client has to pin [fingerprint], as a user does who accepted the certificate of a printer.
 * [context] is the TLS context for the stand-in's services ([StandInBroker], [StandInFileServer]).
 */
class StandInIdentity private constructor(val serial: String, val context: SSLContext, val fingerprint: String) {
    companion object {
        // of a key store that only exists while the certificate is being made
        private const val STORE_PASSWORD = "changeit"

        /** Makes a key and a certificate with the keytool of the JDK; null if there is no keytool. */
        fun create(serial: String): StandInIdentity? {
            val keytool = File(System.getProperty("java.home"), "bin/keytool")
            if (!keytool.canExecute()) return null
            val directory = Files.createTempDirectory("slicy-standin").toFile()
            try {
                val store = File(directory, "printer.p12")
                val process = ProcessBuilder(
                    keytool.path, "-genkeypair", "-alias", "printer", "-keyalg", "RSA", "-keysize", "2048",
                    "-dname", "CN=$serial", "-validity", "2", "-storetype", "PKCS12",
                    "-keystore", store.path, "-storepass", STORE_PASSWORD,
                ).redirectErrorStream(true).start()
                process.outputStream.close() // it must not wait for an answer to a question
                val output = process.inputStream.bufferedReader().readText()
                check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool failed: $output" }

                val keys = KeyStore.getInstance("PKCS12")
                store.inputStream().use { keys.load(it, STORE_PASSWORD.toCharArray()) }
                val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
                managers.init(keys, STORE_PASSWORD.toCharArray())
                val context = SSLContext.getInstance("TLS")
                context.init(managers.keyManagers, null, SecureRandom())
                return StandInIdentity(serial, context, PrinterTrustManager.sha256(keys.getCertificate("printer") as X509Certificate))
            } finally {
                directory.deleteRecursively()
            }
        }

        /**
         * Starts stand-in services on an address of this machine that no other test uses, at the
         * ports a printer has: the app always connects to those. [start] gets the address and
         * binds its servers to it; if a port is taken there (it throws the BindException, after
         * closing what it had opened), the next address is tried.
         *
         * @return what [start] made, or null if this machine does not let the test bind the ports
         *         of a printer (990 is one that needs the right to)
         */
        fun <T> onFreeAddress(start: (InetAddress) -> T): T? {
            val random = SecureRandom()
            var last: BindException? = null
            repeat(20) {
                // any address in 127.0.0.0/8 is this machine
                val address = InetAddress.getByAddress(byteArrayOf(127, 77, (1 + random.nextInt(250)).toByte(), (1 + random.nextInt(250)).toByte()))
                try {
                    return start(address)
                } catch (e: BindException) {
                    if (e.message.orEmpty().contains("Permission denied", ignoreCase = true)) return null
                    last = e
                }
            }
            throw last ?: IllegalStateException("no address tried")
        }
    }
}
