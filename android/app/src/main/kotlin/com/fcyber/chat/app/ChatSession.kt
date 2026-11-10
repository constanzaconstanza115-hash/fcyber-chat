package com.fcyber.chat.app

import android.content.Context
import com.fcyber.chat.core.crypto.BUNDLE_DEFAULT_TTL_MS
import com.fcyber.chat.core.crypto.ChatError
import com.fcyber.chat.core.crypto.HybridIdentity
import com.fcyber.chat.core.crypto.Pinned
import com.fcyber.chat.core.crypto.PrekeyParts
import com.fcyber.chat.core.crypto.VerifyResult
import com.fcyber.chat.core.crypto.addressOf
import com.fcyber.chat.core.crypto.pqIdentityFromSeed
import com.fcyber.chat.core.crypto.seal
import com.fcyber.chat.core.crypto.signHybridBundle
import com.fcyber.chat.core.crypto.startSession
import com.fcyber.chat.core.crypto.unseal
import com.fcyber.chat.core.crypto.verifyHybridBundle
import com.fcyber.chat.core.net.RelayClient
import com.fcyber.chat.core.store.ChatStorage
import com.fcyber.chat.core.store.Contact
import com.fcyber.chat.core.store.Opened
import com.fcyber.chat.core.wire.BundleWire
import com.fcyber.chat.core.wire.BundleWire.HybridBundle
import com.fcyber.chat.core.wire.InnerWire
import com.fcyber.chat.core.wire.Primitives.b64u
import com.fcyber.chat.core.wire.Primitives.sha256
import com.fcyber.chat.core.wire.QrWire
import com.fcyber.chat.core.wire.RelayWireV2.ServerFrame
import com.fcyber.chat.feature.messaging.Disappear
import com.fcyber.chat.feature.messaging.RealClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.security.SecureRandom

/** Result of [ChatSession.addContactFromQr]. */
sealed class AddContactResult {
    data class Ok(val uuid: String, val alias: String) : AddContactResult()
    data class Error(val reason: String) : AddContactResult()
}

/** The Railway staging deployment from A10 (docs/PHASE_A_RESULTS.md). */
const val STAGING_RELAY_URL = "wss://chat-server-production-6dc5.up.railway.app"

/**
 * A10: the sealed-sender trust root's PUBLIC half (scripts/gen-trust.mjs; matches the
 * TRUST_ROOT_PRIV/TRUST_SERVER_PRIV/TRUST_SERVER_CERT Railway variables set on `chat-server`, so
 * this is the public counterpart of a secret the client never sees). Safe to bake into every
 * client build -- it only lets a client verify "the relay's own cert-issuing key vouched for this
 * sender," the same trust decision the relay itself already enforced before issuing a cert.
 * Regenerating `scripts/gen-trust.mjs` changes this and breaks every client build until updated.
 */
private const val TRUST_ROOT_PUB_B64 = "BSE6KTOThAVls97RwnqNsZUtoyQ9fJFvyu8BJM0MwUkC"
private val trustRootPub: ECPublicKey by lazy { ECPublicKey(java.util.Base64.getDecoder().decode(TRUST_ROOT_PUB_B64)) }

/**
 * Ties the real, Keystore-backed `ChatStorage` (A6) to a real `RelayClient` (A8) and the hybrid
 * identity it needs (A4/A5) -- the wiring PRODUCTION_PLAN.md's A9 notes deliberately deferred to
 * A10. Not routed through `:core:crypto`'s `Account`/`makeBundle`/`SessionCrypto` helpers: those
 * are hard-typed to the in-memory `Stores` (A4/A5's own test/bootstrap type), and retyping them
 * to work with the real, SQLCipher-backed `SqlStores` would mean editing already-well-tested
 * crypto code for this first connectivity milestone. This builds the one bootstrap bundle the
 * same way `makeBundle` does (prekey id 1, same `PrekeyParts`/`signHybridBundle` calls -- those
 * ARE already generic, not `Account`-typed), directly against `SqlStores`, which implements the
 * same `PreKeyStore`/`SignedPreKeyStore`/`KyberPreKeyStore` interfaces `makeBundle` writes
 * through. Full prekey-pool rotation (`PrekeyManager`) is NOT wired here -- out of scope for
 * "can the app reach the real server with a real identity", worth doing before any real launch.
 */
class ChatSession(context: Context) {
    val opened: Opened = ChatStorage(context).open()
    val stores = opened.stores
    val uuid: String = opened.uuid
    val registrationId: Int = opened.registrationId

    val identity: HybridIdentity = run {
        val pqSeed = ChatStorage(context).ownPqSeed(stores.db)
        HybridIdentity(stores.identity.identityKeyPair, pqIdentityFromSeed(pqSeed))
    }

    val inboxId: ByteArray = sha256(identity.classical.publicKey.serialize())

    val relay: RelayClient = RelayClient(url = STAGING_RELAY_URL, identity = identity, uuid = uuid)

    /** Real-time disappearing-message state (feature:messaging A9) -- in memory only, never written to disk, same as every other client of this engine. */
    val disappear = Disappear(RealClock)

    private var cert: SenderCertificate? = null

    /** Fires after [autoAddContactFrom] saves a new contact (with its uuid), so the UI can refresh its contact list and check for a display-name collision without polling. */
    var onContactAdded: (uuid: String) -> Unit = {}

    /**
     * Fires ONLY for a real incoming text message (not for sending, opening, expiring, or wiping
     * one -- those also fire `disappear.onChange`, which this is deliberately separate from).
     * `ChatForegroundService` uses this alone to decide when to post the content-free "tienes un
     * mensaje nuevo" notification, so it never fires for the owner's own actions.
     */
    var onIncomingMessage: (peerUuid: String) -> Unit = {}

    /**
     * Real bug found 2026-11-10: every incoming message used to get its OWN parallel coroutine,
     * and sends ran in parallel too -- but libsignal's session state for a contact is one record
     * that each encrypt/decrypt loads, advances and writes back. Two at once (most likely right
     * after reconnecting, when the relay pushes every queued message -- e.g. a text plus a photo
     * -- back to back; or a send overlapping a receive) could both load the same old state: the
     * loser either failed to decrypt (two first-ever "prekey" messages racing for the same
     * one-time prekey -> treated as permanently undecryptable, acked, gone) or saved a stale
     * ratchet that broke the next message. Now incoming messages are handled strictly one at a
     * time, in arrival order ([deliveries]), and every libsignal call that touches session state
     * holds [cryptoLock].
     */
    private val cryptoLock = Any()
    private val deliveries = Channel<Triple<ByteArray, ByteArray, Long>>(Channel.UNLIMITED)

    init {
        relay.onDeliver = { mid, body, ageMin -> deliveries.trySend(Triple(mid, body, ageMin)) }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for ((mid, body, ageMin) in deliveries) {
                // Real bug found 2026-11-09: this used to ack unconditionally in a `finally`, so a
                // merely TRANSIENT failure (e.g. the network blip fetching a new sender's bundle
                // during autoAddContactFrom, more likely right at cold start) told the server the
                // message was delivered -- it then dropped it from the queue, and the message was
                // gone forever even though it was never actually shown. Now: only ack when
                // handleDelivery says the message was genuinely handled (shown, or permanently
                // undecryptable/malformed -- either way, redelivering it again would not help).
                // Anything else stays queued and comes back on the next `listen` (reconnect).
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
    }

    /** Builds (and persists the private halves of) a fresh bootstrap bundle -- one prekey, id 1, same shape `makeBundle` produces. */
    fun buildOwnBundle(now: Long = System.currentTimeMillis()): HybridBundle {
        val idPriv = identity.classical.privateKey
        val pk = ECKeyPair.generate()
        stores.storePreKey(1, PreKeyRecord(1, pk))
        val spk = ECKeyPair.generate()
        val spkSig = idPriv.calculateSignature(spk.publicKey.serialize())
        stores.storeSignedPreKey(1, SignedPreKeyRecord(1, now, spk, spkSig))
        val kp = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kpkSig = idPriv.calculateSignature(kp.publicKey.serialize())
        stores.storeKyberPreKey(1, KyberPreKeyRecord(1, now, kp, kpkSig))
        val parts = PrekeyParts(
            pkId = 1L, pk = pk.publicKey.serialize(),
            spkId = 1L, spk = spk.publicKey.serialize(), spkSig = spkSig,
            kpkId = 1L, kpk = kp.publicKey.serialize(), kpkSig = kpkSig,
        )
        return signHybridBundle(identity, parts, reg = registrationId.toLong(), uuid = uuid, now = now, ttlMs = BUNDLE_DEFAULT_TTL_MS)
    }

    /**
     * Scanning a QR only gives us the other person's `inbox` id and the hashes to check against
     * (docs/WIRE_SPEC.md W8) -- the actual bundle (their real public keys) is fetched fresh from
     * the real server, then checked against those hashes, then cryptographically verified
     * (`verifyHybridBundle`, :core:crypto A4) before anything is trusted or saved. TOFU: the
     * first bundle we see for a `uuid` pins that identity; a later bundle for the same `uuid`
     * must match the pin (or this returns `identity_mismatch`/`rollback`), so a QR for an already
     * known contact can't quietly swap their key.
     */
    suspend fun addContactFromQr(qrText: String): AddContactResult {
        val payload = QrWire.parseQr(qrText) ?: return AddContactResult.Error("bad_qr")
        val frame = try {
            relay.getBundle(payload.inbox)
        } catch (_: Exception) {
            // Real bug found 2026-11-09: this used to surface the raw exception's own `.message`
            // (e.g. a full `UnknownHostException` string when there's no internet/data) straight
            // to the UI, through `scanErrorLabel`'s generic fallback -- reported as "a big
            // alphanumeric code" showing up after scanning a QR with no connectivity. A network
            // failure is always this one stable, short, translatable reason, never whatever text
            // happened to be inside the exception.
            return AddContactResult.Error("network_error")
        }
        val bundleBytes = (frame as? ServerFrame.Bundle)?.bundle
            ?: return AddContactResult.Error((frame as? ServerFrame.Error)?.reason ?: "not_found")
        val bundle: HybridBundle = BundleWire.parseBundle(bundleBytes) ?: return AddContactResult.Error("bad_bundle")
        QrWire.checkBundleAgainstQr(payload, bundle)?.let { return AddContactResult.Error(it) }

        val existing = stores.contacts.get(bundle.fields.uuid)
        val pinned = existing?.pinnedIk?.let { Pinned(it, existing.pinnedPqik!!, existing.lastIat) }
        val verify = verifyHybridBundle(bundle, pinned)
        if (verify !is VerifyResult.Ok) return AddContactResult.Error((verify as VerifyResult.Fail).reason)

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
        return AddContactResult.Ok(bundle.fields.uuid, payload.alias)
    }

    private suspend fun ensureCert(): SenderCertificate {
        cert?.let { return it }
        val frame = relay.requestCert()
        val bytes = (frame as? ServerFrame.Cert)?.cert ?: throw ChatError("cert_failed")
        return SenderCertificate(bytes).also { cert = it }
    }

    /** Establishes a real libsignal session with [contact] if one doesn't already exist, fetching and verifying their CURRENT bundle fresh (never reusing whatever was true when they were added). */
    private suspend fun ensureSessionWith(contact: Contact) {
        val remote = addressOf(contact.uuid)
        if (stores.containsSession(remote)) return
        val pinnedIk = contact.pinnedIk ?: throw ChatError("no_pinned_identity")
        val pinnedPqik = contact.pinnedPqik ?: throw ChatError("no_pinned_identity")
        // Same reasoning as addContactFromQr's catch above: never let a raw network exception's
        // own .message (e.g. a full UnknownHostException string with no internet/data) reach the
        // "No se pudo enviar: ..." text shown on a failed send -- always this one stable reason.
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
    }

    /**
     * Sends real text (and an optional reply quote) to an already-added contact: hybrid
     * double-ratchet end-to-end encryption (the server can never read the content) plus sealed
     * sender (the server can't even see who sent it to whom -- see [trustRootPub]'s doc comment).
     * Returns the Disappear-visible message id (same shape [Disappear.view] expects).
     */
    suspend fun sendText(toUuid: String, text: ByteArray, quote: ByteArray? = null): String {
        val contact = stores.contacts.get(toUuid)?.takeIf { it.isContact } ?: throw ChatError("unknown_contact")
        ensureSessionWith(contact)

        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val qmid = if (quote != null) ByteArray(16).also { SecureRandom().nextBytes(it) } else null
        val meta = InnerWire.Meta(
            mid = mid, kind = InnerWire.Meta.Kind.TEXT, lang = InnerWire.Lang.ES,
            sent = System.currentTimeMillis(), qmid = qmid, tl = text.size, ql = quote?.size ?: 0,
        )
        val padded = InnerWire.pad(InnerWire.encodeInner(meta, text, quote))
        val cert = ensureCert()
        val blob = synchronized(cryptoLock) { seal(stores, uuid, toUuid, cert, padded) }
        val wireMid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        relay.send(sha256(contact.pinnedIk!!), wireMid, blob)

        disappear.addOutgoing(toUuid, b64u(mid), text, quote)
        return b64u(mid)
    }

    /**
     * Owner decision 2026-11-09: photos are always view-once, never a persistent/gallery-style
     * image message -- there is no other image-sending path. [imageBytes] must already be
     * compressed by the caller (`:app`'s `ImageCodec.kt`) to under [InnerWire.MAX_IMAGE_BYTES];
     * this just rejects anything over that instead of silently truncating or failing server-side.
     * Reuses the exact same `Disappear`/TTL machinery as text (see `handleDelivery`'s IMAGE
     * branch and `imageMids` below) -- a photo is just bytes this session doesn't try to render
     * as UTF-8.
     */
    suspend fun sendImage(toUuid: String, imageBytes: ByteArray): String {
        if (imageBytes.size > InnerWire.MAX_IMAGE_BYTES) throw ChatError("image_too_big")
        val contact = stores.contacts.get(toUuid)?.takeIf { it.isContact } ?: throw ChatError("unknown_contact")
        ensureSessionWith(contact)

        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val meta = InnerWire.Meta(
            mid = mid, kind = InnerWire.Meta.Kind.IMAGE, lang = InnerWire.Lang.ES,
            sent = System.currentTimeMillis(), qmid = null, tl = imageBytes.size, ql = 0,
        )
        val padded = InnerWire.pad(InnerWire.encodeInner(meta, imageBytes, null))
        val cert = ensureCert()
        val blob = synchronized(cryptoLock) { seal(stores, uuid, toUuid, cert, padded) }
        val wireMid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        relay.send(sha256(contact.pinnedIk!!), wireMid, blob)

        val midB64 = b64u(mid)
        imageMids.add(midB64)
        disappear.addOutgoing(toUuid, midB64, imageBytes, null)
        return midB64
    }

    /**
     * Owner decision 2026-11-09: voice notes are always listen-once, same reasoning as photos --
     * [voiceBytes] must already be recorded/compressed by the caller (`:app`'s `VoiceCodec.kt`)
     * to under [InnerWire.MAX_VOICE_BYTES] and [InnerWire.MAX_VOICE_SECONDS]; this just rejects
     * anything over the byte ceiling rather than silently truncating audio mid-playback.
     */
    suspend fun sendVoice(toUuid: String, voiceBytes: ByteArray): String {
        if (voiceBytes.size > InnerWire.MAX_VOICE_BYTES) throw ChatError("voice_too_big")
        val contact = stores.contacts.get(toUuid)?.takeIf { it.isContact } ?: throw ChatError("unknown_contact")
        ensureSessionWith(contact)

        val mid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val meta = InnerWire.Meta(
            mid = mid, kind = InnerWire.Meta.Kind.VOICE, lang = InnerWire.Lang.ES,
            sent = System.currentTimeMillis(), qmid = null, tl = voiceBytes.size, ql = 0,
        )
        val padded = InnerWire.pad(InnerWire.encodeInner(meta, voiceBytes, null))
        val cert = ensureCert()
        val blob = synchronized(cryptoLock) { seal(stores, uuid, toUuid, cert, padded) }
        val wireMid = ByteArray(16).also { SecureRandom().nextBytes(it) }
        relay.send(sha256(contact.pinnedIk!!), wireMid, blob)

        val midB64 = b64u(mid)
        voiceMids.add(midB64)
        disappear.addOutgoing(toUuid, midB64, voiceBytes, null)
        return midB64
    }

    /**
     * `Disappear` keeps every message's bytes as opaque -- this is the one place that remembers
     * WHICH mids are photos or voice notes, purely so the UI (`:feature:chat`'s
     * `ConversationScreen`) knows to decode-as-Bitmap/play-as-audio instead of decode-as-UTF-8-
     * text. Entries are never removed: a stray mid left behind after `Disappear` deletes the real
     * bytes is harmless (just a 22-char string), far simpler and lower-risk than threading a
     * `kind` field through the already well-tested `Disappear`/`DisappearTest` core for this.
     */
    private val imageMids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val voiceMids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun isImage(mid: String): Boolean = imageMids.contains(mid)
    fun isVoice(mid: String): Boolean = voiceMids.contains(mid)

    /**
     * Returns true only when this delivery is DONE WITH -- shown (or wiped) successfully, or
     * permanently undecryptable/malformed, where redelivering the exact same bytes again would
     * never help. Returns false for anything that might just be a transient hiccup (most likely
     * the network call `autoAddContactFrom` makes to fetch a new sender's bundle, especially right
     * at cold start before the connection has fully stabilized) -- the caller must NOT ack in that
     * case, so the message stays queued server-side and comes back on the next `listen`, instead
     * of being acked-and-dropped for a reason that had nothing to do with the message itself.
     */
    private suspend fun handleDelivery(body: ByteArray, ageMin: Long): Boolean {
        val u = try {
            synchronized(cryptoLock) { unseal(stores, uuid, body, trustRootPub, System.currentTimeMillis()) }
        } catch (_: Exception) {
            return true // genuinely undecryptable (wrong key, corrupt, expired cert) -- will never succeed later either
        }
        val senderUuid = u.senderUuid
        val inner = try {
            InnerWire.unpad(u.message)
        } catch (_: Exception) {
            return true // malformed padding -- same reasoning, permanent
        }
        val decoded = InnerWire.decodeInner(inner) ?: return true // malformed envelope -- permanent

        val existing = stores.contacts.get(senderUuid)
        if (existing == null || !existing.isContact) {
            if (autoAddContactFrom(senderUuid) == null) return false
        }

        when (decoded.meta.kind) {
            InnerWire.Meta.Kind.WIPE -> disappear.wipePeer(senderUuid, byPeer = true)
            InnerWire.Meta.Kind.TEXT -> {
                disappear.addIncoming(senderUuid, b64u(decoded.meta.mid), decoded.text, decoded.quote, ageMin)
                onIncomingMessage(senderUuid)
            }
            InnerWire.Meta.Kind.IMAGE -> {
                val midB64 = b64u(decoded.meta.mid)
                imageMids.add(midB64)
                disappear.addIncoming(senderUuid, midB64, decoded.text, null, ageMin)
                onIncomingMessage(senderUuid)
            }
            InnerWire.Meta.Kind.VOICE -> {
                val midB64 = b64u(decoded.meta.mid)
                voiceMids.add(midB64)
                disappear.addIncoming(senderUuid, midB64, decoded.text, null, ageMin)
                onIncomingMessage(senderUuid)
            }
        }
        return true
    }

    /**
     * First message ever received from [senderUuid]: libsignal already pinned their classical
     * identity key while establishing the session (TOFU at the session layer, built into
     * `SessionCipher.decrypt` itself) -- this fetches their current bundle to get the matching
     * post-quantum identity too, checks it against that already-pinned classical key, and only
     * then saves a real contact row. This is what makes contact-adding mutual: scanning someone's
     * QR adds them on the scanner's side; receiving their first message now adds them back on the
     * other side too, instead of silently accepting a message from a stranger forever.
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
}
