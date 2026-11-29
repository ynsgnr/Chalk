package chalk.core

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** ISO/IEC 7810 ID-1 card (bank card): the reference object for the screen's pixel pitch. */
object Card {
    const val LENGTH_MM = 85.60
    const val WIDTH_MM = 53.98
}

/** Screen pixel pitch from a card measured in screen pixels. */
class ScaleFit(val mmPerPx: Double, val edgeBiasMm: Double, val lengthMmPerPx: Double, val widthMmPerPx: Double) {
    companion object {
        /**
         * Two known sizes give scale and edge bias together: measured = scale * true + bias (a dark silhouette on a lit screen
         * reads small by the light bleeding over each edge). Null if the shape is not a card (length / width off by over 1 %).
         */
        fun fromCard(lengthPx: Double, widthPx: Double): ScaleFit? {
            if (Math.abs(lengthPx / widthPx / (Card.LENGTH_MM / Card.WIDTH_MM) - 1) > 0.01) return null
            val pxPerMm = (lengthPx - widthPx) / (Card.LENGTH_MM - Card.WIDTH_MM)
            val bias = lengthPx - pxPerMm * Card.LENGTH_MM            // px, both edges together; negative = reads small
            return ScaleFit(1 / pxPerMm, bias / 2 / pxPerMm, Card.LENGTH_MM / lengthPx, Card.WIDTH_MM / widthPx)
        }
    }
}

/** Finds the card in a rectified screen image and measures it between its straight edges, so the rounded corners never count. */
object CardMeasure {
    private const val MIN_AREA_FRACTION = 0.5   // of the nominal card area, to be called a card at all
    private const val MIN_FILL = 0.97           // blob area / its rotated bounding box: lower means a hand or a bent card is attached
    private const val CORNER_FRACTION = 0.25    // edge points within this fraction of the side from either end are ignored (corner radius is 3.2 mm of 54)

    fun find(rect: Mat, layout: Layout): CardOutcome = Scope().use { s ->
        val gray = s(Mat())
        if (rect.channels() == 1) rect.copyTo(gray)
        else { Imgproc.cvtColor(rect, gray, Imgproc.COLOR_BGR2GRAY); Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0) }
        val roi = s(Segment.roiMask(gray.size(), layout))
        val data = ByteArray(gray.total().toInt()).also { gray.get(0, 0, it) }
        val inRoi = ByteArray(data.size).also { roi.get(0, 0, it) }
        val vals = data.indices.filter { inRoi[it].toInt() != 0 }.map { data[it].toInt() and 0xFF }.sorted()
        val screen = vals[vals.size / 2]
        val dark = vals.filter { it < screen / 2 }
        if (dark.size < 1000) return@use CardOutcome.Failed(Fault("card_missing", "No card found on the screen", "lay the card flat in the middle of the lit area"))
        val level = dark.average()
        val th = Segment.linearMid(screen.toDouble(), level)   // light half way, as in Segment
        val mask = s(Mat())
        Imgproc.threshold(gray, mask, th, 255.0, Imgproc.THRESH_BINARY_INV)
        Core.bitwise_and(mask, roi, mask)
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, s(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))))
        val cs = ArrayList<MatOfPoint>(); val hier = s(Mat())
        Imgproc.findContours(mask, cs, hier, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE)
        try {
            val best = cs.maxByOrNull { Imgproc.contourArea(it) }
            val area = best?.let { Imgproc.contourArea(it) } ?: 0.0
            if (best == null || area < MIN_AREA_FRACTION * Card.LENGTH_MM * Card.WIDTH_MM * Sheet.PPM * Sheet.PPM)
                return@use CardOutcome.Failed(Fault("card_missing", "No card found on the screen", "lay the card flat in the middle of the lit area"))
            val pts = best.toArray()
            val c2f = MatOfPoint2f(*pts)
            val box = Imgproc.minAreaRect(c2f); c2f.release()
            if (area / (box.size.width * box.size.height) < MIN_FILL)
                return@use CardOutcome.Failed(Fault("card_not_clear", "The card's edges are not clear", "keep hands and other things off the card and lay it flat"))
            // rotate the contour into the card's frame, then take each side from its middle part only
            val rot = s(Imgproc.getRotationMatrix2D(box.center, box.angle, 1.0))
            val r = DoubleArray(6).also { rot.get(0, 0, it) }
            val xs = pts.map { r[0] * it.x + r[1] * it.y + r[2] }
            val ys = pts.map { r[3] * it.x + r[4] * it.y + r[5] }
            fun pct(v: List<Double>, p: Double) = v.sorted()[((v.size - 1) * p).toInt()]
            val x0 = pct(xs, 0.02); val x1 = pct(xs, 0.98); val y0 = pct(ys, 0.02); val y1 = pct(ys, 0.98)
            val wd = x1 - x0; val hd = y1 - y0
            fun med(v: List<Double>) = v.sorted()[v.size / 2]
            val midY = ys.indices.filter { ys[it] > y0 + CORNER_FRACTION * hd && ys[it] < y1 - CORNER_FRACTION * hd }
            val midX = xs.indices.filter { xs[it] > x0 + CORNER_FRACTION * wd && xs[it] < x1 - CORNER_FRACTION * wd }
            val left = midY.filter { xs[it] < x0 + 0.1 * wd }.map { xs[it] }
            val right = midY.filter { xs[it] > x1 - 0.1 * wd }.map { xs[it] }
            val top = midX.filter { ys[it] < y0 + 0.1 * hd }.map { ys[it] }
            val bottom = midX.filter { ys[it] > y1 - 0.1 * hd }.map { ys[it] }
            if (listOf(left, right, top, bottom).any { it.size < 50 })
                return@use CardOutcome.Failed(Fault("card_not_clear", "The card's edges are not clear", "keep hands and other things off the card and lay it flat"))
            val a = med(right) - med(left); val b = med(bottom) - med(top)
            CardOutcome.Ok(maxOf(a, b), minOf(a, b))
        } finally { cs.forEach { it.release() } }
    }
}
