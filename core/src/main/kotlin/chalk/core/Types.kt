package chalk.core

/** Capture settings that must match between calibration and scan. */
data class CaptureSettings(
    val focusDiopters: Float, val exposureNs: Long, val iso: Int,
    val whiteBalance: String, val ois: Boolean, val width: Int, val height: Int, val cameraId: String,
)

/** One locked-config full-res JPEG. */
class Shot(val jpeg: ByteArray, val settings: CaptureSettings, val timeMs: Long)

/** Lens calibration (calib.json). */
data class Calib(val matrix: DoubleArray, val distortion: DoubleArray, val rms: Double, val frames: Int, val settings: CaptureSettings)

/** Gate failures. [action] is the user-facing "what to do" text; [message] says exactly what is wrong. */
data class Fault(val code: String, val message: String, val action: String)

/** A scan either produces files (shape.dxf, shape.svg, measurements.json, overlay.png, rectified.png) or a Fault. */
sealed interface ScanOutcome {
    class Ok(val files: Map<String, ByteArray>, val residualMm: Double) : ScanOutcome
    data class Failed(val fault: Fault) : ScanOutcome
}

/** Implemented by the vision core; the server only sees this. */
interface Scanner {
    /** [partHeightMm]: how far the part's plane is above the marker sheet (a part on a tablet, a thick part): results are rescaled to that plane. */
    fun scan(shot: Shot, calib: Calib, partHeightMm: Double = 0.0): ScanOutcome
    /** Cheap check for the live preview: which of the 4 sheet markers (44-47) are visible. */
    fun markersSeen(jpeg: ByteArray): Set<Int>
}
