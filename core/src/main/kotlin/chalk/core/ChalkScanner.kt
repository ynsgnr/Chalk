package chalk.core

import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point3
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Vision core: undistort, find 4 markers, rectify to 10 px/mm, gate (markers, residual, settings), segment, export. */
class ChalkScanner(private val newId: () -> String = { "scan" }) : Scanner {

    override fun markersSeen(jpeg: ByteArray): Set<Int> = Scope().use { s ->
        val img = s(decode(jpeg))
        if (img.empty()) emptySet() else detectMarkers(img).keys.filter { it in Sheet.names }.toSet()
    }

    override fun scan(shot: Shot, calib: Calib, options: ScanOptions): ScanOutcome = try {
        Scope().use { scan(it, shot, calib, options) }
    } catch (e: FaultException) {
        ScanOutcome.Failed(e.fault)
    }

    override fun measureCard(shot: Shot, calib: Calib, layout: Layout): CardOutcome = try {
        Scope().use { s ->
            val rz = rectify(s, shot, calib, layout)
            settingsDiff(shot.settings, calib.settings)?.let { throw settings(it) }
            CardMeasure.find(rz.gray, layout)
        }
    } catch (e: FaultException) {
        CardOutcome.Failed(e.fault)
    }

    private fun scan(s: Scope, shot: Shot, calib: Calib, options: ScanOptions): ScanOutcome {
        val partHeightMm = options.partHeightMm
        val layout = options.layout
        val rz = rectify(s, shot, calib, layout)
        val rect = rz.rect; val gray = rz.gray; val k = rz.k; val srcM = rz.srcM; val dst = rz.dst; val residual = rz.residual
        settingsDiff(shot.settings, calib.settings)?.let { throw settings(it) }

        val seen = Segment.find(gray, options.backlit, layout)   // as seen from the camera: matches rectified.png
        var part = seen
        var camH = 0.0
        if (partHeightMm > 0) {
            val cam = cameraAbove(s, k, srcM, dst)
            camH = cam.third
            if (partHeightMm >= 0.9 * camH) throw fault("part_height_invalid", "Part height ${f(partHeightMm, 1)} mm is not below the camera (${f(camH, 0)} mm up)", "check the part height setting")
            part = seen.scaledAbout(cam.first, cam.second, (camH - partHeightMm) / camH)
        }
        val id = newId()
        val files = mapOf(
            "shape.dxf" to Export.dxf(part),
            "shape.svg" to Export.svg(part),
            "measurements.json" to Export.measurements(id, part, residual, partHeightMm, camH),
            "overlay.png" to encodePng(overlay(s, rect, seen)),
            "rectified.png" to encodePng(rect),
        )
        return ScanOutcome.Ok(files, residual)
    }

    /**
     * The rectified image as 8-bit gray for segmentation, with everything that mixes pixels (undistort, warp, the 5x5 blur) done
     * in linear light, like the optics, and encoded afterwards: an edge then sits where the light is half way (see Segment.linearMid).
     */
    private fun linearGray(s: Scope, raw: Mat, k: Mat, d: Mat, h: Mat, size: Size): Mat {
        val g8 = s(Mat()); Imgproc.cvtColor(raw, g8, Imgproc.COLOR_BGR2GRAY)
        val lin = Mat(); g8.convertTo(lin, CvType.CV_32F, 1 / 255.0); Core.pow(lin, Segment.GAMMA, lin)
        val und = Mat(); Calib3d.undistort(lin, und, k, d); lin.release()
        val rect = s(Mat())
        Imgproc.warpPerspective(und, rect, h, size, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(1.0)); und.release()
        Imgproc.GaussianBlur(rect, rect, Size(5.0, 5.0), 0.0)
        Core.pow(rect, 1 / Segment.GAMMA, rect)
        val out = Mat(); rect.convertTo(out, CvType.CV_8U, 255.0)
        return s(out)
    }

    /** The undistorted, marker-rectified image (10 px/mm of the layout) with its gates: resolution, markers, residual. */
    private class Rectified(val rect: Mat, val gray: Mat, val k: Mat, val srcM: MatOfPoint2f, val dst: List<Point>, val residual: Double)

    private fun rectify(s: Scope, shot: Shot, calib: Calib, layout: Layout): Rectified {
        val raw = s(decode(shot.jpeg))
        if (raw.empty()) throw fault("image_unreadable", "Capture could not be decoded", "retry the capture")
        // The lens model only fits the calibrated resolution; everything else is checked after the sheet gates.
        if (raw.cols() != calib.settings.width || raw.rows() != calib.settings.height) throw settings("Resolution")

        val k = s(Mat(3, 3, CvType.CV_64F)).also { it.put(0, 0, *calib.matrix) }
        val d = s(Mat(1, calib.distortion.size, CvType.CV_64F)).also { it.put(0, 0, *calib.distortion) }
        val img = s(Mat())
        Calib3d.undistort(raw, img, k, d)

        val found = detectMarkers(img)
        layout.markers.keys.sorted().forEach { id ->
            val name = Layout.NAMES.getValue(id)
            if (id !in found) throw fault("marker_missing", "Marker $id ($name) not found", "move the sheet or the light")
        }

        val ids = layout.markers.keys.sorted()
        val src = ids.flatMap { found.getValue(it) }
        val dst = ids.flatMap { id -> layout.corners(id).map { Point(it.first * Sheet.PPM, it.second * Sheet.PPM) } }
        val srcM = s(MatOfPoint2f(*src.toTypedArray()))
        val dstM = s(MatOfPoint2f(*dst.toTypedArray()))
        val h = s(Calib3d.findHomography(srcM, dstM, 0))
        if (h.empty()) throw fault("marker_missing", "Markers do not form a valid sheet", "move the sheet or the light")
        val rect = s(Mat())
        Imgproc.warpPerspective(
            img, rect, h, Size(Math.round(layout.widthMm * Sheet.PPM).toDouble(), Math.round(layout.heightMm * Sheet.PPM).toDouble()),
            Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(255.0, 255.0, 255.0),
        )

        val proj = s(MatOfPoint2f())
        Core.perspectiveTransform(srcM, proj, h)
        val pp = proj.toArray()
        val residual = pp.indices.maxOf { Math.hypot(pp[it].x - dst[it].x, pp[it].y - dst[it].y) / Sheet.PPM }
        if (residual > MAX_RESIDUAL_MM) {
            var shown = f(residual, 2)
            if (shown == f(MAX_RESIDUAL_MM, 2)) shown = f(residual, 3)
            throw fault("residual_high", "Residual $shown mm > ${f(MAX_RESIDUAL_MM, 2)} limit", "flatten the sheet, check the light")
        }
        return Rectified(rect, linearGray(s, raw, k, d, h, rect.size()), k, srcM, dst, residual)
    }

    /**
     * Camera position over the sheet in mm: (x, y of the point straight below it, height above the sheet), from the marker
     * corners ([dstPx] = their sheet position in rectified px) and the undistorted image points [img]. A point at height h is
     * seen where the ray to it meets the sheet, which is the true point magnified about this nadir by H / (H - h).
     */
    private fun cameraAbove(s: Scope, k: Mat, img: MatOfPoint2f, dstPx: List<Point>): Triple<Double, Double, Double> {
        val obj = s(MatOfPoint3f(*dstPx.map { Point3(it.x / Sheet.PPM, it.y / Sheet.PPM, 0.0) }.toTypedArray()))
        val rvec = s(Mat()); val tvec = s(Mat())
        if (!Calib3d.solvePnP(obj, img, k, s(MatOfDouble()), rvec, tvec))
            throw fault("marker_missing", "Markers do not form a valid sheet", "move the sheet or the light")
        val rm = s(Mat()); Calib3d.Rodrigues(rvec, rm)
        val r = DoubleArray(9).also { rm.get(0, 0, it) }
        val t = DoubleArray(3).also { tvec.get(0, 0, it) }
        // camera centre in the sheet frame: C = -R^T t
        val c = DoubleArray(3) { j -> -(0..2).sumOf { i -> r[i * 3 + j] * t[i] } }
        return Triple(c[0], c[1], kotlin.math.abs(c[2]))
    }

    private fun fault(code: String, msg: String, action: String) = FaultException(Fault(code, msg, action))
    private fun settings(what: String) = fault("settings_changed", "$what changed since calibration", "recalibrate")

    /** Name of the first capture setting that differs, worded like the API gate messages. */
    private fun settingsDiff(a: CaptureSettings, b: CaptureSettings): String? = when {
        a.focusDiopters != b.focusDiopters -> "Focus"
        a.exposureNs != b.exposureNs -> "Exposure"
        a.iso != b.iso -> "ISO"
        a.whiteBalance != b.whiteBalance -> "White balance"
        a.ois != b.ois -> "Stabilisation"
        a.width != b.width || a.height != b.height -> "Resolution"
        a.cameraId != b.cameraId -> "Camera"
        else -> null
    }

    private fun overlay(s: Scope, rect: Mat, part: Part): Mat {
        val o = s(rect.clone())
        val colour = Scalar(0.0, 0.0, 255.0)
        for (sh in listOf(part.outer) + part.holes) {
            val m = MatOfPoint(*sh.pts.map { Point(it.first * Sheet.PPM, it.second * Sheet.PPM) }.toTypedArray())
            Imgproc.polylines(o, listOf(m), true, colour, 2)
            m.release()
        }
        return o
    }

    companion object { const val MAX_RESIDUAL_MM = 0.30 }
}
