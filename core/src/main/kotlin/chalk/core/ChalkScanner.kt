package chalk.core

import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** Vision core: undistort, find 4 markers, rectify to 10 px/mm, gate, segment, export. */
class ChalkScanner(private val newId: () -> String = { "scan" }) : Scanner {

    override fun markersSeen(jpeg: ByteArray): Set<Int> {
        val img = decode(jpeg)
        if (img.empty()) return emptySet()
        return detectMarkers(img).keys.filter { it in Sheet.names }.toSet()
    }

    override fun scan(shot: Shot, calib: Calib): ScanOutcome {
        settingsFault(shot.settings, calib.settings)?.let { return ScanOutcome.Failed(it) }
        val raw = decode(shot.jpeg)
        if (raw.empty()) return fail("image_unreadable", "Capture could not be decoded", "retry the capture")
        if (raw.cols() != calib.settings.width || raw.rows() != calib.settings.height)
            return fail("settings_changed", "Resolution changed since calibration", "recalibrate")

        val k = Mat(3, 3, CvType.CV_64F).also { it.put(0, 0, *calib.matrix) }
        val d = Mat(1, calib.distortion.size, CvType.CV_64F).also { it.put(0, 0, *calib.distortion) }
        val img = Mat()
        Calib3d.undistort(raw, img, k, d)

        val found = detectMarkers(img)
        Sheet.names.forEach { (id, name) ->
            if (id !in found) return fail("marker_missing", "Marker $id ($name) not found", "move the sheet or the light")
        }

        val ids = Sheet.names.keys.sorted()
        val src = ids.flatMap { found.getValue(it) }
        val dst = ids.flatMap { id -> Sheet.corners(id).map { Point(it.first * Sheet.PPM, it.second * Sheet.PPM) } }
        val srcM = MatOfPoint2f(*src.toTypedArray())
        val dstM = MatOfPoint2f(*dst.toTypedArray())
        val h = Calib3d.findHomography(srcM, dstM, 0)
        val rect = Mat()
        Imgproc.warpPerspective(
            img, rect, h, Size(Sheet.W_MM * Sheet.PPM, Sheet.H_MM * Sheet.PPM),
            Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(255.0, 255.0, 255.0),
        )

        val proj = MatOfPoint2f()
        Core.perspectiveTransform(srcM, proj, h)
        val residual = proj.toArray().indices.maxOf { i ->
            val p = proj.toArray()[i]
            Math.hypot(p.x - dst[i].x, p.y - dst[i].y) / Sheet.PPM
        }
        if (residual > MAX_RESIDUAL_MM)
            return fail("residual_high", "Residual ${f(residual, 2)} mm > ${f(MAX_RESIDUAL_MM, 2)} limit", "flatten the sheet, check the light")

        val part = Segment.find(rect) ?: return fail("part_missing", "No part found on the sheet", "place the part between the markers")
        val id = newId()
        val files = mapOf(
            "shape.dxf" to Export.dxf(part),
            "shape.svg" to Export.svg(part),
            "measurements.json" to Export.measurements(id, part, residual),
            "overlay.png" to encodePng(overlay(rect, part)),
            "rectified.png" to encodePng(rect),
        )
        return ScanOutcome.Ok(files, residual)
    }

    private fun fail(code: String, msg: String, action: String) = ScanOutcome.Failed(Fault(code, msg, action))

    /** First differing capture setting, worded like the API gate messages. */
    private fun settingsFault(a: CaptureSettings, b: CaptureSettings): Fault? {
        val what = when {
            a.focusDiopters != b.focusDiopters -> "Focus"
            a.exposureNs != b.exposureNs -> "Exposure"
            a.iso != b.iso -> "ISO"
            a.whiteBalance != b.whiteBalance -> "White balance"
            a.ois != b.ois -> "Stabilisation"
            a.width != b.width || a.height != b.height -> "Resolution"
            a.cameraId != b.cameraId -> "Camera"
            else -> return null
        }
        return Fault("settings_changed", "$what changed since calibration", "recalibrate")
    }

    private fun overlay(rect: Mat, part: Part): Mat {
        val o = rect.clone()
        val colour = Scalar(0.0, 0.0, 255.0)
        for (s in listOf(part.outer) + part.holes) {
            val px = s.pts.map { Point(it.first * Sheet.PPM, it.second * Sheet.PPM) }
            Imgproc.polylines(o, listOf(MatOfPoint(*px.map { org.opencv.core.Point(it.x, it.y) }.toTypedArray())), true, colour, 2)
        }
        return o
    }

    companion object { const val MAX_RESIDUAL_MM = 0.30 }
}
