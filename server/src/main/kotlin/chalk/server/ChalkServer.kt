package chalk.server

import chalk.core.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.util.pipeline.*
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writeStringUtf8
import io.ktor.utils.io.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*
import java.io.File
import java.security.MessageDigest
import java.util.Locale

interface ChalkServer { fun stop() }

/** Optional lens-calibration backend (corner detection + solve); without it the calib routes answer 422. */
interface Calibrator {
    fun cornerCount(jpeg: ByteArray): Int
    fun solve(frames: List<ByteArray>, settings: CaptureSettings): Calib
}

const val MAX_RESIDUAL_MM = 0.30
const val MAX_CALIB_RMS = 0.7
const val MIN_CALIB_FRAMES = 20
private val CORNERS = mapOf(44 to "top-left", 45 to "top-right", 46 to "bottom-right", 47 to "bottom-left")
private val SCAN_FILES = mapOf(
    "shape.dxf" to "application/dxf", "shape.svg" to "image/svg+xml", "measurements.json" to "application/json",
    "overlay.png" to "image/png", "rectified.png" to "image/png", "raw.jpg" to "image/jpeg", "meta.json" to "application/json",
)
private val MIME = mapOf(
    "html" to "text/html", "css" to "text/css", "js" to "text/javascript", "woff2" to "font/woff2",
    "svg" to "image/svg+xml", "png" to "image/png", "txt" to "text/plain", "json" to "application/json",
)

fun startServer(
    camera: CameraSource, scanner: Scanner, probe: DeviceProbe, dataDir: File, token: String, port: Int = 8080,
    calibrator: Calibrator? = null,
): ChalkServer {
    val app = ChalkApp(camera, scanner, probe, Store(dataDir), token, calibrator)
    val engine = embeddedServer(CIO, port = port, host = "0.0.0.0") { app.install(this) }
    engine.start(wait = false)
    return object : ChalkServer { override fun stop() { engine.stop(100, 1000) } }
}

private class ChalkApp(
    val camera: CameraSource, val scanner: Scanner, val probe: DeviceProbe, val store: Store, val token: String,
    val calibrator: Calibrator?,
) {
    private val busy = Mutex()
    private val faultSince = HashMap<String, Long>()
    @Volatile private var residualFault: Pair<Fault, Long>? = null

    private class Status(val fault: Fault, val severity: String, val blocks: Boolean)

    fun install(a: Application) = a.routing {
        intercept(ApplicationCallPipeline.Plugins) {
            val given = listOfNotNull(
                call.request.headers["Authorization"]?.removePrefix("Bearer "),
                call.request.queryParameters["token"], call.request.cookies["chalk_token"],
            )
            if (given.none { MessageDigest.isEqual(it.toByteArray(), token.toByteArray()) }) {
                call.respondText("""{"code":"unauthorized","message":"Token missing or wrong","action":"open the URL from the phone"}""",
                    ContentType.Application.Json, HttpStatusCode.Unauthorized)
                finish()
            } else if (call.request.queryParameters["token"] != null) {
                call.response.cookies.append("chalk_token", token, path = "/", httpOnly = true, extensions = mapOf("SameSite" to "Lax"))
            }
        }
        get("/status") { json(status()) }
        get("/capture.jpg") {
            if (!busy.tryLock()) return@get fail(HttpStatusCode.Conflict, Fault("busy", "Camera is busy", "try again in a moment"))
            try {
                val shot = camera.capture()
                val meta = metaJson(shot).toString()
                store.saveLastCapture(meta)
                call.response.header("X-Chalk-Meta", meta)
                call.respondBytes(shot.jpeg, ContentType.Image.JPEG)
            } finally { busy.unlock() }
        }
        get("/preview.mjpg") {
            call.respondBytesWriter(ContentType.parse("multipart/x-mixed-replace; boundary=frame")) {
                while (currentCoroutineContext().isActive) {
                    camera.preview()?.let {
                        writeStringUtf8("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${it.size}\r\n\r\n")
                        writeFully(it); writeStringUtf8("\r\n"); flush()
                    }
                    delay(200)
                }
            }
        }
        post("/calib/frame") { calibFrame() }
        post("/calib/solve") { calibSolve() }
        post("/scan") { scan() }
        get("/scans") { json(store.history()) }
        get("/scans/{id}/{file}") {
            val type = SCAN_FILES[call.parameters["file"]]
            val dir = store.scanDir(call.parameters["id"] ?: "")
            if (type == null || dir == null || !File(dir, call.parameters["file"]!!).isFile) notFound()
            else call.respondBytes(File(dir, call.parameters["file"]!!).readBytes(), ContentType.parse(type))
        }
        delete("/scans/{id}") {
            if (store.deleteScan(call.parameters["id"] ?: "")) call.respond(HttpStatusCode.NoContent) else notFound()
        }
        get("/{path...}") { static(call.parameters.getAll("path")?.joinToString("/") ?: "") }
    }

    private suspend fun RoutingContext.json(e: JsonElement, status: HttpStatusCode = HttpStatusCode.OK) =
        call.respondText(e.toString(), ContentType.Application.Json, status)

    private suspend fun RoutingContext.fail(status: HttpStatusCode, f: Fault) = json(buildJsonObject {
        put("code", f.code); put("message", f.message); put("action", f.action)
    }, status)

    private suspend fun RoutingContext.notFound() =
        fail(HttpStatusCode.NotFound, Fault("not_found", "Not found", "check the address"))

    private suspend fun RoutingContext.static(path: String) {
        val name = path.ifEmpty { "index.html" }
        val bytes = if (name.contains("..") || name.startsWith("/")) null
        else javaClass.classLoader.getResourceAsStream("web/$name")?.use { it.readBytes() }
        if (bytes == null) return notFound()
        call.respondBytes(bytes, ContentType.parse(MIME[name.substringAfterLast('.')] ?: "application/octet-stream"))
    }

    private fun metaJson(shot: Shot, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("timeMs", shot.timeMs); put("width", shot.settings.width); put("height", shot.settings.height)
        put("settings", settingsJson(shot.settings)); extra()
    }

    // ---- status -----------------------------------------------------------------------------

    private fun faults(): List<Status> {
        val out = ArrayList<Status>()
        val calib = store.calib()
        val seen = camera.preview()?.let { scanner.markersSeen(it) }
        seen?.let { s -> CORNERS.keys.firstOrNull { it !in s }?.let { out += Status(markerFault(it), "warn", true) } }
        residualFault?.let { (f, t) ->
            if (System.currentTimeMillis() - t < 30_000) out += Status(f, "warn", false) else residualFault = null
        }
        if (calib == null) out += Status(Fault("calib_missing", "Not calibrated", "calibrate in Setup"), "caution", true)
        else if (calib.settings != camera.settings) out += Status(settingsFault(calib.settings), "caution", true)
        return out
    }

    private fun markerFault(n: Int) =
        Fault("marker_missing", "Marker $n (${CORNERS[n]}) not found", "move the sheet or the light")

    private fun settingsFault(old: CaptureSettings) = Fault(
        "settings_changed",
        if (old.focusDiopters != camera.settings.focusDiopters) "Focus changed since calibration" else "Capture settings changed since calibration",
        "recalibrate",
    )

    private fun status(): JsonObject {
        val now = System.currentTimeMillis()
        val fs = faults()
        synchronized(faultSince) {
            faultSince.keys.retainAll(fs.map { it.fault.code }.toSet())
            fs.forEach { faultSince.putIfAbsent(it.fault.code, now) }
        }
        val calib = store.calib()
        val seen = camera.preview()?.let { scanner.markersSeen(it) } ?: emptySet()
        val d = probe.read()
        val last = store.history().firstOrNull()?.jsonObject
        return buildJsonObject {
            put("chip", when { fs.any { it.severity == "warn" } -> "warn"; fs.isNotEmpty() -> "caution"; else -> "ok" })
            put("faults", JsonArray(fs.sortedByDescending { it.severity == "warn" }.map {
                buildJsonObject {
                    put("code", it.fault.code); put("message", it.fault.message); put("action", it.fault.action)
                    put("severity", it.severity); put("blocks", it.blocks); put("sinceMs", faultSince[it.fault.code] ?: now)
                }
            }))
            put("calibration", buildJsonObject {
                put("state", when { calib == null -> "missing"; calib.settings != camera.settings -> "stale"; else -> "ok" })
                put("rms", calib?.rms ?: 0.0); put("frames", calib?.frames ?: store.frameCount())
                put("ageS", if (calib == null) 0 else store.calibAgeS())
            })
            put("markersSeen", JsonArray(seen.sorted().map { JsonPrimitive(it) }))
            put("settingsLocked", calib != null && calib.settings == camera.settings)
            put("lastScan", last?.let { buildJsonObject { put("id", it["id"]!!); put("timeMs", it["timeMs"]!!) } } ?: JsonNull)
            put("device", buildJsonObject { put("batteryPct", d.batteryPct); put("tempC", d.tempC); put("url", d.url) })
            put("updatedMs", now)
        }
    }

    // ---- scan and calibration ---------------------------------------------------------------

    private suspend fun RoutingContext.scan() {
        if (!busy.tryLock()) return fail(HttpStatusCode.Conflict, Fault("busy", "Already chalking", "wait for the scan to finish"))
        try {
            val calib = store.calib()
                ?: return gate(Fault("calib_missing", "Not calibrated", "calibrate in Setup"), false)
            val shot = camera.capture()
            if (calib.settings != shot.settings) return gate(settingsFault(calib.settings), false)
            val seen = scanner.markersSeen(shot.jpeg)
            CORNERS.keys.firstOrNull { it !in seen }?.let { return gate(markerFault(it), false) }
            when (val r = scanner.scan(shot, calib)) {
                is ScanOutcome.Failed -> gate(r.fault, r.fault.code.startsWith("residual"))
                is ScanOutcome.Ok -> if (r.residualMm > MAX_RESIDUAL_MM) {
                    gate(Fault("residual", String.format(Locale.ROOT, "Residual %.2f mm > %.2f limit", r.residualMm, MAX_RESIDUAL_MM),
                        "flatten the sheet, check the light"), true)
                } else {
                    val id = store.nextId()
                    store.saveScan(id, shot.jpeg, metaJson(shot) { put("id", id); put("residualMm", r.residualMm) }, r.files)
                    residualFault = null
                    json(buildJsonObject { put("id", id) })
                }
            }
        } finally { busy.unlock() }
    }

    private suspend fun RoutingContext.gate(f: Fault, remember: Boolean) {
        if (remember) residualFault = f to System.currentTimeMillis()
        fail(HttpStatusCode.UnprocessableEntity, f)
    }

    private suspend fun RoutingContext.calibFrame() {
        val cal = calibrator ?: return fail(HttpStatusCode.UnprocessableEntity, Fault("calib_unavailable", "Calibration not available", "update the app"))
        if (!busy.tryLock()) return fail(HttpStatusCode.Conflict, Fault("busy", "Camera is busy", "try again in a moment"))
        try {
            val jpeg = camera.capture().jpeg
            val n = cal.cornerCount(jpeg)
            val ok = n >= 20
            val total = if (ok) store.addFrame(jpeg) else store.frameCount()
            json(buildJsonObject {
                put("accepted", ok); put("corners", n); put("total", total)
                if (!ok) put("reason", "only $n corners seen, need 20: show more of the board")
            })
        } finally { busy.unlock() }
    }

    private suspend fun RoutingContext.calibSolve() {
        val cal = calibrator ?: return fail(HttpStatusCode.UnprocessableEntity, Fault("calib_unavailable", "Calibration not available", "update the app"))
        val n = store.frameCount()
        if (n < MIN_CALIB_FRAMES) return fail(HttpStatusCode.UnprocessableEntity,
            Fault("calib_frames", "Only $n of $MIN_CALIB_FRAMES frames", "take more frames"))
        if (!busy.tryLock()) return fail(HttpStatusCode.Conflict, Fault("busy", "Camera is busy", "try again in a moment"))
        try {
            val c = cal.solve(store.frameJpegs(), camera.settings)
            if (c.rms > MAX_CALIB_RMS) return fail(HttpStatusCode.UnprocessableEntity, Fault("calib_rms",
                String.format(Locale.ROOT, "Calibration error %.2f px > %.1f limit", c.rms, MAX_CALIB_RMS), "retake frames, hold the board flat"))
            store.saveCalib(c); store.clearFrames()
            json(buildJsonObject { put("rms", c.rms); put("frames", c.frames) })
        } finally { busy.unlock() }
    }
}
