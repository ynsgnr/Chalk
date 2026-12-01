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

/**
 * [partHeightMm]: how far the part's plane is above the marker sheet (a part on a tablet, a thick part): results are rescaled to it.
 * [backlit]: the part lies on a lit screen: the working area is the bright screen and the part is the dark shape on it.
 * [edgeOffsetMm]: dark parts read this much too small per edge and bright holes too big (light bleeding over the edge): every boundary is
 * moved this far toward the bright side. 0 = raw. Fitted on ground-shank bits, see docs/phase-reports.md.
 * [layout]: where the markers are (the A4 sheet by default, or markers shown on a tablet screen).
 */
class ScanOptions(val partHeightMm: Double = 0.0, val backlit: Boolean = false, val layout: Layout = Layout.A4, val edgeOffsetMm: Double = 0.0)

/** A card on a lit screen measured in screen pixels (between its straight edges), or why that failed. */
sealed interface CardOutcome {
    class Ok(val lengthPx: Double, val widthPx: Double) : CardOutcome
    data class Failed(val fault: Fault) : CardOutcome
}

/** One test shape on a screen, as the scanner should measure it: a dark disc on the lit screen, or a bright hole in a dark patch. */
class ShapeCell(val hole: Boolean, val windowMm: List<Double>)   // window = x0, y0, x1, y1 around the shape (and its patch), in layout mm

/** Measured diameters in mm, one per cell (null where the shape was not found). */
sealed interface ShapesOutcome {
    class Ok(val diametersMm: List<Double?>) : ShapesOutcome
    data class Failed(val fault: Fault) : ShapesOutcome
}

/** Implemented by the vision core; the server only sees this. */
interface Scanner {
    fun scan(shot: Shot, calib: Calib, options: ScanOptions = ScanOptions()): ScanOutcome
    /** Cheap check for the live preview: which of the 4 sheet markers (44-47) are visible. */
    fun markersSeen(jpeg: ByteArray): Set<Int>

    /** Measures an ID-1 card lying on the screen layout [layout] (built at 0.1 mm/px so one rectified pixel is one screen pixel). */
    fun measureCard(shot: Shot, calib: Calib, layout: Layout): CardOutcome

    /** Measures known test shapes drawn on the screen with the normal part pipeline (edge handling included). */
    fun measureShapes(shot: Shot, calib: Calib, layout: Layout, cells: List<ShapeCell>): ShapesOutcome
}
