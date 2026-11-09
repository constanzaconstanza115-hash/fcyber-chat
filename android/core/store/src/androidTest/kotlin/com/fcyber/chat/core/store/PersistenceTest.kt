package com.fcyber.chat.core.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.state.PreKeyRecord
import java.io.File

/**
 * Instrumented (PRODUCTION_PLAN.md A6 acceptance): data survives a process restart, and the DB
 * file on disk never carries a planted marker in plaintext. Needs a real Android Keystore, so
 * this cannot run on the desktop JVM like every other module's tests in this project.
 */
@RunWith(AndroidJUnit4::class)
class PersistenceTest {
    private val dbName = "persistence_test.db"

    @Before
    fun cleanStart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getDatabasePath(dbName).delete()
        File(context.filesDir, "db_key.enc").delete()
    }

    @Test
    fun dataSurvivesProcessRestart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val opened1 = ChatStorage(context, dbName).open()
        assertFalse(opened1.wasReset)
        val pk = ECKeyPair.generate()
        opened1.stores.pre.storePreKey(42, PreKeyRecord(42, pk))
        opened1.stores.contacts.upsert(Contact("c-uuid", "Marked Alias", null, null, null, null, true))
        opened1.stores.db.close()

        // A fresh ChatStorage instance, as a new process would create: same files, same Keystore alias.
        val opened2 = ChatStorage(context, dbName).open()
        assertFalse("re-opening must not look like a reset", opened2.wasReset)
        assertEquals(opened1.uuid, opened2.uuid)
        assertEquals(opened1.registrationId, opened2.registrationId)
        assertTrue(opened2.stores.pre.has(42))
        assertEquals(42, opened2.stores.pre.loadPreKey(42).id)
        val contact = opened2.stores.contacts.get("c-uuid")
        assertEquals("Marked Alias", contact?.alias)
        opened2.stores.db.close()
    }

    @Test
    fun openingNeverThrowsRegardlessOfKeystoreProtectionTierAndIsConsistentAcrossReopens() {
        // Owner decision (2026-11-08): a device with no secure lock screen cannot get the
        // setUnlockedDeviceRequired(true) Keystore tier at all, and must still work (messages
        // already vanish 30s after being opened, which is the thing actually at risk). This does
        // not assert which tier this particular test device has -- that depends on whether a PIN
        // is set, which this test does not control -- only that opening never throws either way,
        // and that checking the tier of an already-created key is stable across repeated opens
        // (regression guard for a real bug found on-device: KeyInfo.isUnlockedDeviceRequired()
        // threw NoSuchMethodError, an Error, not an Exception, on a real Android 14 image).
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val opened1 = ChatStorage(context, dbName).open()
        val tier1 = opened1.unlockedDeviceRequired
        opened1.stores.db.close()
        val opened2 = ChatStorage(context, dbName).open()
        assertFalse(opened2.wasReset)
        assertEquals("the protection tier must not flap between opens of the same device/key", tier1, opened2.unlockedDeviceRequired)
        opened2.stores.db.close()
    }

    @Test
    fun dbFileOnDiskNeverContainsAPlantedMarkerInPlaintext() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val marker = "PLAINTEXT-MARKER-1279"
        val opened = ChatStorage(context, dbName).open()
        opened.stores.contacts.upsert(Contact("marker-uuid", marker, null, null, null, null, true))
        opened.stores.db.close()

        val dbBytes = context.getDatabasePath(dbName).readBytes()
        val markerBytes = marker.toByteArray(Charsets.UTF_8)
        assertFalse("the marker must not appear in plaintext in the encrypted DB file", containsSubsequence(dbBytes, markerBytes))
    }

    private fun containsSubsequence(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }
}
