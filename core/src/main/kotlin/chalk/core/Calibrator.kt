package chalk.core

import org.opencv.calib3d.Calib3d
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.objdetect.CharucoBoard
import org.opencv.objdetect.CharucoDetector
import org.opencv.objdetect.Objdetect

class CalibException(fault: Fault) : FaultException(fault)

data class FrameResult(val accepted: Boolean, val corners: Int, val total: Int, val reason: String? = null)

/** Collects ChArUco frames (7x10, 24 mm squares, 18 mm markers, DICT_4X4_50) and solves the lens calibration. Thread-safe. */
class Calibrator {
    private val board = CharucoBoard(Size(7.0, 10.0), 24f, 18f, Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50))
    private val detector = CharucoDetector(board)
    private val obj = ArrayList<Mat>()
    private val img = ArrayList<Mat>()
    private var size: Size? = null

    val total @Synchronized get() = obj.size

    /** Drops all collected frames (start a new calibration). */
    @Synchronized fun reset() {
        (obj + img).forEach { it.release() }
        obj.clear(); img.clear(); size = null
    }

    @Synchronized fun addFrame(jpeg: ByteArray): FrameResult = Scope().use { s ->
        val im = s(decode(jpeg))
        if (im.empty()) return FrameResult(false, 0, obj.size, "unreadable image")
        val sz = size ?: im.size().also { size = it }
        if (im.size() != sz) return FrameResult(false, 0, obj.size, "image size differs from earlier frames")
        val cc = s(Mat())
        val ci = s(Mat())
        detector.detectBoard(im, cc, ci)
        val n = ci.rows()
        if (n < MIN_CORNERS) return FrameResult(false, n, obj.size, "only $n corners, need $MIN_CORNERS")
        val chess = board.chessboardCorners
        val all = chess.toArray()
        chess.release()
        obj.add(MatOfPoint3f(*Array(n) { all[ci.get(it, 0)[0].toInt()] }))
        img.add(MatOfPoint2f(*Array(n) { Point(cc.get(it, 0)[0], cc.get(it, 0)[1]) }))
        FrameResult(true, n, obj.size)
    }

    private class Fit(val rms: Double, val k: DoubleArray, val d: DoubleArray, val err: DoubleArray)

    private fun calibrate(keep: List<Int>): Fit = Scope().use { s ->
        val k = s(Mat()); val d = s(Mat()); val err = s(Mat())
        val rv = ArrayList<Mat>(); val tv = ArrayList<Mat>()
        val rms = try {
            Calib3d.calibrateCameraExtended(keep.map { obj[it] }, keep.map { img[it] }, size, k, d, rv, tv, s(Mat()), s(Mat()), err, Calib3d.CALIB_FIX_K3)
        } finally { (rv + tv).forEach { it.release() } }
        Fit(rms, DoubleArray(9).also { k.get(0, 0, it) }, DoubleArray(d.total().toInt()).also { d.get(0, 0, it) },
            DoubleArray(keep.size).also { err.get(0, 0, it) })
    }

    /** Fits all frames; while RMS is over the limit, drops the worst-fitting eighth (never below [MIN_FRAMES]) and refits. */
    @Synchronized fun solve(settings: CaptureSettings): Calib {
        if (obj.size < MIN_FRAMES) throw fail("Only ${obj.size} calibration frames, need $MIN_FRAMES", "capture more frames")
        var keep = obj.indices.toList()
        while (true) {
            val r = calibrate(keep)
            if (r.rms <= MAX_RMS) return Calib(r.k, r.d, r.rms, keep.size, settings)
            val drop = maxOf(1, keep.size / 8)
            if (!(r.rms.isFinite()) || keep.size - drop < MIN_FRAMES)
                throw fail("Calibration RMS ${f(r.rms, 2)} px > $MAX_RMS limit", "recapture frames with the board flat and sharp")
            keep = keep.indices.sortedBy { r.err[it] }.dropLast(drop).map { keep[it] }.sorted()
        }
    }

    private fun fail(msg: String, action: String) = CalibException(Fault("calibration_failed", msg, action))

    companion object {
        const val MIN_CORNERS = 20
        const val MIN_FRAMES = 20
        const val MAX_RMS = 0.7
    }
}
