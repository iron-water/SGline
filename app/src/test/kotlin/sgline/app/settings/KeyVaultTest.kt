package sgline.app.settings

import java.io.File
import java.security.KeyStoreException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeyVaultTest {
    @get:Rule val folder = TemporaryFolder()
    private val file get() = File(folder.root, "credential")
    private val keys = object : VaultKeys {
        var key: SecretKey? = null
        var unavailable = false
        override fun get(create: Boolean): SecretKey? {
            if (unavailable) throw KeyStoreException("unavailable")
            if (key == null && create) key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            return key
        }
        override fun clear() { key = null }
    }
    private val vault get() = KeyVault(file, keys)

    @Test fun replacementUsesAFreshIvAndOnlyPersistsCiphertext() {
        val credential = "local-test-credential"
        assertFalse(vault.hasKey())
        assertNull(keys.key)
        assertTrue(vault.save(" $credential "))
        assertTrue(vault.hasKey())
        assertEquals(credential, vault.read())
        val original = file.readBytes()
        assertFalse(original.decodeToString().contains(credential))
        assertTrue(vault.save(credential))
        assertFalse(original.contentEquals(file.readBytes()))
        assertEquals(credential, vault.read())
        assertTrue(vault.save("next"))
        assertEquals("next", vault.read())
        assertEquals(listOf(file), folder.root.listFiles()!!.toList())
    }

    @Test fun credentialIsBoundToFullEndpointEvenAcrossInstances() {
        val endpoint = "https://gateway.invalid/Tenant/v1"
        assertTrue(vault.save("first", endpoint))
        val bytes = file.readBytes()
        assertFalse(bytes.decodeToString().contains("gateway.invalid"))
        assertEquals("first", vault.read("https://GATEWAY.invalid:443/Tenant/v1/chat/completions/"))
        assertTrue(vault.hasKey("$endpoint/"))
        for (other in listOf("https://different.invalid/Tenant/v1", "https://gateway.invalid:8443/Tenant/v1",
            "https://gateway.invalid/tenant/v1", "$endpoint/other", "http://gateway.invalid/Tenant/v1")) {
            assertNull(vault.read(other))
            assertFalse(vault.hasKey(other))
        }
        assertFalse(vault.hasKey())
        assertArrayEquals(bytes, file.readBytes())
        assertEquals("first", vault.read(endpoint))
        assertTrue(vault.save("second"))
        assertNull(vault.read(endpoint))
        assertEquals("second", vault.read())
        file.writeBytes(bytes)
        assertNull(vault.read())
        assertEquals("first", vault.read(endpoint))
    }

    @Test fun invalidDestinationCannotCreateOrReplaceACredential() {
        assertFalse(vault.save("ignored", "http://insecure.invalid/"))
        assertNull(keys.key)
        assertFalse(file.exists())
        assertTrue(vault.save("existing"))
        assertFalse(vault.save("new", "https://gateway.invalid/v1?token=secret"))
        assertEquals("existing", vault.read())
    }

    @Test fun clearAlsoInvalidatesOldCopiesAndNeverCreatesAKeyOnRead() {
        assertTrue(vault.save("temporary"))
        val ciphertext = file.readBytes()
        assertTrue(vault.clear())
        assertTrue(vault.clear())
        assertFalse(file.exists())
        file.writeBytes(ciphertext)
        assertNull(vault.read())
        assertNull(keys.key)
        assertTrue(vault.save("new-credential"))
        file.writeBytes(ciphertext)
        assertNull(vault.read())
    }

    @Test fun corruptedOrOversizedDataIsUnavailable() {
        assertTrue(vault.save("temporary"))
        val bytes = file.readBytes()
        for (offset in listOf(0, bytes.lastIndex)) {
            file.writeBytes(bytes.clone().apply { this[offset] = (this[offset].toInt() xor 1).toByte() })
            assertFalse(vault.hasKey())
        }
        for (invalid in listOf(ByteArray(0), ByteArray(10), ByteArray(5000))) {
            file.writeBytes(invalid)
            assertNull(vault.read())
        }
    }

    @Test fun providerFailureOrInvalidInputNeverFallsBackToPlaintextOrDestroysOldKey() {
        assertTrue(vault.save("first"))
        val bytes = file.readBytes()
        for (bad in listOf(" ", "a\nb", "a b", "x".repeat(4097))) assertFalse(vault.save(bad))
        keys.unavailable = true
        assertFalse(vault.save("second"))
        assertNull(vault.read())
        assertArrayEquals(bytes, file.readBytes())
        keys.unavailable = false
        assertEquals("first", vault.read())
    }
}
