package com.fcyber.chat.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/**
 * Draws one WebRTC video track (owner 2026-12-02, 1:1 video calls). [overlay] = the small self-view
 * drawn ON TOP of the full-screen remote video (two SurfaceViews need an explicit z-order).
 * [mirror] for the front camera, so moving right moves right, like a mirror.
 */
@Composable
fun CallVideoView(
    track: VideoTrack,
    eglContext: EglBase.Context,
    modifier: Modifier = Modifier,
    mirror: Boolean = false,
    overlay: Boolean = false,
) {
    val context = LocalContext.current
    val renderer = remember(eglContext) {
        SurfaceViewRenderer(context).apply {
            init(eglContext, null)
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
            setEnableHardwareScaler(true)
            if (overlay) setZOrderMediaOverlay(true)
        }
    }
    DisposableEffect(renderer) {
        onDispose { try { renderer.release() } catch (_: Exception) {} }
    }
    DisposableEffect(track, renderer) {
        try { track.addSink(renderer) } catch (_: Exception) {}
        onDispose { try { track.removeSink(renderer) } catch (_: Exception) {} }
    }
    AndroidView(factory = { renderer }, modifier = modifier, update = { it.setMirror(mirror) })
}
