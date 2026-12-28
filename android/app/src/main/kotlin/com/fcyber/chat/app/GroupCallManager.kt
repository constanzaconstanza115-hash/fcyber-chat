package com.fcyber.chat.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import com.fcyber.chat.core.wire.CallWire
import com.fcyber.chat.core.wire.GroupCallWire
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.FrameCryptor
import org.webrtc.FrameCryptorAlgorithm
import org.webrtc.FrameCryptorFactory
import org.webrtc.FrameCryptorKeyProvider
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.security.SecureRandom

/** What the group-call screen shows (owner 2026-12-02: group VOICE calls). */
data class GroupCallUi(
    val state: State = State.IDLE,
    val groupId: ByteArray? = null,
    /** Everyone currently connected or connecting with us, by uuid -> true once audio flows. */
    val participants: Map<String, Boolean> = emptyMap(),
    val inviter: String? = null,
) {
    enum class State { IDLE, RINGING, ACTIVE }
}

private val GROUP_MEDIA_SALT = "fcyber-groupcall-media-salt-v1".toByteArray(Charsets.US_ASCII)
private const val GROUP_RING_TIMEOUT_MS = 45_000L
private const val ALONE_TIMEOUT_MS = 60_000L
/** A healthy pair connects in 1-5 s (offer + answer over Tor, then the relay); past this it is rebuilt. */
private const val CONNECT_TIMEOUT_MS = 9_000L
private const val MAX_PAIR_RETRIES = 3

/**
 * Group voice call engine (owner 2026-12-02). Full mesh over the self-hosted TURN relay (relay-only
 * ICE, so nobody learns anybody's IP): one PeerConnection per other participant, each with its own
 * frame key derived from two fresh shares exchanged inside OFFER/ANSWER over the post-quantum 1:1
 * channel -- exactly the 1:1 call's protection, per pair. Audio only, up to
 * [GroupCallWire.MAX_PARTICIPANTS]. Kept separate from [CallManager] so 1:1 calls are untouched;
 * only one kind of call can run at a time ([isBusyElsewhere]).
 *
 * Joining: whoever is already in the call sends each newcomer an OFFER when its JOIN arrives, so
 * every pair connects exactly once.
 */
class GroupCallManager(
    private val appContext: Context,
    /** Our own uuid -- tie-break when two newcomers offer each other at the same moment. */
    private val selfUuid: String,
    private val sendSignal: (toUuid: String, kind: GroupCallWire.Kind, callId: ByteArray, groupId: ByteArray, payload: String) -> Unit,
    /** Current roster of a group, without us. */
    private val membersOf: (groupId: ByteArray) -> List<String>,
    private val relayIce: () -> List<PeerConnection.IceServer>? = { null },
    private val isBusyElsewhere: () -> Boolean = { false },
    private val onError: (String) -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val _ui = MutableStateFlow(GroupCallUi())
    val ui: StateFlow<GroupCallUi> = _ui

    private var factory: PeerConnectionFactory? = null
    private var audioSource: AudioSource? = null
    private var localAudio: AudioTrack? = null
    private var callId: ByteArray? = null
    private var groupId: ByteArray? = null
    private var inviter: String? = null
    private var ringtone: Ringtone? = null

    /** One connection per other participant. */
    private inner class Link(val peer: String) {
        var pc: PeerConnection? = null
        var keyProvider: FrameCryptorKeyProvider? = null
        val cryptors = ArrayList<FrameCryptor>()
        val cryptedReceivers = HashSet<String>()
        var myShare: ByteArray? = null
        var remoteDescSet = false
        val pendingIce = ArrayList<IceCandidate>()
        var connected = false
        /** Owner 2026-12-03 (slow to connect): our SDP is sent ONCE, with every candidate inside. */
        var onGathered: (() -> Unit)? = null
        /** The other side's share from the OFFER we answered: the same offer arriving twice is ignored. */
        var theirShare: ByteArray? = null
        /** 2026-12-26: rebuilds this pair if it is not connected in time (see [CONNECT_TIMEOUT_MS]). */
        var watchdog: Runnable? = null
    }

    /** Rebuilds per pair this call (2026-12-26: a pair sometimes never connected and the call gave up). */
    private val retries = HashMap<String, Int>()

    /**
     * A pair that did not connect (lost or repeated signal over Tor, failed ICE): close it and send a
     * fresh OFFER. If both sides do it at once, the usual tie-break in [answer] picks one offer. An
     * app without this retry still answers it, because its stuck link already has a remote description.
     */
    private fun retryOrDrop(l: Link) {
        val peer = l.peer
        if (links[peer] !== l) return
        val n = retries[peer] ?: 0
        if (state == GroupCallUi.State.ACTIVE && n < MAX_PAIR_RETRIES) {
            retries[peer] = n + 1
            closeLink(peer)
            offerTo(peer)
            if (peer !in links) peerGone(peer)
        } else {
            peerGone(peer)
        }
    }

    /**
     * Sends [l]'s local description once ICE gathering finished (relay-only gathering takes about a
     * second), so a pair needs 2 messages over Tor instead of ~8 (offer, answer and each candidate
     * separately). A 4 s backstop sends whatever was gathered by then.
     */
    private fun sendWhenGathered(l: Link, kind: GroupCallWire.Kind, share: ByteArray) {
        var sent = false
        val fire = {
            if (!sent && links[l.peer] === l) {
                sent = true
                l.pc?.localDescription?.let { d -> send(l.peer, kind, CallWire.packSdpWithShare(share, d.description)) }
            }
        }
        l.onGathered = { main.post(fire) }
        main.postDelayed(fire, 4_000L)
        if (l.pc?.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) main.post(fire)
    }
    private val links = HashMap<String, Link>()
    /** Owner 2026-12-03: someone was actually connected at some point -- being left alone then ends the call. */
    private var hadPeers = false
    private val dropTimers = HashMap<String, Runnable>()

    /** Removes [peer]; if that leaves us alone in a call that had people, the call ends (like WhatsApp). */
    private fun peerGone(peer: String) {
        dropTimers.remove(peer)?.let { main.removeCallbacks(it) }
        closeLink(peer)
        if (state == GroupCallUi.State.ACTIVE && links.isEmpty() && hadPeers) { endLocal(); return }
        publish()
    }

    val state: GroupCallUi.State get() = _ui.value.state

    private fun publish() {
        _ui.value = GroupCallUi(
            state = _ui.value.state, groupId = groupId,
            participants = links.mapValues { it.value.connected }, inviter = inviter,
        )
    }

    private fun setState(s: GroupCallUi.State) {
        _ui.value = _ui.value.copy(state = s)
        publish()
    }

    // ---- starting / ringing ----------------------------------------------------------------------

    /** Starts a group call: rings every other member; we are "in" (alone) until someone joins. */
    fun start(gid: ByteArray) = onMain {
        if (state != GroupCallUi.State.IDLE || isBusyElsewhere()) return@onMain
        if (relayIce().isNullOrEmpty()) { onError("no_relay"); return@onMain }
        val id = ByteArray(CallWire.CALL_ID_LEN).also { SecureRandom().nextBytes(it) }
        callId = id; groupId = gid; inviter = null
        setState(GroupCallUi.State.ACTIVE)
        startAudio()
        for (m in membersOf(gid)) sendSignal(m, GroupCallWire.Kind.INVITE, id, gid, "")
        main.postDelayed(aloneTimeout, ALONE_TIMEOUT_MS)
    }

    fun accept() = onMain {
        if (state != GroupCallUi.State.RINGING) return@onMain
        main.removeCallbacks(ringTimeout)
        stopRinging()
        setState(GroupCallUi.State.ACTIVE)
        startAudio()
        val id = callId ?: return@onMain; val gid = groupId ?: return@onMain
        for (m in membersOf(gid)) sendSignal(m, GroupCallWire.Kind.JOIN, id, gid, "")
    }

    fun decline() = onMain {
        if (state != GroupCallUi.State.RINGING) return@onMain
        endLocal()
    }

    /** Hang up: tell everyone (so a lone caller's ring stops too), close every connection. */
    fun hangup() = onMain {
        val id = callId; val gid = groupId
        if (id != null && gid != null && state == GroupCallUi.State.ACTIVE) {
            for (m in membersOf(gid)) sendSignal(m, GroupCallWire.Kind.LEAVE, id, gid, "")
        }
        endLocal()
    }

    fun setMuted(muted: Boolean) { localAudio?.setEnabled(!muted) }

    fun setSpeaker(on: Boolean) = onMain { speakerOn = on; routeAudio() }

    private val ringTimeout = Runnable { if (state == GroupCallUi.State.RINGING) endLocal() }
    private val aloneTimeout = Runnable { if (state == GroupCallUi.State.ACTIVE && links.isEmpty()) hangup() }

    // ---- signals -----------------------------------------------------------------------------------

    /** A group-call record arrived from [from], already checked to be a member of [s].groupId. */
    fun onSignal(from: String, s: GroupCallWire.Signal) = onMain {
        // Audit 12 (2026-12-28): the same call id AND the same group. The sender was checked to be a member of
        // s.groupId only, so without this a member of ANOTHER group we share, who knew this call's id (say,
        // removed from this group mid-call), could join this group's call.
        val sameCall = callId?.contentEquals(s.callId) == true && groupId?.contentEquals(s.groupId) == true
        when (s.kind) {
            GroupCallWire.Kind.INVITE -> {
                if (state == GroupCallUi.State.IDLE && !isBusyElsewhere()) {
                    callId = s.callId; groupId = s.groupId; inviter = from
                    setState(GroupCallUi.State.RINGING)
                    startRinging()
                    main.postDelayed(ringTimeout, GROUP_RING_TIMEOUT_MS)
                }
            }
            GroupCallWire.Kind.JOIN -> {
                if (state == GroupCallUi.State.ACTIVE && sameCall && from !in links && links.size < GroupCallWire.MAX_PARTICIPANTS - 1) {
                    main.removeCallbacks(aloneTimeout)
                    offerTo(from)
                }
            }
            GroupCallWire.Kind.OFFER -> {
                if (state == GroupCallUi.State.ACTIVE && sameCall) answer(from, s.payload)
            }
            GroupCallWire.Kind.ANSWER -> {
                if (sameCall) onAnswer(from, s.payload)
            }
            GroupCallWire.Kind.ICE -> {
                if (sameCall) links[from]?.let { l -> decodeCandidate(s.payload)?.let { c -> if (l.remoteDescSet) l.pc?.addIceCandidate(c) else l.pendingIce.add(c) } }
            }
            GroupCallWire.Kind.LEAVE -> {
                if (!sameCall) return@onMain
                if (state == GroupCallUi.State.RINGING && from == inviter && links.isEmpty()) { endLocal(); return@onMain }
                peerGone(from)
            }
        }
    }

    // ---- per-pair connections -----------------------------------------------------------------------

    private fun offerTo(peer: String) {
        val l = newLink(peer) ?: return
        val pc = l.pc ?: return
        val share = l.myShare ?: return
        pc.createOffer(object : Sdp() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                pc.setLocalDescription(object : Sdp() {
                    override fun onSetSuccess() { main.post { sendWhenGathered(l, GroupCallWire.Kind.OFFER, share) } }
                }, sdp)
            }
        }, audioConstraints())
    }

    private fun answer(peer: String, payload: String) {
        val (theirs, sdp) = CallWire.unpackSdpWithShare(payload) ?: return
        // Both sides offered each other (two people joined at once): the smaller uuid's offer wins.
        val existing = links[peer]
        if (existing != null && !existing.remoteDescSet && selfUuid < peer) return
        // The same OFFER delivered twice: answering again would throw away the link the first answer set up.
        if (existing?.theirShare?.contentEquals(theirs) == true) return
        closeLink(peer)
        val l = newLink(peer) ?: return
        val pc = l.pc ?: return
        val mine = l.myShare ?: return
        l.theirShare = theirs.copyOf()
        if (!installKey(l, CallMediaCrypto.deriveKey(theirs, mine, callId!!))) { closeLink(peer); return }
        pc.setRemoteDescription(object : Sdp() {
            override fun onSetSuccess() {
                main.post {
                    l.remoteDescSet = true
                    for (c in l.pendingIce) pc.addIceCandidate(c)
                    l.pendingIce.clear()
                    attachReceiverCryptors(l)
                    pc.createAnswer(object : Sdp() {
                        override fun onCreateSuccess(answer: SessionDescription) {
                            pc.setLocalDescription(object : Sdp() {
                                override fun onSetSuccess() { main.post { sendWhenGathered(l, GroupCallWire.Kind.ANSWER, mine) } }
                            }, answer)
                        }
                    }, audioConstraints())
                }
            }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun onAnswer(peer: String, payload: String) {
        val l = links[peer] ?: return
        val pc = l.pc ?: return
        // Only an offer still waiting takes an answer (a repeated or stale ANSWER is ignored).
        if (l.remoteDescSet || pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
        val (theirs, sdp) = CallWire.unpackSdpWithShare(payload) ?: return
        val mine = l.myShare ?: return
        if (!installKey(l, CallMediaCrypto.deriveKey(mine, theirs, callId!!))) { closeLink(peer); return }
        pc.setRemoteDescription(object : Sdp() {
            override fun onSetSuccess() {
                main.post {
                    l.remoteDescSet = true
                    for (c in l.pendingIce) pc.addIceCandidate(c)
                    l.pendingIce.clear()
                    attachReceiverCryptors(l)
                }
            }
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    private fun newLink(peer: String): Link? {
        val f = factory ?: return null
        val servers = relayIce()?.takeIf { it.isNotEmpty() } ?: run { onError("no_relay"); return null }
        val l = Link(peer)
        l.myShare = ByteArray(CallWire.MEDIA_SHARE_LEN).also { SecureRandom().nextBytes(it) }
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            // Gather once, then put every candidate in the SDP (no per-candidate messages over Tor).
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            iceTransportsType = PeerConnection.IceTransportsType.RELAY // never a direct connection
        }
        val pc = f.createPeerConnection(config, object : Obs() {
            // Candidates now travel inside the SDP; v88 peers that still trickle ICE are handled on receive.
            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
                if (newState == PeerConnection.IceGatheringState.COMPLETE) l.onGathered?.invoke()
            }
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) { main.post { attachReceiverCryptors(l) } }
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                main.post {
                    when (newState) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            dropTimers.remove(peer)?.let { main.removeCallbacks(it) }
                            l.watchdog?.let { main.removeCallbacks(it) }; l.watchdog = null
                            retries.remove(peer)
                            l.connected = true; hadPeers = true; publish()
                        }
                        // Lost without a goodbye (app killed, no signal): 10 s to come back, then out.
                        PeerConnection.PeerConnectionState.DISCONNECTED -> {
                            if (peer !in dropTimers) {
                                val r = Runnable { if (links[peer] === l) peerGone(peer) }
                                dropTimers[peer] = r
                                main.postDelayed(r, 10_000L)
                            }
                        }
                        // Never connected and failed: rebuild it (a few times) instead of giving up.
                        PeerConnection.PeerConnectionState.FAILED -> { if (links[peer] === l) { if (l.connected) peerGone(peer) else retryOrDrop(l) } }
                        PeerConnection.PeerConnectionState.CLOSED -> { if (links[peer] === l) peerGone(peer) }
                        else -> {}
                    }
                }
            }
        }) ?: return null
        l.pc = pc
        val track = localAudio ?: return null
        val sender = pc.addTrack(track, listOf("gstream"))
        // PBKDF2 = what the previous WebRTC build always used (interop with phones still on the old app).
        val kp = FrameCryptorFactory.createFrameCryptorKeyProvider(true, GROUP_MEDIA_SALT, 0, ByteArray(0), -1, 16, true, org.webrtc.FrameCryptorKeyDerivationAlgorithm.PBKDF2)
        l.keyProvider = kp
        try {
            val c = FrameCryptorFactory.createFrameCryptorForRtpSender(f, sender, "local", FrameCryptorAlgorithm.AES_GCM, kp)
            c.setKeyIndex(0); c.setEnabled(true)
            l.cryptors.add(c)
        } catch (_: Exception) {
            // never send unencrypted audio
            try { pc.close(); pc.dispose() } catch (_: Exception) {}
            return null
        }
        links[peer] = l
        val wd = Runnable { if (links[peer] === l && !l.connected) retryOrDrop(l) }
        l.watchdog = wd
        main.postDelayed(wd, CONNECT_TIMEOUT_MS)
        publish()
        return l
    }

    private fun attachReceiverCryptors(l: Link) {
        val pc = l.pc ?: return
        val f = factory ?: return
        val kp = l.keyProvider ?: return
        for (r in try { pc.receivers } catch (_: Exception) { return }) {
            val rid = try { r.id() } catch (_: Exception) { continue }
            if (!l.cryptedReceivers.add(rid)) continue
            try {
                val c = FrameCryptorFactory.createFrameCryptorForRtpReceiver(f, r, "remote", FrameCryptorAlgorithm.AES_GCM, kp)
                c.setKeyIndex(0); c.setEnabled(true)
                l.cryptors.add(c)
            } catch (_: Exception) { l.cryptedReceivers.remove(rid) }
        }
    }

    private fun installKey(l: Link, key: ByteArray): Boolean = try {
        l.keyProvider?.setSharedKey(0, key) ?: false
    } catch (_: Exception) {
        false
    } finally {
        key.fill(0)
    }

    private fun closeLink(peer: String) {
        val l = links.remove(peer) ?: return
        l.watchdog?.let { main.removeCallbacks(it) }; l.watchdog = null
        l.theirShare?.fill(0)
        for (c in l.cryptors) try { c.setEnabled(false); c.dispose() } catch (_: Exception) {}
        try { l.pc?.close() } catch (_: Exception) {}
        try { l.pc?.dispose() } catch (_: Exception) {}
        try { l.keyProvider?.dispose() } catch (_: Exception) {}
        l.myShare?.fill(0)
    }

    // ---- local audio, routing, ringing ----------------------------------------------------------------

    private fun ensureFactory(): PeerConnectionFactory {
        factory?.let { return it }
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(appContext).also(::silenceWebRtcLogs).createInitializationOptions())
        silenceWebRtcAfterInit()
        val adm = JavaAudioDeviceModule.builder(appContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        return PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory().also { factory = it }
    }

    private fun startAudio() {
        val f = ensureFactory()
        if (localAudio == null) {
            val src = f.createAudioSource(MediaConstraints())
            localAudio = f.createAudioTrack("gaudio0", src).also { it.setEnabled(true) }
            audioSource = src
        }
        @Suppress("DEPRECATION")
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        speakerOn = null
        routeAudio()
        runCatching { audioManager.registerAudioDeviceCallback(deviceCallback, main) }
    }

    private var speakerOn: Boolean? = null
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { if (state == GroupCallUi.State.ACTIVE) routeAudio() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { if (state == GroupCallUi.State.ACTIVE) routeAudio() }
    }

    /** Headphones first; otherwise the loudspeaker (a group call is usually on speaker) unless turned off. */
    private fun routeAudio() {
        val devs = try { audioManager.availableCommunicationDevices } catch (_: Exception) { return }
        fun first(vararg types: Int) = devs.firstOrNull { it.type in types }
        val headset = first(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
            ?: first(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)
        val pick = when (speakerOn) {
            true -> first(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            false -> headset ?: first(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
            null -> headset ?: first(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        }
        if (pick != null) runCatching { audioManager.setCommunicationDevice(pick) }
    }

    private fun startRinging() {
        if (audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        try {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(appContext, RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            RingtoneManager.getRingtone(appContext, uri)?.let { r ->
                r.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                r.isLooping = true
                r.play()
                ringtone = r
            }
        } catch (_: Exception) {}
    }

    private fun stopRinging() {
        try { ringtone?.stop() } catch (_: Exception) {}
        ringtone = null
    }

    private fun endLocal() {
        main.removeCallbacks(ringTimeout)
        main.removeCallbacks(aloneTimeout)
        for (r in dropTimers.values) main.removeCallbacks(r)
        dropTimers.clear()
        retries.clear()
        hadPeers = false
        stopRinging()
        for (p in links.keys.toList()) closeLink(p)
        try { localAudio?.dispose() } catch (_: Exception) {}
        try { audioSource?.dispose() } catch (_: Exception) {}
        localAudio = null; audioSource = null
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        runCatching { audioManager.clearCommunicationDevice() }
        @Suppress("DEPRECATION")
        audioManager.mode = AudioManager.MODE_NORMAL
        callId = null; groupId = null; inviter = null
        _ui.value = GroupCallUi()
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private fun send(peer: String, kind: GroupCallWire.Kind, payload: String) {
        val id = callId ?: return; val gid = groupId ?: return
        sendSignal(peer, kind, id, gid, payload)
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun audioConstraints() = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
    }

    private fun encodeCandidate(c: IceCandidate) = "${c.sdpMid}\n${c.sdpMLineIndex}\n${c.sdp}"
    private fun decodeCandidate(p: String): IceCandidate? {
        val parts = p.split("\n", limit = 3)
        if (parts.size != 3) return null
        return IceCandidate(parts[0], parts[1].toIntOrNull() ?: return null, parts[2])
    }

    private open class Sdp : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    private open class Obs : PeerConnection.Observer {
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(dataChannel: org.webrtc.DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
    }
}
