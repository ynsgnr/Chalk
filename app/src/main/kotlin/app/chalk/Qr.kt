package app.chalk

import android.graphics.Bitmap
import android.graphics.Color
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.objdetect.QRCodeEncoder

/** QR for [text] using OpenCV's encoder (already shipped); [px] is the bitmap side. Needs OpenCV natives loaded. */
fun qrBitmap(text: String, px: Int = 480): Bitmap {
    val m = Mat()
    QRCodeEncoder.create().encode(text, m)
    val big = Mat()
    org.opencv.imgproc.Imgproc.resize(m, big, org.opencv.core.Size(px.toDouble(), px.toDouble()), 0.0, 0.0, org.opencv.imgproc.Imgproc.INTER_NEAREST)
    val buf = ByteArray(px * px).also { big.get(0, 0, it) }
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    bmp.setPixels(IntArray(px * px) { if (buf[it].toInt() and 0xFF > 127) Color.WHITE else Color.BLACK }, 0, px, 0, 0, px, px)
    m.release(); big.release()
    return bmp
}
