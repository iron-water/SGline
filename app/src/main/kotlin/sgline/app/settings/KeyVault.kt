package sgline.app.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import sgline.ai.network.ChatConfig

/** A single encrypted credential outside notebooks, exports, preferences and Android backups. */
class KeyVault internal constructor(private val file: File, private val keys: VaultKeys) {
    constructor(context: Context) : this(
        File(context.noBackupFilesDir, "ai-credential.bin"), AndroidVaultKeys("sgline.ai.credential.v1"),
    )

    /** A missing, corrupted or inaccessible credential is never replaced while reading. */
    fun read(baseUrl: String = ChatConfig().baseUrl): String? = synchronized(lock) {
        try {
            if (file.length() !in (IV_BYTES + TAG_BYTES + 1L)..(IV_BYTES + TAG_BYTES + MAX_LENGTH.toLong())) return null
            val destination = authenticatedEndpoint(baseUrl)
            val key = keys.get(create = false) ?: return null
            val bytes = file.readBytes()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, bytes, 0, IV_BYTES))
            cipher.updateAAD(destination)
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
            try { plain.toString(Charsets.UTF_8).takeIf { valid(it) } } finally { plain.fill(0) }
        } catch (_: Exception) {
            null
        }
    }

    fun hasKey(baseUrl: String = ChatConfig().baseUrl): Boolean = read(baseUrl) != null

    /** Replacement is atomic. A provider or disk error leaves the previous file untouched. */
    fun save(key: String, baseUrl: String = ChatConfig().baseUrl): Boolean = synchronized(lock) {
        val value = key.trim()
        if (!valid(value)) return false
        val plain = value.toByteArray(Charsets.UTF_8)
        try {
            val destination = authenticatedEndpoint(baseUrl)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(create = true) ?: return false)
            cipher.updateAAD(destination)
            val iv = cipher.iv
            if (iv.size != IV_BYTES) return false
            val encrypted = cipher.doFinal(plain)
            val pending = File.createTempFile("ai-credential", ".tmp", file.parentFile)
            try {
                FileOutputStream(pending).use { output ->
                    output.write(iv)
                    output.write(encrypted)
                    output.fd.sync()
                }
                Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                true
            } finally {
                pending.delete()
            }
        } catch (_: Exception) {
            false
        } finally {
            plain.fill(0)
        }
    }

    /** Also invalidate old ciphertext if a previous interrupted write left a temporary file. */
    fun clear(): Boolean = synchronized(lock) {
        val removed = try { !file.exists() || file.delete() } catch (_: Exception) { false }
        try {
            keys.clear()
            removed
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        val lock = Any()
        const val MAX_LENGTH = 4096
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        fun valid(value: String) = value.length in 1..MAX_LENGTH && value.all { it in '!'..'~' }

        // Bind the entire request URL, including any gateway-specific port and tenant path.
        fun authenticatedEndpoint(baseUrl: String): ByteArray =
            ChatConfig(baseUrl = baseUrl).endpoint().toExternalForm().toByteArray(Charsets.UTF_8)
    }
}

internal interface VaultKeys {
    fun get(create: Boolean): SecretKey?
    fun clear()
}

/** The platform creates and retains the encryption key. No software fallback or plaintext migration. */
internal class AndroidVaultKeys(private val alias: String) : VaultKeys {
    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    override fun get(create: Boolean): SecretKey? {
        val existing = store().getKey(alias, null)
        if (existing != null || !create) return existing as? SecretKey
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    override fun clear() {
        val store = store()
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }

    private companion object { const val PROVIDER = "AndroidKeyStore" }
}
