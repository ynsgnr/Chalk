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

    @Test fun rectangleAndHoles() {
        val r = ok(good)
        assertTrue(r.residualMm < 0.3, "residual ${r.residualMm}")
        val m = String(r.files.getValue("measurements.json"))
        fun num(k: String) = Regex("\"$k\":([0-9.]+)").find(m)!!.groupValues[1].toDouble()
        val w = num("widthMm"); val h = num("heightMm")
        assertTrue(abs(w - 100) < 0.1 && abs(h - 60) < 0.1, "got $w x $h")
        val holes = Regex("\\{\"cxMm\":([0-9.]+),\"cyMm\":([0-9.]+),\"dMm\":([0-9.]+)\\}").findAll(m).toList()
        assertEquals(2, holes.size, m)
        for (x in holes) assertTrue(abs(x.groupValues[3].toDouble() - 8.0) < 0.15, "hole d ${x.groupValues[3]}")
        val cx = holes.map { it.groupValues[1].toDouble() }.sorted()
        assertTrue(abs(cx[0] - 75) < 0.15 && abs(cx[1] - 135) < 0.15, "centres $cx")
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
        assertTrue(abs(xs.max() - xs.min() - 100) < 0.1)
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

    @Test fun calibJsonRoundTrip() {
        val back = CalibJson.parse(CalibJson.write(Synth.calib))
        assertEquals(Synth.calib.settings, back.settings)
        assertContentEquals(Synth.calib.matrix, back.matrix)
        assertEquals(Synth.calib.frames, back.frames)
    }

    /** Compares our rectified markers with the Python oracle ref/rectify_sheet.py (venv outside the repo). */
    @Test fun matchesPythonOracle() {
        val py = System.getenv("CHALK_ORACLE_PYTHON") ?: "/home/paseo/venv-chalk/bin/python"
        if (!File(py).exists()) { println("ORACLE NOT RUN: $py missing (set CHALK_ORACLE_PYTHON)"); return }
        val dir = createTempDir("oracle")
        val photo = File(dir, "photo.jpg").also { it.writeBytes(good) }
        val ref = File("../ref").canonicalFile
        val out = File(dir, "oracle.png")
        val p = ProcessBuilder(py, File(ref, "rectify_sheet.py").path, photo.path, out.path, "--params", File(ref, "marker_sheet_params.json").path)
            .redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), log)
        val theirs = detectMarkers(Imgcodecs.imread(out.path))
        val mine = detectMarkers(Imgcodecs.imdecode(org.opencv.core.MatOfByte(*ok(good).files.getValue("rectified.png")), Imgcodecs.IMREAD_COLOR))
        assertEquals(setOf(44, 45, 46, 47), theirs.keys)
        assertEquals(theirs.keys, mine.keys)
        var worst = 0.0
        for (id in theirs.keys) for (i in 0..3)
            worst = maxOf(worst, hypot(theirs.getValue(id)[i].x - mine.getValue(id)[i].x, theirs.getValue(id)[i].y - mine.getValue(id)[i].y) / Sheet.PPM)
        println("oracle vs ours, worst marker corner diff: $worst mm; oracle: ${log.trim()}")
        assertTrue(worst <= 0.05, "worst $worst mm")
        dir.deleteRecursively()
    }
}
