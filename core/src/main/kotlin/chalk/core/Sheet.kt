package chalk.core

import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.DetectorParameters
import org.opencv.objdetect.Objdetect
import org.opencv.objdetect.RefineParameters
import java.util.Locale

/** Marker sheet geometry (ref/marker_sheet_params.json): 4 markers of 25 mm, 9 mm from the A4 edge. */
object Sheet {
    const val PPM = 10.0
    const val W_MM = 210.0
    const val H_MM = 297.0
    const val MARKER_MM = 25.0
    const val EDGE_MM = 9.0
    val names = mapOf(44 to "top-left", 45 to "top-right", 46 to "bottom-right", 47 to "bottom-left")

    /** Corner order TL, TR, BR, BL in sheet mm. */
    fun corners(id: Int): List<Pair<Double, Double>> {
        val x = if (id == 44 || id == 47) EDGE_MM else W_MM - EDGE_MM - MARKER_MM
        val y = if (id == 44 || id == 45) EDGE_MM else H_MM - EDGE_MM - MARKER_MM
        val s = MARKER_MM
        return listOf(x to y, x + s to y, x + s to y + s, x to y + s)
    }
}

/**
 * Where the four markers (44 top-left, 45 top-right, 46 bottom-right, 47 bottom-left) are, in mm from the top-left of the
 * sheet or screen, plus the usable area [roi] = x0, y0, x1, y1 in mm. Rectified images are 10 px/mm of [widthMm] x [heightMm].
 */
class Layout(val name: String, val widthMm: Double, val heightMm: Double, val markers: Map<Int, List<Pair<Double, Double>>>, val roi: List<Double>) {
    fun corners(id: Int) = markers.getValue(id)

    companion object {
        val NAMES = mapOf(44 to "top-left", 45 to "top-right", 46 to "bottom-right", 47 to "bottom-left")

        /** The printed A4 marker sheet (ref/marker_sheet_params.json); the bottom strip holds the 100 mm check bar. */
        val A4 = Layout("A4", Sheet.W_MM, Sheet.H_MM, NAMES.keys.associateWith { Sheet.corners(it) }, listOf(3.0, 3.0, Sheet.W_MM - 3, 278.0))

        /** Markers drawn on a screen: [markersPx] are corner pixels (TL, TR, BR, BL), [mmPerPx] the panel's pixel pitch. */
        /**
         * Light bleeds over the black cells of a screen marker, so each detected marker edge sits about [MARKER_INSET_MM] inside the drawn
         * one. The layout markers are shrunk by that much per edge so the detected corners match them (0.07 to 0.10 cut the residual by a third).
         */
        const val MARKER_INSET_MM = 0.08

        fun screen(name: String, canvasPx: Pair<Int, Int>, markersPx: Map<Int, List<Pair<Double, Double>>>, mmPerPx: Double, insetMm: Double = MARKER_INSET_MM): Layout {
            val w = canvasPx.first * mmPerPx; val h = canvasPx.second * mmPerPx
            fun inset(c: List<Pair<Double, Double>>): List<Pair<Double, Double>> {   // corners TL, TR, BR, BL move toward the centre
                val cx = c.sumOf { it.first } / 4; val cy = c.sumOf { it.second } / 4
                return c.map { (x, y) -> (x * mmPerPx + if (x < cx) insetMm else -insetMm) to (y * mmPerPx + if (y < cy) insetMm else -insetMm) }
            }
            return Layout(name, w, h, markersPx.mapValues { (_, c) -> inset(c) }, listOf(3.0, 3.0, w - 3, h - 3))
        }
    }
}

/** Thrown inside the core for a gate failure; the scanner/server turns it into a Fault. */
open class FaultException(val fault: Fault) : Exception(fault.message)

/** Collects native Mats and releases them all on close. */
class Scope : AutoCloseable {
    private val mats = ArrayList<Mat>()
    operator fun <T : Mat> invoke(m: T): T = m.also { mats.add(it) }
    override fun close() = mats.forEach { it.release() }
}

fun decode(jpeg: ByteArray): Mat = MatOfByte(*jpeg).let { b -> try { Imgcodecs.imdecode(b, Imgcodecs.IMREAD_COLOR) } finally { b.release() } }

fun encodePng(img: Mat): ByteArray {
    val b = MatOfByte()
    try { Imgcodecs.imencode(".png", img, b); return b.toArray() } finally { b.release() }
}

/** Detects DICT_4X4_50 markers with default parameters (same as the Python oracle). id -> corners TL,TR,BR,BL. */
fun detectMarkers(img: Mat): Map<Int, List<Point>> {
    val dict = Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50)
    val det = ArucoDetector(dict, DetectorParameters(), RefineParameters())
    val corners = ArrayList<Mat>()
    val ids = Mat()
    try {
        det.detectMarkers(img, corners, ids, ArrayList())
        val out = HashMap<Int, List<Point>>()
        for (i in corners.indices) {
            val m = MatOfPoint2f(corners[i].reshape(2, 4))
            out[ids.get(i, 0)[0].toInt()] = m.toList()
            m.release()
        }
        return out
    } finally {
        corners.forEach { it.release() }
        ids.release()
    }
}

internal fun f(v: Double, digits: Int = 3) = String.format(Locale.ROOT, "%.${digits}f", v)
