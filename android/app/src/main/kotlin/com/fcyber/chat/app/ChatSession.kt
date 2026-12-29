package com.fcyber.chat.app

import android.content.Context
import io.github.androidpoet.tor.okhttp.tor
import com.fcyber.chat.core.crypto.ChatError
import com.fcyber.chat.core.crypto.SealedEnvelope
import com.fcyber.chat.core.crypto.HybridIdentity
import com.fcyber.chat.core.crypto.Pinned
import com.fcyber.chat.core.crypto.PrekeyParts
import com.fcyber.chat.core.crypto.RosterSignature
import com.fcyber.chat.core.crypto.VerifyResult
import com.fcyber.chat.core.crypto.verifyRoster
import com.fcyber.chat.core.crypto.addressOf
import com.fcyber.chat.core.crypto.pqIdentityFromSeed
import com.fcyber.chat.core.crypto.seal
import com.fcyber.chat.core.crypto.signHybridBundle
import com.fcyber.chat.core.crypto.signRoster
import com.fcyber.chat.core.crypto.startSession
import com.fcyber.chat.core.crypto.unseal
import com.fcyber.chat.core.crypto.verifyHybridBundle
import com.fcyber.chat.core.net.RelayClient
import com.fcyber.chat.core.net.RelayState
import com.fcyber.chat.core.store.ChatStorage
import com.fcyber.chat.core.store.Contact
import com.fcyber.chat.core.store.Group
import com.fcyber.chat.core.store.GroupMember
import com.fcyber.chat.core.store.InviteStore
import com.fcyber.chat.core.store.MessageRequestStore
import com.fcyber.chat.core.store.Opened
import com.fcyber.chat.core.store.OutboxRow
import com.fcyber.chat.core.store.ProfileStore
import com.fcyber.chat.core.store.UnopenedRow
import com.fcyber.chat.core.wire.BundleWire
import com.fcyber.chat.core.wire.CallWire
import com.fcyber.chat.core.wire.GroupWire
import com.fcyber.chat.core.wire.IntroWire
import com.fcyber.chat.core.wire.MoveWire
import com.fcyber.chat.core.crypto.MoveCrypto
import com.fcyber.chat.core.wire.BundleWire.HybridBundle
import com.fcyber.chat.core.wire.InnerWire
import com.fcyber.chat.core.wire.Primitives
import com.fcyber.chat.core.wire.Primitives.b64u
import com.fcyber.chat.core.wire.Primitives.isValidAlias
import com.fcyber.chat.core.wire.Primitives.normalizeAlias
import com.fcyber.chat.core.wire.Primitives.sha256
import com.fcyber.chat.core.wire.QrWire
import com.fcyber.chat.core.wire.RelayWireV2.ServerFrame
import com.fcyber.chat.feature.messaging.Disappear
import com.fcyber.chat.feature.messaging.OpenedMessage
import com.fcyber.chat.feature.messaging.RealClock
import com.fcyber.chat.feature.messaging.UNOPENED_TTL_MS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.security.SecureRandom

/** Result of [ChatSession.addContactFromQr]. */
sealed class AddContactResult {
    data class Ok(val uuid: String, val alias: String) : AddContactResult()
    data class Error(val reason: String) : AddContactResult()
}

/**
 * The Disappear/notification thread key for a group (B.7 step 5). Disappear keys every thread by a
 * `peer` string; a group reuses that machinery under a reserved `grp:` namespace so it can never
 * collide with a 1:1 peer uuid (uuids contain no ':'). The group id is rendered as canonical b64u.
 */
fun groupThreadKey(groupId: ByteArray): String = "grp:" + b64u(groupId)

/** True if [threadKey] names a group thread (not a 1:1 peer). */
fun isGroupThread(threadKey: String): Boolean = threadKey.startsWith("grp:")

/** Reverses [groupThreadKey]: the 16-byte group id a group thread key refers to, or null if it is not one. */
fun groupIdFromThreadKey(threadKey: String): ByteArray? =
    if (threadKey.startsWith("grp:")) com.fcyber.chat.core.wire.Primitives.fromB64u(threadKey.substring(4), 16) else null

/** The Railway staging deployment from A10 (docs/PHASE_A_RESULTS.md). Clearnet (leaves IP/metadata
 *  to the host) -- this is what the free tier would use. */
/** Audit 18 (2026-12-28): caps on what may wait unopened (see handleDelivery). ~26 full-size photos per chat. */
const val MAX_UNOPENED_PER_THREAD = 300
const val MAX_UNOPENED_BYTES_PER_THREAD = 24L * 1024 * 1024
const val MAX_UNOPENED_BYTES_TOTAL = 96L * 1024 * 1024
/** Audit 18: groups someone else may put us in (our own groups are not limited by this). */
const val MAX_GROUPS_PER_ADMIN = 30
const val MAX_GROUPS_TOTAL = 200

const val STAGING_RELAY_URL = "wss://chat-server-production-6dc5.up.railway.app"

/**
 * The self-hosted relay reached over embedded Tor (owner 2026-11-30): no IP / no metadata to any
 * third party -- what the paid tier sells. `ws://` is fine to a `.onion` (Tor authenticates and
 * encrypts the hop). NOTE: this is the PROTOTYPE onion running in Docker on the dev laptop; the Dell
 * (the permanent home) will generate its OWN address -- swap it here when it does.
 */
const val ONION_RELAY_URL = "ws://uqxakr4ffpoftk6xoxh5j4utc77zwh4jvnesy2yk3qultnuopzhpcyqd.onion"

/**
 * A10: the sealed-sender trust root's PUBLIC half (scripts/gen-trust.mjs; matches the
 * TRUST_ROOT_PRIV/TRUST_SERVER_PRIV/TRUST_SERVER_CERT Railway variables set on `chat-server`, so
 * this is the public counterpart of a secret the client never sees). Safe to bake into every
 * client build -- it only lets a client verify "the relay's own cert-issuing key vouched for this
 * sender," the same trust decision the relay itself already enforced before issuing a cert.
 * Regenerating `scripts/gen-trust.mjs` changes this and breaks every client build until updated.
 */
// Trust root of the SELF-HOSTED relay on the Dell (owner 2026-11-30, gen-trust.mjs on the Dell).
// This is the public counterpart of the TRUST_ROOT_PRIV/SERVER_PRIV/SERVER_CERT set in the Dell's
// C:\fcyber-relay\trust.bat. Replaced the old Railway staging root since the app now talks to the
// Dell over Tor. (Railway's old root was BSE6KTOThAVls97RwnqNsZUtoyQ9fJFvyu8BJM0MwUkC.)
private const val TRUST_ROOT_PUB_B64 = "BahuJVbTLjfx98GTfqq9kmKrUNvub2v4zqKag9kNntgq"
private val trustRootPub: ECPublicKey by lazy { ECPublicKey(java.util.Base64.getDecoder().decode(TRUST_ROOT_PUB_B64)) }

private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

/** Published bundle lifetime; re-signed (same keys, new dates) well before that. Max accepted by verifyHybridBundle is 7 days. */
private const val BUNDLE_TTL_MS = 3 * DAY_MS
/** How long a peer's ML-KEM envelope key is reused from memory (their key rotates every few days and the old pair is kept, see BUNDLE_TTL_MS). */
private const val ENV_KEY_TTL_MS = 6 * 3_600_000L
private const val BUNDLE_RESIGN_AFTER_MS = 12 * HOUR_MS
/** Signed prekey + last-resort ML-KEM key rotation, and how long a replaced pair is kept for messages already in flight. */
private const val PREKEY_ROTATE_MS = 7 * DAY_MS
private const val PREKEY_GRACE_MS = 2 * DAY_MS
/** Renew the 24h sender certificate this long before it expires (must exceed the relay's 1h queue life, so a queued message's cert is still valid on arrival). */
private const val CERT_RENEW_MARGIN_MS = 2 * HOUR_MS
/** Relay replies that will never succeed on retry. */
private val PERMANENT_SEND_ERRORS = setOf("too_big", "bad_message", "queue_full", "no_inbox")
/** Receipts for the same person within this window go out as one message (2026-12-26). */
private const val ACK_BATCH_MS = 1_500L
private const val ACK_MAX_PER_MESSAGE = 32

/**
 * Ties the real, Keystore-backed `ChatStorage` (A6) to a real `RelayClient` (A8) and the hybrid
 * identity it needs (A4/A5).
 *
 * Audit 2026-11-12 changes, each with its reason next to the code:
 *  - ONE long-lived "static" bundle (signed prekey + last-resort ML-KEM key, no one-time EC key),
 *    persisted, rotated weekly, re-signed every 12h. Before, every reconnect regenerated a bundle
 *    with the SAME ids and one single one-time key: the second new contact lost their first
 *    message, any first message in flight during a reconnect was lost, and the bundle expired
 *    after 24h of not opening the app. The relay stores exactly one bundle per inbox, so it can't
 *    hand a different one-time key to each sender; the static form is what Signal itself falls
 *    back to when its one-time pool runs out (the ML-KEM part still protects the first message).
 *  - The sender certificate (24h) is renewed before it expires; before, it was cached forever and
 *    everything sent after hour 24 was silently discarded by the receiver.
 *  - Scanning a QR pins the contact's identity key for libsignal too, closing the window in which
 *    a third party could message you under that contact's id before the first real message.
 *  - Sends go through an on-disk outbox (sealed ciphertext only) over anonymous connections, and
 *    a relay refusal is reported instead of looking "sent". Unopened incoming messages are kept
 *    in the encrypted database (owner decision E2, max 1 hour) so a killed app doesn't lose them.
 */
class ChatSession(context: Context) {
    private val appContext: Context = context.applicationContext
    val opened: Opened = ChatStorage(context).open()
    val stores = opened.stores
    val uuid: String = opened.uuid
    val registrationId: Int = opened.registrationId

    val identity: HybridIdentity = run {
        val pqSeed = ChatStorage(context).ownPqSeed(stores.db)
        HybridIdentity(stores.identity.identityKeyPair, pqIdentityFromSeed(pqSeed))
    }

    val inboxId: ByteArray = sha256(identity.classical.publicKey.serialize())

    // Embedded-Tor relay connection (owner 2026-11-30): both the authenticated connection and the
    // per-send anonymous connections route through Tor so no IP/metadata reaches any third party.
    // Tor may still be bootstrapping when this is built -- RelayClient's own reconnect/backoff keeps
    // retrying until Tor is Ready (a few seconds), then connects.
    val relay: RelayClient = run {
        val torInstance = TorManager.instance()
        // Audit 2026-12-26 (fail closed): if embedded Tor could not even be created on this phone, NO
        // connection may be attempted outside it -- not even the system DNS lookup of the .onion name,
        // which would tell the carrier "this phone uses FCyber Chat". Every relay client then refuses
        // to resolve anything, so it just keeps failing (and retrying) until the app restarts with Tor.
        val noTor: (okhttp3.OkHttpClient.Builder) -> okhttp3.OkHttpClient.Builder = { b ->
            if (torInstance != null) b.tor(torInstance) else b.dns { throw java.net.UnknownHostException("tor_unavailable") }
        }
        val authClient = okhttp3.OkHttpClient.Builder()
            .pingInterval(30, java.util.concurrent.TimeUnit.SECONDS)
            .let(noTor)
            .build()
        // Owner 2026-12-11: optional post-quantum transport (TLS 1.3 + X25519MLKEM768, inside Tor) on a
        // second onion port; used first only while the signed manifest enables it, otherwise (or if the
        // port is unreachable) exactly the plain connection above.
        val pqPin = PQ_RELAY_PIN_HEX.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        // Built defensively: if anything about the PQ stack fails to initialise on this phone, the app simply has no PQ client and behaves as before.
        val pqAuthClient = try {
            okhttp3.OkHttpClient.Builder()
                .pingInterval(30, java.util.concurrent.TimeUnit.SECONDS)
                .let(noTor)
                .also { com.fcyber.chat.core.net.PqTls.apply(it, pqPin) }
                .build()
        } catch (_: Throwable) {
            null
        }
        RelayClient(
            url = ONION_RELAY_URL,
            identity = identity,
            uuid = uuid,
            httpClient = authClient,
            anonClientConfig = { b -> noTor(b) },
            clientVersion = BuildConfig.VERSION_CODE.toLong(),
            pqUrl = if (pqAuthClient != null) PQ_RELAY_URL else null,
            pqHttpClient = pqAuthClient,
            pqAnonClientConfig = { b ->
                noTor(b)
                com.fcyber.chat.core.net.PqTls.apply(b, pqPin)
            },
            pqEnabled = { PqTunnelGate.enabled },
            // Audit 16 (2026-12-28): the latest certificate even if EXPIRED, kept on disk across restarts --
            // the relay now accepts an expired one as proof that we held our uuid first (see OwnCertStore).
            senderCert = { cert?.serialized ?: runCatching { stores.ownCert.get() }.getOrNull() },
        )
    }

    /** Real-time disappearing-message state (feature:messaging A9) -- opened messages live only here, in memory. */
    val disappear = Disappear(RealClock)

    @Volatile private var cert: SenderCertificate? = null

    /** Fires after [autoAddContactFrom] saves a new contact (with its uuid), so the UI can refresh its contact list and check for a display-name collision without polling. */
    var onContactAdded: (uuid: String) -> Unit = {}

    /**
     * Fires ONLY for a real incoming message (not for sending, opening, expiring, or wiping one).
     * `ChatForegroundService` uses this alone to decide when to post the content-free
     * "tienes un mensaje nuevo" notification, so it never fires for the owner's own actions.
     */
    var onIncomingMessage: (peerUuid: String) -> Unit = {}

    /** Fires after a signed roster record is received and saved (B.7 step 6), so the UI can show the new/updated group. */
    var onGroupsChanged: () -> Unit = {}

    /**
     * Fires when a voice-call signalling record arrives from [senderUuid] (an offer/answer/ICE/hangup/
     * busy, [CallWire]). The call layer (`CallManager`, wired in `MainActivity`) drives WebRTC from it.
     * Delivered on a background coroutine, same as [onIncomingMessage]; the handler must hop to its own
     * thread as needed. First version: a live call only works with the app open on both sides.
     */
    var onCallSignal: (senderUuid: String, signal: CallWire.CallSignal) -> Unit = { _, _ -> }

    /**
     * Real bug found 2026-11-10: libsignal's session state for a contact is one record that each
     * encrypt/decrypt loads, advances and writes back, so concurrent calls corrupted it. Incoming
     * messages are handled strictly one at a time, in arrival order ([deliveries]), and every
     * libsignal call that touches session or prekey state holds [cryptoLock].
     */
    private val cryptoLock = Any()
    private val deliveries = Channel<Triple<ByteArray, ByteArray, Long>>(Channel.UNLIMITED)
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * `Disappear` keeps every message's bytes as opaque -- this remembers WHICH mids are photos or
     * voice notes, purely so the UI knows to decode-as-Bitmap/play-as-audio instead of UTF-8.
     */
    private val imageMids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val voiceMids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun isImage(mid: String): Boolean = imageMids.contains(mid)
    fun isVoice(mid: String): Boolean = voiceMids.contains(mid)
    // Owner 2026-12-02: documents and short videos.
    private val fileMids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val videoMids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun isFile(mid: String): Boolean = fileMids.contains(mid)
    fun isVideo(mid: String): Boolean = videoMids.contains(mid)

    /** A group voice-call record from a verified member of that group (owner 2026-12-02). */
    var onGroupCallSignal: (senderUuid: String, signal: com.fcyber.chat.core.wire.GroupCallWire.Signal) -> Unit = { _, _ -> }

    /** The other members of a group we are in (for group calls). */
    fun groupMembersExceptMe(groupId: ByteArray): List<String> = stores.groups.members(groupId).map { it.uuid }.filter { it != uuid }

    /**
     * Sends a group-call record to one member over our E2EE 1:1 channel with them -- their pinned keys
     * if they are a contact, otherwise the keys the admin signed for them (group v2).
     */
    suspend fun sendGroupCallSignal(toUuid: String, record: ByteArray, groupId: ByteArray) {
        val contact = stores.contacts.get(toUuid)?.takeIf { it.isContact }
        if (contact != null) { sendKind(toUuid, InnerWire.Meta.Kind.TEXT, record, null); return }
        val m = stores.groups.members(groupId).firstOrNull { it.uuid == toUuid && it.ik != null } ?: return
        ensureSessionWithMember(m)
        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val meta = InnerWire.Meta(mid = mid, kind = InnerWire.Meta.Kind.TEXT, lang = InnerWire.Lang.ES, sent = System.currentTimeMillis(), qmid = null, tl = record.size, ql = 0)
        val padded = InnerWire.pad(InnerWire.encodeInner(meta, record, null))
        val cert = ensureCert()
        val sealed = synchronized(cryptoLock) { seal(stores, uuid, toUuid, cert, padded) }
        padded.fill(0)
        val blob = pqWrap(toUuid, m.ik, null, m.pqikHash, sealed)
        deliver(sha256(m.ik!!), ByteArray(16).also { SecureRandom().nextBytes(it) }, blob)
    }

    /** True if [sender] is on [groupId]'s roster and, for a keyed roster, writes with the key the admin signed. */
    private fun isVerifiedMember(groupId: ByteArray, sender: String): Boolean {
        val m = stores.groups.members(groupId).firstOrNull { it.uuid == sender } ?: return false
        val signedIk = m.ik ?: return true
        val seen = stores.identity.getIdentity(addressOf(sender))?.publicKey?.serialize() ?: return false
        return seen.contentEquals(signedIk)
    }

    /** Fires when a contact's security key changed (owner 2026-12-02), so the UI can warn. */
    var onKeyChanged: (uuid: String) -> Unit = {}

    /**
     * Strict PQ mode dropped a message from a contact because it arrived without a verified envelope. The
     * message is gone (acked, never shown), so the owner is told, at most once every 5 minutes, that a contact
     * is sending with an app that cannot wrap yet. Carries no name or content.
     */
    var onStrictReject: () -> Unit = {}
    @Volatile private var lastStrictRejectMs = 0L

    /** Wakes [housekeepingLoop] at once (new connection, or a send that has to be retried). */
    private val housekeepingNudge = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    init {
        restoreUnopened()
        relay.onDeliver = { mid, body, ageMin -> deliveries.trySend(Triple(mid, body, ageMin)) }
        bgScope.launch {
            for ((mid, body, ageMin) in deliveries) {
                // Only ack when handleDelivery says the message is genuinely done with (stored, or
                // permanently undecryptable). Anything else stays queued on the relay and comes
                // back on the next `listen`.
                val handled = try {
                    handleDelivery(body, ageMin)
                } catch (_: Throwable) {
                    false
                }
                if (handled) {
                    try {
                        relay.ack(mid)
                    } catch (_: Exception) {
                    }
                }
            }
        }
        relay.onReadyInternal = { housekeepingNudge.trySend(Unit) }
        bgScope.launch { housekeepingLoop() }
    }

    // ---- own bundle ---------------------------------------------------------------------------

    private val bundleMutex = Mutex()
    @Volatile private var published: HybridBundle? = null
    @Volatile private var publishedGeneration = -1L

    /**
     * Returns the current published bundle, (re)publishing it when this is a new relay connection
     * or it is due for re-signing. Same keys every time until the weekly rotation, so a QR shared
     * earlier keeps working and a first message in flight is never orphaned.
     */
    suspend fun ensureBundlePublished(): HybridBundle = bundleMutex.withLock {
        val now = System.currentTimeMillis()
        val gen = relay.readyGeneration
        val cur = published
        if (cur != null && gen == publishedGeneration && now - cur.fields.iat < BUNDLE_RESIGN_AFTER_MS) return cur
        val bundle = synchronized(cryptoLock) { currentStaticBundle(now) }
        val reply = relay.putBundle(BundleWire.serializeBundle(bundle))
        if (reply !is ServerFrame.Ok) throw ChatError("bundle_publish_failed")
        published = bundle
        publishedGeneration = gen
        bundle
    }

    private fun currentStaticBundle(now: Long): HybridBundle {
        val signedAll = stores.signed.loadSignedPreKeys()
        val kyberAll = stores.kyber.loadKyberPreKeys()
        val lastResorts = kyberAll.filter { stores.kyber.isLastResort(it.id) }
        var spk: SignedPreKeyRecord? = signedAll.maxByOrNull { it.id }
        var lr: KyberPreKeyRecord? = lastResorts.maxByOrNull { it.id }

        // First run of this version (an older install only has the single id-1 keys, none marked
        // last-resort), a brand-new install, or the weekly rotation: make a fresh pair.
        if (spk == null || lr == null || now - minOf(spk.timestamp, lr.timestamp) >= PREKEY_ROTATE_MS) {
            val idPriv = identity.classical.privateKey
            val spkId = (signedAll.maxOfOrNull { it.id } ?: 0) + 1
            val spkKeys = ECKeyPair.generate()
            spk = SignedPreKeyRecord(spkId, now, spkKeys, idPriv.calculateSignature(spkKeys.publicKey.serialize()))
            stores.storeSignedPreKey(spkId, spk)
            val lrId = (kyberAll.maxOfOrNull { it.id } ?: 0) + 1
            val kemKeys = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
            lr = KyberPreKeyRecord(lrId, now, kemKeys, idPriv.calculateSignature(kemKeys.publicKey.serialize()))
            stores.storeKyberPreKey(lrId, lr)
            stores.kyber.markLastResort(lrId)
        }

        // Retire replaced keys once nothing can still be in flight for them (the relay keeps a
        // message at most 1h; the grace period is far longer). Also clears the old builds' id-1
        // one-time ML-KEM key the same way.
        val retireBefore = now - PREKEY_ROTATE_MS - PREKEY_GRACE_MS
        for (r in signedAll) if (r.id != spk.id && r.timestamp <= retireBefore) stores.signed.remove(r.id)
        for (r in kyberAll) if (r.id != lr.id && r.timestamp <= retireBefore) stores.kyber.remove(r.id)

        val parts = PrekeyParts(
            pkId = 0L, pk = ByteArray(0),
            spkId = spk.id.toLong(), spk = spk.keyPair.publicKey.serialize(), spkSig = spk.signature,
            kpkId = lr.id.toLong(), kpk = lr.keyPair.publicKey.serialize(), kpkSig = lr.signature,
        )
        return signHybridBundle(identity, parts, reg = registrationId.toLong(), uuid = uuid, now = now, ttlMs = BUNDLE_TTL_MS)
    }

    // ---- TURN for calls (owner 2026-12-01) ----------------------------------------------------

    /** Short-lived credentials for our own TURN relay, fetched over the authenticated Tor connection. */
    class TurnCreds(val urls: List<String>, val user: String, val pass: String, val expiresAtMs: Long)

    @Volatile private var turnCreds: TurnCreds? = null

    /** Valid credentials with at least 10 minutes left, or null (the call layer then refuses to call). */
    fun currentTurn(): TurnCreds? = turnCreds?.takeIf { it.expiresAtMs - System.currentTimeMillis() > 10 * 60_000L }

    private suspend fun refreshTurnIfDue() {
        val c = turnCreds
        if (c != null && c.expiresAtMs - System.currentTimeMillis() > 60 * 60_000L) return
        val f = relay.requestTurn() as? ServerFrame.Turn ?: return
        val urls = f.urls.split(',').map { it.trim() }.filter { turnUrlAllowed(it) }
        if (urls.isNotEmpty()) turnCreds = TurnCreds(urls, f.user, f.pass, System.currentTimeMillis() + f.ttl * 1000L)
    }

    // ---- invitation passes ("Cambiar mi link", owner 2026-12-01) -------------------------------

    private val inviteLock = Any()

    /** Fires when a stranger used one of our passes, so the UI can show a fresh link/QR. */
    var onInviteUsed: () -> Unit = {}

    /** Our current invitation pass (single-use, expires in 7 days), creating one when none is live. */
    fun currentInvite(): ByteArray = synchronized(inviteLock) {
        val now = System.currentTimeMillis()
        stores.invites.current(now) ?: ByteArray(InviteStore.SECRET_LEN).also {
            SecureRandom().nextBytes(it)
            stores.invites.create(it, now)
        }
    }

    // ---- message requests ("Solicitudes de mensaje", owner 2026-12-02) ------------------------

    /** Fires when a request arrives or is resolved, so the UI can refresh the count/list. */
    var onRequestsChanged: () -> Unit = {}

    fun messageRequests(): List<MessageRequestStore.Request> = stores.requests.all(System.currentTimeMillis())

    /**
     * Accepts a request: the sender becomes a real contact exactly as if they had used a live pass
     * (bundle fetched and checked against the identity pinned when their message was decrypted), and
     * our own name goes back to them. Anything they sent BEFORE being accepted was dropped, so they
     * have to write again. Returns false if it could not be done right now (no connection) -- the
     * request stays, try again.
     */
    suspend fun acceptRequest(peer: String): Boolean {
        val req = stores.requests.get(peer) ?: return false
        if (stores.contacts.get(peer)?.isContact != true) {
            autoAddContactFrom(peer) ?: return false
        }
        req.alias?.let { stores.contacts.setAlias(peer, it) }
        stores.requests.remove(peer)
        onContactAdded(peer)
        onRequestsChanged()
        sendIntro(peer)
        return true
    }

    /** Rejects a request: forgotten, and the crypto session with that sender is dropped. They may ask again. */
    fun rejectRequest(peer: String) {
        stores.requests.remove(peer)
        if (stores.contacts.get(peer)?.isContact != true) {
            synchronized(cryptoLock) { stores.session.deleteAllSessions(peer) }
        }
        onRequestsChanged()
    }

    /** Rejects and blocks: nothing from that sender is ever shown again (see [blockPeer]). */
    fun blockRequest(peer: String) {
        stores.requests.remove(peer)
        blockPeer(peer)
        onRequestsChanged()
    }

    /** "Cambiar mi link": every link/QR handed out so far stops letting strangers in. Contacts are untouched. */
    fun changeLink() = synchronized(inviteLock) {
        stores.invites.revokeAll()
        stores.invites.prune(System.currentTimeMillis())
    }

    // ---- contacts -----------------------------------------------------------------------------

    /**
     * Scanning a QR only gives us the other person's `inbox` id and the hashes to check against
     * (docs/WIRE_SPEC.md W8) -- the actual bundle is fetched fresh from the server, checked
     * against the QR's identity key + PQ key hash, then cryptographically verified before anything
     * is trusted or saved.
     *
     * The QR's whole-bundle hash (`bh`) is deliberately NOT required to match any more: the bundle
     * is re-signed every 12h with new dates, which changes that hash, so a QR shared yesterday
     * would be refused today. Nothing is lost by it -- the bundle must still be signed by BOTH
     * identity keys the QR pins (classical key directly, ML-DSA key by hash).
     */
    suspend fun addContactFromQr(qrText: String): AddContactResult {
        val payload = QrWire.parseQr(qrText) ?: return AddContactResult.Error("bad_qr")
        val frame = try {
            relay.getBundle(payload.inbox)
        } catch (_: Exception) {
            // Never surface a raw exception's text (a long technical string) to the UI.
            return AddContactResult.Error("network_error")
        }
        val bundleBytes = (frame as? ServerFrame.Bundle)?.bundle
            ?: return AddContactResult.Error((frame as? ServerFrame.Error)?.reason ?: "not_found")
        val bundle: HybridBundle = BundleWire.parseBundle(bundleBytes) ?: return AddContactResult.Error("bad_bundle")
        QrWire.checkBundleAgainstQr(payload, bundle)?.takeIf { it != "qr_hash_mismatch" }?.let { return AddContactResult.Error(it) }

        val existing = stores.contacts.get(bundle.fields.uuid)
        val pinned = existing?.pinnedIk?.let { Pinned(it, existing.pinnedPqik!!, existing.lastIat) }
        val verify = verifyHybridBundle(bundle, pinned)
        if (verify !is VerifyResult.Ok) return AddContactResult.Error((verify as VerifyResult.Fail).reason)

        // Audit 2026-11-12: pin the scanned key for libsignal itself, not just in `contacts`.
        // Without this, between scanning and the first real message, anyone could send a message
        // claiming this contact's id with their OWN key and libsignal would accept it (trust on
        // first use) -- shown under this contact's name. Now that is an untrusted-identity error.
        synchronized(cryptoLock) {
            val address = addressOf(bundle.fields.uuid)
            val known = stores.identity.getIdentity(address)
            if (known != null && !known.serialize().contentEquals(bundle.fields.ik)) return AddContactResult.Error("identity_mismatch")
            stores.identity.pin(address, IdentityKey(bundle.fields.ik))
        }

        stores.contacts.upsert(
            Contact(
                uuid = bundle.fields.uuid,
                alias = payload.alias,
                pinnedIk = bundle.fields.ik,
                pinnedPqik = bundle.fields.pqik,
                lastIat = bundle.fields.iat,
                isContact = true,
            ),
        )
        // The link's pass must reach its owner, or their phone will not accept us (owner 2026-12-01).
        // Kept on disk until the intro carrying it is queued; any message we send them first sends it.
        payload.cs?.let { stores.invites.putPendingIntro(bundle.fields.uuid, it) }
        // Tell them our name so WE don't show up on their phone as a raw uuid (the asymmetry the
        // owner hit 2026-11-29: they learn us only when we first reach them). Fire-and-forget.
        bgScope.launch { runCatching { sendIntro(bundle.fields.uuid) } }
        return AddContactResult.Ok(bundle.fields.uuid, payload.alias)
    }

    private val certMutex = Mutex()

    /** The 24h sender certificate, renewed [CERT_RENEW_MARGIN_MS] before it runs out. */
    private suspend fun ensureCert(): SenderCertificate = certMutex.withLock {
        cert?.let { if (it.expiration - System.currentTimeMillis() > CERT_RENEW_MARGIN_MS) return it }
        val frame = try {
            relay.requestCert()
        } catch (_: Exception) {
            throw ChatError("network_error")
        }
        val bytes = (frame as? ServerFrame.Cert)?.cert ?: throw ChatError("cert_failed")
        SenderCertificate(bytes).also {
            cert = it
            runCatching { stores.ownCert.put(bytes) } // audit 16: proof of our uuid after a relay restart
        }
    }

    /** Establishes a real libsignal session with [contact] if one doesn't already exist, fetching and verifying their CURRENT bundle fresh. */
    // ---- post-quantum envelope around sealed sender (owner 2026-12-11) -------------------------
    //
    // Receiving: ALWAYS accepted (a blob starting with 0xCE is opened with our own ML-KEM key, then
    // handled exactly like a plain sealed blob). Sending: only when [PqEnvelopeGate.enabled], which
    // the signed update manifest turns on once `min_version` forces every phone to an app that can
    // open envelopes. Any problem on the way (no bundle, timeout, bad key) just sends the plain
    // sealed blob as before, so this can never stop a message from going out.

    private class EnvKey(val id: Long, val pub: ByteArray, val atMs: Long)
    private val envKeys = java.util.concurrent.ConcurrentHashMap<String, EnvKey>()

    /** [pqik] (contact) or [pqikHash] (group member keyed by the admin) pins the peer's ML-DSA key; the ML-KEM key comes from their fresh signed bundle. */
    private suspend fun pqWrap(toUuid: String, ik: ByteArray?, pqik: ByteArray?, pqikHash: ByteArray?, sealed: ByteArray): ByteArray {
        val strict = PqEnvelopeGate.enforce
        if (!PqEnvelopeGate.enabled && !strict) return sealed
        // strict mode never sends a plain blob: no key material or no envelope key means "not now" (the caller retries)
        if (ik == null || (pqik == null && pqikHash == null)) { if (strict) throw ChatError("pq_no_peer_keys") else return sealed }
        val now = System.currentTimeMillis()
        var key = envKeys[toUuid]?.takeIf { now - it.atMs < ENV_KEY_TTL_MS }
        if (key == null) {
            key = try {
                // strict mode waits longer: a plain fallback is not allowed, and a bundle fetch over Tor can take several seconds
                withTimeoutOrNull(if (strict) 20_000L else 4_000L) {
                    val frame = relay.getBundle(sha256(ik))
                    val b = (frame as? ServerFrame.Bundle)?.bundle?.let { BundleWire.parseBundle(it) } ?: return@withTimeoutOrNull null
                    if (b.fields.uuid != toUuid || !b.fields.ik.contentEquals(ik)) return@withTimeoutOrNull null
                    if (pqik == null && !sha256(b.fields.pqik).contentEquals(pqikHash!!)) return@withTimeoutOrNull null
                    if (verifyHybridBundle(b, Pinned(ik, pqik ?: b.fields.pqik, null)) !is VerifyResult.Ok) return@withTimeoutOrNull null
                    EnvKey(b.fields.kpkId, b.fields.kpk, now)
                }
            } catch (_: Exception) {
                null
            }
            if (key != null) envKeys[toUuid] = key
        }
        // version 2: the envelope also proves WHO sent it with our ML-DSA-65 key (it signs the envelope, never the message)
        val wrapped = if (key != null) SealedEnvelope.wrap(sealed, key.pub, key.id, SealedEnvelope.Auth(uuid, toUuid, identity.pq.secretKey)) else null
        if (wrapped == null && strict) throw ChatError(if (key == null) "pq_peer_key_unavailable" else "pq_wrap_failed")
        return wrapped ?: sealed
    }

    /** Opens a received envelope with the ML-KEM key it names; null if we no longer hold that key or it does not authenticate. */
    private fun openPqEnvelope(envelope: ByteArray): SealedEnvelope.Opened? {
        val id = SealedEnvelope.keyId(envelope) ?: return null
        val rec = try { stores.kyber.loadKyberPreKey(id.toInt()) } catch (_: Exception) { return null }
        return SealedEnvelope.open(envelope, rec.keyPair.secretKey.serialize(), uuid)
    }

    private suspend fun ensureSessionWith(contact: Contact) {
        val remote = addressOf(contact.uuid)
        if (stores.containsSession(remote)) return
        val pinnedIk = contact.pinnedIk ?: throw ChatError("no_pinned_identity")
        val pinnedPqik = contact.pinnedPqik ?: throw ChatError("no_pinned_identity")
        val frame = try {
            relay.getBundle(sha256(pinnedIk))
        } catch (_: Exception) {
            throw ChatError("network_error")
        }
        val bundleBytes = (frame as? ServerFrame.Bundle)?.bundle ?: throw ChatError((frame as? ServerFrame.Error)?.reason ?: "bundle_unavailable")
        val bundle = BundleWire.parseBundle(bundleBytes) ?: throw ChatError("bad_bundle")
        val pinned = Pinned(pinnedIk, pinnedPqik, contact.lastIat)
        val v = verifyHybridBundle(bundle, pinned)
        if (v !is VerifyResult.Ok) throw ChatError("hybrid_verify_failed:" + (v as VerifyResult.Fail).reason)
        synchronized(cryptoLock) {
            // re-checked under the lock: a second send to the same new contact that raced past
            // the early return above must not replace the session the first one just created
            if (!stores.containsSession(remote)) startSession(stores, addressOf(uuid), bundle, pinned)
        }
        stores.contacts.recordSeenIat(contact.uuid, bundle.fields.iat)
    }

    // ---- sending ------------------------------------------------------------------------------

    private suspend fun sendKind(toUuid: String, kind: InnerWire.Meta.Kind, body: ByteArray, quote: ByteArray?, lowPriority: Boolean = false): String {
        // A pass still owed to this contact goes out FIRST (same destination queue, FIFO), so their
        // phone has accepted us before our first real message arrives.
        if (stores.invites.pendingIntro(toUuid) != null) sendIntro(toUuid)
        // Transfer (owner 2026-12-28): a contact that has not confirmed our move yet gets the signed
        // notice first (same queue, FIFO), or it would drop this message from an unknown uuid.
        sendMoveNoticesIfPending(toUuid)
        return sendKindRaw(toUuid, kind, body, quote, lowPriority)
    }

    private val introMutex = Mutex()

    private suspend fun sendKindRaw(toUuid: String, kind: InnerWire.Meta.Kind, body: ByteArray, quote: ByteArray?, lowPriority: Boolean = false): String {
        val contact = stores.contacts.get(toUuid)?.takeIf { it.isContact } ?: throw ChatError("unknown_contact")
        return sendKindToContact(contact, kind, body, quote, lowPriority)
    }

    /** [sendKindRaw] for a [contact] given directly (the transfer's other phone is not a stored contact). */
    private suspend fun sendKindToContact(contact: Contact, kind: InnerWire.Meta.Kind, body: ByteArray, quote: ByteArray?, lowPriority: Boolean = false): String {
        val toUuid = contact.uuid
        ensureSessionWith(contact)
        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val qmid = if (quote != null) ByteArray(16).also { SecureRandom().nextBytes(it) } else null
        val meta = InnerWire.Meta(
            mid = mid, kind = kind, lang = InnerWire.Lang.ES,
            sent = System.currentTimeMillis(), qmid = qmid, tl = body.size, ql = quote?.size ?: 0,
        )
        val padded = InnerWire.pad(InnerWire.encodeInner(meta, body, quote))
        val cert = ensureCert()
        val sealed = synchronized(cryptoLock) { seal(stores, uuid, toUuid, cert, padded) }
        padded.fill(0)
        val blob = pqWrap(toUuid, contact.pinnedIk, contact.pinnedPqik, null, sealed)
        val wireMid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        deliver(sha256(contact.pinnedIk!!), wireMid, blob, lowPriority)
        return b64u(mid)
    }

    /**
     * Group send = client-side fan-out over the existing 1:1 sessions (PRODUCTION_PLAN B.7): the
     * one inner frame -- same `mid`, same `sent`, carrying the group envelope `g:{id,epoch}` -- is
     * sealed-sender encrypted separately to every current member (except us) and delivered as an
     * ordinary relay message. One logical message, one `mid`, N ciphertexts.
     *
     * The roster read here was admin-signed and verified before it was stored ([GroupStore.save]
     * is only reached after `verifyRoster`), and the epoch comes from that stored roster, so the
     * receiver can drop any copy whose sender/epoch is not in the member list it also holds
     * (receive-side validation is a later step). Each recipient is independent: [deliver] queues
     * every copy in the on-disk outbox first (so an offline member is retried, never lost), and a
     * single member that can't be prepared (unknown/unverified) is skipped without aborting the
     * rest. Only an all-members failure surfaces an error.
     */
    private suspend fun sendGroupKind(groupId: ByteArray, kind: InnerWire.Meta.Kind, body: ByteArray, quote: ByteArray?, showOwnCopy: Boolean = true): String {
        val group = upgradeRosterIfNeeded(stores.groups.get(groupId) ?: throw ChatError("unknown_group"))
        val memberRows = stores.groups.members(groupId).associateBy { it.uuid }
        val recipients = memberRows.keys.filter { it != uuid }
        if (recipients.isEmpty()) throw ChatError("empty_group")
        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val qmid = if (quote != null) ByteArray(16).also { SecureRandom().nextBytes(it) } else null
        val meta = InnerWire.Meta(
            mid = mid, kind = kind, lang = InnerWire.Lang.ES,
            sent = System.currentTimeMillis(), qmid = qmid, tl = body.size, ql = quote?.size ?: 0,
            group = InnerWire.GroupRef(id = groupId, epoch = group.epoch),
        )
        val padded = InnerWire.pad(InnerWire.encodeInner(meta, body, quote))
        try {
            val cert = ensureCert()
            var failures = 0
            var lastErr: ChatError? = null
            for (r in recipients) {
                try {
                    // A contact: its own pinned keys. Not a contact (group v2): the keys the admin signed.
                    val contact = stores.contacts.get(r)?.takeIf { it.isContact }
                    val inboxIk: ByteArray
                    var peerPqik: ByteArray? = null
                    var peerPqikHash: ByteArray? = null
                    if (contact != null) {
                        sendMoveNoticesIfPending(r)
                        ensureSessionWith(contact)
                        inboxIk = contact.pinnedIk!!
                        peerPqik = contact.pinnedPqik
                    } else {
                        val m = memberRows[r] ?: throw ChatError("unknown_contact")
                        ensureSessionWithMember(m)
                        inboxIk = m.ik!!
                        peerPqikHash = m.pqikHash
                    }
                    val sealed = synchronized(cryptoLock) { seal(stores, uuid, r, cert, padded) }
                    val blob = pqWrap(r, inboxIk, peerPqik, peerPqikHash, sealed)
                    val wireMid = ByteArray(16).also { SecureRandom().nextBytes(it) }
                    deliver(sha256(inboxIk), wireMid, blob)
                } catch (e: Exception) {
                    failures++
                    lastErr = e as? ChatError ?: ChatError("group_member_failed")
                }
            }
            if (failures == recipients.size) throw lastErr ?: ChatError("group_send_failed")
        } finally {
            padded.fill(0)
        }
        // Our own copy, shown in the group thread (step 5). Reached only if at least one member was
        // sent to (an all-members failure threw above) -- same place sendText adds its 1:1 copy.
        val midB64 = b64u(mid)
        if (showOwnCopy) disappear.addOutgoing(groupThreadKey(groupId), midB64, body, quote)
        return midB64
    }

    /** Sends real text to a group via fan-out (B.7). Returns the one logical message id. */
    suspend fun sendGroupText(groupId: ByteArray, text: ByteArray, quote: ByteArray? = null): String =
        sendGroupKind(groupId, InnerWire.Meta.Kind.TEXT, text, quote)

    /**
     * Sends a view-once photo to a group via fan-out (same owner rule as the 1:1 [sendImage]:
     * photos are always view-once). [imageBytes] must already be compressed under the wire cap.
     * The receive side already handles a group IMAGE (handleDelivery routes any kind under the
     * group thread); this is the missing send half. Registers the own copy as an image so this
     * phone shows it as a sent photo, not text.
     */
    suspend fun sendGroupImage(groupId: ByteArray, imageBytes: ByteArray): String {
        if (imageBytes.size > InnerWire.MAX_IMAGE_BYTES) throw ChatError("image_too_big")
        val mid = sendGroupKind(groupId, InnerWire.Meta.Kind.IMAGE, imageBytes, null)
        imageMids.add(mid)
        return mid
    }

    /** Sends a listen-once voice note to a group via fan-out (same owner rule as the 1:1 [sendVoice]). */
    suspend fun sendGroupVoice(groupId: ByteArray, voiceBytes: ByteArray): String {
        if (voiceBytes.size > InnerWire.MAX_VOICE_BYTES) throw ChatError("voice_too_big")
        val mid = sendGroupKind(groupId, InnerWire.Meta.Kind.VOICE, voiceBytes, null)
        voiceMids.add(mid)
        return mid
    }

    /**
     * Creates a group with this user as admin (B.7 step 5): a random 16-byte id, the epoch-1 roster
     * (self + [memberUuids], de-duplicated), signed with this user's own hybrid identity, saved
     * locally. Returns the new group id. NOTE: getting this signed roster to the OTHER members (so
     * their receive-side validation accepts the group's messages) is a separate step -- until then
     * only this creator holds the roster, so only the creator's own sent copies are visible.
     * Not suspend: the caller already dispatches store/crypto work to Dispatchers.IO.
     */
    fun createGroup(name: String, memberUuids: List<String>): ByteArray {
        val name = com.fcyber.chat.core.wire.Primitives.cleanGroupName(name).ifEmpty { throw ChatError("empty_group_name") } // audit 22
        val groupId = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val epoch = 1L
        val allUuids = (listOf(uuid) + memberUuids).distinct() // the admin is always a member too
        val members = withMemberKeys(allUuids.map { GroupMember(it, epoch) })
        val sig = signRoster(identity, groupId, name, uuid, epoch, members.map { it.toWire() })
        val group = Group(
            groupId = groupId, name = name, createdBy = uuid, adminUuid = uuid, epoch = epoch,
            adminSigC = sig.sigC, adminSigPq = sig.sigPQ, createdAt = System.currentTimeMillis(),
        )
        stores.groups.save(group, members)
        return groupId
    }

    /**
     * Distributes the stored signed roster of [groupId] to every other member (B.7 step 6), so their
     * receive-side validation stops dropping the group's messages as "unknown group". The record is
     * sent as an app-level control message (an ordinary 1:1 TEXT whose body IS the roster record,
     * recognised by its magic and never shown as chat) over each member's own 1:1 session. Best
     * effort per member: [deliver] already queues each sealed copy to the on-disk outbox first, so an
     * offline member is retried, not lost. Does nothing if the group is unknown locally.
     */
    suspend fun announceRoster(groupId: ByteArray) {
        val group = stores.groups.get(groupId) ?: return
        fanOutRoster(group, stores.groups.members(groupId), extraRecipients = emptyList())
    }

    /**
     * Serialises [group]'s signed roster once and fans it out as an app-level control message to
     * every member (minus self) plus [extraRecipients]. [extraRecipients] is how a REMOVAL reaches
     * the people just dropped: the new signed roster that no longer lists them is their cue to delete
     * the group locally (see [handleRosterRecord]). Best effort per recipient -- [deliver] queues each
     * sealed copy to the on-disk outbox first, so someone offline is retried, not lost.
     */
    private suspend fun fanOutRoster(group: Group, members: List<GroupMember>, extraRecipients: List<String>) {
        val gwMembers = members.map { it.toWire() }
        val record = GroupWire.encodeRosterRecord(
            group.groupId, group.name, group.adminUuid, group.epoch, gwMembers, group.adminSigC, group.adminSigPq,
        )
        val recipients = (members.map { it.uuid } + extraRecipients).distinct().filter { it != uuid }
        for (r in recipients) {
            try {
                sendKind(r, InnerWire.Meta.Kind.TEXT, record, null) // sendKind does not mutate the body, so the record is reused
            } catch (_: Exception) {
                // Unreachable right now -> retried by the outbox; a non-contact is skipped.
            }
        }
    }

    /**
     * Re-signs [group]'s roster at [newEpoch] over exactly [members] (this user signs as admin) and
     * writes the whole group+roster atomically. Returns the updated [Group]. Shared by add/remove.
     */
    private fun resignRosterAtEpoch(group: Group, members: List<GroupMember>, newEpoch: Long, name: String = group.name): Group {
        val keyed = withMemberKeys(members)
        val sig = signRoster(identity, group.groupId, name, uuid, newEpoch, keyed.map { it.toWire() })
        val updated = Group(
            groupId = group.groupId, name = name, createdBy = group.createdBy, adminUuid = uuid,
            epoch = newEpoch, adminSigC = sig.sigC, adminSigPq = sig.sigPQ, createdAt = group.createdAt,
        )
        stores.groups.save(updated, keyed)
        return updated
    }

    // ---- group v2: every member's keys under the admin's signature (owner 2026-12-02) ----------

    private fun GroupMember.toWire() =
        if (ik != null && pqikHash != null) GroupWire.Member(uuid, joinedEpoch, ik, pqikHash, alias.orEmpty())
        else GroupWire.Member(uuid, joinedEpoch)

    /** A name that fits the signed roster (W1 alias), or "" -- never blocks signing. */
    private fun rosterAlias(a: String?): String {
        val n = normalizeAlias(a.orEmpty()).take(32).trim()
        return if (n.isNotEmpty() && isValidAlias(n)) n else ""
    }

    /**
     * Owner 2026-12-02: a member's name in the group is FROZEN at the moment they joined -- the name
     * they had when the admin added them. Changing it later in their own app does not change it here
     * (someone could rename themselves to pass as another member). It only changes if they leave or
     * are removed and the admin adds them again. So an existing member's stored name always wins.
     *
     * Fills each member's identity key, ML-DSA key hash and self-chosen name (admin side): ourselves
     * from our own identity, a contact from the keys pinned when we added them, anyone else from the
     * keys an earlier signed roster already gave us. If ANY member's keys are unknown the roster stays
     * v1 (no keys at all) -- the old behaviour, never a half-keyed roster.
     */
    private fun withMemberKeys(members: List<GroupMember>): List<GroupMember> {
        val myAlias = ProfileStore(stores.db).get()?.ownAlias
        val out = members.map { m ->
            if (m.uuid == uuid) {
                GroupMember(m.uuid, m.joinedEpoch, identity.classical.publicKey.serialize(), sha256(identity.pq.publicKey), rosterAlias(m.alias ?: myAlias))
            } else {
                val c = stores.contacts.get(m.uuid)
                if (c?.pinnedIk != null && c.pinnedPqik != null) {
                    GroupMember(m.uuid, m.joinedEpoch, c.pinnedIk, sha256(c.pinnedPqik!!), rosterAlias(m.alias ?: c.alias))
                } else if (m.ik != null && m.pqikHash != null) {
                    GroupMember(m.uuid, m.joinedEpoch, m.ik, m.pqikHash, rosterAlias(m.alias))
                } else {
                    GroupMember(m.uuid, m.joinedEpoch)
                }
            }
        }
        return if (out.all { it.ik != null && it.pqikHash != null }) out else members.map { GroupMember(it.uuid, it.joinedEpoch) }
    }

    /**
     * Admin only: an old (v1, no keys) roster is re-signed once as v2 at the next epoch and re-announced,
     * so members who are not each other's contacts can start reaching each other. Returns the group to use.
     */
    private suspend fun upgradeRosterIfNeeded(group: Group): Group {
        if (group.adminUuid != uuid) return group
        val members = stores.groups.members(group.groupId)
        if (members.all { it.ik != null && it.pqikHash != null }) return group
        val keyed = withMemberKeys(members)
        if (keyed.any { it.ik == null }) return group // someone's keys are unknown: stay v1
        val updated = resignRosterAtEpoch(group, members, group.epoch + 1)
        fanOutRoster(updated, stores.groups.members(group.groupId), extraRecipients = emptyList())
        return updated
    }

    /**
     * A session with a group member who is NOT our contact (group v2): their current bundle is fetched
     * by the identity key the admin signed and accepted only if the key, the ML-DSA key hash and the
     * uuid all match that signed roster entry and both bundle signatures verify. They do not become a
     * contact -- they only share the group.
     */
    private suspend fun ensureSessionWithMember(m: GroupMember) {
        val remote = addressOf(m.uuid)
        if (stores.containsSession(remote)) return
        val ik = m.ik ?: throw ChatError("unknown_member_keys")
        val pqikHash = m.pqikHash ?: throw ChatError("unknown_member_keys")
        val frame = try {
            relay.getBundle(sha256(ik))
        } catch (_: Exception) {
            throw ChatError("network_error")
        }
        val bundleBytes = (frame as? ServerFrame.Bundle)?.bundle ?: throw ChatError("bundle_unavailable")
        val bundle = BundleWire.parseBundle(bundleBytes) ?: throw ChatError("bad_bundle")
        if (bundle.fields.uuid != m.uuid || !bundle.fields.ik.contentEquals(ik) || !sha256(bundle.fields.pqik).contentEquals(pqikHash)) {
            throw ChatError("member_key_mismatch")
        }
        val pinned = Pinned(ik, bundle.fields.pqik, 0L)
        val v = verifyHybridBundle(bundle, pinned)
        if (v !is VerifyResult.Ok) throw ChatError("hybrid_verify_failed:" + (v as VerifyResult.Fail).reason)
        synchronized(cryptoLock) {
            if (!stores.containsSession(remote)) startSession(stores, addressOf(uuid), bundle, pinned)
        }
    }

    /** Display name of a group member who may not be a contact (the name the admin signed), or null. */
    fun groupMemberAlias(memberUuid: String): String? = stores.groups.memberAlias(memberUuid)

    /** The name [memberUuid] has IN [groupId] (frozen at join, signed by the admin), or null for an old v1 roster. */
    fun groupMemberAlias(groupId: ByteArray, memberUuid: String): String? =
        stores.groups.members(groupId).firstOrNull { it.uuid == memberUuid }?.alias

    /**
     * Admin-only (B.7 step 6): adds [newUuids] to the group, bumps the epoch, re-signs the roster and
     * announces it to every member (the new ones included, so they bootstrap the group on receipt).
     * New members join AT the new epoch. Throws if this user is not the group's admin, if nothing new
     * would be added, or if it would exceed the member cap. The added uuids must already be 1:1
     * contacts (the roster is sealed to them over their own session); the UI only offers contacts.
     */
    suspend fun addMembers(groupId: ByteArray, newUuids: List<String>): Group {
        val group = stores.groups.get(groupId) ?: throw ChatError("unknown_group")
        if (group.adminUuid != uuid) throw ChatError("not_group_admin")
        val current = stores.groups.members(groupId)
        val have = current.map { it.uuid }.toHashSet()
        val newEpoch = group.epoch + 1
        val toAdd = newUuids.distinct().filter { it != uuid && it !in have }
        if (toAdd.isEmpty()) throw ChatError("no_new_members")
        if (current.size + toAdd.size > GroupWire.MAX_ROSTER_MEMBERS) throw ChatError("group_full")
        val members = current + toAdd.map { GroupMember(it, newEpoch) }
        val updated = resignRosterAtEpoch(group, members, newEpoch)
        fanOutRoster(updated, stores.groups.members(groupId), extraRecipients = emptyList())
        onGroupsChanged()
        return updated
    }

    /**
     * Admin-only (B.7 step 6): removes [removedUuids] from the group, bumps the epoch, re-signs the
     * roster and fans it out to the REMAINING members AND to the removed ones. Per-member fan-out has
     * no group key to rotate -- dropping them from the signed roster IS the revocation: at the new
     * epoch their own messages fail the receiver's roster check, and the roster that no longer lists
     * them makes their phone delete the group locally. The admin cannot remove self (no admin transfer
     * in Phase-1). Throws if this user is not the admin or no listed member was actually present.
     */
    suspend fun removeMembers(groupId: ByteArray, removedUuids: List<String>): Group {
        val group = stores.groups.get(groupId) ?: throw ChatError("unknown_group")
        if (group.adminUuid != uuid) throw ChatError("not_group_admin")
        val removeSet = removedUuids.toHashSet()
        if (uuid in removeSet) throw ChatError("admin_cannot_leave")
        val current = stores.groups.members(groupId)
        val removed = current.map { it.uuid }.filter { it in removeSet }
        if (removed.isEmpty()) throw ChatError("no_such_member")
        val remaining = current.filter { it.uuid !in removeSet }
        val newEpoch = group.epoch + 1
        val updated = resignRosterAtEpoch(group, remaining, newEpoch)
        fanOutRoster(updated, stores.groups.members(groupId), extraRecipients = removed)
        onGroupsChanged()
        return updated
    }

    /**
     * Admin-only (B.7 step 6): renames the group. The name is part of the admin-signed roster, so a
     * rename bumps the epoch, re-signs with the new name over the SAME members and re-announces it;
     * receivers accept it like any other newer roster (verifyRoster covers the name). A no-op if the
     * name is unchanged. Throws if this user is not the admin or the name is blank.
     */
    suspend fun renameGroup(groupId: ByteArray, newName: String): Group {
        val group = stores.groups.get(groupId) ?: throw ChatError("unknown_group")
        if (group.adminUuid != uuid) throw ChatError("not_group_admin")
        val trimmed = com.fcyber.chat.core.wire.Primitives.cleanGroupName(newName) // audit 22
        if (trimmed.isEmpty()) throw ChatError("empty_group_name")
        if (trimmed == group.name) return group
        val updated = resignRosterAtEpoch(group, stores.groups.members(groupId), group.epoch + 1, name = trimmed)
        fanOutRoster(updated, stores.groups.members(groupId), extraRecipients = emptyList())
        onGroupsChanged()
        return updated
    }

    /**
     * Admin-only: deletes the group for EVERYONE. Signs a roster at a new epoch that lists only the
     * admin and fans it out to every other member; each of them sees itself dropped from a newer
     * roster by the same admin and deletes the group locally (the exact "we were removed" path in
     * [handleRosterRecord]). Then the admin wipes it on this device. There is no group key to destroy
     * -- dropping members from the signed roster is the revocation. The admin's own local store is
     * never left in the admin-only state: we sign without saving, fan out, then delete. Throws if this
     * user is not the group's admin. A member who is offline gets the final roster from the outbox
     * retry; one who never comes back simply keeps a dead group locally (it can no longer reach anyone).
     */
    suspend fun deleteGroup(groupId: ByteArray) {
        val group = stores.groups.get(groupId) ?: throw ChatError("unknown_group")
        if (group.adminUuid != uuid) throw ChatError("not_group_admin")
        val others = stores.groups.members(groupId).map { it.uuid }.filter { it != uuid }
        val newEpoch = group.epoch + 1
        // Roster listing only the admin: everyone else is absent -> their phones delete locally.
        val adminOnly = withMemberKeys(listOf(GroupMember(uuid, group.epoch)))
        val gwMembers = adminOnly.map { it.toWire() }
        val sig = signRoster(identity, group.groupId, group.name, uuid, newEpoch, gwMembers)
        val revoked = Group(
            groupId = group.groupId, name = group.name, createdBy = group.createdBy, adminUuid = uuid,
            epoch = newEpoch, adminSigC = sig.sigC, adminSigPq = sig.sigPQ, createdAt = group.createdAt,
        )
        fanOutRoster(revoked, adminOnly, extraRecipients = others)
        // Wipe it on the admin's own device.
        stores.groups.delete(groupId)
        wipePeer(groupThreadKey(groupId)); stores.chatPrefs.remove(groupThreadKey(groupId))
        onGroupsChanged()
    }

    /**
     * Member-initiated leave (non-admin): a member cannot edit the admin-signed roster, so it asks the
     * admin to drop it -- it sends the admin a tiny [GroupWire.encodeLeaveRecord] control message (an
     * ordinary 1:1 TEXT, recognised before chat routing) and deletes the group locally. The admin's app
     * runs the ordinary remove on receipt (re-signs the roster without them and fans it out). We tombstone
     * the group ([GroupStore.markLeft]) so a stale or in-flight roster that still lists us cannot resurrect
     * it before the admin processes the leave; the tombstone clears when the admin's newer roster drops us
     * ([handleRosterRecord]). The admin cannot "leave" its own group -- it uses [deleteGroup]. If the admin
     * is offline the leave request is retried by the outbox; meanwhile the group is already gone for us.
     */
    suspend fun leaveGroup(groupId: ByteArray) {
        val group = stores.groups.get(groupId) ?: throw ChatError("unknown_group")
        if (group.adminUuid == uuid) throw ChatError("admin_cannot_leave")
        val record = GroupWire.encodeLeaveRecord(group.groupId)
        try {
            sendKind(group.adminUuid, InnerWire.Meta.Kind.TEXT, record, null)
        } catch (_: Exception) {
            // Admin unreachable right now -> retried by the outbox; we still leave locally below.
        }
        stores.groups.markLeft(groupId, group.epoch)
        stores.groups.delete(groupId)
        wipePeer(groupThreadKey(groupId)); stores.chatPrefs.remove(groupThreadKey(groupId))
        onGroupsChanged()
    }

    /** Sends real text (and an optional reply quote): hybrid double-ratchet E2EE plus sealed sender. Returns the Disappear-visible message id. */
    suspend fun sendText(toUuid: String, text: ByteArray, quote: ByteArray? = null): String {
        val mid = sendKind(toUuid, InnerWire.Meta.Kind.TEXT, text, quote)
        disappear.addOutgoing(toUuid, mid, text, quote)
        return mid
    }

    /** Owner decision 2026-11-09: photos are always view-once. [imageBytes] must already be compressed under [InnerWire.MAX_IMAGE_BYTES]. */
    suspend fun sendImage(toUuid: String, imageBytes: ByteArray): String {
        if (imageBytes.size > InnerWire.MAX_IMAGE_BYTES) throw ChatError("image_too_big")
        val mid = sendKind(toUuid, InnerWire.Meta.Kind.IMAGE, imageBytes, null)
        imageMids.add(mid)
        disappear.addOutgoing(toUuid, mid, imageBytes, null)
        return mid
    }

    /** Owner decision 2026-11-09: voice notes are always listen-once. */
    suspend fun sendVoice(toUuid: String, voiceBytes: ByteArray): String {
        if (voiceBytes.size > InnerWire.MAX_VOICE_BYTES) throw ChatError("voice_too_big")
        val mid = sendKind(toUuid, InnerWire.Meta.Kind.VOICE, voiceBytes, null)
        voiceMids.add(mid)
        disappear.addOutgoing(toUuid, mid, voiceBytes, null)
        return mid
    }

    // ---- documents, videos, reactions (owner 2026-12-02) --------------------------------------

    /** Sends a document to a 1:1 contact or a group thread ([threadKey]). */
    suspend fun sendFile(threadKey: String, name: String, mime: String, bytes: ByteArray): String {
        if (bytes.size > InnerWire.MAX_FILE_BYTES) throw ChatError("file_too_big")
        val body = com.fcyber.chat.core.wire.FileWire.encode(com.fcyber.chat.core.wire.FileWire.safeName(name), mime.take(100), bytes)
        val mid = if (isGroupThread(threadKey)) {
            sendGroupKind(groupIdFromThreadKey(threadKey)!!, InnerWire.Meta.Kind.FILE, body, null)
        } else {
            sendKind(threadKey, InnerWire.Meta.Kind.FILE, body, null).also { disappear.addOutgoing(threadKey, it, body, null) }
        }
        fileMids.add(mid)
        return mid
    }

    /** Sends a short video clip (already under [InnerWire.MAX_VIDEO_BYTES]). */
    suspend fun sendVideo(threadKey: String, bytes: ByteArray): String {
        if (bytes.size > InnerWire.MAX_VIDEO_BYTES) throw ChatError("video_too_big")
        val mid = if (isGroupThread(threadKey)) {
            sendGroupKind(groupIdFromThreadKey(threadKey)!!, InnerWire.Meta.Kind.VIDEO, bytes, null)
        } else {
            sendKind(threadKey, InnerWire.Meta.Kind.VIDEO, bytes, null).also { disappear.addOutgoing(threadKey, it, bytes, null) }
        }
        videoMids.add(mid)
        return mid
    }

    /** Reacts to (or, with "", un-reacts) message [targetMid] in [threadKey]. Shown at once on our side. */
    suspend fun sendReaction(threadKey: String, targetMid: String, emoji: String) {
        val target = Primitives.fromB64u(targetMid, 16) ?: return
        val e = emoji.toByteArray(Charsets.UTF_8)
        if (e.size > InnerWire.MAX_REACTION_EMOJI_BYTES) return
        disappear.setReaction(targetMid, "me", emoji)
        val body = target + e
        if (isGroupThread(threadKey)) {
            sendGroupKind(groupIdFromThreadKey(threadKey)!!, InnerWire.Meta.Kind.REACTION, body, null, showOwnCopy = false)
        } else {
            sendKind(threadKey, InnerWire.Meta.Kind.REACTION, body, null)
        }
    }

    /** A document or video opened for viewing: memory-only, deleted by [finishVoiceMessage] or a 5-minute backstop. */
    fun openMediaMessage(mid: String): OpenedMessage? {
        val m = disappear.openVoice(mid, 5 * 60_000L)
        stores.unopened.delete(mid)
        if (m != null) tellSeen(m.peer, mid)
        return m
    }

    // ---- chat preferences: pin / mute / archive (owner 2026-12-02) -----------------------------

    fun chatPrefs(): Map<String, com.fcyber.chat.core.store.ChatPrefsStore.Prefs> = stores.chatPrefs.all()
    fun isMuted(threadKey: String): Boolean = stores.chatPrefs.get(threadKey).muted
    fun setPinned(threadKey: String, on: Boolean) = stores.chatPrefs.set(threadKey, stores.chatPrefs.get(threadKey).copy(pinned = on))
    fun setMuted(threadKey: String, on: Boolean) = stores.chatPrefs.set(threadKey, stores.chatPrefs.get(threadKey).copy(muted = on))
    fun setArchived(threadKey: String, on: Boolean) = stores.chatPrefs.set(threadKey, stores.chatPrefs.get(threadKey).copy(archived = on))

    // ---- security key changes (owner 2026-12-02) -------------------------------------------------

    fun keyChangedContacts(): Set<String> = stores.keyChanges.all()

    /**
     * Audit 11 (2026-12-28, owner: "sí hazlo con el QR"): a changed key is accepted ONLY by scanning
     * the contact's QR (or opening their link) again. Before, "Accept new key" trusted whatever the
     * relay served for the new key -- and the relay also issues sender certificates, so whoever ran
     * the relay could pose as a contact with their own key and be accepted with one tap. The QR pins
     * the identity key and PQ key hash directly, so the relay cannot fake it.
     *
     * Results: [KeyCheck.Accepted] (QR shows a new key: pinned), [KeyCheck.Unchanged] (QR shows the
     * key we already had: the change notice did NOT come from their phone -- dismissed, old key kept),
     * or [KeyCheck.Failed] with a scanErrorLabel reason.
     */
    sealed class KeyCheck {
        data object Accepted : KeyCheck()
        data object Unchanged : KeyCheck()
        data class Failed(val reason: String) : KeyCheck()
    }

    suspend fun acceptNewKeyFromQr(peer: String, qrText: String): KeyCheck {
        if (stores.keyChanges.get(peer) == null) return KeyCheck.Failed("no_key_change")
        val old = stores.contacts.get(peer) ?: return KeyCheck.Failed("no_key_change")
        val payload = QrWire.parseQr(qrText) ?: return KeyCheck.Failed("bad_qr")
        if (old.pinnedIk != null && payload.ik.contentEquals(old.pinnedIk)) {
            // Their real QR still carries the key we trust: the "key changed" message was not theirs.
            stores.keyChanges.remove(peer)
            onContactAdded(peer)
            return KeyCheck.Unchanged
        }
        val frame = try { relay.getBundle(payload.inbox) } catch (_: Exception) { return KeyCheck.Failed("network_error") }
        val bundleBytes = (frame as? ServerFrame.Bundle)?.bundle
            ?: return KeyCheck.Failed((frame as? ServerFrame.Error)?.reason ?: "not_found")
        val bundle = BundleWire.parseBundle(bundleBytes) ?: return KeyCheck.Failed("bad_bundle")
        QrWire.checkBundleAgainstQr(payload, bundle)?.takeIf { it != "qr_hash_mismatch" }?.let { return KeyCheck.Failed(it) }
        if (bundle.fields.uuid != peer) return KeyCheck.Failed("qr_other_person")
        val v = verifyHybridBundle(bundle, pinned = null)
        if (v !is VerifyResult.Ok) return KeyCheck.Failed((v as VerifyResult.Fail).reason)
        stores.contacts.upsert(
            Contact(peer, old.alias, old.nickname, bundle.fields.ik, bundle.fields.pqik, bundle.fields.iat, old.isContact),
        )
        synchronized(cryptoLock) {
            stores.session.deleteAllSessions(peer)
            stores.identity.retrust(addressOf(peer), org.signal.libsignal.protocol.IdentityKey(bundle.fields.ik))
        }
        stores.keyChanges.remove(peer)
        onContactAdded(peer)
        return KeyCheck.Accepted
    }

    private val outboxMutex = Mutex() // only one whole-outbox flush at a time

    /**
     * Owner 2026-12-26 ("messages and calls take so long to go out"): this used to be ONE lock for
     * the whole outbox, so every send -- to anyone, including the automatic "delivered"/"seen"
     * receipts -- waited for the previous one (~5-8 s each over Tor). Now each recipient has its own
     * lock (different people go out in parallel; the order to ONE person is still kept), and
     * receipts are low priority: a real message or call signal does not wait behind them.
     */
    private val inboxLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private fun inboxLock(to: ByteArray): Mutex = inboxLocks.getOrPut(b64u(to)) { Mutex() }
    /** Wire mids (b64u) of queued receipts: sent after real messages to the same person. In memory only. */
    private val lowPriorityMids: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Writes the sealed message to the on-disk outbox first, then tries to hand it to the relay
     * over an anonymous connection. Accepted -> removed. Refused for good -> removed and reported
     * (thrown), instead of silently looking "sent" as before. Relay unreachable -> stays in the
     * outbox and [flushOutbox] retries it (same wire mid, so a retry is never a duplicate).
     */
    private suspend fun deliver(to: ByteArray, wireMid: ByteArray, blob: ByteArray, lowPriority: Boolean = false) {
        if (lowPriority) lowPriorityMids.add(b64u(wireMid))
        var skippedLow = false
        try {
            inboxLock(to).withLock {
                stores.outbox.put(OutboxRow(wireMid, to, blob, System.currentTimeMillis()))
                // Per-destination FIFO (owner 2026-12-01): anything older still queued for the same inbox
                // goes first, and nothing newer overtakes a message that could not be sent yet. The
                // receiver relies on this order (the intro with the invitation pass before the first text).
                // Exception (2026-12-26): queued receipts are skipped by a real message and sent after it.
                for (row in stores.outbox.forInbox(to)) {
                    val isThis = row.wireMid.contentEquals(wireMid)
                    val rowKey = b64u(row.wireMid)
                    if (!lowPriority && !isThis && rowKey in lowPriorityMids) { skippedLow = true; continue }
                    val reply = try {
                        relay.sendNow(row.toInbox, row.wireMid, row.sealed)
                    } catch (_: Exception) {
                        null
                    }
                    when {
                        reply is ServerFrame.Ok -> { stores.outbox.delete(row.wireMid); lowPriorityMids.remove(rowKey) }
                        reply is ServerFrame.Error && reply.reason in PERMANENT_SEND_ERRORS -> {
                            stores.outbox.delete(row.wireMid)
                            lowPriorityMids.remove(rowKey)
                            if (isThis) throw ChatError("send_rejected:" + reply.reason)
                        }
                        else -> { housekeepingNudge.trySend(Unit); return } // transient: keep it and everything after it queued; flushOutbox retries in order
                    }
                }
            }
        } finally {
            if (skippedLow) bgScope.launch { runCatching { flushInbox(to) } }
        }
    }

    /** Sends everything still queued for ONE recipient, in order. Stops at the first transient failure. */
    private suspend fun flushInbox(to: ByteArray) = inboxLock(to).withLock {
        for (row in stores.outbox.forInbox(to)) {
            val reply = try {
                relay.sendNow(row.toInbox, row.wireMid, row.sealed)
            } catch (_: Exception) {
                return@withLock // still offline; try again next round
            }
            val done = reply is ServerFrame.Ok || (reply is ServerFrame.Error && reply.reason in PERMANENT_SEND_ERRORS)
            if (!done) return@withLock
            stores.outbox.delete(row.wireMid)
            lowPriorityMids.remove(b64u(row.wireMid))
        }
    }

    private suspend fun flushOutbox() = outboxMutex.withLock {
        val now = System.currentTimeMillis()
        stores.outbox.deleteCreatedBefore(now - UNOPENED_TTL_MS) // the receiver would drop it unread anyway
        val inboxes = stores.outbox.inboxes() // audit 24: no blobs loaded
        kotlinx.coroutines.coroutineScope {
            for (to in inboxes) launch { runCatching { flushInbox(to) } } // recipients in parallel, each in order
        }
    }

    // ---- receipts ("delivered" ✓ / "seen" ✓✓): batched and low priority (2026-12-26) --------------
    // Before, EVERY received message sent its own "delivered" and every opened message its own "seen",
    // each a separate Tor connection queued ahead of the reply. Now those for the same person within
    // [ACK_BATCH_MS] go out as ONE message (the receiving side already reads several mids per receipt).
    private val ackBatches = HashMap<String, MutableList<ByteArray>>()

    private fun queueAck(peer: String, kind: InnerWire.Meta.Kind, mid: ByteArray) {
        val key = kind.name + "|" + peer
        val first = synchronized(ackBatches) {
            val list = ackBatches[key]
            if (list == null) { ackBatches[key] = mutableListOf(mid); true } else { list.add(mid); false }
        }
        if (!first) return
        bgScope.launch {
            kotlinx.coroutines.delay(ACK_BATCH_MS)
            val mids = synchronized(ackBatches) { ackBatches.remove(key) } ?: return@launch
            for (chunk in mids.chunked(ACK_MAX_PER_MESSAGE)) {
                val body = ByteArray(chunk.size * 16)
                chunk.forEachIndexed { i, m -> m.copyInto(body, i * 16, 0, 16) }
                runCatching { sendKind(peer, kind, body, null, lowPriority = true) }
            }
        }
    }

    /** Keep anonymous relay connections ready (Tor circuit already built) for [ms]: sending is then near-instant. */
    fun keepRelayWarm(ms: Long) = relay.keepWarm(ms)

    /** The app left the screen: stop keeping connections ready (no background cost). */
    fun stopRelayWarm() = relay.stopWarm()

    // ---- receiving ----------------------------------------------------------------------------

    /** Opens a received message: from here on it lives only in memory, for the 20/30 s window. */
    fun openMessage(mid: String): OpenedMessage? {
        val m = disappear.open(mid)
        stores.unopened.delete(mid)
        if (m != null) tellSeen(m.peer, mid)
        return m
    }

    /** Owner 2026-12-03: when we OPEN a 1:1 message, its sender gets ✓✓. Best effort, never for groups. */
    private fun tellSeen(thread: String, mid: String) {
        if (isGroupThread(thread)) return
        val raw = Primitives.fromB64u(mid, 16) ?: return
        queueAck(thread, InnerWire.Meta.Kind.SEEN, raw)
    }

    /**
     * Opens a received VOICE note (owner 2026-11-23): memory-only afterwards like any opened message,
     * but its deletion is NOT the read-TTL -- it is deferred to [finishVoiceMessage], called when the
     * note finishes playing. A backstop well over the longest possible note guards against a hung
     * player keeping it alive. Text and photos still use [openMessage] (TTL from the instant opened).
     */
    fun openVoiceMessage(mid: String): OpenedMessage? {
        val safetyMs = (InnerWire.MAX_VOICE_SECONDS + 10) * 1000L
        val m = disappear.openVoice(mid, safetyMs)
        stores.unopened.delete(mid)
        if (m != null) tellSeen(m.peer, mid)
        return m
    }

    /** A voice note finished playing (or its viewer was closed): delete it now. */
    fun finishVoiceMessage(mid: String) {
        disappear.finishVoice(mid)
    }

    /**
     * Sends one voice-call signalling record ([CallWire]) to [toUuid] over the E2EE 1:1 channel: an
     * offer/answer SDP, an ICE candidate, a hangup or a busy. It is NOT a chat message -- it rides the
     * same sealed session but is intercepted on the far side before chat routing and handed to the call
     * layer. These are not stored or shown anywhere; they only set up (or tear down) the live call.
     */
    suspend fun sendCallSignal(toUuid: String, kind: CallWire.Kind, callId: ByteArray, payload: String) {
        sendKind(toUuid, InnerWire.Meta.Kind.TEXT, CallWire.encode(kind, callId, payload), null)
    }

    /** "Borrar chat" on this phone: forgets everything from [peer], including unopened copies on disk. */
    fun wipePeer(peer: String) {
        disappear.wipePeer(peer, byPeer = false)
        stores.unopened.deletePeer(peer)
    }

    /**
     * Owner 2026-11-28: fully remove a 1:1 contact -- wipe the chat, forget the contact row, and drop
     * its crypto sessions. The person is NOT silenced: they can re-add/re-message later and a fresh
     * contact appears. Use [blockPeer] when you also want their future messages ignored.
     */
    fun removeContact(peer: String) {
        wipePeer(peer)
        stores.contacts.remove(peer)
        // Owner 2026-12-03: no trace left -- its pin/mute/archive flags and any key-change notice go too.
        stores.chatPrefs.remove(peer)
        stores.keyChanges.remove(peer)
        synchronized(cryptoLock) { stores.session.deleteAllSessions(peer) }
    }

    /**
     * Owner 2026-11-28: block a 1:1 contact. Removes them (as [removeContact]) and records the block,
     * so every future delivery from them is dropped by [handleDelivery] before it is shown or stored.
     * Enforced on THIS phone, not the server (the server is kept blind to who-talks-to-whom on purpose).
     * Reversible through the blocklist store.
     */
    fun blockPeer(peer: String) {
        stores.blocked.block(peer)
        removeContact(peer)
    }

    private fun restoreUnopened() {
        val now = System.currentTimeMillis()
        stores.unopened.deleteQueuedBefore(now - UNOPENED_TTL_MS)
        for (r in stores.unopened.all()) {
            when (r.kind) {
                InnerWire.Meta.Kind.IMAGE.wire -> imageMids.add(r.mid)
                InnerWire.Meta.Kind.VOICE.wire -> voiceMids.add(r.mid)
                InnerWire.Meta.Kind.FILE.wire -> fileMids.add(r.mid)
                InnerWire.Meta.Kind.VIDEO.wire -> videoMids.add(r.mid)
            }
            disappear.addIncoming(r.peer, r.mid, r.payload, r.quote, maxOf(0L, (now - r.queuedAt) / 60_000L))
        }
    }

    /**
     * Returns true only when this delivery is DONE WITH -- stored and shown, or permanently
     * undecryptable/malformed, where redelivering the exact same bytes would never help. False for
     * anything that might be transient (the caller then does NOT ack, so the relay redelivers it).
     */
    private suspend fun handleDelivery(wireBody: ByteArray, ageMin: Long): Boolean {
        // Post-quantum envelope (0xCE): open it first; a plain sealed blob passes straight through.
        // An envelope we cannot open (key already retired, or tampered) can never be opened later, so it is done with.
        var originUuid: String? = null
        val body = if (SealedEnvelope.isEnveloped(wireBody)) {
            val o = openPqEnvelope(wireBody) ?: return true
            if (o.fromUuid != null) {
                // Origin proof (ML-DSA-65): checked against the sender's PINNED post-quantum key when we hold one
                // (a contact). A bad proof is a forgery: dropped, and done with. A sender we hold no key for (a stranger,
                // or a group member who is not a contact) is accepted as before.
                val pinnedPq = stores.contacts.get(o.fromUuid!!)?.pinnedPqik
                if (pinnedPq != null && !SealedEnvelope.verifyOrigin(o, pinnedPq)) return true
                originUuid = o.fromUuid
            }
            o.sealed
        } else wireBody
        val u = try {
            synchronized(cryptoLock) { unseal(stores, uuid, body, trustRootPub, System.currentTimeMillis()) }
        } catch (e: org.signal.libsignal.metadata.ProtocolUntrustedIdentityException) {
            // Owner 2026-12-02: a CONTACT now writes with a different security key (reinstall, new
            // phone... or someone else). Never accepted silently: recorded, and the owner decides.
            val from = try { e.senderAci?.toString()?.removePrefix("ACI:") ?: e.sender } catch (_: Exception) { e.sender }
            val newIk = try { e.unidentifiedSenderMessageContent.orElse(null)?.senderCertificate?.key?.serialize() } catch (_: Exception) { null }
            if (from != null && newIk != null && stores.contacts.get(from)?.isContact == true && !stores.blocked.isBlocked(from)) {
                stores.keyChanges.put(from, newIk, System.currentTimeMillis())
                onKeyChanged(from)
            }
            return true
        } catch (_: Exception) {
            return true // genuinely undecryptable (wrong key, corrupt, expired cert) -- will never succeed later either
        }
        val senderUuid = u.senderUuid
        // Strict mode: a contact whose post-quantum key we hold must have sent this inside a verified envelope.
        if (PqEnvelopeGate.enforce && originUuid == null) {
            val c = stores.contacts.get(senderUuid)
            if (c != null && c.isContact && c.pinnedPqik != null) {
                val t = System.currentTimeMillis()
                if (t - lastStrictRejectMs > 300_000L) { lastStrictRejectMs = t; try { onStrictReject() } catch (_: Exception) {} }
                return true
            }
        }
        // the sender named inside the envelope must be the one the sealed layer says (else someone re-wrapped a message)
        if (originUuid != null && originUuid != senderUuid) return true
        // Owner 2026-11-28: drop everything from a blocked sender here -- before it is shown, stored,
        // or allowed to touch group state -- and ack it (return true) so the relay stops redelivering.
        if (stores.blocked.isBlocked(senderUuid)) return true
        val inner = try {
            InnerWire.unpad(u.message)
        } catch (_: Exception) {
            return true // malformed padding -- same reasoning, permanent
        }
        val decoded = InnerWire.decodeInner(inner) ?: return true // malformed envelope -- permanent

        // Transfer (owner 2026-12-28). All three are 1:1 control records, never shown, done with either way.
        if (decoded.meta.group == null && decoded.meta.kind == InnerWire.Meta.Kind.TEXT) {
            when {
                MoveWire.isMoved(decoded.text) -> { handleMovedRecord(senderUuid, decoded.text); return true }
                MoveWire.isChunk(decoded.text) -> { handleMoveChunk(senderUuid, decoded.text); return true }
                MoveWire.isAck(decoded.text) -> { handleMoveAck(senderUuid, decoded.text); return true }
            }
        }
        // A contact that moved to a new phone: its old uuid is dead here (the move was verified).
        if (stores.moves.isMovedAway(senderUuid)) return true
        // Anything from a contact at OUR new uuid means they follow the move: no more notices for them.
        if (stores.moves.isPending(senderUuid) && stores.contacts.get(senderUuid)?.isContact == true) stores.moves.clearPending(senderUuid)

        // Roster control (B.7 step 6): a 1:1 TEXT whose body is a signed roster record. Handled before
        // any chat routing -- it bootstraps/updates a group and is never shown as a chat bubble. Done
        // with either way (valid -> saved; invalid/forged -> dropped), so ack it.
        if (decoded.meta.group == null && decoded.meta.kind == InnerWire.Meta.Kind.TEXT && GroupWire.isRosterRecord(decoded.text)) {
            handleRosterRecord(senderUuid, decoded.text)
            return true
        }

        // Leave control (member-initiated leave): a 1:1 TEXT whose body is a leave record. Only the
        // admin acts on it (drops the authenticated sender from the roster). Done with either way, so ack.
        if (decoded.meta.group == null && decoded.meta.kind == InnerWire.Meta.Kind.TEXT && GroupWire.isLeaveRecord(decoded.text)) {
            handleLeaveRecord(senderUuid, decoded.text)
            return true
        }

        // Voice-call signalling: a 1:1 TEXT whose body is a call record (offer/answer/ICE/hangup/busy).
        // Handed to the call layer, never shown as a chat bubble. Done with either way, so ack.
        if (decoded.meta.group == null && decoded.meta.kind == InnerWire.Meta.Kind.TEXT && CallWire.isCallRecord(decoded.text)) {
            // Only contacts can ring this phone (owner 2026-12-01): a stranger holding an old link can't.
            // 2026-12-17: an offer that waited in the relay a minute or more (phone was locked / app
            // restarting) belongs to a call the caller already gave up on (it rings 45 s), so it must
            // not ring now -- it did, for a second, until that call's own hangup arrived right behind it.
            // The relay only reports whole minutes, so ageMin >= 1 means at least 60 s old.
            if (stores.contacts.get(senderUuid)?.isContact == true) CallWire.decode(decoded.text)?.let {
                if (!(it.kind == CallWire.Kind.OFFER && ageMin >= 1)) {
                    // 2026-12-26: the answer/ICE must leave at once when the call is picked up.
                    if (it.kind == CallWire.Kind.OFFER) relay.keepWarm(120_000L)
                    onCallSignal(senderUuid, it)
                }
            }
            return true
        }

        // Group voice call (owner 2026-12-02): only from a verified member of the named group.
        if (decoded.meta.group == null && decoded.meta.kind == InnerWire.Meta.Kind.TEXT && com.fcyber.chat.core.wire.GroupCallWire.isRecord(decoded.text)) {
            val sig = com.fcyber.chat.core.wire.GroupCallWire.decode(decoded.text) ?: return true
            if (stores.groups.get(sig.groupId) != null && isVerifiedMember(sig.groupId, senderUuid) && !stores.blocked.isBlocked(senderUuid)) {
                // 2026-12-26 (group call took 27 s): a group call is a chain of signals over Tor (invite,
                // join, offer, answer per pair). Keep ready connections for the replies, as 1:1 calls do.
                relay.keepWarm(120_000L)
                onGroupCallSignal(senderUuid, sig)
            }
            return true
        }

        // Contact-intro: a 1:1 TEXT whose body carries the sender's self-chosen name (owner
        // 2026-11-29). A contact auto-added from an incoming message has no name (the bundle carries
        // none), so without this it showed as the raw uuid. Applied before chat routing, never shown
        // as a bubble. Done with either way (added/updated or dropped), so ack it.
        if (decoded.meta.group == null && decoded.meta.kind == InnerWire.Meta.Kind.TEXT && IntroWire.isIntroRecord(decoded.text)) {
            return handleIntro(senderUuid, decoded.text)
        }

        val group = decoded.meta.group
        if (group != null) {
            // Wire v3 group message (B.7 paso 4): authorize it by the admin-signed roster, NOT by
            // 1:1 contact status. The stored roster was verified (GroupRoster.verifyRoster) before it
            // was saved, so membership in it is the admin's own signed statement of who may post.
            // Fail-closed: anything we can't positively validate is dropped and acked (return true) so
            // a forged, stale, or out-of-group message never loops on the relay nor surfaces to the user.
            val g = stores.groups.get(group.id) ?: return true                          // we hold no signed roster for this group
            if (group.epoch != g.epoch) return true                                     // epoch is stale, or ahead of the roster we have
            val member = stores.groups.members(group.id).firstOrNull { it.uuid == senderUuid } ?: return true // sender is not on the current roster
            // Group v2: the sender's identity (pinned by libsignal when this message decrypted) must be
            // exactly the key the admin signed for them -- someone else using their uuid is dropped.
            member.ik?.let { signedIk ->
                val seen = stores.identity.getIdentity(addressOf(senderUuid))?.publicKey?.serialize()
                if (seen == null || !seen.contentEquals(signedIk)) return true
            }
            // A group WIPE is not a Phase-1 feature; drop it so a group control message can never
            // wipe the separate 1:1 thread with the sender (fan-out only ever sends group TEXT).
            if (decoded.meta.kind == InnerWire.Meta.Kind.WIPE) return true
            // Authorized. Group-conversation threading (storing/showing it under the group instead of
            // under the sender) is step 5; for now it flows through the path below, attributed to the
            // sender -- still correct, just not yet grouped in the UI.
        } else {
            // Owner 2026-12-01 ("Cambiar mi link"): a stranger becomes a contact ONLY through an intro
            // that presents one of our live invitation passes (handleIntro). Anything else from someone
            // who is not a contact is dropped and acked -- before this, any holder of an old link could
            // write to us forever.
            if (stores.contacts.get(senderUuid)?.isContact != true) return true
        }

        val midB64 = b64u(decoded.meta.mid)
        val queuedAt = System.currentTimeMillis() - maxOf(0L, ageMin) * 60_000L
        // A group message threads under the group (step 5), attributed to its real sender; a 1:1
        // message threads under the sender, where the thread already IS the sender (no label).
        val threadKey = if (group != null) groupThreadKey(group.id) else senderUuid
        when (decoded.meta.kind) {
            InnerWire.Meta.Kind.WIPE -> { // a group WIPE was already dropped above, so this is always a 1:1 "borrar chat"
                disappear.wipePeer(senderUuid, byPeer = true)
                stores.unopened.deletePeer(senderUuid)
                return true
            }
            InnerWire.Meta.Kind.IMAGE -> imageMids.add(midB64)
            InnerWire.Meta.Kind.VOICE -> voiceMids.add(midB64)
            InnerWire.Meta.Kind.FILE -> fileMids.add(midB64)
            InnerWire.Meta.Kind.VIDEO -> videoMids.add(midB64)
            // Every control record starts with 0x00 (typed text never does): one this version does not know
            // (from a newer app) is dropped, never shown as a bubble of symbols. Owner 2026-12-28 audit.
            InnerWire.Meta.Kind.TEXT -> if (decoded.text.isNotEmpty() && decoded.text[0] == 0.toByte()) return true
            InnerWire.Meta.Kind.RECEIPT -> {
                // "Delivered" for our messages (1:1 only). Never shown as a bubble.
                if (group == null) {
                    var i = 0
                    while (i + 16 <= decoded.text.size) {
                        disappear.markDelivered(b64u(decoded.text.copyOfRange(i, i + 16)))
                        i += 16
                    }
                }
                return true
            }
            InnerWire.Meta.Kind.SEEN -> {
                if (group == null) {
                    var i = 0
                    while (i + 16 <= decoded.text.size) {
                        disappear.markSeen(b64u(decoded.text.copyOfRange(i, i + 16)))
                        i += 16
                    }
                }
                return true
            }
            InnerWire.Meta.Kind.REACTION -> {
                val target = b64u(decoded.text.copyOfRange(0, 16))
                val emoji = String(decoded.text, 16, decoded.text.size - 16, Charsets.UTF_8)
                // Audit 2026-12-27: only emoji (or "" = removed); text or invisible tricks are dropped.
                if (com.fcyber.chat.core.wire.Primitives.isAcceptableReaction(emoji)) disappear.setReaction(target, senderUuid, emoji)
                return true
            }
        }
        // Stored BEFORE the relay is told it was delivered (the caller acks after this returns),
        // so a killed app still has it on the next start. Copies: Disappear zero-fills its own.
        // (The row keeps only the thread key, not the group sender -- an unopened group message
        // restored after an app restart shows without its sender label until opened; it expires
        // within the hour regardless. Persisting the sender is a later refinement, not a schema bump now.)
        // Audit 18 (2026-12-28): unopened messages are held in memory AND in the database until opened or
        // 1 hour old, and nothing capped them. A contact or a group member could keep sending large photos
        // and files until the app ran out of memory -- and since every restart loads the unopened rows back,
        // it then crashed again on each start until they expired. Past these caps a new message is not kept:
        // it shows as "expired" (so the owner sees something arrived) and its bytes are wiped at once.
        val incomingBytes = decoded.text.size.toLong() + (decoded.quote?.size ?: 0)
        val (threadRows, threadBytes) = stores.unopened.usage(threadKey)
        if (threadRows >= MAX_UNOPENED_PER_THREAD ||
            threadBytes + incomingBytes > MAX_UNOPENED_BYTES_PER_THREAD ||
            stores.unopened.totalBytes() + incomingBytes > MAX_UNOPENED_BYTES_TOTAL
        ) {
            disappear.addIncoming(threadKey, midB64, decoded.text, decoded.quote, UNOPENED_TTL_MS / 60_000L, sender = if (group != null) senderUuid else null)
            return true
        }
        stores.unopened.put(UnopenedRow(midB64, threadKey, decoded.meta.kind.wire, decoded.text.copyOf(), decoded.quote?.copyOf(), queuedAt))
        disappear.addIncoming(threadKey, midB64, decoded.text, decoded.quote, ageMin, sender = if (group != null) senderUuid else null)
        relay.keepWarm(90_000L) // a reply usually follows: have a ready connection for it
        onIncomingMessage(threadKey)
        // Owner 2026-12-02: tell a 1:1 sender it ARRIVED (✓✓) -- not that it was read.
        if (group == null) {
            queueAck(senderUuid, InnerWire.Meta.Kind.RECEIPT, decoded.meta.mid.copyOf())
        }
        return true
    }

    /**
     * Receives a signed roster record (B.7 step 6) and, only if it is genuine, saves the group so
     * this phone can take part. Fail-closed at every check (silently drops on any mismatch):
     *  - the sender MUST be the admin named in the record (you can't be slipped a group by a third party);
     *  - both of the admin's hybrid signatures MUST verify against the admin's PINNED keys
     *    (`verifyRoster`), so a tampered or server-forged roster is rejected on the client;
     *  - a strictly OLDER epoch never changes anything we hold (replay protection);
     *  - then, on the VERIFIED roster: if we are on it we bootstrap/update the group; if we are NOT on
     *    it and the admin's NEWER roster drops a group we held, that is a removal -> we delete the
     *    group and its thread locally. A roster for a group we were never in is ignored.
     */
    private suspend fun handleRosterRecord(senderUuid: String, body: ByteArray) {
        val rec = GroupWire.decodeRosterRecord(body) ?: return
        if (rec.adminUuid != senderUuid) return
        // Only a contact can put us in a group (owner 2026-12-01): no auto-add of a stranger here.
        val contact = stores.contacts.get(senderUuid)?.takeIf { it.isContact } ?: return
        val ik = contact.pinnedIk ?: return
        val pqik = contact.pinnedPqik ?: return
        val ok = verifyRoster(
            RosterSignature(rec.sigC, rec.sigPQ), ik, pqik,
            rec.groupId, rec.name, rec.adminUuid, rec.epoch, rec.members,
        )
        if (!ok) return
        val existing = stores.groups.get(rec.groupId)
        // Audit 11 (2026-12-28): a group's admin never changes (there is no hand-over feature). Before
        // this, ANY contact who knew the group id (every member does) could sign a roster naming
        // THEMSELVES admin with a higher epoch: it was saved, so they took the group over (renamed it,
        // chose who our group messages fan out to, and a huge epoch locked the real admin out for good)
        // -- even a group WE created. A roster from a different admin for a group we hold is now ignored.
        if (existing != null && existing.adminUuid != rec.adminUuid) return
        // Audit 18 (2026-12-28): a NEW group from someone else's roster is capped -- a contact could otherwise
        // put us in thousands of groups (each roster up to ~15 KB), filling the chat list and the database.
        if (existing == null && rec.members.any { it.uuid == uuid } &&
            (stores.groups.countByAdmin(rec.adminUuid) >= MAX_GROUPS_PER_ADMIN || stores.groups.countAll() >= MAX_GROUPS_TOTAL)
        ) return
        if (existing != null && rec.epoch < existing.epoch) return // stale: never moves us backwards
        // If we voluntarily left this group, we hold a leave tombstone (VERSION 5). It guards against a
        // stale or in-flight roster resurrecting the group before the admin processes our leave.
        val leftEpoch = stores.groups.leftEpoch(rec.groupId)

        if (rec.members.none { it.uuid == uuid }) {
            // We are not on this verified roster. If we had left, the admin's roster (at or past the
            // epoch we left at) that no longer lists us acknowledges the leave: clear the tombstone so
            // a deliberate later re-add by the admin is accepted normally.
            if (leftEpoch != null && rec.epoch >= leftEpoch) stores.groups.clearLeft(rec.groupId)
            // If it is a NEWER roster from the SAME admin for a group we currently hold, we were
            // removed: drop the group and wipe its local thread. (No group key to rotate -- per-member
            // fan-out already stops reaching us.) Otherwise it is a group we were never in, or a
            // stale/forged removal: ignore it.
            if (existing != null && existing.adminUuid == senderUuid && rec.epoch > existing.epoch) {
                stores.groups.delete(rec.groupId)
                wipePeer(groupThreadKey(rec.groupId)); stores.chatPrefs.remove(groupThreadKey(rec.groupId))
                onGroupsChanged()
            }
            return
        }
        // We ARE on this roster. If we voluntarily left, the admin has not processed it yet (or this is
        // a stale/in-flight roster that still lists us) -- do NOT resurrect the group; wait for the
        // admin's roster that drops us (handled above, which also clears the tombstone).
        if (leftEpoch != null) return
        // A re-announce at the epoch we already hold is a no-op (every roster change bumps the epoch,
        // so equal epoch means an identical roster).
        if (existing != null && rec.epoch == existing.epoch) return
        stores.groups.save(
            // Audit 22 (2026-12-28): the name and the members' names are the admin's free text. Stored
            // cleaned (no invisible/direction tricks, capped). Only the admin ever re-signs a roster, from
            // its own copy, so the signature is never checked against these stored strings.
            Group(rec.groupId, com.fcyber.chat.core.wire.Primitives.cleanGroupName(rec.name).ifEmpty { "Grupo" },
                createdBy = rec.adminUuid, adminUuid = rec.adminUuid, epoch = rec.epoch,
                adminSigC = rec.sigC, adminSigPq = rec.sigPQ, createdAt = System.currentTimeMillis()),
            rec.members.map {
                GroupMember(it.uuid, it.joinedEpoch, it.ik, it.pqikHash,
                    com.fcyber.chat.core.wire.Primitives.cleanForeignAlias(it.alias).ifBlank { null })
            },
        )
        onGroupsChanged()
    }

    /**
     * Receives a member-initiated leave record. Only the admin acts: if [senderUuid] (authenticated by
     * the 1:1 session this arrived over -- the leaver's identity is NOT taken from the body) is actually
     * on the current roster of the named group that WE admin, we run the ordinary remove, which bumps
     * the epoch, re-signs the roster without them and fans it out (to them too, so their local delete is
     * confirmed). Fail-closed: a leave for a group we don't admin, or from a non-member, is ignored.
     */
    private suspend fun handleLeaveRecord(senderUuid: String, body: ByteArray) {
        val groupId = GroupWire.decodeLeaveRecord(body) ?: return
        val group = stores.groups.get(groupId) ?: return
        if (group.adminUuid != uuid) return // only the admin drops members from the signed roster
        if (stores.groups.members(groupId).none { it.uuid == senderUuid }) return // already gone / never a member
        try {
            removeMembers(groupId, listOf(senderUuid))
        } catch (_: Exception) {
            // no_such_member race etc. -- nothing to do; the leaver has already deleted locally.
        }
    }

    /**
     * First message ever received from [senderUuid] (they scanned OUR QR): libsignal pinned their
     * classical identity key while establishing the session; this fetches their current bundle to
     * get the matching post-quantum identity too, checks it against that pinned key, and only then
     * saves a real contact row. That is what makes contact-adding mutual.
     */
    private suspend fun autoAddContactFrom(senderUuid: String): Contact? {
        val pinnedIk = stores.identity.getIdentity(addressOf(senderUuid))?.publicKey?.serialize() ?: return null
        val frame = try {
            relay.getBundle(sha256(pinnedIk))
        } catch (_: Exception) {
            return null
        }
        val bundleBytes = (frame as? ServerFrame.Bundle)?.bundle ?: return null
        val bundle = BundleWire.parseBundle(bundleBytes) ?: return null
        if (bundle.fields.uuid != senderUuid || !bundle.fields.ik.contentEquals(pinnedIk)) return null
        if (verifyHybridBundle(bundle, pinned = null) !is VerifyResult.Ok) return null

        val contact = Contact(
            uuid = senderUuid, alias = null,
            pinnedIk = bundle.fields.ik, pinnedPqik = bundle.fields.pqik,
            lastIat = bundle.fields.iat, isContact = true,
        )
        stores.contacts.upsert(contact)
        onContactAdded(senderUuid)
        return contact
    }

    /**
     * Sends our own display name to [toUuid] over the E2EE 1:1 channel, as an [IntroWire] record, so
     * their phone shows a name instead of our raw uuid. It is NOT a chat bubble (goes through
     * [sendKind] directly, like a call signal), so neither side sees a message for it. Best-effort:
     * a send failure is swallowed (the name just isn't learned until some later intro succeeds).
     */
    suspend fun sendIntro(toUuid: String) = introMutex.withLock {
        val myAlias = ProfileStore(stores.db).get()?.ownAlias?.trim().orEmpty()
        val pass = stores.invites.pendingIntro(toUuid)
        if (myAlias.isBlank() && pass == null) return@withLock
        runCatching {
            sendKindRaw(toUuid, InnerWire.Meta.Kind.TEXT, IntroWire.encode(myAlias, pass), null)
            // Queued (on the relay, or in the ordered outbox): the pass is no longer owed.
            if (pass != null) stores.invites.clearPendingIntro(toUuid)
        }
    }

    /**
     * Fills a contact's self-declared name from a received [IntroWire] record. A sender who is not a
     * contact yet is accepted ONLY if the intro carries one of our live invitation passes (owner
     * 2026-12-01); a single-use pass is spent here. Returns whether the delivery is done with (false =
     * transient failure, leave it on the relay so it comes back).
     */
    private suspend fun handleIntro(senderUuid: String, body: ByteArray): Boolean {
        val intro = IntroWire.decodeIntro(body) ?: return true
        val alias = com.fcyber.chat.core.wire.Primitives.cleanForeignAlias(intro.alias) // audit 2026-12-26: no invisible/bidi tricks
        if (stores.contacts.get(senderUuid)?.isContact != true) {
            val now = System.currentTimeMillis()
            val pass = intro.invite
            if (pass == null || !stores.invites.isLive(pass, now)) {
                // Owner 2026-12-02 ("Solicitudes de mensaje"): no live pass (old, used or expired
                // link) -> not let in, but the owner sees who asked and decides. Name + time only.
                stores.requests.put(senderUuid, alias.ifBlank { null }, now)
                onRequestsChanged()
                return true
            }
            if (autoAddContactFrom(senderUuid) == null) return false
            stores.invites.consume(pass, now)
            onInviteUsed()
        }
        if (alias.isNotBlank()) {
            stores.contacts.setAlias(senderUuid, alias)
            onContactAdded(senderUuid)
        }
        return true
    }

    // ---- "Transferir a teléfono nuevo" (owner 2026-12-28) -----------------------------------------
    //
    // Design: docs/PLAN_TRANSFERIR_A_TELEFONO_NUEVO.md. The new phone keeps its own fresh identity; the old
    // phone signs a MOVED link with both of its identity keys, hands contacts/groups/profile over in an
    // encrypted package, and once the new phone confirms, tells every contact and deletes itself.
    // Contacts check the link against the keys they already pinned and from then on ignore the old uuid.

    sealed class Transfer {
        data object Idle : Transfer()
        /** New phone: show [qrText] and the 6-digit [code]; waiting for the old phone. */
        data class InWaiting(val qrText: String, val code: String) : Transfer()
        data class InReceiving(val got: Int, val total: Int) : Transfer()
        data class InDone(val contacts: Int, val groups: Int) : Transfer()
        /** Old phone: the new phone's QR checked out; the owner must compare [code] with the new screen. */
        data class OutConfirm(val code: String, val contacts: Int, val groups: Int) : Transfer()
        data object OutSending : Transfer()
        data object OutNotifying : Transfer()
        /** Old phone: everything is done and the account is deleted here. */
        data object OutDone : Transfer()
        data class Failed(val reason: String) : Transfer()
    }

    val transfer = kotlinx.coroutines.flow.MutableStateFlow<Transfer>(Transfer.Idle)

    private class InState(val transferId: ByteArray, val secret: ByteArray) {
        var from: String? = null
        var total = 0
        val chunks = HashMap<Int, ByteArray>()
        var importing = false
    }
    @Volatile private var inState: InState? = null

    private class OutState(val qr: MoveWire.Qr, val bundle: HybridBundle) {
        @Volatile var sent = false
        @Volatile var acked = false
        /** The MOVED chain signed for THIS attempt (ends with old -> this new phone). */
        @Volatile var chain: List<ByteArray> = emptyList()
    }
    @Volatile private var outState: OutState? = null
    /** Every package this run already sent: a late confirmation from ANY of them still finishes the hand-over. */
    private val sentOuts = java.util.concurrent.CopyOnWriteArrayList<OutState>()

    /**
     * When each unconfirmed contact last got our move notices (this run). The relay keeps a message for
     * 1 hour only, so a contact offline longer would miss them: they are re-sent hourly while the
     * contact has not confirmed (its echo of the link, or any message to us), for 14 days at most.
     */
    private val noticesSentAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** New phone: only a fresh account (no contacts, no groups) may receive a transfer -- never merged into one in use. */
    fun canReceiveTransfer(): Boolean = stores.contacts.all().none { it.isContact } && stores.groups.countAll() == 0

    /** New phone: makes the QR the old phone scans. Its secret only ever exists on this screen and in memory. */
    suspend fun startTransferIn(): Transfer.InWaiting {
        if (!canReceiveTransfer()) throw ChatError("not_empty")
        ensureBundlePublished() // the old phone fetches our keys from the relay by the QR's inbox id
        val tid = ByteArray(MoveWire.TRANSFER_ID_LEN).also { SecureRandom().nextBytes(it) }
        val secret = ByteArray(MoveWire.SECRET_LEN).also { SecureRandom().nextBytes(it) }
        val ik = identity.classical.publicKey.serialize()
        val pq = identity.pq.publicKey
        val qr = MoveWire.encodeQr(MoveWire.Qr(uuid, sha256(ik), sha256(ik + pq), tid, secret))
        inState = InState(tid, secret)
        val w = Transfer.InWaiting(qr, MoveCrypto.sas(secret, ik))
        transfer.value = w
        return w
    }

    fun cancelTransfer() {
        inState?.secret?.fill(0)
        inState = null
        // Once the package went out, the new phone may still confirm later: keep listening for that
        // confirmation (this run), so this phone still hands over cleanly instead of living on beside it.
        val o = outState
        if (o != null && !o.sent) o.qr.secret.fill(0) // a sent one keeps its secret in sentOuts for a late confirmation
        outState = null
        transfer.value = Transfer.Idle
    }

    /** Old phone: checks the scanned QR against the new phone's signed keys on the relay; returns the code to compare. */
    suspend fun prepareTransferOut(qrText: String): Transfer.OutConfirm {
        val q = MoveWire.parseQr(qrText) ?: throw ChatError("bad_qr")
        if (q.uuid == uuid) throw ChatError("same_phone")
        val frame = try { relay.getBundle(q.inbox) } catch (_: Exception) { throw ChatError("network_error") }
        val bundle = (frame as? ServerFrame.Bundle)?.bundle?.let { BundleWire.parseBundle(it) } ?: throw ChatError("not_found")
        if (bundle.fields.uuid != q.uuid || !sha256(bundle.fields.ik).contentEquals(q.inbox) ||
            !sha256(bundle.fields.ik + bundle.fields.pqik).contentEquals(q.keysHash)
        ) throw ChatError("qr_mismatch")
        if (verifyHybridBundle(bundle, pinned = null) !is VerifyResult.Ok) throw ChatError("bad_bundle")
        outState = OutState(q, bundle)
        val c = Transfer.OutConfirm(
            MoveCrypto.sas(q.secret, bundle.fields.ik),
            stores.contacts.all().count { it.isContact && it.pinnedIk != null && it.pinnedPqik != null },
            stores.groups.countAll(),
        )
        transfer.value = c
        return c
    }

    private fun newPhoneContact(o: OutState) = Contact(
        uuid = o.qr.uuid, alias = null, pinnedIk = o.bundle.fields.ik, pinnedPqik = o.bundle.fields.pqik,
        lastIat = o.bundle.fields.iat, isContact = false,
    )

    /** Old phone, after the owner confirmed the code AND the "this phone will stop working" warning: sends the package. */
    suspend fun confirmTransferOut() {
        val o = outState ?: throw ChatError("no_transfer")
        transfer.value = Transfer.OutSending
        try {
            val newIk = o.bundle.fields.ik
            val newPq = o.bundle.fields.pqik
            val link = MoveCrypto.signLink(identity, uuid, o.qr.uuid, newIk, newPq, System.currentTimeMillis())
            // Links this phone signed itself in an earlier attempt that never finished are left out (the chain
            // must run old -> ... -> this account -> the new phone, each link continuing the previous one).
            val earlier = stores.moves.chain().filter { MoveWire.decodeMoved(it)?.oldUuid != uuid }
            val chain = (earlier + MoveWire.encodeMoved(link)).takeLast(MoveWire.MAX_CHAIN)
            val profile = ProfileStore(stores.db).get()
            // Anything malformed is left out rather than failing the whole transfer.
            val contacts = stores.contacts.all().filter {
                it.isContact && it.uuid != o.qr.uuid && MoveWire.validUuid(it.uuid) &&
                    it.pinnedIk?.size == MoveWire.IK_LEN && it.pinnedPqik?.size == MoveWire.PQIK_LEN
            }
            val payload = MoveWire.Payload(
                oldUuid = uuid, oldIk = identity.classical.publicKey.serialize(), oldPqik = identity.pq.publicKey,
                alias = profile?.ownAlias.orEmpty(), lang = profile?.lang ?: "es", ttlSeconds = profile?.ttlSeconds ?: 30,
                themeMode = profile?.themeMode ?: "auto", accent = profile?.accent ?: "teal",
                chain = chain,
                contacts = contacts.take(MoveWire.MAX_CONTACTS).map {
                    MoveWire.PContact(it.uuid, it.alias?.take(64), it.nickname?.take(64), it.fullName?.take(64), it.pinnedIk!!, it.pinnedPqik!!, it.lastIat)
                },
                groups = stores.groups.list().take(MoveWire.MAX_GROUPS).mapNotNull { g ->
                    val ms = stores.groups.members(g.groupId)
                    val okMembers = ms.all { MoveWire.validUuid(it.uuid) && (it.ik == null || it.ik!!.size == MoveWire.IK_LEN) && (it.pqikHash == null || it.pqikHash!!.size == 32) }
                    if (ms.isEmpty() || ms.size > MoveWire.MAX_MEMBERS || !okMembers || g.groupId.size != 16 ||
                        !MoveWire.validUuid(g.adminUuid) || !MoveWire.validUuid(g.createdBy) ||
                        g.adminSigC.size > MoveWire.MAX_SIG_C || g.adminSigPq.size > MoveWire.MAX_SIG_PQ) null
                    else MoveWire.PGroup(g.groupId, g.name.take(64), g.createdBy, g.adminUuid, g.epoch, g.adminSigC, g.adminSigPq, g.createdAt,
                        ms.map { MoveWire.PMember(it.uuid, it.joinedEpoch, it.ik, it.pqikHash, it.alias?.take(64)) })
                },
                blocked = stores.blocked.all().filter { MoveWire.validUuid(it) }.take(MoveWire.MAX_BLOCKED),
                prefs = stores.chatPrefs.all().entries.filter { it.key.length <= 128 }.take(MoveWire.MAX_PREFS)
                    .map { (k, p) -> MoveWire.PPref(k, p.pinned, p.muted, p.archived) },
            )
            val bytes = MoveWire.encodePayload(payload)
            val total = (bytes.size + MoveWire.CHUNK_PLAIN - 1) / MoveWire.CHUNK_PLAIN
            if (total > MoveWire.MAX_CHUNKS) throw ChatError("too_big")
            val dest = newPhoneContact(o)
            for (i in 0 until total) {
                val part = bytes.copyOfRange(i * MoveWire.CHUNK_PLAIN, minOf(bytes.size, (i + 1) * MoveWire.CHUNK_PLAIN))
                val ct = MoveCrypto.encryptChunk(o.qr.secret, o.qr.transferId, i, total, part)
                sendKindToContact(dest, InnerWire.Meta.Kind.TEXT, MoveWire.encodeChunk(MoveWire.Chunk(o.qr.transferId, i, total, ct)), null)
                part.fill(0)
            }
            bytes.fill(0)
            o.chain = chain
            o.sent = true
            sentOuts.add(o)
            relay.keepWarm(180_000L)
            // No confirmation in 3 minutes: tell the owner (nothing was deleted). A late one is still honoured.
            bgScope.launch {
                delay(180_000L)
                if (!o.acked && transfer.value is Transfer.OutSending) transfer.value = Transfer.Failed("no_answer")
            }
        } catch (e: Exception) {
            transfer.value = Transfer.Failed((e as? ChatError)?.message ?: "send_failed")
            throw e
        }
    }

    /** Old phone: the new phone proved it holds the QR secret and got everything. Notify contacts, then delete this account. */
    private suspend fun handleMoveAck(senderUuid: String, body: ByteArray) {
        val ack = MoveWire.decodeAck(body) ?: return
        val o = sentOuts.firstOrNull { it.qr.uuid == senderUuid && it.qr.transferId.contentEquals(ack.transferId) } ?: return
        if (sentOuts.any { it.acked } || !MoveCrypto.ackValid(o.qr.secret, ack)) return
        o.acked = true
        outState = o
        stores.moves.setChain(o.chain) // the chain of the attempt that was confirmed, not of a later one
        // From here the account belongs to the new phone: even if this phone dies mid-way, it never comes back up with it.
        ChatStorage.markMoved(appContext, runCatching { ProfileStore(stores.db).get()?.lang }.getOrNull())
        bgScope.launch { finishTransferOut() }
    }

    private suspend fun finishTransferOut() {
        transfer.value = Transfer.OutNotifying
        val chain = outState?.chain ?: stores.moves.chain()
        for (c in stores.contacts.all().filter { it.isContact }) {
            try {
                for (l in chain) sendKindRaw(c.uuid, InnerWire.Meta.Kind.TEXT, l, null)
            } catch (_: Exception) {
                // unreachable now: the new phone sends the same notice too, and again before its first message
            }
        }
        // Give the outbox up to 90 s to hand the notices to the relay (the new phone repeats them anyway).
        val until = System.currentTimeMillis() + 90_000L
        while (!stores.outbox.isEmpty() && System.currentTimeMillis() < until) {
            runCatching { flushOutbox() }
            delay(2_000L)
        }
        relay.stopWarm()
        runCatching { relay.close() }
        ChatStorage(appContext).destroyAfterTransfer()
        for (x in sentOuts) x.qr.secret.fill(0)
        transfer.value = Transfer.OutDone
        // The account is gone: end this process (the service would otherwise keep running on it). The
        // screen gets a few seconds to show "Listo"; the next start shows the "transferred" screen.
        delay(10_000L)
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    /** New phone: collects the encrypted pieces; only this transfer's QR secret opens them. */
    private suspend fun handleMoveChunk(senderUuid: String, body: ByteArray) {
        val st = inState ?: return
        if (st.importing) return
        val c = MoveWire.decodeChunk(body) ?: return
        if (!c.transferId.contentEquals(st.transferId)) return
        val from = st.from
        if (from != null && from != senderUuid) return
        if (st.total != 0 && st.total != c.total) return
        val plain = MoveCrypto.decryptChunk(st.secret, st.transferId, c.index, c.total, c.ciphertext) ?: return
        st.from = senderUuid
        st.total = c.total
        st.chunks[c.index] = plain
        transfer.value = Transfer.InReceiving(st.chunks.size, st.total)
        if (st.chunks.size < st.total) return
        st.importing = true
        val all = java.io.ByteArrayOutputStream().also { out -> for (i in 0 until st.total) out.write(st.chunks[i] ?: return) }.toByteArray()
        st.chunks.values.forEach { it.fill(0) }
        st.chunks.clear()
        val p = MoveWire.decodePayload(all)
        all.fill(0)
        if (p == null) { transfer.value = Transfer.Failed("bad_package"); inState = null; return }
        try {
            importTransfer(senderUuid, p, st)
        } catch (e: Exception) {
            transfer.value = Transfer.Failed((e as? ChatError)?.message ?: "import_failed")
            inState = null
        }
    }

    private suspend fun importTransfer(senderUuid: String, p: MoveWire.Payload, st: InState) {
        // The package must come from the account it describes, and end with a link to THIS phone.
        if (p.oldUuid != senderUuid) throw ChatError("wrong_sender")
        val seenIk = stores.identity.getIdentity(addressOf(senderUuid))?.serialize()
        if (seenIk == null || !seenIk.contentEquals(p.oldIk)) throw ChatError("wrong_sender")
        val links = p.chain.map { MoveWire.decodeMoved(it) ?: throw ChatError("bad_chain") }
        val last = links.lastOrNull() ?: throw ChatError("bad_chain")
        val myIk = identity.classical.publicKey.serialize()
        if (last.oldUuid != p.oldUuid || !last.oldIk.contentEquals(p.oldIk) || !last.oldPqik.contentEquals(p.oldPqik) ||
            last.newUuid != uuid || !last.newIk.contentEquals(myIk) || !last.newPqik.contentEquals(identity.pq.publicKey) ||
            !MoveCrypto.verifyLink(last)
        ) throw ChatError("bad_chain")
        // Earlier links must chain into each other (each one's new account is the next one's old account).
        for (i in 0 until links.size - 1) {
            val a = links[i]; val b = links[i + 1]
            if (a.newUuid != b.oldUuid || !a.newIk.contentEquals(b.oldIk) || !a.newPqik.contentEquals(b.oldPqik) || !MoveCrypto.verifyLink(a)) throw ChatError("bad_chain")
        }
        if (!canReceiveTransfer()) throw ChatError("not_empty")

        val alias = normalizeAlias(p.alias).let { if (isValidAlias(it)) it else "" }
        val lang = if (p.lang == "en") "en" else "es"
        val ttl = if (p.ttlSeconds == 20 || p.ttlSeconds == 30) p.ttlSeconds else 30
        val theme = p.themeMode.takeIf { it in setOf("auto", "light", "dark") } ?: "auto"
        val accent = p.accent.takeIf { it.length <= 16 && it.all { ch -> ch.isLetterOrDigit() || ch == '_' } } ?: "teal"
        stores.transaction {
            if (alias.isNotEmpty()) ProfileStore(stores.db).save(alias, lang, ttl, theme, accent)
            for (c in p.contacts) {
                if (c.uuid == uuid || c.uuid == p.oldUuid) continue
                stores.contacts.upsert(Contact(
                    c.uuid, Primitives.cleanForeignAlias(c.alias.orEmpty()).ifBlank { null }, c.nickname?.take(64), c.ik, c.pqik, c.lastIat, true,
                    c.fullName?.take(64),
                ))
                synchronized(cryptoLock) { stores.identity.pin(addressOf(c.uuid), IdentityKey(c.ik)) }
            }
            for (b in p.blocked) if (b != uuid) stores.blocked.block(b)
            val myPqHash = sha256(identity.pq.publicKey)
            for (g in p.groups) {
                val members = g.members.map { m ->
                    if (m.uuid == p.oldUuid) GroupMember(uuid, m.joinedEpoch, myIk, myPqHash, m.alias) else GroupMember(m.uuid, m.joinedEpoch, m.ik, m.pqikHash, m.alias)
                }.distinctBy { it.uuid }
                val admin = if (g.adminUuid == p.oldUuid) uuid else g.adminUuid
                val createdBy = if (g.createdBy == p.oldUuid) uuid else g.createdBy
                stores.groups.save(
                    Group(g.groupId, Primitives.cleanGroupName(g.name).ifEmpty { "Grupo" }, createdBy, admin, g.epoch, g.sigC, g.sigPq, g.createdAt),
                    members,
                )
            }
            for (x in p.prefs) {
                val key = if (x.threadKey == p.oldUuid) uuid else x.threadKey
                stores.chatPrefs.set(key, stores.chatPrefs.get(key).copy(pinned = x.pinned, muted = x.muted, archived = x.archived))
            }
            stores.moves.setChain(p.chain.takeLast(MoveWire.MAX_CHAIN))
            stores.moves.addPending(p.contacts.map { it.uuid }.filter { it != uuid && it != p.oldUuid })
        }
        val nContacts = stores.contacts.all().count { it.isContact }
        val nGroups = stores.groups.countAll()
        // Tell the old phone we have it all (only the QR secret can produce this), so it may delete itself.
        // Retried until it goes out: we already hold the account, so the old phone MUST learn it is done.
        val ackBody = MoveWire.encodeAck(MoveWire.Ack(st.transferId, MoveCrypto.ackTag(st.secret, st.transferId)))
        val oldPhone = Contact(p.oldUuid, null, pinnedIk = p.oldIk, pinnedPqik = p.oldPqik, lastIat = null, isContact = false)
        st.secret.fill(0)
        bgScope.launch {
            for (attempt in 0 until 40) {
                if (runCatching { sendKindToContact(oldPhone, InnerWire.Meta.Kind.TEXT, ackBody, null) }.isSuccess) break
                delay(15_000L)
            }
        }
        inState = null
        transfer.value = Transfer.InDone(nContacts, nGroups)
        onContactAdded(uuid)
        onGroupsChanged()
        // Our own notices (the old phone sends them too), then the groups we now administer, re-signed with our keys.
        bgScope.launch {
            for (c in stores.moves.pending()) runCatching { sendMoveNoticesIfPending(c) }
            for (g in stores.groups.list().filter { it.adminUuid == uuid }) {
                runCatching {
                    val updated = resignRosterAtEpoch(g, stores.groups.members(g.groupId), g.epoch + 1)
                    fanOutRoster(updated, stores.groups.members(g.groupId), extraRecipients = emptyList())
                }
            }
        }
    }

    /**
     * Sends our MOVED links (oldest first) to [peer] if it has not confirmed the move yet and did not get
     * them in the last 50 minutes. [periodic] (the hourly retry) also stops 14 days after the move; before
     * a real message they always go first.
     */
    private suspend fun sendMoveNoticesIfPending(peer: String, periodic: Boolean = false) {
        if (!stores.moves.isPending(peer)) return
        val now = System.currentTimeMillis()
        val last = noticesSentAt[peer]
        if (last != null && now - last < 50 * 60_000L) return
        val chain = stores.moves.chain()
        if (chain.isEmpty()) return
        if (periodic) {
            val movedAt = MoveWire.decodeMoved(chain.last())?.at ?: return
            if (now - movedAt > 14L * 24 * 3_600_000L) return
        }
        for (l in chain) sendKindRaw(peer, InnerWire.Meta.Kind.TEXT, l, null)
        noticesSentAt[peer] = now
    }

    /**
     * A contact changed phones. Accepted only if the link is signed by the keys WE pinned for that
     * contact (both signatures), whoever delivered it (the old phone or the new one). Then the contact,
     * its chat settings and its place in our groups move to the new uuid, and the old uuid is dead here.
     */
    private suspend fun handleMovedRecord(senderUuid: String, body: ByteArray) {
        val l = MoveWire.decodeMoved(body) ?: return
        // No check on who delivered it: a link is the old account's own signed statement, and a contact who
        // missed an earlier move gets the whole chain from the LAST phone (A->B then B->C, sent by C).
        // A contact echoing OUR link back: it has followed the move, so no more notices for it.
        if (l.newUuid == uuid) {
            if (stores.moves.isPending(senderUuid) && stores.contacts.get(senderUuid)?.isContact == true) stores.moves.clearPending(senderUuid)
            return
        }
        if (l.oldUuid == uuid) return
        if (stores.moves.isMovedAway(l.oldUuid)) return // already followed
        val old = stores.contacts.get(l.oldUuid)?.takeIf { it.isContact } ?: return // only contacts follow a move
        if (old.pinnedIk == null || old.pinnedPqik == null || !old.pinnedIk.contentEquals(l.oldIk) || !old.pinnedPqik.contentEquals(l.oldPqik)) return
        if (!MoveCrypto.verifyLink(l)) return
        if (l.at > System.currentTimeMillis() + 24 * 3_600_000L) return // a link "from the future" is not trusted
        // The new account must be a NEW one: never someone we already know. Otherwise a contact could sign a
        // "move" onto another contact's (or group member's) account and have that person shown under its name.
        val existing = stores.contacts.get(l.newUuid)
        if (existing != null && (existing.isContact || (existing.pinnedIk != null && !existing.pinnedIk.contentEquals(l.newIk)))) return
        if (stores.groups.list().any { g -> stores.groups.members(g.groupId).any { it.uuid == l.newUuid } }) return
        if (senderUuid != l.newUuid && synchronized(cryptoLock) { stores.identity.getIdentity(addressOf(l.newUuid)) } != null) return
        if (stores.blocked.isBlocked(l.oldUuid)) { stores.blocked.block(l.newUuid); stores.moves.markMoved(l.oldUuid, l.newUuid, System.currentTimeMillis()); return }
        synchronized(cryptoLock) {
            val known = stores.identity.getIdentity(addressOf(l.newUuid))
            if (known != null && !known.serialize().contentEquals(l.newIk)) return
            stores.identity.pin(addressOf(l.newUuid), IdentityKey(l.newIk))
        }
        val now = System.currentTimeMillis()
        val adminGroups = mutableListOf<ByteArray>()
        stores.transaction {
            stores.contacts.upsert(Contact(l.newUuid, old.alias, old.nickname, l.newIk, l.newPqik, null, true, old.fullName))
            stores.contacts.remove(l.oldUuid)
            stores.keyChanges.remove(l.oldUuid)
            stores.chatPrefs.get(l.oldUuid).let { stores.chatPrefs.set(l.newUuid, it) }
            stores.chatPrefs.remove(l.oldUuid)
            stores.moves.markMoved(l.oldUuid, l.newUuid, now)
            val newPqHash = sha256(l.newPqik)
            for (g in stores.groups.list()) {
                val ms = stores.groups.members(g.groupId)
                if (ms.none { it.uuid == l.oldUuid } && g.adminUuid != l.oldUuid) continue
                val replaced = ms.map { m ->
                    if (m.uuid == l.oldUuid) GroupMember(l.newUuid, m.joinedEpoch, l.newIk, newPqHash, m.alias) else m
                }.distinctBy { it.uuid }
                val admin = if (g.adminUuid == l.oldUuid) l.newUuid else g.adminUuid
                val createdBy = if (g.createdBy == l.oldUuid) l.newUuid else g.createdBy
                stores.groups.save(Group(g.groupId, g.name, createdBy, admin, g.epoch, g.adminSigC, g.adminSigPq, g.createdAt), replaced)
                if (g.adminUuid == uuid) adminGroups += g.groupId
            }
        }
        runCatching { stores.session.deleteSession(addressOf(l.oldUuid)) }
        // Messages the old phone sent before moving are theirs too: they follow to the new chat, not lost.
        stores.unopened.renamePeer(l.oldUuid, l.newUuid)
        disappear.renamePeer(l.oldUuid, l.newUuid)
        onContactAdded(l.newUuid)
        onGroupsChanged()
        // Confirm to the new phone (so it stops re-sending), once: when the new phone itself sent the link,
        // or when the old phone sent its OWN link (the last of its chain). Earlier links of a chain get no echo.
        if (senderUuid == l.newUuid || senderUuid == l.oldUuid) bgScope.launch {
            runCatching { sendKindRaw(l.newUuid, InnerWire.Meta.Kind.TEXT, body, null) }
        }
        // Groups we administer: re-sign with the member's new keys so the others accept them right away.
        if (adminGroups.isNotEmpty()) bgScope.launch {
            for (gid in adminGroups) runCatching {
                val g = stores.groups.get(gid) ?: return@runCatching
                val updated = resignRosterAtEpoch(g, stores.groups.members(gid), g.epoch + 1)
                fanOutRoster(updated, stores.groups.members(gid), extraRecipients = emptyList())
            }
        }
    }

    /** New uuids of contacts who changed phones, whose note the owner has not closed yet. */
    fun movedContactsToNote(): Set<String> = stores.moves.unnoted()
    fun dismissMovedNote(peer: String) = stores.moves.markNoted(peer)

    // ---- housekeeping -------------------------------------------------------------------------

    /**
     * Runs for the life of the session (owned by the always-on ChatForegroundService): keeps the
     * bundle published and fresh on every new connection, retries the outbox, and deletes unopened
     * messages past their 1 hour (Disappear removes them from memory on its own timer).
     */
    private suspend fun housekeepingLoop() {
        var lastSweep = 0L
        var lastGen = -1L
        while (true) {
            // Owner 2026-12-26 (Samsung S25 gets warm): this woke every 5 s, 24/7, and read the
            // encrypted outbox each time even when it was empty. Now it runs every 5 s only while
            // something is waiting to go out, right after a (re)connection, or after the UI asked;
            // otherwise once a minute (bundle refresh, TURN and the 1 h sweep don't need more).
            var busy = false
            try {
                if (relay.state == RelayState.Ready) {
                    val gen = relay.readyGeneration
                    ensureBundlePublished()
                    flushOutbox()
                    runCatching { refreshTurnIfDue() }
                    busy = !stores.outbox.isEmpty() || gen != lastGen // audit 24: no blobs loaded
                    lastGen = gen
                } else {
                    busy = true // offline: check again soon so we reconnect/send quickly
                }
                val now = System.currentTimeMillis()
                if (now - lastSweep >= 60_000L) {
                    // Transfer: contacts we could not notify yet (offline, no bundle) are retried here.
                    if (relay.state == RelayState.Ready) for (p in stores.moves.pending()) runCatching { sendMoveNoticesIfPending(p, periodic = true) }
                    stores.unopened.deleteQueuedBefore(now - UNOPENED_TTL_MS)
                    lastSweep = now
                }
            } catch (_: Exception) {
                // transient (connection dropped mid-way); next round retries
                busy = true
            }
            if (busy) delay(5_000) else kotlinx.coroutines.withTimeoutOrNull(60_000) { housekeepingNudge.receive() }
        }
    }
}
