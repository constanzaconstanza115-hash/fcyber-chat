package com.fcyber.chat.core.crypto

import com.fcyber.chat.core.wire.BundleWire.HybridBundle
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/**
 * Prekey pools, last-resort ML-KEM key, signed-prekey rotation and issuing policy. Memory only.
 * Ported from packages/protocol/src/prekeys.ts `PrekeyManager`. The Java libsignal bindings are
 * synchronous (unlike the TS async ones), so this port has no suspend functions.
 */
private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

class PoolConfig(
    val poolSize: Int = 20,
    val threshold: Int = 5,
    val rotateMs: Long = 7 * DAY_MS,
    val graceMs: Long = 2 * DAY_MS,
    val staticTtlMs: Long = BUNDLE_DEFAULT_TTL_MS,
    val issuedTtlMs: Long = HOUR_MS,
) {
    init {
        require(poolSize in 1..200) { "bad_pool_config" }
        require(threshold in 0..poolSize) { "bad_pool_config" }
        require(rotateMs > 0 && graceMs >= 0 && staticTtlMs > 0 && issuedTtlMs > 0) { "bad_pool_config" }
    }
}

private class EcEntry(val pub: ByteArray, var issuedExp: Long?)
private class KemEntry(val pub: ByteArray, val sig: ByteArray, var issuedExp: Long?)
private class Signed(val id: Int, val createdAt: Long, val pub: ByteArray, val sig: ByteArray)
private class Retired(val kind: RetiredKind, val id: Int, val at: Long)
private enum class RetiredKind { SPK, LAST_RESORT }

data class Issued(val bundle: HybridBundle, val oneTimeEc: Boolean, val oneTimeKem: Boolean)
class PoolStats(
    val ecAvailable: Int, val kemAvailable: Int, val ecIssued: Int, val kemIssued: Int,
    val consumed: Int, val rotations: Int, val resigns: Int,
)

class PrekeyManager(private val account: Account, val cfg: PoolConfig = PoolConfig()) {
    private val ec = LinkedHashMap<Int, EcEntry>()
    private val ecAvail = ArrayDeque<Int>()
    private val kem = LinkedHashMap<Int, KemEntry>()
    private val kemAvail = ArrayDeque<Int>()
    private lateinit var spk: Signed
    private lateinit var lr: Signed
    private val retired = mutableListOf<Retired>()
    private var nextEc = 1
    private var nextKem = 1 // shared by one-time and last-resort ML-KEM keys: ids never collide
    private var nextSpk = 1
    private lateinit var staticB: HybridBundle
    private var consumedCount = 0
    private var rotationsCount = 0
    private var resignsCount = 0
    private var wiped = false

    fun init(now: Long) {
        newSigned(now)
        fill(now)
        sign(now)
    }

    fun staticBundle(): HybridBundle = staticB
    fun lastResortId(): Int = lr.id
    fun signedPrekeyId(): Int = spk.id
    fun signedPrekeyCreatedAt(): Long = spk.createdAt
    fun stats(): PoolStats {
        val ei = ec.values.count { it.issuedExp != null }
        val ki = kem.values.count { it.issuedExp != null }
        return PoolStats(ecAvail.size, kemAvail.size, ei, ki, consumedCount, rotationsCount, resignsCount)
    }

    // ---- generation ------------------------------------------------------------------------
    private fun newSigned(now: Long) {
        val idPriv = account.identity.classical.privateKey
        val spkId = nextSpk++
        val spkKp = ECKeyPair.generate()
        val spkSig = idPriv.calculateSignature(spkKp.publicKey.serialize())
        account.stores.signed.storeSignedPreKey(spkId, SignedPreKeyRecord(spkId, now, spkKp, spkSig))
        val lrId = nextKem++
        val kp = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val lrSig = idPriv.calculateSignature(kp.publicKey.serialize())
        account.stores.kyber.lastResort.add(lrId)
        account.stores.kyber.storeKyberPreKey(lrId, KyberPreKeyRecord(lrId, now, kp, lrSig))
        spk = Signed(spkId, now, spkKp.publicKey.serialize(), spkSig)
        lr = Signed(lrId, now, kp.publicKey.serialize(), lrSig)
    }

    private fun fill(now: Long) {
        val idPriv = account.identity.classical.privateKey
        while (ecAvail.size < cfg.poolSize) {
            val id = nextEc++
            val k = ECKeyPair.generate()
            account.stores.pre.storePreKey(id, PreKeyRecord(id, k))
            ec[id] = EcEntry(k.publicKey.serialize(), null)
            ecAvail.addLast(id)
        }
        while (kemAvail.size < cfg.poolSize) {
            val id = nextKem++
            val kp = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
            val sig = idPriv.calculateSignature(kp.publicKey.serialize())
            account.stores.kyber.storeKyberPreKey(id, KyberPreKeyRecord(id, now, kp, sig))
            kem[id] = KemEntry(kp.publicKey.serialize(), sig, null)
            kemAvail.addLast(id)
        }
    }

    private fun sign(now: Long) {
        val parts = PrekeyParts(
            pkId = 0L, pk = ByteArray(0),
            spkId = spk.id.toLong(), spk = spk.pub, spkSig = spk.sig,
            kpkId = lr.id.toLong(), kpk = lr.pub, kpkSig = lr.sig,
        )
        staticB = signHybridBundle(account.identity, parts, reg = account.registrationId.toLong(), uuid = account.uuid, now = now, ttlMs = cfg.staticTtlMs)
    }

    // ---- issuing ----------------------------------------------------------------------------
    /**
     * A fresh hybrid-signed bundle for ONE contact. Takes the oldest unissued one-time EC key and
     * one-time ML-KEM key; when the EC pool is empty the bundle has no one-time EC key, when the
     * ML-KEM pool is empty it carries the last-resort key. Nothing is ever issued twice.
     */
    fun issue(now: Long): Issued {
        check(!wiped) { "wiped" }
        val exp = now + cfg.issuedTtlMs
        val ecId = ecAvail.removeFirstOrNull()
        val kemId = kemAvail.removeFirstOrNull()
        val ecE = ecId?.let { ec[it]!! }
        val kemE = kemId?.let { kem[it]!! }
        ecE?.issuedExp = exp
        kemE?.issuedExp = exp
        val parts = PrekeyParts(
            pkId = (ecId ?: 0).toLong(), pk = ecE?.pub ?: ByteArray(0),
            spkId = spk.id.toLong(), spk = spk.pub, spkSig = spk.sig,
            kpkId = (kemId ?: lr.id).toLong(), kpk = kemE?.pub ?: lr.pub, kpkSig = kemE?.sig ?: lr.sig,
        )
        val bundle = signHybridBundle(account.identity, parts, reg = account.registrationId.toLong(), uuid = account.uuid, now = now, ttlMs = cfg.issuedTtlMs)
        return Issued(bundle, ecE != null, kemE != null)
    }

    // ---- upkeep -----------------------------------------------------------------------------
    class MaintainResult(val rotated: Boolean, val resigned: Boolean, val replenished: Int, val expired: Int)

    /** Call from a timer (and after issuing). Order: forget consumed keys, delete expired issued keys, retire old signed keys, rotate, re-sign, refill. */
    fun maintain(now: Long): MaintainResult {
        if (wiped) return MaintainResult(false, false, 0, 0)
        val st = account.stores
        var expired = 0
        for ((id, e) in ec.entries.toList()) {
            if (e.issuedExp == null) continue
            if (!st.pre.has(id)) { ec.remove(id); consumedCount++; continue } // used by a first message: libsignal removed it
            if (now >= e.issuedExp!!) { st.pre.removePreKey(id); ec.remove(id); expired++ } // issued but never used and the bundle is stale
        }
        for ((id, k) in kem.entries.toList()) {
            if (k.issuedExp == null) continue
            if (!st.kyber.has(id)) { kem.remove(id); consumedCount++; continue }
            if (now >= k.issuedExp!!) { st.kyber.remove(id); kem.remove(id); expired++ }
        }
        for (r in retired.toList()) {
            if (now < r.at) continue
            if (r.kind == RetiredKind.SPK) st.signed.remove(r.id) else st.kyber.remove(r.id)
            retired.remove(r)
        }
        var rotated = false
        if (now - spk.createdAt >= cfg.rotateMs) {
            val oldSpk = spk.id
            val oldLr = lr.id
            newSigned(now)
            retired += Retired(RetiredKind.SPK, oldSpk, now + cfg.graceMs)
            retired += Retired(RetiredKind.LAST_RESORT, oldLr, now + cfg.graceMs)
            rotationsCount++
            rotated = true
        }
        var resigned = false
        if (rotated || now >= staticB.fields.iat + cfg.staticTtlMs / 2) {
            sign(now)
            resignsCount++
            resigned = true
        }
        var replenished = 0
        if (ecAvail.size < cfg.threshold || kemAvail.size < cfg.threshold) {
            val had = ecAvail.size + kemAvail.size
            fill(now)
            replenished = ecAvail.size + kemAvail.size - had
        }
        return MaintainResult(rotated, resigned, replenished, expired)
    }

    fun wipe() {
        wiped = true
        ec.clear(); kem.clear(); ecAvail.clear(); kemAvail.clear(); retired.clear()
    }
}
