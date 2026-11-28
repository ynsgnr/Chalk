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

class CalibException(val fault: Fault) : Exception(fault.message)

data class FrameResult(val accepted: Boolean, val corners: Int, val total: Int, val reason: String? = null)

/** Collects ChArUco frames (7x10, 24 mm squares, 18 mm markers, DICT_4X4_50) and solves the lens calibration. */
class Calibrator {
    private val board = CharucoBoard(Size(7.0, 10.0), 24f, 18f, Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50))
    private val detector = CharucoDetector(board)
    private val obj = ArrayList<Mat>()
    private val img = ArrayList<Mat>()
    private var size: Size? = null

    val total get() = obj.size

    fun addFrame(jpeg: ByteArray): FrameResult {
        val im = decode(jpeg)
        if (im.empty()) return FrameResult(false, 0, total, "unreadable image")
        val s = size ?: im.size().also { size = it }
        if (im.size() != s) return FrameResult(false, 0, total, "image size differs from earlier frames")
        val cc = Mat()
        val ci = Mat()
        detector.detectBoard(im, cc, ci)
        val n = ci.rows()
        if (n < MIN_CORNERS) return FrameResult(false, n, total, "only $n corners, need $MIN_CORNERS")
        val all = board.chessboardCorners.toArray()
        obj.add(MatOfPoint3f(*Array(n) { all[ci.get(it, 0)[0].toInt()] }))
        img.add(MatOfPoint2f(*Array(n) { Point(cc.get(it, 0)[0], cc.get(it, 0)[1]) }))
        return FrameResult(true, n, total)
    }

    fun solve(settings: CaptureSettings): Calib {
        if (total < MIN_FRAMES) throw fail("Only $total calibration frames, need $MIN_FRAMES", "capture more frames")
        val k = Mat()
        val d = Mat()
        val rms = Calib3d.calibrateCamera(obj, img, size, k, d, ArrayList(), ArrayList())
        if (rms > MAX_RMS) throw fail("Calibration RMS ${f(rms, 2)} px > $MAX_RMS limit", "recapture frames with the board flat and sharp")
        val kk = DoubleArray(9).also { k.get(0, 0, it) }
        val dd = DoubleArray(d.total().toInt()).also { d.get(0, 0, it) }
        return Calib(kk, dd, rms, total, settings)
    }

    private fun fail(msg: String, action: String) = CalibException(Fault("calibration_failed", msg, action))

    companion object {
        const val MIN_CORNERS = 20
        const val MIN_FRAMES = 20
        const val MAX_RMS = 0.7
    }
}
