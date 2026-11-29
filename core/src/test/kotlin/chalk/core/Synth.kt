package chalk.core

import org.opencv.core.*
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import org.opencv.objdetect.CharucoBoard
import org.opencv.objdetect.Objdetect

/** Synthetic photos: marker sheet + 100x60 mm part with two 8 mm holes, or a ChArUco board, under a known perspective. */
enum class PartKind { PLAIN, NONE, EDGE, ASYM, PCB, BACKLIT_PCB }

object Synth {
    const val W = 3000
    const val H = 4000
    private const val S = 12.0   // sheet render px/mm

    init { nu.pattern.OpenCV.loadLocally() }
    fun load() {}

    val settings = CaptureSettings(2.5f, 10_000_000, 100, "locked", false, W, H, "0")
    val calib = Calib(doubleArrayOf(3000.0, 0.0, W / 2.0, 0.0, 3000.0, H / 2.0, 0.0, 0.0, 1.0), DoubleArray(5), 0.2, 25, settings)

    fun mm(v: Double) = (v * S).toInt()

    /** Filled disc without OpenCV's anti-aliasing (LINE_AA adds a ~0.5 px border and would bias every hole). */
    fun disc(img: Mat, cx: Int, cy: Int, r: Int) = Imgproc.circle(img, Point(cx.toDouble(), cy.toDouble()), r, Scalar(255.0, 255.0, 255.0), -1, Imgproc.LINE_8)

    fun sheet(skipMarker: Int? = null, shift46Mm: Double = 0.0, part: PartKind = PartKind.PLAIN): Mat {
        val paper = if (part == PartKind.BACKLIT_PCB) 150.0 else 255.0   // dim paper around a lit screen
        val img = Mat(mm(297.0), mm(210.0), CvType.CV_8UC3, Scalar(paper, paper, paper))
        val dict = Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50)
        for (id in 44..47) {
            if (id == skipMarker) continue
            val m = Mat()
            dict.generateImageMarker(id, mm(25.0), m, 1)
            Imgproc.cvtColor(m, m, Imgproc.COLOR_GRAY2BGR)
            val c = Sheet.corners(id)[0]
            val dx = if (id == 46) shift46Mm else 0.0
            m.copyTo(img.submat(mm(c.second + dx), mm(c.second + dx) + m.rows(), mm(c.first + dx), mm(c.first + dx) + m.cols()))
        }
        if (part == PartKind.BACKLIT_PCB) {
            // tablet lying on the sheet: dark bezel 5 mm wide around a 144 x 216 mm lit screen, the PCB on the glass
            Imgproc.rectangle(img, Point(mm(28.0).toDouble(), mm(35.0).toDouble()), Point(mm(182.0).toDouble(), mm(262.0).toDouble()), Scalar(30.0, 30.0, 30.0), -1)
            Imgproc.rectangle(img, Point(mm(33.0).toDouble(), mm(40.0).toDouble()), Point(mm(177.0).toDouble(), mm(257.0).toDouble()), Scalar(255.0, 255.0, 255.0), -1)
            pcb(img)
        } else if (part == PartKind.PCB) pcb(img)
        else if (part != PartKind.NONE) {
            val x0 = if (part == PartKind.EDGE) 0.0 else 55.0
            Imgproc.rectangle(img, Point(mm(x0).toDouble(), mm(100.0).toDouble()), Point(mm(155.0).toDouble() - 1, mm(160.0).toDouble() - 1), Scalar(40.0, 40.0, 40.0), -1)
            for (cx in listOf(75.0, 135.0)) disc(img, mm(cx), mm(130.0), mm(4.0))
            if (part == PartKind.ASYM) Imgproc.circle(img, Point(mm(140.0).toDouble(), mm(148.0).toDouble()), mm(3.0), Scalar(255.0, 255.0, 255.0), -1, Imgproc.LINE_AA)
        }
        return img
    }

    /** PCB-like part, 29.0 x 18.85 mm with two 2.0 mm holes; bounding box bottom-left at sheet (PCB_X0, PCB_Y0) with y up. */
    const val PCB_X0 = 90.5
    const val PCB_Y0 = 157.4
    val PCB_HOLES = listOf(7.2 to 11.9, 19.7 to 16.6)
    /** Pixel (index) centre of hole [i] in the sheet render. */
    fun pcbHolePx(i: Int, ox: Double = PCB_X0, oy: Double = PCB_Y0) = mm(ox + PCB_HOLES[i].first) to mm(oy - PCB_HOLES[i].second)
    /** The same centre in sheet mm (pixel-edge convention: a drawn pixel i spans i..i+1). */
    fun pcbHoleMm(i: Int, ox: Double = PCB_X0, oy: Double = PCB_Y0) = (pcbHolePx(i, ox, oy).first + 0.5) / S to (pcbHolePx(i, ox, oy).second + 0.5) / S
    private fun pcb(img: Mat, ox: Double = PCB_X0, oy: Double = PCB_Y0) {
        val outline = listOf(4.6 to 0.0, 25.4 to 0.0, 25.4 to 6.85, 29.0 to 6.85, 29.0 to 17.9, 25.2 to 17.9, 25.2 to 18.85,
            1.1 to 18.85, 0.0 to 17.7, 0.0 to 6.85)
        fun px(x: Double, y: Double) = Point(mm(ox + x).toDouble(), mm(oy - y).toDouble())
        val pts = MatOfPoint(*outline.map { px(it.first, it.second) }.toTypedArray())
        Imgproc.fillPoly(img, listOf(pts), Scalar(70.0, 140.0, 60.0), Imgproc.LINE_8)
        for (i in PCB_HOLES.indices) disc(img, pcbHolePx(i, ox, oy).first, pcbHolePx(i, ox, oy).second, mm(1.0))
        // pad / silkscreen-like light specks that are not holes: irregular, 1.3 x 1.6 mm and a thin 0.6 x 3 mm line
        val sx = mm(ox + 14.0); val sy = mm(oy - 9.0)
        Imgproc.rectangle(img, Point(sx.toDouble(), sy.toDouble()), Point((sx + mm(1.3)).toDouble(), (sy + mm(1.6)).toDouble()), Scalar(255.0, 255.0, 255.0), -1)
        Imgproc.rectangle(img, Point(mm(ox + 10.0).toDouble(), mm(oy - 5.0).toDouble()), Point(mm(ox + 10.6).toDouble(), mm(oy - 2.0).toDouble()), Scalar(255.0, 255.0, 255.0), -1)
    }

    /** What the tablet page shows: a white screen with the layout's four markers and a dark PCB on it (backlit), at S px/mm. */
    const val TAB_OX = 59.0
    const val TAB_OY = 127.0
    fun tabletScreen(layout: Layout, card: Boolean = false, cardAngleDeg: Double = 0.0, part: Boolean = true): Mat {
        val img = Mat(mm(layout.heightMm), mm(layout.widthMm), CvType.CV_8UC3, Scalar(255.0, 255.0, 255.0))
        val dict = Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50)
        for (id in layout.markers.keys) {
            val c = layout.corners(id); val side = mm(c[1].first - c[0].first)
            val m = Mat(); dict.generateImageMarker(id, side, m, 1); Imgproc.cvtColor(m, m, Imgproc.COLOR_GRAY2BGR)
            m.copyTo(img.submat(mm(c[0].second), mm(c[0].second) + m.rows(), mm(c[0].first), mm(c[0].first) + m.cols()))
        }
        if (card) {
            // ISO ID-1 card, 85.60 x 53.98 mm with 3.18 mm corner radius, dark, at the centre, turned by cardAngleDeg
            val cx = layout.widthMm / 2; val cy = layout.heightMm / 2; val hw = 85.60 / 2; val hh = 53.98 / 2; val r = 3.18
            val a = Math.toRadians(cardAngleDeg)
            val pts = ArrayList<Point>()
            for ((ccx, ccy, a0) in listOf(Triple(hw - r, -hh + r, -90.0), Triple(hw - r, hh - r, 0.0), Triple(-hw + r, hh - r, 90.0), Triple(-hw + r, -hh + r, 180.0)))
                for (i in 0..16) {
                    val t = Math.toRadians(a0 + i * 90.0 / 16); val x = ccx + r * Math.cos(t); val y = ccy + r * Math.sin(t)
                    pts.add(Point((cx + x * Math.cos(a) - y * Math.sin(a)) * S, (cy + x * Math.sin(a) + y * Math.cos(a)) * S))
                }
            Imgproc.fillPoly(img, listOf(MatOfPoint(*pts.toTypedArray())), Scalar(30.0, 30.0, 30.0), Imgproc.LINE_8)
        } else if (part) pcb(img, TAB_OX, TAB_OY)
        return img
    }

    /** Pinhole camera [d] mm above the sheet, slightly tilted and off-centre; uses [calib]'s intrinsics. Sheet frame: x right, y down, z into the table. */
    class Pinhole(val d: Double, tiltDeg: Double = 2.0) {
        private val a = Math.toRadians(tiltDeg)
        private val r = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, Math.cos(a), -Math.sin(a)), doubleArrayOf(0.0, Math.sin(a), Math.cos(a)))
        val c = doubleArrayOf(105.0 + 4.0, 148.5 + 7.0, -d)                      // camera centre
        private val t = DoubleArray(3) { i -> -(0..2).sumOf { j -> r[i][j] * c[j] } }
        val nadirX get() = c[0]
        val nadirY get() = c[1]
        /** Sheet render pixel (S px/mm) -> image pixel. */
        fun homography(): Mat {
            val k = Synth.calib.matrix
            val m = Array(3) { i -> doubleArrayOf(r[i][0], r[i][1], t[i]) }
            val kr = Array(3) { i -> DoubleArray(3) { j -> (0..2).sumOf { q -> k[i * 3 + q] * m[q][j] } } }
            val h = Mat(3, 3, CvType.CV_64F)
            h.put(0, 0, *DoubleArray(9) { idx -> kr[idx / 3][idx % 3] * (if (idx % 3 == 2) 1.0 else 1.0 / S) })
            return h
        }
    }

    /** Marker sheet plus the PCB at height [h] above the sheet, drawn where the camera sees it (magnified about the nadir). */
    fun raisedPcbSheet(cam: Pinhole, h: Double): Mat {
        val img = sheet(part = PartKind.NONE)
        val k = cam.d / (cam.d - h)
        fun app(x: Double, y: Double) = (cam.nadirX + (PCB_X0 + x - cam.nadirX) * k) to (cam.nadirY + (PCB_Y0 - y - cam.nadirY) * k)
        val outline = listOf(4.6 to 0.0, 25.4 to 0.0, 25.4 to 6.85, 29.0 to 6.85, 29.0 to 17.9, 25.2 to 17.9, 25.2 to 18.85, 1.1 to 18.85, 0.0 to 17.7, 0.0 to 6.85)
        val pts = MatOfPoint(*outline.map { app(it.first, it.second).let { a -> Point(Math.round(a.first * S).toDouble(), Math.round(a.second * S).toDouble()) } }.toTypedArray())
        Imgproc.fillPoly(img, listOf(pts), Scalar(70.0, 140.0, 60.0), Imgproc.LINE_8)
        for ((hx, hy) in PCB_HOLES) {
            val a = app(hx, hy); disc(img, Math.round(a.first * S - 0.5).toInt(), Math.round(a.second * S - 0.5).toInt(), Math.round(1.0 * k * S).toInt())
        }
        return img
    }

    /** True (height-h plane) centre and diameter of raised hole [i] as drawn by [raisedPcbSheet]. */
    fun raisedHoleTruth(cam: Pinhole, h: Double, i: Int): Triple<Double, Double, Double> {
        val k = cam.d / (cam.d - h)
        val ax = PCB_X0 + PCB_HOLES[i].first; val ay = PCB_Y0 - PCB_HOLES[i].second
        val px = Math.round((cam.nadirX + (ax - cam.nadirX) * k) * S - 0.5).toInt() + 0.5
        val py = Math.round((cam.nadirY + (ay - cam.nadirY) * k) * S - 0.5).toInt() + 0.5
        val rPx = Math.round(1.0 * k * S).toInt()
        return Triple(cam.nadirX + (px / S - cam.nadirX) / k, cam.nadirY + (py / S - cam.nadirY) / k, 2.0 * rPx / S / k)
    }

    fun pinholePhoto(sheet: Mat, cam: Pinhole): Mat {
        val out = Mat()
        Imgproc.warpPerspective(sheet, out, cam.homography(), Size(W.toDouble(), H.toDouble()), Imgproc.INTER_AREA, Core.BORDER_CONSTANT, Scalar(120.0, 120.0, 120.0))
        return encode(out)
    }

    /** Camera image with the flat [src] warped by a perspective; [seed] varies the pose. */
    fun photo(src: Mat, seed: Int = 0, scale: Double = 1.0, rot180: Boolean = false): Mat {
        val w = src.cols().toDouble(); val h = src.rows().toDouble()
        val a = MatOfPoint2f(Point(0.0, 0.0), Point(w, 0.0), Point(w, h), Point(0.0, h))
        val j = seed * 37.0
        val s = scale
        val b = MatOfPoint2f(
            Point(W / 2 - s * 1300 + j, H / 2 - s * 1800 + 60), Point(W / 2 + s * 1300, H / 2 - s * 1800 - 40 + j),
            Point(W / 2 + s * 1350 - j, H / 2 + s * 1850), Point(W / 2 - s * 1250, H / 2 + s * 1780 - j),
        )
        val m = Imgproc.getPerspectiveTransform(a, if (rot180) MatOfPoint2f(*b.toArray().let { arrayOf(it[2], it[3], it[0], it[1]) }) else b)
        val out = Mat()
        Imgproc.warpPerspective(src, out, m, Size(W.toDouble(), H.toDouble()), Imgproc.INTER_AREA, Core.BORDER_CONSTANT, Scalar(120.0, 120.0, 120.0))
        return encode(out)
    }

    /** A camera blurs and samples LIGHT, then encodes it: sheet renders are treated as linear light and gamma-encoded like a JPEG. */
    private fun encode(linear: Mat): Mat {
        val lut = Mat(1, 256, CvType.CV_8U).also { m -> m.put(0, 0, ByteArray(256) { (255.0 * Math.pow(it / 255.0, 1 / Segment.GAMMA) + 0.5).toInt().toByte() }) }
        val out = Mat(); Core.LUT(linear, lut, out); lut.release()
        return out
    }

    fun jpeg(img: Mat): ByteArray = MatOfByte().also { Imgcodecs.imencode(".jpg", img, it, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 95)) }.toArray()

    /** Board image at 10 px/mm (168x240 mm, no margin). */
    fun board(): Mat {
        val b = CharucoBoard(Size(7.0, 10.0), 24f, 18f, Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50))
        val m = Mat()
        b.generateImage(Size(1680.0, 2400.0), m, 0)
        Imgproc.cvtColor(m, m, Imgproc.COLOR_GRAY2BGR)
        return m
    }

    /** Pinhole photo of the flat board (consistent with [calib]'s K) at pose [i]. */
    fun boardPhoto(board: Mat, i: Int): Mat {
        val ax = (i % 5 - 2) * 0.14; val ay = (i / 5 % 5 - 2) * 0.14; val az = i * 0.2
        fun rx(a: Double) = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, Math.cos(a), -Math.sin(a)), doubleArrayOf(0.0, Math.sin(a), Math.cos(a)))
        fun ry(a: Double) = arrayOf(doubleArrayOf(Math.cos(a), 0.0, Math.sin(a)), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(-Math.sin(a), 0.0, Math.cos(a)))
        fun rz(a: Double) = arrayOf(doubleArrayOf(Math.cos(a), -Math.sin(a), 0.0), doubleArrayOf(Math.sin(a), Math.cos(a), 0.0), doubleArrayOf(0.0, 0.0, 1.0))
        fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>) = Array(3) { r -> DoubleArray(3) { c -> (0..2).sumOf { a[r][it] * b[it][c] } } }
        val r = mul(mul(rx(ax), ry(ay)), rz(az))
        val t = doubleArrayOf(0.0, 0.0, 380.0 + (i % 3) * 40)
        val o = doubleArrayOf(-84.0, -120.0, 0.0)
        val t2 = DoubleArray(3) { t[it] + (0..2).sumOf { c -> r[it][c] * o[c] } }
        val k = calib.matrix
        // H = K [r1 r2 t2] * diag(0.1, 0.1, 1)  (board px -> mm -> image)
        val e = Array(3) { row -> doubleArrayOf(r[row][0] * 0.1, r[row][1] * 0.1, t2[row]) }
        val h = Mat(3, 3, CvType.CV_64F)
        for (row in 0..2) for (c in 0..2) h.put(row, c, (0..2).sumOf { k[row * 3 + it] * e[it][c] })
        val out = Mat()
        Imgproc.warpPerspective(board, out, h, Size(W.toDouble(), H.toDouble()), Imgproc.INTER_AREA, Core.BORDER_CONSTANT, Scalar(120.0, 120.0, 120.0))
        return out
    }
}
