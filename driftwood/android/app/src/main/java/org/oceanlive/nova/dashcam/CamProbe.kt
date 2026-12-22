package org.oceanlive.nova.dashcam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Which stream the car's camera HAL really delivers (remote diagnostics: "nova-camprobe"). It claims PRIVATE, YUV
 * and JPEG at six sizes, but refused 1920x1080 into a texture ("processNewStream failed with -22"). Each try opens
 * the camera, streams into one target for a few seconds, counts frames and closes it again. One JPEG still is taken
 * too: only its size is reported, the picture itself (the street, people) is not kept.
 *
 * Only in Park, stops as soon as the car leaves Park, and never holds the camera between tries. Blocking: call it
 * off the main thread.
 */
object CamProbe {
    private const val SECONDS = 3L
    const val COMMAND = "nova-camprobe"

    private fun parked() = org.oceanlive.nova.Hub.state.value.vehicle?.gear == org.oceanlive.nova.link.Gear.P

    @SuppressLint("MissingPermission")
    fun run(context: Context): String {
        val app = context.applicationContext
        val out = StringBuilder()
        if (!parked()) return "Not in Park (gear ${org.oceanlive.nova.Hub.state.value.vehicle?.gear}): the camera probe only runs in Park."
        val m = app.getSystemService(CameraManager::class.java) ?: return "No camera service"
        val thread = HandlerThread("nova-camprobe").also { it.start() }
        val h = Handler(thread.looper)
        try {
            for (id in m.cameraIdList) {
                val ch = m.getCameraCharacteristics(id)
                val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
                out.append("camera $id facing=${ch.get(CameraCharacteristics.LENS_FACING)} level=${ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}\n")
                val texSizes = map.getOutputSizes(android.graphics.SurfaceTexture::class.java).orEmpty().sortedBy { it.width * it.height }
                val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888).orEmpty().sortedBy { it.width * it.height }
                val jpegSizes = map.getOutputSizes(ImageFormat.JPEG).orEmpty().sortedBy { it.width * it.height }
                // Smallest first: the HAL is most likely to take those, and EVS's own stream is 920x512.
                for (s in yuvSizes) {
                    if (!parked()) { out.append("left Park: stopped\n"); return out.toString() }
                    out.append(tryReader(m, id, h, s.width, s.height, ImageFormat.YUV_420_888, CameraDevice.TEMPLATE_PREVIEW)).append('\n')
                }
                for (tpl in listOf(CameraDevice.TEMPLATE_PREVIEW, CameraDevice.TEMPLATE_RECORD)) for (s in texSizes) {
                    if (!parked()) { out.append("left Park: stopped\n"); return out.toString() }
                    out.append(tryTexture(m, id, h, s.width, s.height, tpl)).append('\n')
                }
                jpegSizes.firstOrNull { it.width >= 640 }?.let { s ->
                    if (parked()) out.append(tryJpeg(app, m, id, h, s.width, s.height)).append('\n')
                }
            }
        } catch (t: Throwable) {
            out.append("probe failed: ${t.javaClass.simpleName}: ${t.message}\n")
        } finally {
            thread.quitSafely()
        }
        return out.toString()
    }

    private fun tplName(t: Int) = if (t == CameraDevice.TEMPLATE_RECORD) "record" else if (t == CameraDevice.TEMPLATE_PREVIEW) "preview" else "still"
    private fun fmtName(f: Int) = when (f) { ImageFormat.YUV_420_888 -> "YUV"; ImageFormat.JPEG -> "JPEG"; else -> "fmt$f" }

    /** Opens the camera, streams [target] with [template] for [SECONDS] (or until [enough]), closes it. */
    @SuppressLint("MissingPermission")
    private fun stream(m: CameraManager, id: String, h: Handler, target: Surface, template: Int, enough: CountDownLatch?,
                       tweak: (CaptureRequest.Builder) -> Unit = {}): String {
        val done = CountDownLatch(1)
        var err = ""
        var dev: CameraDevice? = null
        var ses: CameraCaptureSession? = null
        var over = false                // set and read on [h] only: a camera that opens after this try ended is closed at once
        m.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) {
                if (over) { d.close(); return }
                dev = d
                @Suppress("DEPRECATION")
                runCatching {
                    d.createCaptureSession(listOf(target), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (over) return
                            ses = s
                            runCatching {
                                val b = d.createCaptureRequest(template).apply { addTarget(target) }
                                tweak(b)
                                s.setRepeatingRequest(b.build(), null, h)
                            }.onFailure { err = "request: ${it.message}"; done.countDown() }
                        }
                        override fun onConfigureFailed(s: CameraCaptureSession) { err = "configure failed"; done.countDown() }
                    }, h)
                }.onFailure { err = "session: ${it.message}"; done.countDown() }
            }
            override fun onDisconnected(d: CameraDevice) { err = "disconnected"; d.close(); done.countDown() }
            override fun onError(d: CameraDevice, e: Int) { err = "camera error $e"; d.close(); done.countDown() }
        }, h)
        val end = System.currentTimeMillis() + SECONDS * 1000
        while (System.currentTimeMillis() < end && done.count > 0 && (enough == null || enough.count > 0)) Thread.sleep(50)
        val closed = CountDownLatch(1)
        h.post { over = true; runCatching { ses?.close() }; runCatching { dev?.close() }; closed.countDown() }
        closed.await(3, TimeUnit.SECONDS)
        Thread.sleep(500)   // let the HAL settle before the next try
        return err
    }

    private fun tryReader(m: CameraManager, id: String, h: Handler, w: Int, hh: Int, fmt: Int, tpl: Int): String {
        val frames = AtomicInteger()
        val r = ImageReader.newInstance(w, hh, fmt, 4)
        // Guarded: the reader may be closed by the time its last picture is announced here.
        r.setOnImageAvailableListener({ rd -> runCatching { rd.acquireLatestImage()?.close(); frames.incrementAndGet() } }, h)
        val err = runCatching { stream(m, id, h, r.surface, tpl, null) }.getOrElse { "open: ${it.message}" }
        runCatching { r.close() }
        return "${fmtName(fmt)} ${w}x$hh ${tplName(tpl)}: ${frames.get()} frames in ${SECONDS}s${if (err.isNotEmpty()) " ($err)" else ""}"
    }

    private fun tryTexture(m: CameraManager, id: String, h: Handler, w: Int, hh: Int, tpl: Int): String {
        val frames = AtomicInteger()
        val made = CountDownLatch(1)
        var gl: GlCamera? = null
        h.post { gl = runCatching { GlCamera(w, hh) }.getOrNull(); made.countDown() }
        made.await(3, TimeUnit.SECONDS)
        val g = gl ?: return "texture ${w}x$hh ${tplName(tpl)}: graphics failed"
        g.texture.setOnFrameAvailableListener({ runCatching { g.latch() }; frames.incrementAndGet() }, h)
        val surface = Surface(g.texture)
        val err = runCatching { stream(m, id, h, surface, tpl, null) }.getOrElse { "open: ${it.message}" }
        val gone = CountDownLatch(1)
        h.post { runCatching { surface.release() }; runCatching { g.release() }; gone.countDown() }
        gone.await(3, TimeUnit.SECONDS)
        return "texture ${w}x$hh ${tplName(tpl)}: ${frames.get()} frames in ${SECONDS}s${if (err.isNotEmpty()) " ($err)" else ""}"
    }

    private fun tryJpeg(app: Context, m: CameraManager, id: String, h: Handler, w: Int, hh: Int): String {
        runCatching { File(app.getExternalFilesDir(null) ?: app.filesDir, "camprobe.jpg").delete() }     // kept by older versions
        val got = CountDownLatch(1)
        var size = 0
        val r = ImageReader.newInstance(w, hh, ImageFormat.JPEG, 2)
        r.setOnImageAvailableListener({ rd ->
            runCatching { rd.acquireLatestImage()?.use { img -> if (got.count > 0) { size = img.planes[0].buffer.remaining(); got.countDown() } } }
        }, h)
        val err = runCatching { stream(m, id, h, r.surface, CameraDevice.TEMPLATE_STILL_CAPTURE, got) }.getOrElse { "open: ${it.message}" }
        runCatching { r.close() }
        return if (got.count == 0L) "JPEG ${w}x$hh: a picture of $size bytes (not kept)"
        else "JPEG ${w}x$hh: no picture${if (err.isNotEmpty()) " ($err)" else ""}"
    }
}
