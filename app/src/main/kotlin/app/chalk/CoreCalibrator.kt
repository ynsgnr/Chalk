package app.chalk

import chalk.core.CaptureSettings
import chalk.core.Calib
import chalk.server.Calibrator

/** Adapts the vision core's frame collector to the server's stateless Calibrator interface. */
class CoreCalibrator : Calibrator {
    private val probe = chalk.core.Calibrator()
    private val run = chalk.core.Calibrator()

    override fun cornerCount(jpeg: ByteArray): Int = synchronized(probe) {
        probe.addFrame(jpeg).corners.also { probe.reset() }
    }

    override fun solve(frames: List<ByteArray>, settings: CaptureSettings): Calib = synchronized(run) {
        run.reset()
        frames.forEach { run.addFrame(it) }
        run.solve(settings).also { run.reset() }
    }
}
