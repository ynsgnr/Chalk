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

fun decode(jpeg: ByteArray): Mat = Imgcodecs.imdecode(MatOfByte(*jpeg), Imgcodecs.IMREAD_COLOR)

fun encodePng(img: Mat): ByteArray = MatOfByte().also { Imgcodecs.imencode(".png", img, it) }.toArray()

/** Detects DICT_4X4_50 markers with default parameters (same as the Python oracle). id -> corners TL,TR,BR,BL. */
fun detectMarkers(img: Mat): Map<Int, List<Point>> {
    val dict = Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50)
    val det = ArucoDetector(dict, DetectorParameters(), RefineParameters())
    val corners = ArrayList<Mat>()
    val ids = Mat()
    det.detectMarkers(img, corners, ids, ArrayList())
    val out = HashMap<Int, List<Point>>()
    for (i in corners.indices) {
        out[ids.get(i, 0)[0].toInt()] = MatOfPoint2f(corners[i].reshape(2, 4)).toList()
    }
    return out
}

internal fun f(v: Double, digits: Int = 3) = String.format(Locale.ROOT, "%.${digits}f", v)
