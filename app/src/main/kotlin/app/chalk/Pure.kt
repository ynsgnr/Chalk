package app.chalk

import chalk.core.CaptureSettings

/** Android-free helpers, unit-tested on the JVM. */

/** Focus distance in diopters for a sheet at [distanceM], clamped to what the lens can do (0 = infinity). */
fun focusDiopters(distanceM: Float, minFocusDiopters: Float): Float =
    (1f / distanceM).coerceIn(0f, minFocusDiopters.coerceAtLeast(0f))

fun <T : Comparable<T>> clampTo(v: T, lo: T, hi: T): T = if (v < lo) lo else if (v > hi) hi else v

/** Pack 3 YUV_420_888 planes into NV21 (Y, then interleaved V/U). Strides as reported by Image.Plane. */
fun yuvToNv21(
    w: Int, h: Int,
    y: ByteArray, yRow: Int,
    u: ByteArray, v: ByteArray, cRow: Int, cPix: Int,
): ByteArray {
    val out = ByteArray(w * h * 3 / 2)
    for (r in 0 until h) System.arraycopy(y, r * yRow, out, r * w, w)
    var o = w * h
    for (r in 0 until h / 2) for (c in 0 until w / 2) {
        val i = r * cRow + c * cPix
        out[o++] = v[i]
        out[o++] = u[i]
    }
    return out
}

private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

/** Per-shot meta.json: requested settings plus what the HAL reported. No secrets. */
fun metaJson(s: CaptureSettings, timeMs: Long, extra: Map<String, Any?> = emptyMap()): String {
    val f = linkedMapOf<String, Any?>(
        "timeMs" to timeMs, "width" to s.width, "height" to s.height, "cameraId" to s.cameraId,
        "focusDiopters" to s.focusDiopters, "exposureNs" to s.exposureNs, "iso" to s.iso,
        "whiteBalance" to s.whiteBalance, "ois" to s.ois,
    )
    f.putAll(extra)
    return f.entries.joinToString(",", "{", "}") { (k, v) ->
        "\"${esc(k)}\":" + when (v) {
            null -> "null"
            is Number, is Boolean -> v.toString()
            else -> "\"${esc(v.toString())}\""
        }
    }
}
