package org.oceanlive.nova.cluster

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.link.Gear

/*
 * THE ONLY MOVING PICTURE ON THE DRIVER DISPLAY.
 *
 * The driver display shows nothing but Nova's own Compose UI (docs/nova-app.md, "Driver display", the
 * no-video rule). The single exception is the reverse camera, and only while the gear is R (plus a short
 * hold, [ReverseGate]). This file is the only place in cluster/ or ui/Cluster*.kt allowed to touch a
 * camera, a Surface or a TextureView; ClusterNoVideoTest checks that.
 */

enum class CameraStatus { OFF, STARTING, LIVE, UNAVAILABLE }

/** Where the reverse picture comes from. The screen asks for [Feed] only while [ReverseGate] says so. */
interface ReverseCameraSource {
    val status: StateFlow<CameraStatus>

    /** The live picture, filling [modifier]. Composed only while the camera panel is shown. */
    @Composable fun Feed(modifier: Modifier)
}

/**
 * Shows the camera as soon as the gear is R and hides it [holdMs] after leaving R, so a quick R-N-R or a
 * gear signal that flickers doesn't flash the panel on and off. Pure: give it the gear and a clock.
 */
class ReverseGate(val holdMs: Long = HOLD_MS) {
    private var visible = false
    private var leftAt: Long? = null

    fun update(gear: Gear?, nowMs: Long): Boolean {
        if (gear == Gear.R) {
            visible = true; leftAt = null
        } else if (visible) {
            val left = leftAt ?: nowMs.also { leftAt = it }
            if (nowMs - left >= holdMs) { visible = false; leftAt = null }
        }
        return visible
    }

    /** How long until [update] may answer differently with the same gear; null if it won't by itself. */
    fun msUntilChange(nowMs: Long): Long? = leftAt?.let { (it + holdMs - nowMs).coerceAtLeast(0) }

    companion object { const val HOLD_MS = 1000L }
}

/** The gate as Compose state: true while the camera panel should be on screen. */
@Composable
fun rememberReverseVisible(gear: Gear?, clock: () -> Long = { System.nanoTime() / 1_000_000 }): Boolean {
    val gate = remember { ReverseGate() }
    var visible by remember { mutableStateOf(gate.update(gear, clock())) }
    LaunchedEffect(gear) {
        visible = gate.update(gear, clock())
        while (true) {
            val wait = gate.msUntilChange(clock()) ?: break
            delay(wait + 1)
            visible = gate.update(gear, clock())
        }
    }
    return visible
}

/**
 * The real camera: the video card's CSI capture of the centre display's stream (which carries the factory
 * reverse camera while in R), through camera2.
 *
 * STUB: the capture hardware isn't built yet. It looks for an external camera (how a CSI capture bridge
 * usually appears) and shows it on a TextureView. TODO(hardware): confirm the camera id and size the
 * Nova image gives the capture, its colour format and latency, and whether the image needs cropping to the
 * camera area of the centre display's picture. Needs the CAMERA permission (granted to the privileged app
 * by the Nova image). Without a camera it says [CameraStatus.UNAVAILABLE] and the screen says so: it never
 * shows a made-up picture on a real car.
 */
class Camera2ReverseCamera(context: Context) : ReverseCameraSource {
    private val app = context.applicationContext
    private val _status = MutableStateFlow(CameraStatus.OFF)
    override val status: StateFlow<CameraStatus> = _status.asStateFlow()

    /** The picture wanted now (main thread); one that ended can't change the status any more. */
    private var feed: Feeding? = null

    private fun cameraId(m: CameraManager): String? = runCatching {
        m.cameraIdList.firstOrNull { id ->
            m.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_EXTERNAL
        }
    }.getOrNull()

    @Synchronized private fun open(texture: SurfaceTexture) {
        close()
        _status.value = CameraStatus.STARTING
        feed = Feeding(texture).also { it.start() }
    }

    @Synchronized private fun close() {
        feed?.end(); feed = null
        _status.value = CameraStatus.OFF
    }

    @Synchronized private fun say(from: Feeding, s: CameraStatus) { if (feed === from) _status.value = s }

    /**
     * One use of the camera, from the texture appearing to its end. Everything runs on its own thread: opening and
     * closing a camera can take a second, which the driver display's drawing must not wait for. A camera that opens
     * after the end is closed at once, and the thread waits for that answer.
     */
    private inner class Feeding(private val texture: SurfaceTexture) {
        private val thread = HandlerThread("nova-reverse-camera").also { it.start() }
        private val handler = Handler(thread.looper)
        private var over = false
        private var opening = false
        private var device: CameraDevice? = null
        private var session: CameraCaptureSession? = null
        private var surface: Surface? = null

        fun start() { handler.post { runCatching { connect() }.onFailure { failed() } } }

        fun end() { handler.post { over = true; release(); if (!opening) thread.quitSafely() } }

        /** Runs [then] once the camera has let go of the texture (at once if it has already). */
        fun afterwards(then: () -> Unit) { if (!handler.post(then)) then() }

        private fun failed() { release(); say(this, CameraStatus.UNAVAILABLE) }

        private fun release() {
            runCatching { session?.close() }; session = null
            runCatching { device?.close() }; device = null
            runCatching { surface?.release() }; surface = null
        }

        /** The camera answered: whether it is still wanted. */
        private fun answered(): Boolean { opening = false; if (over) thread.quitSafely(); return !over }

        @SuppressLint("MissingPermission")
        private fun connect() {
            if (over) return
            val m = app.getSystemService(CameraManager::class.java)
            val id = m?.let(::cameraId)
            if (id == null || app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return failed()
            opening = true
            runCatching {
                m.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(d: CameraDevice) {
                        if (!answered()) { d.close(); return }
                        device = d
                        runCatching { stream(d) }.onFailure { failed() }
                    }
                    override fun onDisconnected(d: CameraDevice) { d.close(); if (answered()) failed() }
                    override fun onError(d: CameraDevice, error: Int) { d.close(); if (answered()) failed() }
                }, handler)
            }.onFailure { opening = false; failed() }
        }

        private fun stream(d: CameraDevice) {
            val target = Surface(texture).also { surface = it }
            @Suppress("DEPRECATION")
            d.createCaptureSession(listOf(target), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (over || device !== d) return
                    session = s
                    runCatching { s.setRepeatingRequest(d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(target) }.build(), null, handler) }
                        .onSuccess { say(this@Feeding, CameraStatus.LIVE) }
                        .onFailure { failed() }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { if (!over && device === d) failed() }
            }, handler)
        }
    }

    @Composable
    override fun Feed(modifier: Modifier) {
        DisposableEffect(Unit) { onDispose { close() } }
        AndroidView(modifier = modifier, factory = { c ->
            TextureView(c).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var feeding: Feeding? = null
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { open(st); feeding = feed }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                    /** false: the texture is released here, once the camera no longer draws into it. */
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        if (feed === feeding) close()
                        feeding?.afterwards { runCatching { st.release() } } ?: st.release()
                        feeding = null
                        return false
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        })
    }
}

/**
 * A still, drawn stand-in for the camera: a driveway with a parking bay behind the car. For the Demo drive,
 * the development preview and the screenshot tests only (labelled "Demo" on screen); never used on a real
 * car's display.
 */
class DemoReverseCamera : ReverseCameraSource {
    override val status: StateFlow<CameraStatus> = MutableStateFlow(CameraStatus.LIVE)

    @Composable
    override fun Feed(modifier: Modifier) {
        Canvas(modifier) {
            val w = size.width; val h = size.height
            // sky / wall, then the ground
            drawRect(Brush.verticalGradient(listOf(Color(0xFF2B3440), Color(0xFF3A4350)), endY = h * .38f), size = size.copy(height = h * .38f))
            drawRect(Brush.verticalGradient(listOf(Color(0xFF4A4E52), Color(0xFF2C2F33)), startY = h * .38f, endY = h),
                topLeft = Offset(0f, h * .38f), size = size.copy(height = h * .62f))
            // a wall with a garage door at the back
            drawRect(Color(0xFF55606C), topLeft = Offset(w * .3f, h * .12f), size = size.copy(width = w * .4f, height = h * .26f))
            for (i in 0..5) drawLine(Color(0x33000000), Offset(w * .3f, h * (.14f + i * .04f)), Offset(w * .7f, h * (.14f + i * .04f)), 2f)
            // the bay's painted lines, in perspective
            fun bay(x0: Float, x1: Float) = drawLine(Color(0xCCE8E4D8), Offset(x0 * w, h), Offset(x1 * w, h * .4f), w * .008f)
            bay(.04f, .3f); bay(.96f, .7f)
            drawLine(Color(0xCCE8E4D8), Offset(w * .3f, h * .4f), Offset(w * .7f, h * .4f), w * .006f)
            // a wheel stop
            val stop = Path().apply {
                moveTo(w * .4f, h * .47f); lineTo(w * .6f, h * .47f); lineTo(w * .61f, h * .5f); lineTo(w * .39f, h * .5f); close()
            }
            drawPath(stop, Color(0xFFB8A070))
            // lens vignette
            drawRect(Brush.radialGradient(listOf(Color.Transparent, Color(0x99000000)), center = Offset(w / 2, h / 2), radius = w * .7f))
        }
    }
}
