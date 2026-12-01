package chalk.server

import chalk.core.Calib
import chalk.core.CaptureSettings
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Everything on disk under dataDir: calib.json, calib_frames/, scans/<id>/. */
const val DEFAULT_EDGE_OFFSET_MM = 0.10

class Store(private val dir: File) {
    private val scans = File(dir, "scans").apply { mkdirs() }
    private val frames = File(dir, "calib_frames").apply { mkdirs() }
    private val calibFile = File(dir, "calib.json")
    private val layoutFile = File(dir, "layout.json")
    private val scaleFile = File(dir, "scale.json")
    private val edgeFile = File(dir, "edge.json")

    private val idFile = File(dir, "last_id")
    private var lastId = maxOf(scans.list()?.mapNotNull { it.toIntOrNull() }?.maxOrNull() ?: 0, idFile.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: 0)

    /** Latest scan (id, timeMs), kept in memory so /status never walks the disk. */
    @Volatile var lastScan: Pair<String, Long>? = history().firstOrNull()?.jsonObject?.let { it["id"]!!.jsonPrimitive.content to it["timeMs"]!!.jsonPrimitive.long }
        private set

    /** Ids only grow: a deleted id is never reused. */
    @Synchronized fun nextId(): String {
        lastId++
        atomicWrite(idFile, lastId.toString().toByteArray())
        return lastId.toString().padStart(4, '0')
    }

    /** Only digit ids are accepted, so a request can never leave the scans dir. */
    fun scanDir(id: String): File? =
        if (id.matches(Regex("\\d{4,9}"))) File(scans, id).takeIf { it.isDirectory } else null

    /** Written to a temp dir and renamed, so a crash never leaves a half scan in the history. */
    fun saveScan(id: String, raw: ByteArray, meta: JsonObject, files: Map<String, ByteArray>) {
        val tmp = File(scans, ".tmp-$id").apply { deleteRecursively(); mkdirs() }
        File(tmp, "raw.jpg").writeBytes(raw)
        File(tmp, "meta.json").writeText(meta.toString())
        files.forEach { (name, bytes) -> File(tmp, name.substringAfterLast('/')).writeBytes(bytes) }
        Files.move(tmp.toPath(), File(scans, id).toPath(), StandardCopyOption.ATOMIC_MOVE)
        lastScan = id to (meta["timeMs"]?.jsonPrimitive?.long ?: System.currentTimeMillis())
    }

    fun saveLastCapture(meta: String) = atomicWrite(File(dir, "last_capture.json"), meta.toByteArray())

    fun deleteScan(id: String): Boolean {
        val ok = scanDir(id)?.deleteRecursively() ?: false
        if (ok && lastScan?.first == id) lastScan = history().firstOrNull()?.jsonObject?.let { it["id"]!!.jsonPrimitive.content to it["timeMs"]!!.jsonPrimitive.long }
        return ok
    }

    /** History, newest first. */
    fun history(): JsonArray = JsonArray(
        (scans.list() ?: emptyArray()).filter { scanDir(it) != null }.sortedByDescending { it.toInt() }.map { id ->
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

    /** The marker layout the tablet page reported (pixels), or null. */
    fun layout(): JsonObject? = readJson(layoutFile)
    fun saveLayout(j: JsonObject) = atomicWrite(layoutFile, j.toString().toByteArray())
    fun deleteLayout() { layoutFile.delete() }

    /** Screen pixel pitch in mm (from a card or typed in), or null. */
    fun scale(): JsonObject? = readJson(scaleFile)
    fun saveScale(j: JsonObject) = atomicWrite(scaleFile, j.toString().toByteArray())

    /** Edge compensation in mm per edge (see ScanOptions.edgeOffsetMm). Default 0.10: fitted on ground drill-bit shanks. */
    fun edgeOffsetMm(): Double = readJson(edgeFile)?.get("mm")?.jsonPrimitive?.doubleOrNull ?: DEFAULT_EDGE_OFFSET_MM
    fun saveEdgeOffset(mm: Double) = atomicWrite(edgeFile, buildJsonObject { put("mm", mm) }.toString().toByteArray())

    fun calibAgeS(): Long = (System.currentTimeMillis() - calibFile.lastModified()) / 1000

    fun saveCalib(c: Calib) = atomicWrite(calibFile, buildJsonObject {
        put("matrix", JsonArray(c.matrix.map { JsonPrimitive(it) }))
        put("distortion", JsonArray(c.distortion.map { JsonPrimitive(it) }))
        put("rms", c.rms); put("frames", c.frames); put("settings", settingsJson(c.settings))
    }.toString().toByteArray())

    fun addFrame(jpeg: ByteArray): Int {
        File(frames, "%03d.jpg".format(frameCount() + 1)).writeBytes(jpeg)
        return frameCount()
    }
    fun frameCount(): Int = frames.list()?.size ?: 0
    fun frameJpegs(): List<ByteArray> = (frames.listFiles() ?: emptyArray()).sortedBy { it.name }.map { it.readBytes() }
    fun clearFrames() { frames.listFiles()?.forEach { it.delete() } }

    private fun atomicWrite(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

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
