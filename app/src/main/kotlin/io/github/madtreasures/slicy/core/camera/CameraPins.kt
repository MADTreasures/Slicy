package io.github.madtreasures.slicy.core.camera

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import java.security.MessageDigest
import java.util.WeakHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Only the camera certificate explicitly approved for this serial. The printer connection
 * has its own pin. Read and accept on the camera worker, since both may use the Keystore.
 */
internal class CameraPins(context: Context, private val key: () -> SecretKey = ::cameraKey) {
    private val store = context.getSharedPreferences("camera_pins", Context.MODE_PRIVATE)

    // The repository removes pins while the camera worker may still be opening a stream.
    // Never hold the shared lock across a Keystore call or a callback to the controller.
    private class Session {
        var revision = 0L
        var configured: Set<String>? = null
        val temporary = mutableMapOf<String, String>()
    }

    private val session = synchronized(sessions) { sessions.getOrPut(store) { Session() } }

    fun get(serial: String): String? {
        if (serial.isBlank()) return null
        val id = entry(serial)
        val revision = synchronized(session) {
            if (session.configured?.contains(id) == false) return null
            session.temporary[id]?.let { return it }
            session.revision
        }
        val pin = try {
            val text = store.getString(id, null) ?: return null
            val bytes = Base64.decode(text, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
            cipher.updateAAD(id.toByteArray())
            cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE).toString(Charsets.UTF_8)
        } catch (_: Exception) {
            // An unreadable entry cannot establish trust.
            return null
        }
        return synchronized(session) { pin.takeIf { revision == session.revision && SHA256.matches(it) } }
    }

    /** A delayed answer to a dismissed certificate dialog must not grant trust. */
    fun accept(serial: String, sha256: String, stillCurrent: () -> Boolean = { true }): Boolean {
        if (serial.isBlank() || !SHA256.matches(sha256)) return false
        val id = entry(serial)
        val pin = sha256.lowercase()
        val revision = synchronized(session) {
            if (session.configured?.contains(id) == false) return false
            session.revision
        }
        if (!stillCurrent()) return false
        val encrypted = try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(id.toByteArray())
            check(cipher.iv.size == IV_SIZE)
            Base64.encodeToString(cipher.iv + cipher.doFinal(pin.toByteArray()), Base64.NO_WRAP)
        } catch (_: Exception) {
            // Without a usable Keystore, approval lasts only for this app session.
            null
        }
        if (!stillCurrent()) return false
        synchronized(session) {
            if (revision != session.revision) return false
            session.revision++
            if (encrypted == null) session.temporary[id] = pin else session.temporary.remove(id)
            // A null value also removes any earlier encrypted pin.
            store.edit { putString(id, encrypted) }
        }
        return true
    }

    fun remove(serial: String) = synchronized(session) {
        session.revision++
        val id = entry(serial)
        session.temporary.remove(id)
        store.edit { remove(id) }
    }

    /** Called on initial load and after edits. Two saved entries may refer to one printer. */
    fun keepOnly(serials: List<String>) {
        val configured = serials.filter { it.isNotBlank() }.mapTo(mutableSetOf(), ::entry)
        synchronized(session) {
            if (configured == session.configured) return
            session.revision++
            session.configured = configured
            session.temporary.keys.retainAll(configured)
            val obsolete = store.all.keys - configured
            if (obsolete.isNotEmpty()) store.edit { obsolete.forEach { remove(it) } }
        }
    }

    private fun entry(serial: String): String =
        Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(serial.trim().uppercase().toByteArray()), Base64.NO_WRAP)

    private companion object {
        val sessions = WeakHashMap<SharedPreferences, Session>()
        val SHA256 = Regex("[0-9a-fA-F]{64}")
        const val IV_SIZE = 12
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

@Synchronized
private fun cameraKey(): SecretKey {
    val alias = "slicy.camera"
    val provider = "AndroidKeyStore"
    val store = KeyStore.getInstance(provider).apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, provider)
    generator.init(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build(),
    )
    return generator.generateKey()
}
