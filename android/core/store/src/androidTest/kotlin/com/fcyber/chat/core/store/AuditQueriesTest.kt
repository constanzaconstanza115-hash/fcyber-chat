package com.fcyber.chat.core.store

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The queries added by audit rounds 16, 18 and 24 (2026-12-28), against the real SQLCipher database. */
@RunWith(AndroidJUnit4::class)
class AuditQueriesTest {
    private val dbName = "audit-queries-test.db"
    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var stores: SqlStores

    @Before
    fun fresh() {
        java.io.File(context().filesDir, "db_key.enc").delete()
        android.database.sqlite.SQLiteDatabase.deleteDatabase(context().getDatabasePath(dbName))
        stores = ChatStorage(context(), dbName).open().stores
    }

    @Test
    fun outboxReadsOnlyWhatIsAsked() {
        val a = ByteArray(32) { 1 }
        val b = ByteArray(32) { 2 }
        assertTrue(stores.outbox.isEmpty())
        stores.outbox.put(OutboxRow(ByteArray(16) { 10 }, a, ByteArray(100), 1))
        stores.outbox.put(OutboxRow(ByteArray(16) { 11 }, b, ByteArray(100), 2))
        stores.outbox.put(OutboxRow(ByteArray(16) { 12 }, a, ByteArray(100), 3))
        assertFalse(stores.outbox.isEmpty())
        val forA = stores.outbox.forInbox(a)
        assertEquals(2, forA.size)
        assertArrayEquals(ByteArray(16) { 10 }, forA[0].wireMid) // oldest first
        assertArrayEquals(ByteArray(16) { 12 }, forA[1].wireMid)
        assertEquals(1, stores.outbox.forInbox(b).size)
        assertEquals(0, stores.outbox.forInbox(ByteArray(32) { 3 }).size)
        assertEquals(2, stores.outbox.inboxes().size)
    }

    @Test
    fun unopenedUsageCountsRowsAndBytes() {
        assertEquals(0 to 0L, stores.unopened.usage("p"))
        stores.unopened.put(UnopenedRow("m1", "p", "text", ByteArray(1000), ByteArray(50), 1))
        stores.unopened.put(UnopenedRow("m2", "p", "text", ByteArray(500), null, 2))
        stores.unopened.put(UnopenedRow("m3", "q", "text", ByteArray(7), null, 3))
        assertEquals(2 to 1550L, stores.unopened.usage("p"))
        assertEquals(1557L, stores.unopened.totalBytes())
    }

    @Test
    fun groupCounts() {
        fun g(id: Byte, admin: String) = Group(ByteArray(16) { id }, "g$id", admin, admin, 1, ByteArray(64), ByteArray(3309), 0)
        stores.groups.save(g(1, "x"), listOf(GroupMember("x", 1)))
        stores.groups.save(g(2, "x"), listOf(GroupMember("x", 1)))
        stores.groups.save(g(3, "y"), listOf(GroupMember("y", 1)))
        assertEquals(3, stores.groups.countAll())
        assertEquals(2, stores.groups.countByAdmin("x"))
        assertEquals(0, stores.groups.countByAdmin("z"))
    }

    @Test
    fun ownCertKeepsTheLatest() {
        assertNull(stores.ownCert.get())
        stores.ownCert.put(byteArrayOf(1, 2, 3))
        stores.ownCert.put(byteArrayOf(4, 5))
        assertArrayEquals(byteArrayOf(4, 5), stores.ownCert.get())
    }
}
