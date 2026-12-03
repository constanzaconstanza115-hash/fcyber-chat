package com.fcyber.chat.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Owner-reported 2026-12-02 (v82): the other person's video never showed and the flipped camera
 * froze. v82 used SurfaceViewRenderer: a SurfaceView sits BEHIND its window, so the call screen's
 * black background covered the remote video (only the self-view, forced on top, was visible), and it
 * could keep showing a stale frame. This is a TextureView: composited like any other view, so it can
 * be stacked, clipped and covered normally. WebRTC's own EglRenderer draws into it (frame rotation
 * handled); setLayoutAspectRatio crops the picture to fill the view.
 */
@SuppressLint("ViewConstructor")
class TextureVideoView(context: Context, eglContext: EglBase.Context) :
    TextureView(context), TextureView.SurfaceTextureListener, VideoSink {

    private val renderer = EglRenderer("FCyberVideo").apply { init(eglContext, EglBase.CONFIG_PLAIN, GlRectDrawer()) }

    init { surfaceTextureListener = this }

    fun setMirrorX(mirror: Boolean) = renderer.setMirror(mirror)

    override fun onFrame(frame: VideoFrame) = renderer.onFrame(frame)

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        if (height > 0) renderer.setLayoutAspectRatio(width.toFloat() / height)
        renderer.createEglSurface(st)
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        if (height > 0) renderer.setLayoutAspectRatio(width.toFloat() / height)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        val done = CountDownLatch(1)
        renderer.releaseEglSurface { done.countDown() }
        try { done.await(1, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    fun releaseRenderer() = try { renderer.release() } catch (_: Exception) {}
}

/** Draws one WebRTC video track. [mirror] for the front camera, so it behaves like a mirror. */
@Composable
fun CallVideoView(
    track: VideoTrack,
    eglContext: EglBase.Context,
    modifier: Modifier = Modifier,
    mirror: Boolean = false,
    @Suppress("UNUSED_PARAMETER") overlay: Boolean = false,
) {
    val context = LocalContext.current
    // One view for the life of this composable (never re-created on recomposition: AndroidView only
    // ever shows the FIRST view its factory returned).
    val view = remember { TextureVideoView(context, eglContext) }
    DisposableEffect(view) {
        onDispose { view.releaseRenderer() }
    }
    DisposableEffect(track, view) {
        try { track.addSink(view) } catch (_: Exception) {}
        onDispose { try { track.removeSink(view) } catch (_: Exception) {} }
    }
    AndroidView(factory = { view }, modifier = modifier, update = { it.setMirrorX(mirror) })
}
