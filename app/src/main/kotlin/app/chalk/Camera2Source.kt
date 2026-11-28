package app.chalk

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import chalk.core.CaptureSettings
import chalk.core.Shot
import chalk.server.CameraSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** Camera2 implementation: one persistent session (low-res YUV preview + full-res JPEG), all 3A locked. */
@SuppressLint("MissingPermission")
class Camera2Source(
    private val ctx: Context,
    private val cfg: LockConfig = LockConfig(),
    private val onLost: () -> Unit = {},
) : CameraSource {
    /** Capture lock values; distance in metres to the sheet, exposure in ms. Tune via [Prefs]. */
    data class LockConfig(val distanceM: Float = 0.35f, val exposureMs: Double = 10.0, val iso: Int = 200, val tele: Boolean = false)

    private val mgr = ctx.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("chalk-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var stillReader: ImageReader? = null
    private var previewReader: ImageReader? = null
    private lateinit var chars: CameraCharacteristics
    private lateinit var lock: CaptureSettings
    private var physicalId: String? = null
    @Volatile private var latestPreview: ByteArray? = null
    @Volatile private var lastPreviewMs = 0L
    @Volatile private var lastMeta: String? = null

    private class Pending(val cont: Continuation<Shot>, var jpeg: ByteArray? = null, var result: TotalCaptureResult? = null)
    private var pending: Pending? = null

    override val settings: CaptureSettings get() = lock
    override fun preview(): ByteArray? = latestPreview
    /** meta.json of the last shot (for the X-Chalk-Meta header). */
    fun lastMetaJson(): String? = lastMeta

    /** Blocking; call off the main thread. */
    fun start() {
        val (logical, physical) = pickCamera()
        physicalId = physical
        chars = mgr.getCameraCharacteristics(physical ?: logical)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val jpegSize = (map.getOutputSizes(ImageFormat.JPEG).toList() + (map.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList() ?: emptyList()))
            .maxBy { it.width.toLong() * it.height }
        Log.i(TAG, "jpeg size chosen ${jpegSize.width}x${jpegSize.height}")
        val prevSize = previewSize(map.getOutputSizes(ImageFormat.YUV_420_888).toList(), jpegSize)
        val awbModes = chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf()
        val minFocus = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val oisOn = (chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf())
            .let { it.isNotEmpty() && !it.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF) }
        val expNs = (cfg.exposureMs * 1e6).toLong().let { if (expRange != null) clampTo(it, expRange.lower, expRange.upper) else it }
        lock = CaptureSettings(
            focusDiopters = focusDiopters(cfg.distanceM, minFocus),
            exposureNs = expNs,
            iso = if (isoRange != null) clampTo(cfg.iso, isoRange.lower, isoRange.upper) else cfg.iso,
            whiteBalance = if (awbModes.contains(CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)) "daylight" else "auto-locked", ois = oisOn,
            width = jpegSize.width, height = jpegSize.height,
            cameraId = if (physical != null) "$logical/$physical" else logical,
        )
        Log.i(TAG, "camera lock: $lock preview=$prevSize minFocus=$minFocus")

        stillReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2).also {
            it.setOnImageAvailableListener({ r -> onStill(r) }, handler)
        }
        previewReader = ImageReader.newInstance(prevSize.width, prevSize.height, ImageFormat.YUV_420_888, 2).also {
            it.setOnImageAvailableListener({ r -> onPreview(r) }, handler)
        }
        openAndConfigure(logical)
    }

    fun close() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { stillReader?.close() }
        runCatching { previewReader?.close() }
        thread.quitSafely()
    }

    /** Back camera: the main one, or (cfg.tele) the longest focal length incl. physical sub-cameras. */
    private fun pickCamera(): Pair<String, String?> {
        data class C(val logical: String, val physical: String?, val focal: Float)
        val all = mutableListOf<C>()
        for (id in mgr.cameraIdList) {
            val c = mgr.getCameraCharacteristics(id)
            if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
            all += C(id, null, c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f)
            if (Build.VERSION.SDK_INT >= 28) for (p in c.physicalCameraIds) {
                val f = runCatching { mgr.getCameraCharacteristics(p).get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() }.getOrNull() ?: 0f
                all += C(id, p, f)
            }
        }
        require(all.isNotEmpty()) { "no back camera" }
        val main = all.first()
        val tele = all.maxBy { it.focal }
        Log.i(TAG, "cameras: " + all.joinToString { "${it.logical}/${it.physical} f=${it.focal}" } +
            " tele=${tele.logical}/${tele.physical} (${if (tele.focal > main.focal * 1.5f) "available" else "not distinct"})")
        val use = if (cfg.tele && tele.focal > main.focal * 1.5f) tele else main
        return use.logical to use.physical
    }

    private fun previewSize(sizes: List<Size>, jpeg: Size): Size {
        val aspect = jpeg.width.toDouble() / jpeg.height
        return sizes.filter { it.width <= 800 && Math.abs(it.width.toDouble() / it.height - aspect) < 0.02 }
            .maxByOrNull { it.width * it.height } ?: sizes.minBy { it.width * it.height }
    }

    private fun openAndConfigure(id: String) {
        val opened = CountDownLatch(1)
        mgr.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) { device = d; opened.countDown() }
            override fun onDisconnected(d: CameraDevice) { lost(d, "camera disconnected") }
            override fun onError(d: CameraDevice, e: Int) { lost(d, "camera error $e"); opened.countDown() }
        }, handler)
        check(opened.await(10, TimeUnit.SECONDS) && device != null) { "camera did not open" }

        val outs = listOf(stillReader!!.surface, previewReader!!.surface).map { s ->
            OutputConfiguration(s).also { if (Build.VERSION.SDK_INT >= 28) physicalId?.let { p -> it.setPhysicalCameraId(p) } }
        }
        val ready = CountDownLatch(1)
        val cb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) { session = s; ready.countDown() }
            override fun onConfigureFailed(s: CameraCaptureSession) { Log.e(TAG, "session configure failed"); ready.countDown() }
        }
        @Suppress("DEPRECATION") // SessionConfiguration needs API 28; this works on 24..35
        device!!.createCaptureSessionByOutputConfigurations(outs, cb, handler)
        check(ready.await(10, TimeUnit.SECONDS) && session != null) { "capture session failed" }

        val req = device!!.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(previewReader!!.surface); applyLock(this)
        }.build()
        session!!.setRepeatingRequest(req, null, handler)
    }

    private fun lost(d: CameraDevice, why: String) {
        Log.w(TAG, why)
        session = null; device = null
        d.close()
        AppState.serviceUp = false
        onLost()
    }

    private fun applyLock(b: CaptureRequest.Builder) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, lock.exposureNs)
        b.set(CaptureRequest.SENSOR_SENSITIVITY, lock.iso)
        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
        b.set(CaptureRequest.LENS_FOCUS_DISTANCE, lock.focusDiopters)
        b.set(CaptureRequest.CONTROL_AE_LOCK, true)
        if (lock.whiteBalance == "daylight") b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
        else { b.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO); b.set(CaptureRequest.CONTROL_AWB_LOCK, true) }
        b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
        b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
        val ois = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()
        if (ois.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)) b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        // Calibration needs the raw lens geometry: no HAL distortion correction if it can be switched off.
        if (Build.VERSION.SDK_INT >= 28 &&
            (chars.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES) ?: intArrayOf()).contains(CaptureRequest.DISTORTION_CORRECTION_MODE_OFF)
        ) b.set(CaptureRequest.DISTORTION_CORRECTION_MODE, CaptureRequest.DISTORTION_CORRECTION_MODE_OFF)
    }

    override suspend fun capture(): Shot = suspendCoroutine { cont ->
        synchronized(this) {
            if (pending != null) { cont.resumeWithException(IllegalStateException("capture already running")); return@suspendCoroutine }
            val s = session
            if (s == null) { cont.resumeWithException(IllegalStateException("camera not ready")); return@suspendCoroutine }
            val p = Pending(cont).also { pending = it }
            try {
                val req = device!!.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(stillReader!!.surface); applyLock(this)
                    set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                    set(CaptureRequest.JPEG_ORIENTATION, 0)
                }.build()
                s.capture(req, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(se: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) { p.result = res; tryFinish(p) }
                    override fun onCaptureFailed(se: CameraCaptureSession, r: CaptureRequest, f: android.hardware.camera2.CaptureFailure) { fail(p, "capture failed reason=${f.reason}") }
                }, handler)
                handler.postDelayed({ fail(p, "capture timeout") }, 10_000)
            } catch (e: Exception) { fail(p, e.toString()) }
        }
    }

    private fun onStill(r: ImageReader) {
        val img = r.acquireLatestImage() ?: return
        val bytes = try { img.planes[0].buffer.let { b -> ByteArray(b.remaining()).also { b.get(it) } } } finally { img.close() }
        synchronized(this) { pending?.let { it.jpeg = bytes; tryFinish(it) } }
    }

    private fun tryFinish(p: Pending) = synchronized(this) {
        if (pending !== p || p.jpeg == null || p.result == null) return@synchronized
        pending = null
        val now = System.currentTimeMillis()
        val res = p.result!!
        val extra = mapOf(
            "actualExposureNs" to res.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            "actualIso" to res.get(CaptureResult.SENSOR_SENSITIVITY),
            "actualFocusDiopters" to res.get(CaptureResult.LENS_FOCUS_DISTANCE),
            "afMode" to res.get(CaptureResult.CONTROL_AF_MODE),
            "oisMode" to res.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE),
            "jpegBytes" to p.jpeg!!.size,
            "aeLock" to true, "awbLock" to (lock.whiteBalance != "daylight"),
            "noiseReduction" to "FAST", "edgeMode" to "FAST",
            "applied" to "AE off, AF off, OIS off if available, distortion correction off if available",
        )
        val meta = metaJson(lock, now, extra)
        lastMeta = meta
        runCatching { File(ctx.filesDir, "shots").apply { mkdirs() }.let { File(it, "$now.meta.json").writeText(meta) } }
        Log.i(TAG, "shot $meta")
        p.cont.resume(Shot(p.jpeg!!, lock, now))
    }

    private fun fail(p: Pending, why: String) = synchronized(this) {
        if (pending !== p) return@synchronized
        pending = null
        Log.e(TAG, why)
        p.cont.resumeWithException(IllegalStateException(why))
    }

    private fun onPreview(r: ImageReader) {
        val img = r.acquireLatestImage() ?: return
        try {
            val now = System.currentTimeMillis()
            if (now - lastPreviewMs < 250) return
            lastPreviewMs = now
            val (w, h) = img.width to img.height
            fun plane(i: Int) = img.planes[i].buffer.let { b -> ByteArray(b.remaining()).also { b.get(it) } }
            val nv = yuvToNv21(w, h, plane(0), img.planes[0].rowStride, plane(1), plane(2), img.planes[1].rowStride, img.planes[1].pixelStride)
            val out = ByteArrayOutputStream()
            YuvImage(nv, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 70, out)
            latestPreview = out.toByteArray()
        } catch (e: Exception) { Log.w(TAG, "preview frame dropped: $e") } finally { img.close() }
    }

    companion object { const val TAG = "Chalk" }
}
