package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.Primitives.lp
import com.fcyber.chat.core.wire.Primitives.sha256
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator

/**
 * Safety number that covers the ML-DSA public key too. Classical part: libsignal Fingerprint,
 * iterations 5200 (checked against the published upstream test vector), version 2. Hybrid part:
 * our own SHA-256 digest over both parties' (id, classical key, SHA-256(pq key)),
 * order-independent, shown as 30 digits in 6 groups. Ported from
 * packages/protocol/src/hybrid.ts `hybridSafetyNumber`.
 */
const val FINGERPRINT_ITERATIONS = 5200
const val FINGERPRINT_VERSION = 2

class PartyKeys(val id: ByteArray, val ik: IdentityKey, val pqik: ByteArray)
class SafetyNumber(val classical: String, val hybrid: String)

private val BYTE_ARRAY_COMPARATOR = Comparator<ByteArray> { a, b ->
    val len = minOf(a.size, b.size)
    for (i in 0 until len) {
        val x = a[i].toInt() and 0xFF
        val y = b[i].toInt() and 0xFF
        if (x != y) return@Comparator x - y
    }
    a.size - b.size
}

private fun readUInt40BE(b: ByteArray, offset: Int): Long {
    var v = 0L
    for (i in 0 until 5) v = (v shl 8) or (b[offset + i].toLong() and 0xFF)
    return v
}

fun hybridSafetyNumber(local: PartyKeys, remote: PartyKeys): SafetyNumber {
    val fp = NumericFingerprintGenerator(FINGERPRINT_ITERATIONS)
        .createFor(FINGERPRINT_VERSION, local.id, local.ik, remote.id, remote.ik)
    val classical = fp.displayableFingerprint.displayText

    fun side(x: PartyKeys): ByteArray = lp(x.id) + lp(x.ik.serialize()) + lp(sha256(x.pqik))
    val sides = listOf(side(local), side(remote)).sortedWith(BYTE_ARRAY_COMPARATOR)
    val d = sha256("CHAT-HYBRID-SAFETY-v1".toByteArray(Charsets.UTF_8), sides[0], sides[1])
    val groups = (0 until 6).joinToString(" ") { i ->
        (readUInt40BE(d, i * 5) % 100_000L).toString().padStart(5, '0')
    }
    return SafetyNumber(classical, groups)
}
