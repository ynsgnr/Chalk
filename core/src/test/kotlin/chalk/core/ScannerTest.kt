package chalk.core

import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.*

class ScannerTest {
    private val scanner = ChalkScanner { "t1" }

    private fun ok(jpeg: ByteArray): ScanOutcome.Ok {
        val r = scanner.scan(Shot(jpeg, Synth.settings, 0), Synth.calib)
        assertIs<ScanOutcome.Ok>(r, (r as? ScanOutcome.Failed)?.fault?.message)
        return r
    }

    private fun failed(jpeg: ByteArray, settings: CaptureSettings = Synth.settings) =
        (scanner.scan(Shot(jpeg, settings, 0), Synth.calib) as ScanOutcome.Failed).fault

    private val good by lazy { Synth.jpeg(Synth.photo(Synth.sheet())) }

    /** Dim sheet with lamp falloff (centre bright, corners 45 % darker) must still give the right outline. */
    @Test fun dimUnevenLightStillFindsThePart() {
        val photo = Synth.photo(Synth.sheet())
        val f = org.opencv.core.Mat(); photo.convertTo(f, org.opencv.core.CvType.CV_32FC3)
        val g = org.opencv.core.Mat(photo.rows(), photo.cols(), org.opencv.core.CvType.CV_32F)
        val cx = photo.cols() / 2.0; val cy = photo.rows() / 2.0; val rmax = Math.hypot(cx, cy)
        g.put(0, 0, FloatArray(photo.rows() * photo.cols()) { i ->
            val r = Math.hypot(i % photo.cols() - cx, i / photo.cols() - cy) / rmax
            (0.3 * (1 - 0.45 * r * r)).toFloat()
        })
        val ch = ArrayList<org.opencv.core.Mat>(); org.opencv.core.Core.split(f, ch)
        ch.forEach { org.opencv.core.Core.multiply(it, g, it) }
        org.opencv.core.Core.merge(ch, f)
        val dim = org.opencv.core.Mat(); f.convertTo(dim, org.opencv.core.CvType.CV_8UC3)
        val m = String(ok(Synth.jpeg(dim)).files.getValue("measurements.json"))
        fun num(k: String) = Regex("\"$k\":([0-9.]+)").find(m)!!.groupValues[1].toDouble()
        assertTrue(abs(num("widthMm") - 100) < 0.1 && abs(num("heightMm") - 60) < 0.1, m)
    }

    /** The user's trackball PCB: the two 2.0 mm holes are what matters. About 7.5 px/mm, like the real mount. */
    @Test fun smallPcbHoles() {
        val r = ok(Synth.jpeg(Synth.photo(Synth.sheet(part = PartKind.PCB), scale = 0.6)))
        val m = String(r.files.getValue("measurements.json"))
        val holes = Regex("\\{\"cxMm\":([0-9.]+),\"cyMm\":([0-9.]+),\"dMm\":([0-9.]+)\\}").findAll(m).map {
            Triple(it.groupValues[1].toDouble(), it.groupValues[2].toDouble(), it.groupValues[3].toDouble())
        }.sortedBy { it.first }.toList()
        assertEquals(2, holes.size, m)
        for ((i, h) in holes.withIndex()) {
            val (ox, oy) = Synth.pcbHoleMm(i)
            assertTrue(abs(h.third - 2.0) < 0.06, "hole $i diameter ${h.third}")
            assertTrue(abs(h.first - ox) < 0.05 && abs(h.second - oy) < 0.05, "hole $i centre ${h.first},${h.second} want $ox,$oy")
        }
        val cc = Math.hypot(holes[1].first - holes[0].first, holes[1].second - holes[0].second)
        val want = Math.hypot(Synth.pcbHoleMm(1).first - Synth.pcbHoleMm(0).first, Synth.pcbHoleMm(1).second - Synth.pcbHoleMm(0).second)
        assertTrue(abs(cc - want) < 0.05, "centre distance $cc want $want")
    }

    /** The PCB sits on a tablet 8.5 mm above the printed markers: the camera sees it magnified by d/(d-h), about 2 %. */
    @Test fun partAboveTheSheetIsRescaledToItsPlane() {
        val cam = Synth.Pinhole(d = 430.0)
        val h = 8.5
        val jpeg = Synth.jpeg(Synth.pinholePhoto(Synth.raisedPcbSheet(cam, h), cam))
        fun measure(height: Double): Triple<Double, List<Triple<Double, Double, Double>>, Double> {
            val r = scanner.scan(Shot(jpeg, Synth.settings, 0), Synth.calib, ScanOptions(height))
            assertIs<ScanOutcome.Ok>(r, (r as? ScanOutcome.Failed)?.fault?.message)
            val m = String(r.files.getValue("measurements.json"))
            fun num(key: String) = Regex("\"$key\":([0-9.]+)").find(m)!!.groupValues[1].toDouble()
            val holes = Regex("\\{\"cxMm\":([0-9.]+),\"cyMm\":([0-9.]+),\"dMm\":([0-9.]+)\\}").findAll(m)
                .map { Triple(it.groupValues[1].toDouble(), it.groupValues[2].toDouble(), it.groupValues[3].toDouble()) }.sortedBy { it.first }.toList()
            return Triple(num("widthMm"), holes, num("heightMm"))
        }
        val raw = measure(0.0)
        assertTrue(abs(raw.first - 29.0 * 430 / (430 - h)) < 0.12, "uncorrected width ${raw.first}: the magnification should be visible")
        val fixed = measure(h)
        // fillPoly includes its boundary pixels, so the drawn polygon is ~0.5 px (0.04 mm) bigger per side than the nominal outline
        assertTrue(abs(fixed.first - 29.0) < 0.15 && abs(fixed.third - 18.85) < 0.15, "corrected ${fixed.first} x ${fixed.third}")
        assertEquals(2, fixed.second.size)
        for ((i, hole) in fixed.second.withIndex()) {
            val (tx, ty, td) = Synth.raisedHoleTruth(cam, h, i)
            assertTrue(abs(hole.first - tx) < 0.06 && abs(hole.second - ty) < 0.06, "hole $i centre ${hole.first},${hole.second} want $tx,$ty")
            assertTrue(abs(hole.third - td) < 0.07, "hole $i diameter ${hole.third} want $td")
        }
        val cc = hypot(fixed.second[1].first - fixed.second[0].first, fixed.second[1].second - fixed.second[0].second)
        val want = hypot(Synth.raisedHoleTruth(cam, h, 1).first - Synth.raisedHoleTruth(cam, h, 0).first, Synth.raisedHoleTruth(cam, h, 1).second - Synth.raisedHoleTruth(cam, h, 0).second)
        assertTrue(abs(cc - want) < 0.06, "centre distance $cc want $want")
    }

    @Test fun partHeightBeyondTheCameraIsRejected() {
        val cam = Synth.Pinhole(d = 430.0)
        val jpeg = Synth.jpeg(Synth.pinholePhoto(Synth.raisedPcbSheet(cam, 5.0), cam))
        val r = scanner.scan(Shot(jpeg, Synth.settings, 0), Synth.calib, ScanOptions(500.0))
        assertEquals("part_height_invalid", (r as ScanOutcome.Failed).fault.code)
    }

    /** The PCB on a lit tablet lying on the sheet: backlit mode works on the screen, plain mode would measure the tablet. */
    @Test fun backlitPcbOnATablet() {
        val jpeg = Synth.jpeg(Synth.photo(Synth.sheet(part = PartKind.BACKLIT_PCB), scale = 0.6))
        val r = scanner.scan(Shot(jpeg, Synth.settings, 0), Synth.calib, ScanOptions(backlit = true))
        assertIs<ScanOutcome.Ok>(r, (r as? ScanOutcome.Failed)?.fault?.message)
        val m = String(r.files.getValue("measurements.json"))
        fun num(k: String) = Regex("\"$k\":([0-9.]+)").find(m)!!.groupValues[1].toDouble()
        assertTrue(abs(num("widthMm") - 29.0) < 0.15 && abs(num("heightMm") - 18.85) < 0.15, "outline ${num("widthMm")} x ${num("heightMm")}")
        val holes = Regex("\\{\"cxMm\":([0-9.]+),\"cyMm\":([0-9.]+),\"dMm\":([0-9.]+)\\}").findAll(m)
            .map { Triple(it.groupValues[1].toDouble(), it.groupValues[2].toDouble(), it.groupValues[3].toDouble()) }.sortedBy { it.first }.toList()
        assertEquals(2, holes.size, m)
        for ((i, h) in holes.withIndex()) {
            val (ox, oy) = Synth.pcbHoleMm(i)
            assertTrue(abs(h.third - 2.0) < 0.1 && abs(h.first - ox) < 0.06 && abs(h.second - oy) < 0.06, "hole $i ${h.first},${h.second} d=${h.third} want $ox,$oy")
        }
        val plain = scanner.scan(Shot(jpeg, Synth.settings, 0), Synth.calib)
        assertTrue(plain is ScanOutcome.Failed || (String((plain as ScanOutcome.Ok).files.getValue("measurements.json")).contains("\"holes\":[]")), "plain mode must not report the PCB")
    }

    /** Markers shown on a tablet screen (S9 FE page: 1440 x 2304 px at 0.1019 mm/px) instead of the printed A4 sheet. */
    @Test fun markersOnATabletScreen() {
        val cell = 51.0; val side = 6 * cell; val m = cell; val w = 1440.0; val h = 2304.0
        fun c(x: Double, y: Double) = listOf(x to y, x + side to y, x + side to y + side, x to y + side)
        val layout = Layout.screen("tablet", 1440 to 2304, mapOf(44 to c(m, m), 45 to c(w - m - side, m), 46 to c(w - m - side, h - m - side), 47 to c(m, h - m - side)), 0.1019, 0.0)
        assertEquals(146.7, layout.widthMm, 0.05)
        val jpeg = Synth.jpeg(Synth.photo(Synth.tabletScreen(layout), scale = 0.6))
        val r = scanner.scan(Shot(jpeg, Synth.settings, 0), Synth.calib, ScanOptions(backlit = true, layout = layout))
        assertIs<ScanOutcome.Ok>(r, (r as? ScanOutcome.Failed)?.fault?.message)
        val j = String(r.files.getValue("measurements.json"))
        assertTrue(r.residualMm < 0.2, "residual ${r.residualMm}")
        fun num(k: String) = Regex("\"$k\":([0-9.]+)").find(j)!!.groupValues[1].toDouble()
        // the drawn polygon is ~0.5 px per side bigger than nominal (fillPoly includes its boundary); the holes below are the strict check
        assertTrue(abs(num("widthMm") - 29.0) < 0.25 && abs(num("heightMm") - 18.85) < 0.25, "outline ${num("widthMm")} x ${num("heightMm")}")
        val holes = Regex("\\{\"cxMm\":([0-9.]+),\"cyMm\":([0-9.]+),\"dMm\":([0-9.]+)\\}").findAll(j)
            .map { Triple(it.groupValues[1].toDouble(), it.groupValues[2].toDouble(), it.groupValues[3].toDouble()) }.sortedBy { it.first }.toList()
        assertEquals(2, holes.size, j)
        for ((i, hole) in holes.withIndex()) {
            val (ox, oy) = Synth.pcbHoleMm(i, Synth.TAB_OX, Synth.TAB_OY)
            assertTrue(abs(hole.third - 2.0) < 0.1 && abs(hole.first - ox) < 0.06 && abs(hole.second - oy) < 0.06, "hole $i ${hole.first},${hole.second} d=${hole.third} want $ox,$oy")
        }
        // the same photo read with the A4 layout cannot find its markers
        val a4 = scanner.scan(Shot(jpeg, Synth.settings, 0), Synth.calib, ScanOptions(backlit = true))
        assertTrue(a4 is ScanOutcome.Failed)
    }

    private fun tabletLayout(mmPerPx: Double): Layout {
        val cell = 51.0; val side = 6 * cell; val m = cell; val w = 1440.0; val h = 2304.0
        fun c(x: Double, y: Double) = listOf(x to y, x + side to y, x + side to y + side, x to y + side)
        return Layout.screen("tablet", 1440 to 2304, mapOf(44 to c(m, m), 45 to c(w - m - side, m), 46 to c(w - m - side, h - m - side), 47 to c(m, h - m - side)), mmPerPx, 0.0)
    }

    /** A card on the screen, turned 3 degrees: measured between its straight edges (corners are rounded), giving the pixel pitch. */
    @Test fun cardOnTheScreenGivesThePixelPitch() {
        val trueLayout = tabletLayout(0.1019)
        val jpeg = Synth.jpeg(Synth.photo(Synth.tabletScreen(trueLayout, card = true, cardAngleDeg = 3.0), scale = 0.6))
        val r = scanner.measureCard(Shot(jpeg, Synth.settings, 0), Synth.calib, tabletLayout(0.1))   // nominal 0.1 mm/px: 1 rectified px = 1 screen px
        assertIs<CardOutcome.Ok>(r, (r as? CardOutcome.Failed)?.fault?.message)
        assertTrue(abs(r.lengthPx - 85.60 / 0.1019) < 2.0 && abs(r.widthPx - 53.98 / 0.1019) < 2.0, "card ${r.lengthPx} x ${r.widthPx} px")
        val fit = ScaleFit.fromCard(r.lengthPx, r.widthPx)!!
        assertTrue(abs(fit.mmPerPx / 0.1019 - 1) < 0.005, "mm per px ${fit.mmPerPx}")
    }

    @Test fun scaleFitMatchesTheRealCardMeasurement() {
        // measured on the real S9 FE with a bank card: 838.6 x 528.3 px between the straight edges
        val fit = ScaleFit.fromCard(838.6, 528.3)!!
        assertEquals(0.1019, fit.mmPerPx, 0.0003)
        assertTrue(fit.edgeBiasMm < 0 && fit.edgeBiasMm > -0.15, "dark edges read small: ${fit.edgeBiasMm}")
        assertNull(ScaleFit.fromCard(900.0, 528.3))   // not a card shape
    }

    @Test fun noCardOnTheScreenIsReported() {
        val jpeg = Synth.jpeg(Synth.photo(Synth.tabletScreen(tabletLayout(0.1019)).also { }, scale = 0.6))
        val r = scanner.measureCard(Shot(jpeg, Synth.settings, 0), Synth.calib, tabletLayout(0.1))
        // the PCB is on the screen here, which is far smaller than a card
        assertEquals("card_missing", (r as CardOutcome.Failed).fault.code)
    }

    /** An M5 washer (10 mm outside, 5.3 mm hole, about 56 mm2 of metal) on a lit screen: small parts must be found, with the hole. */
    @Test fun smallRoundPartOnATablet() {
        val layout = tabletLayout(0.1019)
        val screen = Synth.tabletScreen(layout, part = false)
        val cx = Synth.mm(layout.widthMm / 2).toDouble(); val cy = Synth.mm(layout.heightMm / 2).toDouble()
        org.opencv.imgproc.Imgproc.circle(screen, org.opencv.core.Point(cx, cy), Synth.mm(5.0), org.opencv.core.Scalar(40.0, 40.0, 40.0), -1, org.opencv.imgproc.Imgproc.LINE_8)
        Synth.disc(screen, cx.toInt(), cy.toInt(), Synth.mm(2.65))
        val r = scanner.scan(Shot(Synth.jpeg(Synth.photo(screen, scale = 0.6)), Synth.settings, 0), Synth.calib, ScanOptions(backlit = true, layout = layout))
        assertIs<ScanOutcome.Ok>(r, (r as? ScanOutcome.Failed)?.fault?.message)
        val j = String(r.files.getValue("measurements.json"))
        fun num(k: String) = Regex("\"$k\":([0-9.]+)").find(j)!!.groupValues[1].toDouble()
        assertTrue(abs(num("widthMm") - 10.0) < 0.15 && abs(num("heightMm") - 10.0) < 0.15, "outer ${num("widthMm")} x ${num("heightMm")}")
        val hole = Regex("\"dMm\":([0-9.]+)").findAll(j).map { it.groupValues[1].toDouble() }.toList()
        assertEquals(1, hole.size, j)
        assertTrue(abs(hole[0] - 2 * Synth.mm(2.65) / 12.0) < 0.08, "hole ${hole[0]}")   // drawn with an integer pixel radius: 31 px = 5.17 mm
    }

    /** Known shapes drawn on the screen (dark discs, bright holes in a dark patch) are measured back within 0.1 mm. */
    @Test fun knownShapesOnTheScreenAreMeasured() {
        val mm = 0.1019; val layout = tabletLayout(mm)
        val screen = Synth.tabletScreen(layout, part = false)
        val x0 = layout.widthMm / 2 - 400 * mm; val y0 = layout.heightMm / 2 - 200 * mm
        val cells = ArrayList<ShapeCell>(); val drawn = ArrayList<Double>()
        fun px(v: Double) = Synth.mm(v)
        for ((i, d) in listOf(40, 70, 100).withIndex()) {
            val cx = x0 + i * 400 * mm; val cy = y0
            org.opencv.imgproc.Imgproc.circle(screen, org.opencv.core.Point(px(cx).toDouble(), px(cy).toDouble()), Math.round(d * mm * 12.0 / 2).toInt(), org.opencv.core.Scalar(0.0, 0.0, 0.0), -1, org.opencv.imgproc.Imgproc.LINE_8)
            cells += ShapeCell(false, listOf(cx - 240 * mm, cy - 240 * mm, cx + 240 * mm, cy + 240 * mm)); drawn += d * mm
        }
        for ((i, d) in listOf(20, 50, 100).withIndex()) {
            val cx = x0 + i * 400 * mm; val cy = y0 + 400 * mm
            org.opencv.imgproc.Imgproc.rectangle(screen, org.opencv.core.Point(px(cx - 150 * mm).toDouble(), px(cy - 150 * mm).toDouble()),
                org.opencv.core.Point(px(cx + 150 * mm).toDouble(), px(cy + 150 * mm).toDouble()), org.opencv.core.Scalar(0.0, 0.0, 0.0), -1)
            Synth.disc(screen, px(cx), px(cy), Math.round(d * mm * 12.0 / 2).toInt().coerceAtLeast(1))
            cells += ShapeCell(true, listOf(cx - 240 * mm, cy - 240 * mm, cx + 240 * mm, cy + 240 * mm)); drawn += d * mm
        }
        val r = scanner.measureShapes(Shot(Synth.jpeg(Synth.photo(screen, scale = 0.6)), Synth.settings, 0), Synth.calib, layout, cells)
        assertIs<ShapesOutcome.Ok>(r, (r as? ShapesOutcome.Failed)?.fault?.message)
        for ((i, m) in r.diametersMm.withIndex()) {
            assertNotNull(m, "cell $i not found")
            // the drawn disc has an integer pixel radius at 12 px/mm, so compare with that, not the nominal pixel size
            val want = 2 * Math.round(drawn[i] * 12.0 / 2).toInt().coerceAtLeast(1) / 12.0
            assertTrue(abs(m - want) < 0.1, "cell $i measured $m want $want")
        }
    }

    /** The edge offset moves every boundary toward the bright side: a dark part grows by 2 x offset, its holes shrink by 2 x offset. */
    @Test fun edgeOffsetGrowsPartsAndShrinksHoles() {
        fun dims(edge: Double): Triple<Double, Double, Double> {
            val r = scanner.scan(Shot(good, Synth.settings, 0), Synth.calib, ScanOptions(edgeOffsetMm = edge))
            assertIs<ScanOutcome.Ok>(r, (r as? ScanOutcome.Failed)?.fault?.message)
            val m = String(r.files.getValue("measurements.json"))
            fun num(k: String) = Regex("\"$k\":([0-9.]+)").find(m)!!.groupValues[1].toDouble()
            return Triple(num("widthMm"), num("heightMm"), Regex("\"dMm\":([0-9.]+)").find(m)!!.groupValues[1].toDouble())
        }
        val raw = dims(0.0); val comp = dims(0.1)
        assertEquals(0.2, comp.first - raw.first, 0.03); assertEquals(0.2, comp.second - raw.second, 0.03); assertEquals(-0.2, comp.third - raw.third, 0.03)
    }

    /** A screen with strong brightness falloff toward its edges and nothing on it must not report its dark edges as a part. */
    @Test fun emptyScreenWithStrongFalloffHasNoPart() {
        val layout = tabletLayout(0.1019)
        val screen = Synth.tabletScreen(layout, part = false)
        val f = org.opencv.core.Mat(); screen.convertTo(f, org.opencv.core.CvType.CV_32FC3)
        val g = org.opencv.core.Mat(screen.rows(), screen.cols(), org.opencv.core.CvType.CV_32F)
        val cx = screen.cols() / 2.0; val cy = screen.rows() / 2.0; val rmax = Math.hypot(cx, cy)
        g.put(0, 0, FloatArray(screen.rows() * screen.cols()) { i ->
            val r = Math.hypot(i % screen.cols() - cx, i / screen.cols() - cy) / rmax
            (1.0 - 0.8 * Math.pow(r, 5.0)).toFloat()    // flat in the middle, fast drop near the edges: not a quadratic
        })
        val ch = ArrayList<org.opencv.core.Mat>(); org.opencv.core.Core.split(f, ch)
        ch.forEach { org.opencv.core.Core.multiply(it, g, it) }
        org.opencv.core.Core.merge(ch, f)
        val dim = org.opencv.core.Mat(); f.convertTo(dim, org.opencv.core.CvType.CV_8UC3)
        val r = scanner.scan(Shot(Synth.jpeg(Synth.photo(dim, scale = 0.6)), Synth.settings, 0), Synth.calib, ScanOptions(layout = layout))
        assertEquals("part_missing", (r as ScanOutcome.Failed).fault.code)
    }

    @Test fun screenMarkersAreInsetByTheBleed() {
        val l = Layout.screen("t", 1000 to 1000, mapOf(44 to listOf(0.0 to 0.0, 100.0 to 0.0, 100.0 to 100.0, 0.0 to 100.0)), 0.1)
        val c = l.corners(44)
        assertEquals(0.08, c[0].first, 1e-9); assertEquals(0.08, c[0].second, 1e-9)           // TL moves right and down
        assertEquals(10.0 - 0.08, c[2].first, 1e-9); assertEquals(10.0 - 0.08, c[2].second, 1e-9)   // BR moves left and up
    }

    /** A smudge on the lens (8 % darker, 13 mm wide, fixed in the picture) on an empty screen is not a part. */
    @Test fun lensSmudgeOnAnEmptyScreenIsNotAPart() {
        val layout = tabletLayout(0.1019)
        val screen = Synth.tabletScreen(layout, part = false)
        val o = screen.clone()
        org.opencv.imgproc.Imgproc.circle(o, org.opencv.core.Point(Synth.mm(95.0).toDouble(), Synth.mm(45.0).toDouble()), Synth.mm(6.5), org.opencv.core.Scalar(0.0, 0.0, 0.0), -1)
        org.opencv.core.Core.addWeighted(screen, 0.92, o, 0.08, 0.0, screen)   // 8 % darker disc, like the real smudge
        val r = scanner.scan(Shot(Synth.jpeg(Synth.photo(screen, scale = 0.6)), Synth.settings, 0), Synth.calib, ScanOptions(layout = layout))
        assertEquals("part_missing", (r as ScanOutcome.Failed).fault.code)
        // a real part next to it is still found
        val withPart = Synth.tabletScreen(layout, part = true)
        val o2 = withPart.clone()
        org.opencv.imgproc.Imgproc.circle(o2, org.opencv.core.Point(Synth.mm(95.0).toDouble(), Synth.mm(45.0).toDouble()), Synth.mm(6.5), org.opencv.core.Scalar(0.0, 0.0, 0.0), -1)
        org.opencv.core.Core.addWeighted(withPart, 0.92, o2, 0.08, 0.0, withPart)
        assertIs<ScanOutcome.Ok>(scanner.scan(Shot(Synth.jpeg(Synth.photo(withPart, scale = 0.6)), Synth.settings, 0), Synth.calib, ScanOptions(backlit = true, layout = layout)))
    }

    @Test fun rectangleAndHoles() {
        val r = ok(good)
        assertTrue(r.residualMm < 0.3, "residual ${r.residualMm}")
        val m = String(r.files.getValue("measurements.json"))
        fun num(k: String) = Regex("\"$k\":([0-9.]+)").find(m)!!.groupValues[1].toDouble()
        val w = num("widthMm"); val h = num("heightMm")
        assertTrue(abs(w - 100) < 0.05 && abs(h - 60) < 0.05, "got $w x $h")
        val holes = Regex("\\{\"cxMm\":([0-9.]+),\"cyMm\":([0-9.]+),\"dMm\":([0-9.]+)\\}").findAll(m).toList()
        assertEquals(2, holes.size, m)
        for (x in holes) assertTrue(abs(x.groupValues[3].toDouble() - 8.0) < 0.15, "hole d ${x.groupValues[3]}")
        val cx = holes.map { it.groupValues[1].toDouble() }.sorted()
        assertTrue(abs(cx[0] - 75) < 0.1 && abs(cx[1] - 135) < 0.1, "centres $cx")
        assertTrue(r.files.keys.containsAll(listOf("shape.dxf", "shape.svg", "measurements.json", "overlay.png", "rectified.png")))
    }

    @Test fun dxfParsesBack() {
        val dxf = String(ok(good).files.getValue("shape.dxf")).lines()
        val pairs = dxf.chunked(2).filter { it.size == 2 }.map { it[0].trim() to it[1].trim() }
        assertEquals("EOF", pairs.last().second)
        assertEquals(2, pairs.count { it == "0" to "CIRCLE" })
        assertEquals(1, pairs.count { it == "0" to "LWPOLYLINE" })
        val n = pairs.first { it.first == "90" }.second.toInt()
        val xs = pairs.dropWhile { it != ("0" to "LWPOLYLINE") }.filter { it.first == "10" }.take(n).map { it.second.toDouble() }
        assertEquals(n, xs.size)
        assertTrue(abs(xs.max() - xs.min() - 100) < 0.05)
        val svg = String(ok(good).files.getValue("shape.svg"))
        assertTrue(svg.contains("<circle") && svg.contains("<polygon"))
    }

    @Test fun markersSeen() {
        assertEquals(setOf(44, 45, 46, 47), scanner.markersSeen(good))
        assertEquals(setOf(44, 45, 47), scanner.markersSeen(Synth.jpeg(Synth.photo(Synth.sheet(skipMarker = 46)))))
    }

    @Test fun gateMissingMarker() {
        val f = failed(Synth.jpeg(Synth.photo(Synth.sheet(skipMarker = 46))))
        assertEquals("Marker 46 (bottom-right) not found", f.message)
        assertEquals("move the sheet or the light", f.action)
    }

    @Test fun gateResidual() {
        val f = failed(Synth.jpeg(Synth.photo(Synth.sheet(shift46Mm = 3.0))))
        assertTrue(Regex("Residual [0-9.]+ mm > 0\\.30 limit").matches(f.message), f.message)
        assertEquals("flatten the sheet, check the light", f.action)
    }

    @Test fun gateSettings() {
        val f = failed(good, Synth.settings.copy(focusDiopters = 3.0f))
        assertEquals("Focus changed since calibration", f.message)
        assertEquals("recalibrate", f.action)
    }


    @Test fun emptySheet() {
        val f = failed(Synth.jpeg(Synth.photo(Synth.sheet(part = PartKind.NONE))))
        assertEquals("No part found on the sheet", f.message)
        assertEquals("place the part inside the markers", f.action)
        assertEquals("part_missing", f.code)
    }

    @Test fun partTouchingBorder() {
        val f = failed(Synth.jpeg(Synth.photo(Synth.sheet(part = PartKind.EDGE))))
        assertEquals("Part touches the edge of the usable area", f.message)
        assertEquals("move the part inside the markers", f.action)
    }

    @Test fun markersGateBeatsSettingsGate() {
        val f = failed(Synth.jpeg(Synth.photo(Synth.sheet(skipMarker = 46))), Synth.settings.copy(focusDiopters = 3.0f))
        assertEquals("Marker 46 (bottom-right) not found", f.message)
    }

    /** Asymmetric part: small hole at sheet (140,148). DXF is y-up (y = -sheet y), SVG and JSON are y-down. */
    @Test fun orientationDxfVsSvg() {
        val files = ok(Synth.jpeg(Synth.photo(Synth.sheet(part = PartKind.ASYM)))).files
        val dxf = String(files.getValue("shape.dxf")).lines().chunked(2).filter { it.size == 2 }.map { it[0].trim() to it[1].trim() }
        val i = dxf.indexOf("0" to "CIRCLE")
        val circles = dxf.indices.filter { dxf[it] == ("0" to "CIRCLE") }.map { k ->
            val e = dxf.drop(k + 1).takeWhile { it.first != "0" }.toMap()
            Triple(e.getValue("10").toDouble(), e.getValue("20").toDouble(), e.getValue("40").toDouble())
        }
        assertTrue(i >= 0 && circles.size == 3)
        val small = circles.single { abs(it.third - 3.0) < 0.1 }
        assertTrue(abs(small.first - 140) < 0.1 && abs(small.second + 148) < 0.1, "dxf $small")
        val svg = String(files.getValue("shape.svg"))
        val m = Regex("cx=\"([0-9.]+)\" cy=\"([0-9.]+)\" r=\"([0-9.]+)\"").findAll(svg).map { it.groupValues.drop(1).map(String::toDouble) }
            .single { abs(it[2] - 3.0) < 0.1 }
        assertTrue(abs(m[0] - 140) < 0.1 && abs(m[1] - 148) < 0.1, "svg $m")
        val meas = String(files.getValue("measurements.json"))
        assertTrue(Regex("\"cxMm\":14[0-9.]+,\"cyMm\":148").containsMatchIn(meas) || Regex("\"cxMm\":139.9[0-9]*,\"cyMm\":14[78]").containsMatchIn(meas), meas)
    }

    /** Optional: validate the DXF with ezdxf from the oracle venv (needs `pip install ezdxf`). */
    @Test fun dxfAuditsCleanWithEzdxf() {
        val py = oraclePython()
        org.junit.jupiter.api.Assumptions.assumeTrue(py != null && ProcessBuilder(py, "-c", "import ezdxf").start().waitFor() == 0, "ezdxf not installed")
        val dir = createTempDir("dxf")
        val f = File(dir, "shape.dxf").also { it.writeBytes(ok(Synth.jpeg(Synth.photo(Synth.sheet(part = PartKind.ASYM)))).files.getValue("shape.dxf")) }
        val code = "import ezdxf,sys;d=ezdxf.readfile(sys.argv[1]);a=d.audit();print(len(a.errors),len(a.fixes),len(d.modelspace()));sys.exit(1 if a.errors or a.fixes else 0)"
        val p = ProcessBuilder(py, "-c", code, f.path).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), out)
        assertTrue(out.trim().endsWith("4"), out)
        dir.deleteRecursively()
    }

    /** Marker corners in a rectified image, refined to sub-pixel so 1 px detection jumps do not hide or fake a difference. */
    private fun refined(img: Mat): Map<Int, List<org.opencv.core.Point>> {
        val gray = Mat()
        org.opencv.imgproc.Imgproc.cvtColor(img, gray, org.opencv.imgproc.Imgproc.COLOR_BGR2GRAY)
        return detectMarkers(img).mapValues { (_, c) ->
            val m = org.opencv.core.MatOfPoint2f(*c.toTypedArray())
            org.opencv.imgproc.Imgproc.cornerSubPix(gray, m, org.opencv.core.Size(5.0, 5.0), org.opencv.core.Size(-1.0, -1.0),
                org.opencv.core.TermCriteria(org.opencv.core.TermCriteria.EPS + org.opencv.core.TermCriteria.COUNT, 50, 0.001))
            m.toList()
        }
    }

    private fun oraclePython(): String? =
        (System.getenv("CHALK_ORACLE_PYTHON") ?: "/home/paseo/venv-chalk/bin/python").takeIf { File(it).exists() }

    @Test fun calibJsonRejectsNaN() {
        assertFailsWith<IllegalArgumentException> { CalibJson.write(Synth.calib.copy(rms = Double.NaN)) }
    }

    @Test fun calibJsonRoundTrip() {
        val back = CalibJson.parse(CalibJson.write(Synth.calib))
        assertEquals(Synth.calib.settings, back.settings)
        assertContentEquals(Synth.calib.matrix, back.matrix)
        assertContentEquals(Synth.calib.distortion, back.distortion)
        assertEquals(Synth.calib.rms, back.rms)
        assertEquals(Synth.calib.frames, back.frames)
    }

    /** Compares our rectified markers with the Python oracle ref/rectify_sheet.py, upright and rotated 180 degrees. */
    @Test fun matchesPythonOracle() {
        val py = oraclePython()
        if (System.getenv("CHALK_REQUIRE_ORACLE") != null) assertNotNull(py, "CHALK_REQUIRE_ORACLE set but oracle python missing")
        org.junit.jupiter.api.Assumptions.assumeTrue(py != null, "oracle python missing (set CHALK_ORACLE_PYTHON)")
        for (rot in listOf(false, true)) {
            val jpeg = Synth.jpeg(Synth.photo(Synth.sheet(), rot180 = rot))
            val dir = createTempDir("oracle")
            val photo = File(dir, "photo.jpg").also { it.writeBytes(jpeg) }
            val ref = File("../ref").canonicalFile
            val out = File(dir, "oracle.png")
            val p = ProcessBuilder(py, File(ref, "rectify_sheet.py").path, photo.path, out.path, "--params", File(ref, "marker_sheet_params.json").path)
                .redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            assertEquals(0, p.waitFor(), log)
            val theirs = refined(Imgcodecs.imread(out.path))
            val mine = refined(Imgcodecs.imdecode(org.opencv.core.MatOfByte(*ok(jpeg).files.getValue("rectified.png")), Imgcodecs.IMREAD_COLOR))
            assertEquals(setOf(44, 45, 46, 47), theirs.keys)
            assertEquals(theirs.keys, mine.keys)
            var worst = 0.0
            for (id in theirs.keys) for (i in 0..3)
                worst = maxOf(worst, hypot(theirs.getValue(id)[i].x - mine.getValue(id)[i].x, theirs.getValue(id)[i].y - mine.getValue(id)[i].y) / Sheet.PPM)
            println("rot180=$rot: worst marker corner diff vs oracle $worst mm")
            assertTrue(worst <= 0.05, "rot180=$rot worst $worst mm")
            dir.deleteRecursively()
        }
    }
}
