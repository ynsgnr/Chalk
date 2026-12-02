package chalk.server

import chalk.core.*
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

val FAKE_SETTINGS = CaptureSettings(2.5f, 8_000_000, 100, "locked", false, 640, 480, "0")

private fun image(w: Int, h: Int, draw: java.awt.Graphics2D.() -> Unit): BufferedImage =
    BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { img ->
        img.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            color = Color(0x1e2629); fillRect(0, 0, w, h); draw(); dispose()
        }
    }

private fun bytes(img: BufferedImage, fmt: String) = ByteArrayOutputStream().also { ImageIO.write(img, fmt, it) }.toByteArray()

/** A white sheet with a grey part and four black corner blocks. */
fun sampleJpeg(w: Int = 640, h: Int = 480): ByteArray = bytes(image(w, h) {
    color = Color.WHITE; fillRect(w / 8, h / 16, w * 3 / 4, h * 7 / 8)
    color = Color.BLACK; for ((x, y) in listOf(0.14 to 0.1, 0.8 to 0.1, 0.8 to 0.82, 0.14 to 0.82)) fillRect((w * x).toInt(), (h * y).toInt(), w / 16, w / 16)
    color = Color.GRAY; fillRoundRect(w * 3 / 10, h * 3 / 10, w * 2 / 5, h * 2 / 5, 20, 20)
}, "jpg")

/** Camera that always returns the same JPEG. Knob: set [settings] to simulate a focus change. */
class FakeCamera(override var settings: CaptureSettings = FAKE_SETTINGS, private val jpeg: ByteArray = sampleJpeg()) : CameraSource {
    @Volatile var captureDelayMs = 0L
    @Volatile var previewOn = true
    override suspend fun capture(): Shot { kotlinx.coroutines.delay(captureDelayMs); return Shot(jpeg, settings, System.currentTimeMillis()) }
    override fun preview(): ByteArray? = if (previewOn) jpeg else null
}

/** Canned rectangle outline with two holes. Knobs: [missing] markers, [residualMm]. */
class FakeScanner : Scanner {
    @Volatile var missing: Set<Int> = emptySet()
    @Volatile var residualMm = 0.12

    val seenCalls = java.util.concurrent.atomic.AtomicInteger()
    override fun markersSeen(jpeg: ByteArray): Set<Int> { seenCalls.incrementAndGet(); return setOf(44, 45, 46, 47) - missing }

    @Volatile var lastHeight = -1.0
    @Volatile var lastBacklit = false
    @Volatile var lastLayout = ""
    @Volatile var lastEdge = -1.0
    @Volatile var residualFailuresLeft = 0   // the next scans fail with a residual fault, then succeed
    val scanCalls = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var card: CardOutcome = CardOutcome.Ok(839.3, 529.0)
    override fun measureCard(shot: Shot, calib: Calib, layout: Layout): CardOutcome = card
    @Volatile var shapeBiasMm = 0.0   // dark shapes read this much too small, bright holes this much too big
    override fun measureShapes(shot: Shot, calib: Calib, layout: Layout, cells: List<ShapeCell>): ShapesOutcome =
        ShapesOutcome.Ok(cells.map { c -> 4.0 + if (c.hole) shapeBiasMm else -shapeBiasMm })

    override fun scan(shot: Shot, calib: Calib, options: ScanOptions): ScanOutcome {
        scanCalls.incrementAndGet()
        if (residualFailuresLeft > 0) { residualFailuresLeft--; return ScanOutcome.Failed(chalk.core.Fault("residual_high", "Residual 0.37 mm > 0.30 limit", "flatten the sheet, check the light")) }
        lastHeight = options.partHeightMm; lastBacklit = options.backlit; lastLayout = options.layout.name; lastEdge = options.edgeOffsetMm
        val png = bytes(image(420, 594) { color = Color.GRAY; drawRect(100, 200, 220, 130) }, "png")
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 210 297" width="210mm" height="297mm">
<rect x="55" y="100" width="100" height="60" rx="4"/><circle cx="72" cy="130" r="4"/><circle cx="138" cy="130" r="4"/></svg>"""
        val m = """{"id":"x","sheetMm":[210,297],"pxPerMm":10,"outline":{"widthMm":100.04,"heightMm":60.02,"areaMm2":5900.0},""" +
            """"holes":[{"cxMm":72,"cyMm":130,"dMm":8.01},{"cxMm":138,"cyMm":130,"dMm":7.98}],"residualMm":$residualMm}"""
        return ScanOutcome.Ok(mapOf(
            "shape.dxf" to "0\nSECTION\n2\nENTITIES\n0\nENDSEC\n0\nEOF\n".toByteArray(), "shape.svg" to svg.toByteArray(),
            "measurements.json" to m.toByteArray(), "overlay.png" to png, "rectified.png" to png,
        ), residualMm)
    }
}

class FakeCalibrator : Calibrator {
    @Volatile var corners = 40
    @Volatile var rms = 0.35
    override fun cornerCount(jpeg: ByteArray) = corners
    override fun solve(frames: List<ByteArray>, settings: CaptureSettings) =
        Calib(DoubleArray(9) { if (it % 4 == 0) 1000.0 else 0.0 }, DoubleArray(5), rms, frames.size, settings)
}

val FAKE_PROBE = DeviceProbe { DeviceInfo(87, 34.1, "http://localhost") }
