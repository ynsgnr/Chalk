package chalk.core

/** calib.json: {matrix, distortion, rms, frames, settings}. Flat, hand-rolled, no library. */
object CalibJson {
    fun write(c: Calib): String {
        val s = c.settings
        require((c.matrix + c.distortion + c.rms).all { it.isFinite() }) { "calib has NaN/Infinity values" }
        fun arr(a: DoubleArray) = a.joinToString(",", "[", "]") { it.toString() }
        return """{"matrix":${arr(c.matrix)},"distortion":${arr(c.distortion)},"rms":${c.rms},"frames":${c.frames},""" +
            """"settings":{"focusDiopters":${s.focusDiopters},"exposureNs":${s.exposureNs},"iso":${s.iso},""" +
            """"whiteBalance":"${esc(s.whiteBalance)}","ois":${s.ois},"width":${s.width},"height":${s.height},"cameraId":"${esc(s.cameraId)}"}}"""
    }

    fun parse(json: String): Calib {
        fun raw(k: String) = Regex("\"$k\"\\s*:\\s*(\\[[^\\]]*\\]|\"[^\"]*\"|[^,}\\s]+)").find(json)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("calib.json: missing $k")
        fun str(k: String) = raw(k).trim('"')
        fun nums(k: String) = raw(k).trim('[', ']').split(',').filter { it.isNotBlank() }.map { it.trim().toDouble() }.toDoubleArray()
        val s = CaptureSettings(
            str("focusDiopters").toFloat(), str("exposureNs").toLong(), str("iso").toInt(), str("whiteBalance"),
            str("ois").toBoolean(), str("width").toInt(), str("height").toInt(), str("cameraId"),
        )
        return Calib(nums("matrix"), nums("distortion"), str("rms").toDouble(), str("frames").toInt(), s)
    }

    private fun esc(s: String) = s.replace("\"", "").replace("\\", "")
}
