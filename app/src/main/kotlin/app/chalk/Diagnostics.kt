package app.chalk

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Debug
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.DetectorParameters
import org.opencv.objdetect.Objdetect
import org.opencv.objdetect.RefineParameters
import java.io.File

/** Phase-0 probes: everything is logged to logcat tag `Chalk` with prefix `diag:`. Blocking; run off the main thread. */
object Diagnostics {
    private const val TAG = "Chalk"
    private fun log(s: String) = Log.i(TAG, "diag: $s")

    fun run(ctx: Context) {
        runCatching { cameras(ctx) }.onFailure { Log.e(TAG, "diag cameras failed", it) }
        val loaded = runCatching { opencv() }.onFailure { Log.e(TAG, "diag opencv failed", it) }.getOrDefault(false)
        if (!loaded) return
        runCatching { aruco(ctx) }.onFailure { Log.e(TAG, "diag aruco failed", it) }
        runCatching { warpTiming() }.onFailure { Log.e(TAG, "diag warp failed", it) }
    }

    private fun cameras(ctx: Context) {
        val mgr = ctx.getSystemService(CameraManager::class.java)
        log("device ${Build.MANUFACTURER} ${Build.MODEL} sdk=${Build.VERSION.SDK_INT} abi=${Build.SUPPORTED_ABIS.joinToString()}")
        fun dump(id: String, c: CC, tag: String) {
            val map = c.get(CC.SCALER_STREAM_CONFIGURATION_MAP)
            val jpeg = map?.getOutputSizes(ImageFormat.JPEG)?.sortedByDescending { it.width.toLong() * it.height }
            val hi = map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.sortedByDescending { it.width.toLong() * it.height }
            val level = when (c.get(CC.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                CC.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"; CC.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                CC.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"; CC.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                CC.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"; else -> "?"
            }
            val phys = if (Build.VERSION.SDK_INT >= 28) c.physicalCameraIds.joinToString() else "n/a"
            log("$tag id=$id facing=${c.get(CC.LENS_FACING)} level=$level caps=${c.get(CC.REQUEST_AVAILABLE_CAPABILITIES)?.joinToString()}")
            log("$tag id=$id physicalIds=[$phys] ois=${c.get(CC.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.joinToString()} " +
                "minFocusDiopters=${c.get(CC.LENS_INFO_MINIMUM_FOCUS_DISTANCE)} focal=${c.get(CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.joinToString()} " +
                "afModes=${c.get(CC.CONTROL_AF_AVAILABLE_MODES)?.joinToString()} awbModes=${c.get(CC.CONTROL_AWB_AVAILABLE_MODES)?.joinToString()}")
            log("$tag id=$id sensor=${c.get(CC.SENSOR_INFO_PHYSICAL_SIZE)}mm pixelArray=${c.get(CC.SENSOR_INFO_PIXEL_ARRAY_SIZE)} " +
                "exposure=${c.get(CC.SENSOR_INFO_EXPOSURE_TIME_RANGE)} iso=${c.get(CC.SENSOR_INFO_SENSITIVITY_RANGE)} " +
                "distortionModes=${if (Build.VERSION.SDK_INT >= 28) c.get(CC.DISTORTION_CORRECTION_AVAILABLE_MODES)?.joinToString() else "n/a"}")
            log("$tag id=$id jpegSizes(top5)=${jpeg?.take(5)} highRes=${hi?.take(3)}")
        }
        for (id in mgr.cameraIdList) {
            val c = mgr.getCameraCharacteristics(id)
            dump(id, c, "cam")
            if (Build.VERSION.SDK_INT >= 28) for (p in c.physicalCameraIds)
                runCatching { dump(p, mgr.getCameraCharacteristics(p), "  physical-of-$id") }
                    .onFailure { log("physical $p of $id: characteristics unavailable ($it)") }
        }
    }

    private fun opencv(): Boolean {
        val ok = OpenCVLoader.initLocal()
        log("opencv load=$ok version=${Core.VERSION} native=${Core.getVersionString()}")
        return ok
    }

    private fun aruco(ctx: Context) {
        val f = File(ctx.filesDir, "diag.jpg")
        val bytes = when {
            f.exists() -> f.readBytes()
            else -> runCatching { ctx.assets.open("diag.jpg").use { it.readBytes() } }.getOrNull()
        }
        if (bytes == null) { log("aruco: no test image (push to ${f.path} or add assets/diag.jpg), skipped"); return }
        val img = Imgcodecs.imdecode(org.opencv.core.MatOfByte(*bytes), Imgcodecs.IMREAD_GRAYSCALE)
        val det = ArucoDetector(Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50), DetectorParameters(), RefineParameters())
        val corners = ArrayList<Mat>(); val ids = Mat()
        val t0 = System.nanoTime()
        det.detectMarkers(img, corners, ids)
        val found = (0 until ids.rows()).map { ids.get(it, 0)[0].toInt() }.sorted()
        log("aruco: image=${img.cols()}x${img.rows()} ids=$found expected=44..47 ms=${(System.nanoTime() - t0) / 1_000_000}")
        img.release(); ids.release(); corners.forEach { it.release() }
    }

    private fun warpTiming() {
        val src = Mat(3000, 4000, CvType.CV_8UC3, Scalar(90.0, 120.0, 150.0)) // 12 MP
        val dst = Mat()
        val m = Imgproc.getPerspectiveTransform(
            MatOfPoint2f(Point(300.0, 200.0), Point(3700.0, 260.0), Point(3650.0, 2800.0), Point(350.0, 2750.0)),
            MatOfPoint2f(Point(0.0, 0.0), Point(2100.0, 0.0), Point(2100.0, 2970.0), Point(0.0, 2970.0)),
        )
        val rt = Runtime.getRuntime()
        var peakJava = 0L; var peakNative = 0L
        fun sample() {
            peakJava = maxOf(peakJava, rt.totalMemory() - rt.freeMemory())
            peakNative = maxOf(peakNative, Debug.getNativeHeapAllocatedSize())
        }
        sample()
        val t0 = System.nanoTime()
        Imgproc.warpPerspective(src, dst, m, Size(2100.0, 2970.0), Imgproc.INTER_LINEAR)
        val ms = (System.nanoTime() - t0) / 1_000_000
        sample()
        val hwm = runCatching { File("/proc/self/status").readLines().first { it.startsWith("VmHWM") } }.getOrDefault("VmHWM n/a")
        log("warpPerspective 12MP(4000x3000)->2100x2970 ms=$ms peakJavaHeapMB=${peakJava shr 20} peakNativeHeapMB=${peakNative shr 20} $hwm maxHeapMB=${rt.maxMemory() shr 20}")
        src.release(); dst.release(); m.release()
    }
}
