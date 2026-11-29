package chalk.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfFloat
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

class Part(val outer: Shape, val holes: List<Shape>, val widthMm: Double, val heightMm: Double, val areaMm2: Double) {
    /** Every point moves toward (cx, cy) by factor [k]: a part whose plane is above the sheet is magnified about the camera's nadir. */
    fun scaledAbout(cx: Double, cy: Double, k: Double): Part {
        fun sh(h: Shape) = Shape(h.pts.map { (cx + (it.first - cx) * k) to (cy + (it.second - cy) * k) },
            h.circle?.let { Circle(cx + (it.cx - cx) * k, cy + (it.cy - cy) * k, it.r * k) })
        return Part(sh(outer), holes.map(::sh), widthMm * k, heightMm * k, areaMm2 * k * k)
    }
}

object Segment {
    private const val UP = 2              // contour tracing at 2x resolution
    private const val HALF_PX_MM = 0.5 / UP / Sheet.PPM   // boundary pixels sit this far inside the true edge
    private const val SCREEN_MARGIN_MM = 4.0 // keep this far inside the lit screen
    private const val MIN_THRESHOLD = 8.0 // gray levels above the paper surface: below this it is noise or shading
    internal const val GAMMA = 1.9 // effective tone curve of the Mi 6 JPEGs, fitted on an M5 washer (caliper 10.0 / 5.3): 2.2 over-corrected by about 0.05 mm per dimension; an edge sits where the LIGHT is half way, not the encoded value

    /** The encoded gray level where the light is half way between encoded levels [a] and [b] (an edge blurred by the optics). */
    internal fun linearMid(a: Double, b: Double): Double =
        Math.pow((Math.pow(a / 255.0, GAMMA) + Math.pow(b / 255.0, GAMMA)) / 2, 1 / GAMMA) * 255.0

    /** Distance from the surface [level] to the edge threshold for a part [contrast] levels away, darker or lighter than the surface. */
    private fun edgeThreshold(level: Double, contrast: Double, dark: Boolean): Double {
        val part = (if (dark) level - contrast else level + contrast).coerceIn(0.0, 255.0)
        return Math.abs(level - linearMid(level, part))
    }

    /** Median gray level of the usable area (the surface the part lies on) and whether the part is darker than it. */
    private fun surface(gray: Mat, roi: Mat, floor: Double): Pair<Double, Boolean> {
        val data = ByteArray(gray.total().toInt()).also { gray.get(0, 0, it) }
        val inRoi = ByteArray(data.size).also { roi.get(0, 0, it) }
        val hist = IntArray(256); var n = 0
        for (i in data.indices) if (inRoi[i].toInt() != 0) { hist[data[i].toInt() and 0xFF]++; n++ }
        var acc = 0; var med = 0
        while (med < 255 && acc + hist[med] < n / 2) { acc += hist[med]; med++ }
        val darker = (0 until (med - floor).toInt().coerceAtLeast(0)).sumOf { hist[it] }
        val lighter = ((med + floor).toInt() + 1..255).sumOf { hist[it] }
        return med.toDouble() to (darker >= lighter)
    }
    private const val CIRCLE_RMS_MM = 0.06   // a contour is a circle if its RMS distance from the fitted circle is at most this
    private const val CIRCLE_MAX_MM = 0.15   // and no point is farther than this (real holes: RMS 0.03, max 0.07; specks and pads: RMS 0.5 and up)
    private const val MIN_AREA_MM2 = 8.0   // smaller outlines (an M2 nut is about 14 mm2) are specks
    private const val MIN_HOLE_MM2 = 1.0       // round holes down to ~1.2 mm
    private const val MIN_FREE_HOLE_MM2 = 8.0  // holes that are not round (slots, cut-outs) must be at least this big: smaller ones are silkscreen, pads, specks

    /** Finds the largest part on the rectified sheet, ignoring marker areas and the check-bar strip. Throws FaultException. */
    fun find(rect: Mat, backlit: Boolean = false, layout: Layout = Layout.A4): Part = Scope().use { s ->
        val gray = s(Mat())
        if (rect.channels() == 1) rect.copyTo(gray)   // already linear-light blurred gray from the scanner
        else { Imgproc.cvtColor(rect, gray, Imgproc.COLOR_BGR2GRAY); Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0) }
        val base = s(roiMask(gray.size(), layout))
        val roi = if (backlit) screenRoi(s, gray, base) else base
        val (diff, sigma) = backgroundDiff(s, gray, roi, layout)
        val masked = s(Mat())
        Core.bitwise_and(diff, roi, masked)   // 255-mask AND keeps the value; outside the ROI it is 0
        val floor = maxOf(MIN_THRESHOLD, 6 * sigma)
        val (level, dark) = surface(gray, roi, floor)
        val thr = threshold(masked, floor, level, dark) ?: throw missing()
        val big = s(Mat())
        Imgproc.resize(masked, big, Size(), UP.toDouble(), UP.toDouble(), Imgproc.INTER_CUBIC)
        val mask = s(Mat())
        Imgproc.threshold(big, mask, thr, 255.0, Imgproc.THRESH_BINARY)
        val k = s(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)))
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, k)

        val contours = ArrayList<MatOfPoint>()
        val hier = s(Mat())
        Imgproc.findContours(mask, contours, hier, Imgproc.RETR_CCOMP, Imgproc.CHAIN_APPROX_NONE)
        try {
            val px2 = Sheet.PPM * UP * Sheet.PPM * UP
            var best = -1
            var bestArea = MIN_AREA_MM2 * px2
            for (i in contours.indices) {
                if (hier.get(0, i)[3] >= 0) continue
                val a = Imgproc.contourArea(contours[i])
                if (a > bestArea) { best = i; bestArea = a }
            }
            if (best < 0) throw missing()
            if (touchesBorder(s, roi, contours[best]))
                throw FaultException(Fault("part_touches_border", "Part touches the edge of the usable area", "move the part inside the markers"))

            val outer = toShape(contours[best], HALF_PX_MM)
            val holes = contours.indices
                .filter { hier.get(0, it)[3].toInt() == best && Imgproc.contourArea(contours[it]) >= MIN_HOLE_MM2 * px2 }
                .map { toShape(contours[it], -HALF_PX_MM) }
                .filter { it.circle != null || polyArea(it.pts) >= MIN_FREE_HOLE_MM2 }
            val xs = outer.pts.map { it.first }
            val ys = outer.pts.map { it.second }
            Part(outer, holes, xs.max() - xs.min(), ys.max() - ys.min(), polyArea(outer.pts))
        } finally {
            contours.forEach { it.release() }
        }
    }

    /**
     * Backlit part: the working area is the lit screen (the biggest bright region, Otsu on the sheet), shrunk by [SCREEN_MARGIN_MM]
     * to stay clear of its bezel and glare. The part is then whatever is darker than the screen inside it, holes are screen again.
     */
    private fun screenRoi(s: Scope, gray: Mat, base: Mat): Mat {
        val hi = s(Mat())
        Imgproc.threshold(gray, hi, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
        Core.bitwise_and(hi, base, hi)
        val cs = ArrayList<MatOfPoint>(); val hier = s(Mat())
        Imgproc.findContours(hi, cs, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        try {
            val big = cs.maxByOrNull { Imgproc.contourArea(it) }
            if (big == null || Imgproc.contourArea(big) < 400 * Sheet.PPM * Sheet.PPM)
                throw FaultException(Fault("backlight_missing", "No lit screen found under the part", "put the part on a screen at full white, inside the markers"))
            val screen = s(Mat.zeros(gray.size(), CvType.CV_8UC1))
            Imgproc.drawContours(screen, listOf(big), -1, Scalar(255.0), -1)
            val k = (SCREEN_MARGIN_MM * Sheet.PPM).toInt() * 2 + 1
            Imgproc.erode(screen, screen, s(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(k.toDouble(), k.toDouble()))))
            Core.bitwise_and(screen, base, screen)
            return screen.clone()
        } finally { cs.forEach { it.release() } }
    }

    private fun missing() = FaultException(Fault("part_missing", "No part found on the sheet", "place the part inside the markers"))

    /** True if any contour pixel lies on or next to the unusable area (outside the ROI mask). */
    private fun touchesBorder(s: Scope, roi: Mat, c: MatOfPoint): Boolean {
        val roi2 = s(Mat())
        Imgproc.resize(roi, roi2, Size(), UP.toDouble(), UP.toDouble(), Imgproc.INTER_NEAREST)
        val inner = s(Mat())
        Imgproc.erode(roi2, inner, s(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))))
        val w = inner.cols()
        val data = ByteArray(w * inner.rows()).also { inner.get(0, 0, it) }
        return c.toArray().any { data[it.y.toInt() * w + it.x.toInt()].toInt() == 0 }
    }

    /** 2x pixel (centre convention) -> sheet mm; the polygon/circle is moved [d] mm outward from the filled region. */
    private fun toShape(c: MatOfPoint, d: Double): Shape {
        val src = MatOfPoint2f(*c.toArray())
        val approx = MatOfPoint2f()
        Imgproc.approxPolyDP(src, approx, 1.0, true)
        fun mm(p: Point) = Pair(((p.x + 0.5) / UP - 0.5) / Sheet.PPM, ((p.y + 0.5) / UP - 0.5) / Sheet.PPM)
        val pts = offset(approx.toArray().map(::mm), d)
        val dense = c.toArray().map(::mm)
        src.release(); approx.release()
        val fit = fitCircle(dense)
        val circle = fit?.takeIf { cc ->
            val dev = dense.map { abs(hypot(it.first - cc.cx, it.second - cc.cy) - cc.r) }
            sqrt(dev.sumOf { it * it } / dev.size) <= CIRCLE_RMS_MM && dev.max() <= CIRCLE_MAX_MM
        }?.let { Circle(it.cx, it.cy, it.r + d) }
        return Shape(pts, circle)
    }

    /** Moves each vertex of a closed polygon by [d] along the miter of its outward normals (negative = inward). */
    private fun offset(p: List<Pt>, d: Double): List<Pt> {
        if (p.size < 3) return p
        val sign = if (signedArea(p) > 0) 1.0 else -1.0
        fun normal(a: Pt, b: Pt): Pt {
            val l = hypot(b.first - a.first, b.second - a.second).coerceAtLeast(1e-9)
            return sign * (b.second - a.second) / l to -sign * (b.first - a.first) / l
        }
        return p.indices.map { i ->
            val a = p[(i + p.size - 1) % p.size]; val q = p[i]; val b = p[(i + 1) % p.size]
            val n1 = normal(a, q); val n2 = normal(q, b)
            val k = d / (1 + n1.first * n2.first + n1.second * n2.second).coerceAtLeast(0.2)
            q.first + k * (n1.first + n2.first) to q.second + k * (n1.second + n2.second)
        }
    }

    /**
     * |gray - paper surface| as 8-bit, plus the noise sigma of the paper. The paper surface is a robust quadratic
     * fit (lamp falloff and vignetting make the sheet darker toward its edges) on a 1 px/mm copy.
     */
    private fun backgroundDiff(s: Scope, gray: Mat, roi: Mat, layout: Layout): Pair<Mat, Double> {
        val w = layout.widthMm.toInt(); val h = layout.heightMm.toInt()
        val small = s(Mat()); val roiS = s(Mat())
        Imgproc.resize(gray, small, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.resize(roi, roiS, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_NEAREST)
        Imgproc.erode(roiS, roiS, s(Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))))
        val v = ByteArray(w * h).also { small.get(0, 0, it) }
        val inRoi = ByteArray(w * h).also { roiS.get(0, 0, it) }.map { it.toInt() != 0 }
        fun basis(i: Int): DoubleArray {
            val x = (i % w - w / 2.0) / (w / 2.0); val y = (i / w - h / 2.0) / (h / 2.0)
            return doubleArrayOf(1.0, x, y, x * x, x * y, y * y)
        }
        // Seed with the median level of the usable area (the paper, if the part covers under half of it): the most
        // common level would be a big dark part, because falloff spreads the paper over many gray levels.
        val hist = IntArray(256)
        for (i in v.indices) if (inRoi[i]) hist[v[i].toInt() and 0xFF]++
        val total = hist.sum()
        var acc = 0
        var mode = 0
        while (mode < 255 && acc + hist[mode] < total / 2) { acc += hist[mode]; mode++ }
        val band = 0.35 * mode + 10
        var use = v.indices.map { inRoi[it] && abs((v[it].toInt() and 0xFF) - mode) < band }
        var coef = DoubleArray(6)
        var sigma = 0.0
        repeat(6) {
            val a = Array(6) { DoubleArray(6) }; val b = DoubleArray(6)
            for (i in v.indices) if (use[i]) {
                val f = basis(i); val z = (v[i].toInt() and 0xFF).toDouble()
                for (r in 0 until 6) { b[r] += f[r] * z; for (c in 0 until 6) a[r][c] += f[r] * f[c] }
            }
            coef = solve(a, b)
            val res = DoubleArray(v.size) { i -> (v[i].toInt() and 0xFF) - basis(i).zip(coef).sumOf { (f, c) -> f * c } }
            val n = use.count { it }.coerceAtLeast(1)
            sigma = sqrt(res.indices.filter { use[it] }.sumOf { res[it] * res[it] } / n)
            val cut = (3 * sigma).coerceAtLeast(4.0)
            use = v.indices.map { inRoi[it] && abs(res[it]) < cut }
        }
        val bgSmall = s(Mat(h, w, CvType.CV_32F))
        bgSmall.put(0, 0, FloatArray(w * h) { i -> basis(i).zip(coef).sumOf { (f, c) -> f * c }.toFloat() })
        val bg = s(Mat()); val g32 = s(Mat()); val d32 = s(Mat()); val d8 = s(Mat())
        Imgproc.resize(bgSmall, bg, gray.size(), 0.0, 0.0, Imgproc.INTER_CUBIC)
        gray.convertTo(g32, CvType.CV_32F)
        Core.absdiff(g32, bg, d32)
        d32.convertTo(d8, CvType.CV_8U)
        return Pair(d8.clone(), sigma)
    }

    /** Gauss elimination with partial pivoting for the 6x6 normal equations. */
    private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        for (c in 0 until n) {
            val p = (c until n).maxByOrNull { abs(a[it][c]) }!!
            a[c] = a[p].also { a[p] = a[c] }; b[c] = b[p].also { b[p] = b[c] }
            if (abs(a[c][c]) < 1e-12) continue
            for (r in c + 1 until n) {
                val f = a[r][c] / a[c][c]
                for (k in c until n) a[r][k] -= f * a[c][k]
                b[r] -= f * b[c]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var sum = b[r]
            for (k in r + 1 until n) sum -= a[r][k] * x[k]
            x[r] = if (abs(a[r][r]) < 1e-12) 0.0 else sum / a[r][r]
        }
        return x
    }

    /**
     * Threshold for the part mask: where the light is half way between the surface and the part (the part level is the surface
     * minus or plus the 95th percentile of the pixels above [floor], in encoded gray), never below [floor]. Null if fewer than [MIN_AREA_MM2] of pixels are above the floor (nothing on the sheet).
     */
    private fun threshold(masked: Mat, floor: Double, level: Double, dark: Boolean): Double? {
        val data = ByteArray((masked.total()).toInt()).also { masked.get(0, 0, it) }
        val hist = IntArray(256)
        var n = 0
        for (b in data) { val v = b.toInt() and 0xFF; if (v > floor) { hist[v]++; n++ } }
        if (n < MIN_AREA_MM2 * Sheet.PPM * Sheet.PPM) return null
        var acc = 0; var p95 = 0
        for (v in 0..255) { acc += hist[v]; if (acc >= 0.95 * n) { p95 = v; break } }
        return maxOf(floor, edgeThreshold(level, p95.toDouble(), dark))
    }

    internal fun roiMask(size: Size, layout: Layout): Mat {
        val m = Mat.zeros(size, CvType.CV_8UC1)
        fun mm(v: Double) = (v * Sheet.PPM).toInt()
        val (x0, y0, x1, y1) = layout.roi
        Imgproc.rectangle(m, Rect(mm(x0), mm(y0), mm(x1 - x0), mm(y1 - y0)), Scalar(255.0), -1)
        for (id in layout.markers.keys) {   // the marker squares and a 3 mm margin around them are not part of the working area
            val c = layout.corners(id)
            val ax = c.minOf { it.first } - 3; val ay = c.minOf { it.second } - 3
            Imgproc.rectangle(m, Rect(mm(ax), mm(ay), mm(c.maxOf { it.first } + 3 - ax), mm(c.maxOf { it.second } + 3 - ay)), Scalar(0.0), -1)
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

    private fun signedArea(p: List<Pt>): Double {
        var a = 0.0
        for (i in p.indices) { val q = p[(i + 1) % p.size]; a += p[i].first * q.second - q.first * p[i].second }
        return a / 2
    }

    fun polyArea(p: List<Pt>) = abs(signedArea(p))

    /** Area centroid of a polygon. */
    fun centroid(p: List<Pt>): Pt {
        var a = 0.0; var cx = 0.0; var cy = 0.0
        for (i in p.indices) {
            val q = p[(i + 1) % p.size]
            val cr = p[i].first * q.second - q.first * p[i].second
            a += cr; cx += (p[i].first + q.first) * cr; cy += (p[i].second + q.second) * cr
        }
        return if (abs(a) < 1e-12) p[0] else cx / (3 * a) to cy / (3 * a)
    }
}
