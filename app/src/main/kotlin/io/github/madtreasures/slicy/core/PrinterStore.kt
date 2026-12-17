package io.github.madtreasures.slicy.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import io.github.madtreasures.slicy.printerlink.PrinterEndpoint
import io.github.madtreasures.slicy.printerlink.PrinterModel
import io.github.madtreasures.slicy.printerlink.PrinterModels
import java.io.File
import java.lang.ref.WeakReference
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The name under which a model is sold, for the codes that the printers announce. */
fun modelName(code: String): String =
    PrinterModels.find(PrinterSync.canonicalCode(code))?.shortName ?: PrinterModels.displayName(code)

/** Discovery can give a code before the first connection. A live status supersedes these hints. */
internal fun printerModel(code: String, product: String, serial: String): PrinterModel =
    PrinterModels.find(PrinterSync.canonicalCode(code)) ?: PrinterModels.byProductName(product) ?: PrinterModels.resolve(code, serial)

/** A printer that the user has set up. */
data class SavedPrinter(
    val id: String,
    val name: String,
    /** IPv4 address in the local network */
    val ip: String,
    val serial: String,
    /** the code from the printer's screen */
    val accessCode: String,
    /** model code as the printer announces it ("O1D" for the H2D), or "" if unknown */
    val model: String = "",
    /** fingerprint of a certificate that the user accepted by hand, or null */
    val pinnedCertificate: String? = null,
    /** what the printer says it is ("Bambu Lab H2D"), once it has been connected */
    val product: String = "",
) {
    val resolvedModel: PrinterModel get() = printerModel(model, product, serial)

    /** Prefer the version reply over a conflicting discovery hint on future connections too. */
    internal fun withProduct(reported: String): SavedPrinter {
        val known = PrinterModels.byProductName(reported)
        // A manually entered printer has no discovery code. Its product already identifies it.
        val updated = if (model.isNotBlank() && known != null) PrinterSync.canonicalCode(known.code) else model
        return if (product == reported && updated == model) this else copy(product = reported, model = updated)
    }

    /** What the printer is called on the screen: the name that the user gave it, else what it is. */
    val title: String get() = name.ifBlank {
        product.ifBlank { resolvedModel.takeIf { it.known }?.shortName ?: modelName(model).ifBlank { serial } }
    }

    fun toEndpoint() = PrinterEndpoint(ip = ip, serial = serial, accessCode = accessCode, pinnedCertificate = pinnedCertificate, model = resolvedModel.code)

    override fun toString() = "SavedPrinter(id=$id, model=$model, accessCode=****)"
}

/**
 * Keeps the list of printers in the app's private storage. The access codes are encrypted with a
 * key that lives in the Android Keystore and never leaves the device.
 */
class PrinterStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "printers.json"))

    // Reuse an unchanged ciphertext on metadata-only saves, even when Android
    // temporarily refuses to unlock the key. Never extend the lifetime of a code.
    private class Sealed(val code: WeakReference<String>, val ciphertext: String)
    private var sealedCodes = mapOf<Pair<String, String>, Sealed>()

    @Synchronized
    fun load(): List<SavedPrinter> {
        val text = try {
            file.readFully().toString(Charsets.UTF_8)
        } catch (e: Exception) {
            return emptyList()
        }
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return emptyList()
        val list = root["printers"] as? JsonArray ?: return emptyList()
        val previous = mutableMapOf<Pair<String, String>, Sealed>()
        var migrate = false
        val printers = list.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            fun text(key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
            val stored = text("code").orEmpty()
            val printer = SavedPrinter(
                id = text("id") ?: return@mapNotNull null,
                name = text("name").orEmpty(),
                ip = text("ip") ?: return@mapNotNull null,
                serial = text("serial") ?: return@mapNotNull null,
                // without a readable code the printer stays in the list and asks for the code again
                accessCode = unprotect(stored).orEmpty(),
                model = text("model").orEmpty(),
                pinnedCertificate = text("pin")?.takeIf { it.isNotEmpty() },
                product = text("product").orEmpty(),
            )
            if (stored.startsWith("k:")) previous[printer.id to printer.serial] = Sealed(WeakReference(printer.accessCode), stored)
            if (stored.startsWith("p:")) migrate = true
            printer
        }
        sealedCodes = previous
        if (migrate) save(printers)
        return printers
    }

    @Synchronized
    fun save(printers: List<SavedPrinter>) {
        val next = mutableMapOf<Pair<String, String>, Sealed>()
        fun encrypted(printer: SavedPrinter): String {
            val owner = printer.id to printer.serial
            val previous = sealedCodes[owner]?.takeIf { it.code.get() == printer.accessCode }
            val ciphertext = previous?.ciphertext ?: protect(printer.accessCode)
            if (ciphertext.isNotEmpty()) next[owner] = Sealed(WeakReference(printer.accessCode), ciphertext)
            return ciphertext
        }
        val root = JsonObject(
            mapOf(
                "printers" to JsonArray(
                    printers.map {
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(it.id),
                                "name" to JsonPrimitive(it.name),
                                "ip" to JsonPrimitive(it.ip),
                                "serial" to JsonPrimitive(it.serial),
                                "code" to JsonPrimitive(encrypted(it)),
                                "model" to JsonPrimitive(it.model),
                                "pin" to JsonPrimitive(it.pinnedCertificate.orEmpty()),
                                "product" to JsonPrimitive(it.product),
                            ),
                        )
                    },
                ),
            ),
        )
        val stream = try {
            file.startWrite()
        } catch (_: Exception) {
            return
        }
        try {
            stream.write(root.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
            sealedCodes = next
        } catch (e: Exception) {
            file.failWrite(stream)
        }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun protect(secret: String): String {
        if (secret.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
            "k:" + Base64.encodeToString(byteArrayOf(iv.size.toByte()) + iv + encrypted, Base64.NO_WRAP)
        } catch (e: Exception) {
            // Without the Keystore this code can only be used in the current session.
            ""
        }
    }

    private fun unprotect(stored: String): String? = try {
        when {
            stored.isEmpty() -> ""
            stored.startsWith("k:") -> {
                val bytes = Base64.decode(stored.substring(2), Base64.NO_WRAP)
                val ivLength = bytes[0].toInt()
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 1, ivLength))
                String(cipher.doFinal(bytes, 1 + ivLength, bytes.size - 1 - ivLength), Charsets.UTF_8)
            }
            // Read legacy entries once. load() immediately replaces them with an
            // encrypted value or clears the field if encryption is unavailable.
            stored.startsWith("p:") -> String(Base64.decode(stored.substring(2), Base64.NO_WRAP), Charsets.UTF_8)
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "slicy.printers"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
