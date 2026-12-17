package io.github.madtreasures.slicy.journey

import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * A test device on which the previous version has already created a printer key. Robolectric
 * has no Android Keystore. The key lives only in this JVM, and AES/GCM runs as in PrinterStore.
 */
internal object PrinterTestKeys {
    const val ALIAS = "slicy.printers"
    val key: SecretKey by lazy { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }

    @Suppress("DEPRECATION")
    private val provider = object : Provider("SlicyTestKeys", 1.0, "Read-only printer key for journeys") {
        init {
            put("KeyStore.AndroidKeyStore", Store::class.java.name)
        }
    }

    fun install() {
        check(Security.insertProviderAt(provider, 1) > 0)
    }

    fun uninstall() {
        Security.removeProvider(provider.name)
    }

    class Store : KeyStoreSpi() {
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineGetKey(alias: String, password: CharArray?): Key? = key.takeIf { alias == ALIAS }
        override fun engineAliases() = Collections.enumeration(listOf(ALIAS))
        override fun engineContainsAlias(alias: String) = alias == ALIAS
        override fun engineIsKeyEntry(alias: String) = alias == ALIAS
        override fun engineSize() = 1
        override fun engineGetCreationDate(alias: String) = Date(0)
        override fun engineIsCertificateEntry(alias: String) = false
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCertificateAlias(cert: Certificate): String? = null
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineStore(stream: OutputStream, password: CharArray?) = error("read only")
        override fun engineDeleteEntry(alias: String) = error("read only")
        override fun engineSetCertificateEntry(alias: String, cert: Certificate) = error("read only")
        override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<Certificate>?) = error("read only")
        override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?) = error("read only")
    }
}
