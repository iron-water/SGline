package sgline.app.settings

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyVaultAndroidTest {
    @Test fun nonExportableKeySurvivesReopenAndIsDeletedOnClear() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "sgline.test.${UUID.randomUUID()}"
        val file = File(context.noBackupFilesDir, alias)
        val keys = AndroidVaultKeys(alias)
        val vault = KeyVault(file, keys)
        try {
            assertTrue(vault.save("test-only-credential"))
            assertNull(keys.get(create = false)!!.encoded)
            assertFalse(file.readText().contains("test-only-credential"))
            assertNull(vault.read("https://api.deepseek.com/other-tenant"))
            assertEquals("test-only-credential", KeyVault(file, AndroidVaultKeys(alias)).read())
            assertTrue(vault.clear())
            assertNull(keys.get(create = false))
            assertFalse(file.exists())
        } finally {
            vault.clear()
        }
    }
}
