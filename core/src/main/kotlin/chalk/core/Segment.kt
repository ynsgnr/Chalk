package chalk.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

typealias Pt = Pair<Double, Double>

/** A contour in sheet mm: a fitted circle when it fits within tolerance, else a closed polyline. */
class Shape(val pts: List<Pt>, val circle: Circle?)
class Circle(val cx: Double, val cy: Double, val r: Double)

class Part(val outer: Shape, val holes: List<Shape>, val widthMm: Double, val heightMm: Double, val areaMm2: Double)

object Segment {
    private const val UP = 2              // contour tracing at 2x resolution (edge error 0.025 mm)
    private const val DIFF = 40.0         // gray distance from paper that counts as part
    private const val CIRCLE_TOL_MM = 0.1
    private const val MIN_AREA_MM2 = 100.0
    private const val MIN_HOLE_MM2 = 3.0

    /** Finds the largest part on the rectified sheet, ignoring the marker areas and the check-bar strip. Null if none. */
    fun find(rect: Mat): Part? {
        val gray = Mat()
        Imgproc.cvtColor(rect, gray, Imgproc.COLOR_BGR2GRAY)
        Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)
        val roi = roiMask(gray.size())
        val paper = paperLevel(gray, roi)
        val diff = Mat()
        Core.absdiff(gray, Scalar(paper), diff)
        Core.bitwise_and(diff, diff, diff, roi)
        val big = Mat()
        Imgproc.resize(diff, big, Size(), UP.toDouble(), UP.toDouble(), Imgproc.INTER_CUBIC)
        val mask = Mat()
        Imgproc.threshold(big, mask, DIFF, 255.0, Imgproc.THRESH_BINARY)
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)))

        val contours = ArrayList<MatOfPoint>()
        val hier = Mat()
        Imgproc.findContours(mask, contours, hier, Imgproc.RETR_CCOMP, Imgproc.CHAIN_APPROX_NONE)
        val px2 = Sheet.PPM * UP * Sheet.PPM * UP
        var best = -1
        var bestArea = MIN_AREA_MM2 * px2
        for (i in contours.indices) {
            if (hier.get(0, i)[3] >= 0) continue
            val a = Imgproc.contourArea(contours[i])
            if (a > bestArea) { best = i; bestArea = a }
        }
        if (best < 0) return null

        val outer = toShape(contours[best], grow = 0.5)
        val holes = contours.indices.filter { hier.get(0, it)[3].toInt() == best && Imgproc.contourArea(contours[it]) >= MIN_HOLE_MM2 * px2 }
            .map { toShape(contours[it], grow = -0.5) }
        val xs = outer.pts.map { it.first }
        val ys = outer.pts.map { it.second }
        return Part(outer, holes, xs.max() - xs.min(), ys.max() - ys.min(), polyArea(outer.pts))
    }

    /** Pixel (centre convention) of the 2x image -> sheet mm. [grow] is the half-pixel boundary correction for circles. */
    private fun toShape(c: MatOfPoint, grow: Double): Shape {
        val approx = MatOfPoint2f()
        Imgproc.approxPolyDP(MatOfPoint2f(*c.toArray()), approx, 1.0, true)
        fun mm(p: Point) = Pair(((p.x + 0.5) / UP - 0.5) / Sheet.PPM, ((p.y + 0.5) / UP - 0.5) / Sheet.PPM)
        val pts = approx.toArray().map(::mm)
        val dense = c.toArray().map(::mm)
        val fit = fitCircle(dense)
        val circle = fit?.takeIf { cc -> dense.all { abs(hypot(it.first - cc.cx, it.second - cc.cy) - cc.r) <= CIRCLE_TOL_MM } }
            ?.let { Circle(it.cx, it.cy, it.r + grow / UP / Sheet.PPM) }
        return Shape(pts, circle)
    }

    /** Most common gray level inside the region of interest = the paper. */
    private fun paperLevel(gray: Mat, roi: Mat): Double {
        val hist = Mat()
        Imgproc.calcHist(listOf(gray), MatOfInt(0), roi, hist, MatOfInt(256), org.opencv.core.MatOfFloat(0f, 256f))
        return Core.minMaxLoc(hist).maxLoc.y
    }

    private fun roiMask(size: Size): Mat {
        val m = Mat.zeros(size, CvType.CV_8UC1)
        fun mm(v: Double) = (v * Sheet.PPM).toInt()
        Imgproc.rectangle(m, Rect(mm(3.0), mm(3.0), mm(Sheet.W_MM - 6), mm(275.0)), Scalar(255.0), -1)
        for (id in Sheet.names.keys) {
            val c = Sheet.corners(id)
            Imgproc.rectangle(m, Rect(mm(c[0].first - 3), mm(c[0].second - 3), mm(Sheet.MARKER_MM + 6), mm(Sheet.MARKER_MM + 6)), Scalar(0.0), -1)
        }
        return m
    }

    /** Algebraic (Kasa) least-squares circle fit on centred coordinates. */
    private fun fitCircle(p: List<Pt>): Circle? {
        if (p.size < 8) return null
        val mx = p.sumOf { it.first } / p.size
        val my = p.sumOf { it.second } / p.size
        var suu = 0.0; var suv = 0.0; var svv = 0.0; var suuu = 0.0; var svvv = 0.0; var suvv = 0.0; var svuu = 0.0
        for ((x, y) in p) {
            val u = x - mx; val v = y - my
            suu += u * u; suv += u * v; svv += v * v
            suuu += u * u * u; svvv += v * v * v; suvv += u * v * v; svuu += v * u * u
        }
        val det = suu * svv - suv * suv
        if (abs(det) < 1e-9) return null
        val b1 = (suuu + suvv) / 2
        val b2 = (svvv + svuu) / 2
        val uc = (b1 * svv - b2 * suv) / det
        val vc = (suu * b2 - suv * b1) / det
        return Circle(mx + uc, my + vc, sqrt(uc * uc + vc * vc + (suu + svv) / p.size))
    }

    fun polyArea(p: List<Pt>): Double {
        var a = 0.0
        for (i in p.indices) { val q = p[(i + 1) % p.size]; a += p[i].first * q.second - q.first * p[i].second }
        return abs(a) / 2
    }
}
