package com.fcyber.chat.core.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/**
 * Instrumented (PRODUCTION_PLAN.md A6 acceptance): a wrong or missing wrapping key produces a
 * clean "reset required" state, never a crash.
 */
@RunWith(AndroidJUnit4::class)
class KeyResetTest {
    private val dbName = "key_reset_test.db"
    private val keystoreAlias = "fcyber_chat_db_wrap_v1" // must match DbKeyManager's own constant

    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun wrappedKeyFile() = File(context().filesDir, "db_key.enc")

    @Before
    fun cleanStart() {
        ChatStorage.clearResetNotice(context(), dbName)
        context().getDatabasePath(dbName).delete()
        wrappedKeyFile().delete()
        deleteKeystoreAliasIfPresent()
    }

    private fun deleteKeystoreAliasIfPresent() {
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(keystoreAlias)
        } catch (_: Exception) {
            // nothing to delete
        }
    }

    @Test
    fun missingKeystoreEntryWithAnExistingWrappedFileResetsCleanly() {
        val opened1 = ChatStorage(context(), dbName).open()
        assertFalse(opened1.wasReset)
        opened1.stores.contacts.upsert(Contact("before-wipe", "alias", null, null, null, null, true))
        opened1.stores.db.close()
        assertTrue(wrappedKeyFile().exists())

        // Simulate the OS/Keystore losing the wrapping key (factory reset of credentials, key
        // invalidation, etc.) while the wrapped-key file and the SQLCipher DB file are untouched.
        deleteKeystoreAliasIfPresent()

        val opened2 = ChatStorage(context(), dbName).open() // must not throw
        assertTrue("missing wrapping key must be reported as a reset", opened2.wasReset)
        assertEquals(null, opened2.stores.contacts.get("before-wipe")) // the old (now unreadable) data is gone, not corrupted-looking
        opened2.stores.db.close()
    }

    @Test
    fun corruptedWrappedKeyFileResetsCleanly() {
        val opened1 = ChatStorage(context(), dbName).open()
        assertFalse(opened1.wasReset)
        opened1.stores.db.close()

        val bytes = wrappedKeyFile().readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x01).toByte() // flip one byte of the GCM tag/ciphertext
        wrappedKeyFile().writeBytes(bytes)

        val opened2 = ChatStorage(context(), dbName).open() // must not throw
        assertTrue("a wrapped key that fails to authenticate must be reported as a reset", opened2.wasReset)
        opened2.stores.db.close()
    }

    @Test
    fun missingWrappedKeyFileWithAnExistingDbAlsoResetsCleanly() {
        val opened1 = ChatStorage(context(), dbName).open()
        assertFalse(opened1.wasReset)
        opened1.stores.db.close()
        assertTrue(context().getDatabasePath(dbName).exists())

        wrappedKeyFile().delete() // the key is gone but the (now unopenable) DB file still is there

        val opened2 = ChatStorage(context(), dbName).open() // must not throw
        assertTrue(opened2.wasReset)
        opened2.stores.db.close()
    }

    // Owner 2026-12-28: the "your account was reset" notice.
    @Test
    fun resetOfAnAccountWithDataLeavesTheNoticePendingUntilCleared() {
        val opened1 = ChatStorage(context(), dbName).open()
        opened1.stores.db.close()
        assertFalse(ChatStorage.resetNoticePending(context(), dbName))
        deleteKeystoreAliasIfPresent()
        val opened2 = ChatStorage(context(), dbName).open()
        assertTrue(opened2.wasReset)
        opened2.stores.db.close()
        assertTrue("the notice must survive the app being closed", ChatStorage.resetNoticePending(context(), dbName))
        // Reopening normally afterwards does not clear it by itself: only the user seeing it does.
        ChatStorage(context(), dbName).open().stores.db.close()
        assertTrue(ChatStorage.resetNoticePending(context(), dbName))
        ChatStorage.clearResetNotice(context(), dbName)
        assertFalse(ChatStorage.resetNoticePending(context(), dbName))
    }

    @Test
    fun firstInstallWithNothingToLoseShowsNoNotice() {
        // No database file yet, but a stale wrapped-key file that cannot be unwrapped: the reset path
        // runs, yet nothing was lost, so no notice and wasReset stays false.
        wrappedKeyFile().writeBytes(ByteArray(64) { 7 })
        val opened = ChatStorage(context(), dbName).open()
        assertFalse(opened.wasReset)
        assertFalse(ChatStorage.resetNoticePending(context(), dbName))
        opened.stores.db.close()
    }
}
