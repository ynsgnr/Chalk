package chalk.server

import chalk.core.Calib
import chalk.core.CaptureSettings
import kotlinx.serialization.json.*
import java.io.File

/** Everything on disk under dataDir: calib.json, calib_frames/, scans/<id>/. */
class Store(private val dir: File) {
    private val scans = File(dir, "scans").apply { mkdirs() }
    private val frames = File(dir, "calib_frames").apply { mkdirs() }
    private val calibFile = File(dir, "calib.json")

    fun nextId(): String =
        ((scans.list()?.mapNotNull { it.toIntOrNull() }?.maxOrNull() ?: 0) + 1).toString().padStart(4, '0')

    /** Only digit ids are accepted, so a request can never leave the scans dir. */
    fun scanDir(id: String): File? =
        if (id.matches(Regex("\\d{4,9}"))) File(scans, id).takeIf { it.isDirectory } else null

    fun saveScan(id: String, raw: ByteArray, meta: JsonObject, files: Map<String, ByteArray>) {
        val d = File(scans, id).apply { mkdirs() }
        File(d, "raw.jpg").writeBytes(raw)
        File(d, "meta.json").writeText(meta.toString())
        files.forEach { (name, bytes) -> File(d, name.substringAfterLast('/')).writeBytes(bytes) }
    }

    fun saveLastCapture(meta: String) = File(dir, "last_capture.json").writeText(meta)

    fun deleteScan(id: String): Boolean = scanDir(id)?.deleteRecursively() ?: false

    /** History, newest first. */
    fun history(): JsonArray = JsonArray(
        (scans.list() ?: emptyArray()).filter { scanDir(it) != null }.sortedDescending().map { id ->
            val d = File(scans, id)
            val meta = readJson(File(d, "meta.json"))
            val m = readJson(File(d, "measurements.json"))
            val outline = m?.get("outline")?.jsonObject
            buildJsonObject {
                put("id", id)
                put("timeMs", meta?.get("timeMs") ?: JsonPrimitive(d.lastModified()))
                put("widthMm", outline?.get("widthMm") ?: JsonPrimitive(0))
                put("heightMm", outline?.get("heightMm") ?: JsonPrimitive(0))
                put("holes", m?.get("holes")?.jsonArray?.size ?: 0)
                put("residualMm", m?.get("residualMm") ?: meta?.get("residualMm") ?: JsonPrimitive(0))
            }
        })

    fun calib(): Calib? = readJson(calibFile)?.let { j ->
        Calib(
            j["matrix"]!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray(),
            j["distortion"]!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray(),
            j["rms"]!!.jsonPrimitive.double, j["frames"]!!.jsonPrimitive.int, parseSettings(j["settings"]!!.jsonObject),
        )
    }

    fun calibAgeS(): Long = (System.currentTimeMillis() - calibFile.lastModified()) / 1000

    fun saveCalib(c: Calib) = calibFile.writeText(buildJsonObject {
        put("matrix", JsonArray(c.matrix.map { JsonPrimitive(it) }))
        put("distortion", JsonArray(c.distortion.map { JsonPrimitive(it) }))
        put("rms", c.rms); put("frames", c.frames); put("settings", settingsJson(c.settings))
    }.toString())

    fun addFrame(jpeg: ByteArray): Int {
        File(frames, "%03d.jpg".format(frameCount() + 1)).writeBytes(jpeg)
        return frameCount()
    }
    fun frameCount(): Int = frames.list()?.size ?: 0
    fun frameJpegs(): List<ByteArray> = (frames.listFiles() ?: emptyArray()).sortedBy { it.name }.map { it.readBytes() }
    fun clearFrames() { frames.listFiles()?.forEach { it.delete() } }

    private fun readJson(f: File): JsonObject? =
        runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull()
}

fun settingsJson(s: CaptureSettings) = buildJsonObject {
    put("focusDiopters", s.focusDiopters); put("exposureNs", s.exposureNs); put("iso", s.iso)
    put("whiteBalance", s.whiteBalance); put("ois", s.ois); put("width", s.width); put("height", s.height)
    put("cameraId", s.cameraId)
}

fun parseSettings(j: JsonObject) = CaptureSettings(
    j["focusDiopters"]!!.jsonPrimitive.float, j["exposureNs"]!!.jsonPrimitive.long, j["iso"]!!.jsonPrimitive.int,
    j["whiteBalance"]!!.jsonPrimitive.content, j["ois"]!!.jsonPrimitive.boolean,
    j["width"]!!.jsonPrimitive.int, j["height"]!!.jsonPrimitive.int, j["cameraId"]!!.jsonPrimitive.content,
)
