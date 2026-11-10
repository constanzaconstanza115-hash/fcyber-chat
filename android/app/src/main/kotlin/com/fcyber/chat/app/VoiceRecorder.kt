package com.fcyber.chat.app

import android.content.Context
import android.media.MediaRecorder
import com.fcyber.chat.core.wire.InnerWire
import java.io.File

/**
 * Owner decision 2026-11-09: records a listen-once voice note, capped at
 * [InnerWire.MAX_VOICE_SECONDS] (see that constant's doc comment for why it must stay well under
 * the smaller selectable TTL, not just under it). `MediaRecorder` can only write to a real file
 * (no in-memory API at this level) -- [stop] reads it back into a `ByteArray` and deletes the
 * file immediately after, so the raw recording never outlives the call that sends it. The file
 * also never leaves [Context.getCacheDir] (app-private storage), unlike anything written to
 * public/shared storage.
 */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null

    /** [onMaxDurationReached] fires if the recording hits the cap on its own, so the caller can stop its own UI timer in sync. */
    fun start(onMaxDurationReached: () -> Unit) {
        val f = File.createTempFile("voice-rec-", ".m4a", context.cacheDir)
        file = f
        @Suppress("DEPRECATION")
        val r = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioEncodingBitRate(32_000)
        r.setAudioSamplingRate(22_050)
        r.setMaxDuration(InnerWire.MAX_VOICE_SECONDS * 1000)
        r.setOutputFile(f.absolutePath)
        r.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onMaxDurationReached()
        }
        r.prepare()
        r.start()
        recorder = r
    }

    /** Stops, reads the recorded bytes, and deletes the file -- returns null on any failure (nothing to send). */
    fun stop(): ByteArray? {
        val r = recorder ?: return null
        val f = file
        recorder = null
        file = null
        return try {
            r.stop()
            r.release()
            f?.readBytes()
        } catch (_: Exception) {
            null
        } finally {
            f?.delete()
        }
    }

    /** User cancelled -- stop and discard without ever reading the bytes. */
    fun cancel() {
        val r = recorder
        val f = file
        recorder = null
        file = null
        try {
            r?.stop()
        } catch (_: Exception) {
            // may throw if stopped too soon after start -- the file gets deleted either way
        }
        r?.release()
        f?.delete()
    }
}
