package org.oceanlive.nova.dashcam

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.MediaRecorder
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Records loop clips from one camera to the car's storage or a USB stick ([DashcamStore]): camera2 into a texture in
 * Nova, drawn into an H.264 encoder ([GlCamera], [ClipEncoder]), no audio, one file per [DashcamPlan.CLIP_MINUTES]
 * clip. The camera session stays open across clips; only the encoder and file change. Before every clip it deletes the oldest loop clips over the
 * budget or when the stick runs low. It never draws anything: nothing appears on screen while it records.
 *
 * All work runs on one thread. Errors (stick pulled, camera busy) are shown as the status and retried every
 * [RETRY_MS]; only that retry is ever cancelled, so a restart, a save or a quit queued behind it still runs.
 */
class DashcamRecorder(context: Context, private val store: DashcamStore) {
    private val app = context.applicationContext
    private val thread = HandlerThread("nova-dashcam").also { it.start() }
    private val handler = Handler(thread.looper)
    private val retry = Runnable { if (running) openCamera() }

    private var running = false
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var gl: GlCamera? = null
    private var cameraSurface: android.view.Surface? = null
    private var encoder: ClipEncoder? = null
    private var target: EGLSurface? = null
    private var clipStartNs = -1L
    private var clipName = ""
    private var clip: DashcamStore.Open? = null
    private var clipStarted = false
    /** The loop on the car's storage was deleted since recording moved to the stick. */
    private var loopCleared = false
    private var size: Pair<Int, Int>? = null
    private var lastStartMs = 0L
    /** Clips written since the dashcam started: never deleted by the loop, even if the clock was wrong. */
    private val session_ = HashSet<String>()
    /** The same names in the order they were made (the car's storage trims by this, not by the clock). */
    private val sessionOrder = ArrayList<String>()

    fun start() { handler.post { if (!running) { running = true; openCamera() } } }

    fun stop() {
        handler.post {
            running = false
            handler.removeCallbacks(retry)
            endClip(); closeCamera()
        }
    }

    /** Stops for good. If the camera is still opening, the thread waits for it so the camera is always closed. */
    fun quit() { stop(); handler.post { if (opening) quitPending = true else thread.quitSafely() } }
    private var opening = false
    private var quitPending = false
    private fun openDone() { opening = false; if (quitPending) { closeCamera(); thread.quitSafely() } }

    /** Moves the clips of the last minute (the current one too) to Saved. The current clip is finished first. */
    fun saveRecent() {
        handler.post {
            val wasRecording = encoder != null
            if (wasRecording) endClip()
            val clipMs = DashcamSettings.clipMinutes(app) * 60_000L
            if (store.internal && store.internalSavedBytes() >= DashcamSettings.INTERNAL_SAVED_MAX_BYTES) {
                _lastSave.value = "Saved is full (${DashcamSettings.INTERNAL_SAVED_MAX_BYTES shr 30} GB): copy the clips off, then delete them here"
                if (wasRecording && running) startClip()
                return@post
            }
            val n = runCatching {
                val picked = DashcamPlan.toSave(store.list(saved = false), System.currentTimeMillis(), DashcamSettings.SAVE_WINDOW_MS, clipMs)
                store.save(picked.map { it.name })
            }.getOrDefault(0)
            _lastSave.value = if (n == 0) "Nothing to save yet" else "Saved $n clip${if (n == 1) "" else "s"}"
            if (wasRecording && running) startClip()
        }
    }

    private fun retryLater(why: String) {
        DashcamSettings.setStatus(why)
        endClip(); closeCamera()
        handler.removeCallbacks(retry)
        if (running) handler.postDelayed(retry, RETRY_MS)
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (!running || device != null) return
        val hasPerm = app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val picked = DashcamPlan.pickCamera(if (hasPerm) cameras(app) else emptyList(), DashcamSettings.camera(app))
        DashcamPlan.blocker(true, runCatching { store.available() }.getOrDefault(false), hasPerm, picked != null)?.let { return retryLater(it) }
        // On the car's own storage, check the space before opening the camera at all.
        if (store.internal) {
            trimLoop(store.internalFreeBytes())
            val free = store.internalFreeBytes()
            if (DashcamPlan.tooFull(true, free, DashcamSettings.reserveBytes(app)))
                return retryLater("Paused: the car's storage is nearly full (${(free ?: 0) / 1_000_000} MB free)")
        }
        size = DashcamPlan.pickSize(picked!!.sizes) ?: return retryLater("Camera ${picked.id} has no size to record")
        val m = app.getSystemService(CameraManager::class.java) ?: return retryLater("No camera service")
        DashcamSettings.setStatus("Opening camera ${picked.id}…")
        opening = true
        runCatching {
            m.openCamera(picked.id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    device = d
                    if (running && !quitPending) startCamera() else closeCamera()
                    openDone()
                }
                override fun onDisconnected(d: CameraDevice) { d.close(); if (device === d) device = null; openDone(); retryLater("Camera disconnected") }
                override fun onError(d: CameraDevice, error: Int) { d.close(); if (device === d) device = null; openDone(); retryLater("Camera error $error") }
            }, handler)
        }.onFailure { opening = false; retryLater("Can't open the camera: ${it.message}") }
    }

    private fun startClip() {
        if (device == null) return retryLater("Camera closed")
        val (w, h) = size ?: return retryLater("No size")
        // One second per name: never reuse a second, or the stick would rename the file and the loop lose track of it.
        var start = maxOf(System.currentTimeMillis(), lastStartMs + 1000)
        // After a reboot with a reset clock a name can come round again: never reuse one on the car's storage.
        var tries = 0
        while (store.internalHas(DashcamPlan.clipName(start)) && tries++ < 3600) start += 1000
        lastStartMs = start
        val name = DashcamPlan.clipName(start)
        val out = runCatching { store.create(name) }.getOrNull() ?: return retryLater("Can't write to ${store.label}")
        clip = out; clipStarted = false; clipName = name
        session_ += name; sessionOrder += name
        trimLoop(store.freeBytes(out.pfd))
        // The car's own storage is shared with Fisker's software: never record into its last INTERNAL_RESERVE_BYTES.
        val freeNow = store.freeBytes(out.pfd)
        if (DashcamPlan.tooFull(store.internal, freeNow, DashcamSettings.reserveBytes(app))) {
            runCatching { out.pfd.close() }; runCatching { store.delete(out.uri) }
            clip = null; session_ -= name; sessionOrder -= name
            return retryLater("Paused: the car's storage is nearly full (${(freeNow ?: 0) / 1_000_000} MB free)")
        }
        val g = gl ?: return retryLater("Camera closed")
        val enc = runCatching { ClipEncoder(w, h, DashcamPlan.bitrate(w, h), out.pfd.fileDescriptor) }
            .getOrElse { return retryLater("Can't start the encoder: ${it.message}") }
        encoder = enc
        recordingNow = true
        target = runCatching { g.windowSurface(enc.input) }.getOrElse { return retryLater("Can't draw into the encoder: ${it.message}") }
        clipStartNs = -1L
        DashcamSettings.setStatus("Waiting for the camera's first frame…")
    }

    /** Once the camera is open: the texture, then one repeating request into it for as long as the camera stays open. */
    private fun startCamera() {
        val d = device ?: return retryLater("Camera closed")
        val (w, h) = size ?: return retryLater("No size")
        val g = runCatching { GlCamera(w, h) }.getOrElse { return retryLater("Graphics failed: ${it.message}") }
        gl = g
        g.texture.setOnFrameAvailableListener({ onFrame() }, handler)
        val surface = android.view.Surface(g.texture).also { cameraSurface = it }
        @Suppress("DEPRECATION")
        runCatching {
            d.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device !== d) { s.close(); return }
                    session = s
                    runCatching {
                        val req = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(surface) }.build()
                        s.setRepeatingRequest(req, null, handler)
                    }.onSuccess { if (running) startClip() }.onFailure { retryLater("Can't start the camera: ${it.message}") }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { if (device === d) retryLater("Camera won't stream at ${w}x$h") }
            }, handler)
        }.onFailure { retryLater("Camera session failed: ${it.message}") }
    }

    /** Each camera frame: into the texture, then into the current clip (if any); a new clip once this one is long enough. */
    private fun onFrame() {
        val g = gl ?: return
        val ts = runCatching { g.latch() }.getOrElse { return retryLater("Camera frame failed: ${it.message}") }
        val enc = encoder ?: return
        val t = target ?: return
        val now = if (ts > 0) ts else System.nanoTime()
        if (clipStartNs < 0) clipStartNs = now
        runCatching { g.draw(t, enc.width, enc.height, now); enc.drain(false) }
            .onFailure { return retryLater("Recording failed: ${it.message}") }
        if (!clipStarted && enc.samples > 0) {
            clipStarted = true
            DashcamSettings.setStatus("Recording $clipName (${enc.width}x${enc.height})")
            // recording to the stick works: only now does the old loop on the car's storage go
            if (store.internal) loopCleared = false
            else if (!loopCleared) { loopCleared = true; kotlin.concurrent.thread(isDaemon = true, name = "dashcam-clear") { runCatching { store.clearInternalLoop() } } }
        }
        if (now - clipStartNs >= DashcamSettings.clipMinutes(app) * 60_000L * 1_000_000L) nextClip()
    }

    private fun nextClip() {
        endClip()
        if (running) startClip()
    }

    /** Stops the current clip and closes its file. A clip that never started (or failed to finish) is deleted. */
    private fun endClip() {
        val enc = encoder
        encoder = null
        recordingNow = false
        target?.let { t -> runCatching { gl?.releaseSurface(t) } }
        target = null
        // finish() says whether the file holds playable video (the first samples may only come out at the end).
        val good = enc != null && runCatching { enc.finish() }.getOrDefault(false)
        val c = clip
        clip = null; clipStarted = false
        if (c != null) {
            runCatching { c.pfd.close() }
            if (!good) {
                runCatching { store.delete(c.uri) }
                session_ -= clipName; sessionOrder.remove(clipName)   // a deleted clip never holds a protected slot
            }
        }
    }

    /** Deletes the oldest loop clips over the budget or when the stick runs low; never this session's clips. */
    private fun trimLoop(free: Long?) = runCatching {
        val budget = DashcamSettings.loopGb(app) * 1024L * 1024 * 1024
        val loop = store.list(saved = false)
        // On a USB stick this drive's clips are never deleted (a wrong clock can't eat them). On the car's own
        // storage the budget is small and shared, so this drive's clips count too, except the one being written and
        // the one before (by the order they were made, not their names).
        val gone = if (store.internal) DashcamPlan.toDeleteInternal(loop, sessionOrder, budget, free, DashcamSettings.reserveBytes(app))
        else {
            val older = loop.filter { it.name !in session_ }
            val usedBySession = loop.filter { it.name in session_ }.sumOf { it.sizeBytes }
            DashcamPlan.toDelete(older, budget - usedBySession, free, DashcamSettings.reserveBytes(app), keepNewest = 0)
        }
        if (gone.isNotEmpty()) store.deleteLoop(gone.map { it.name })
    }.onFailure { Log.i(TAG, "trim: ${it.message}") }

    private fun closeCamera() {
        runCatching { session?.stopRepeating() }; runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        runCatching { cameraSurface?.release() }; cameraSurface = null
        runCatching { gl?.release() }; gl = null
    }

    companion object {
        private const val TAG = "Dashcam"
        private const val RETRY_MS = 15_000L

        /** A clip is being written right now (Nova's after-compile restart waits for it to end, icc/Grants.kt). */
        @Volatile var recordingNow = false
            private set

        private val _lastSave = MutableStateFlow("")
        /** The result of the last "Save last minute", for Settings. */
        val lastSave: StateFlow<String> = _lastSave.asStateFlow()

        fun cameras(context: Context): List<DashcamPlan.Cam> = runCatching {
            val m = context.getSystemService(CameraManager::class.java) ?: return emptyList()
            m.cameraIdList.map { id ->
                val ch = m.getCameraCharacteristics(id)
                val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = map?.getOutputSizes(MediaRecorder::class.java)?.map { it.width to it.height }.orEmpty()
                DashcamPlan.Cam(id, ch.get(CameraCharacteristics.LENS_FACING), sizes)
            }
        }.getOrDefault(emptyList())
    }
}
