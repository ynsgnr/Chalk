package chalk.core

import kotlin.test.*

class CalibratorTest {
    @BeforeTest fun load() = Synth.load()

    @BeforeTest fun natives() { Synth.settings }
    private val board by lazy { Synth.board() }

    @Test fun solvesFromSyntheticFrames() {
        val b = board
        val c = Calibrator()
        for (i in 0 until 22) assertTrue(c.addFrame(Synth.jpeg(Synth.boardPhoto(board, i))).accepted, "frame $i")
        val calib = c.solve(Synth.settings)
        assertTrue(calib.rms <= 0.7, "rms ${calib.rms}")
        assertEquals(22, calib.frames)
        assertEquals(CalibJson.parse(CalibJson.write(calib)).frames, 22)
    }

    @Test fun rejectsBlankFrameAndTooFewFrames() {
        board
        val c = Calibrator()
        val blank = Synth.jpeg(org.opencv.core.Mat(Synth.H, Synth.W, org.opencv.core.CvType.CV_8UC3, org.opencv.core.Scalar(255.0, 255.0, 255.0)))
        assertFalse(c.addFrame(blank).accepted)
        c.addFrame(Synth.jpeg(Synth.boardPhoto(board, 0)))
        val e = assertFailsWith<CalibException> { c.solve(Synth.settings) }
        assertEquals("Only 1 calibration frames, need 20", e.message)
    }

    @Test fun rejectsHighRms() {
        val c = Calibrator()
        for (i in 0 until 22) c.addFrame(Synth.jpeg(Synth.photo(board, seed = i % 11 - 5, scale = 0.7 + (i % 4) * 0.08)))   // not a pinhole view: RMS is large
        val e = assertFailsWith<CalibException> { c.solve(Synth.settings) }
        assertTrue(e.message!!.endsWith("> 0.7 limit"), e.message)
    }

    @Test fun resetDropsFrames() {
        val c = Calibrator()
        c.addFrame(Synth.jpeg(Synth.boardPhoto(board, 0)))
        assertEquals(1, c.total)
        c.reset()
        assertEquals(0, c.total)
    }
}
