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
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

interface ChalkServer { fun stop() }

/** Optional lens-calibration backend (corner detection + solve); without it the calib routes answer 422. */
interface Calibrator {
    fun cornerCount(jpeg: ByteArray): Int
    fun solve(frames: List<ByteArray>, settings: CaptureSettings): Calib
}

const val MAX_RESIDUAL_MM = 0.30
const val MAX_RESIDUAL_TRIES = 3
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
    private val faultSince = ConcurrentHashMap<String, Long>()
    private var seenAt = 0L
    private var seenCache: Set<Int>? = null
    @Volatile private var boardCorners = 0
    @Volatile private var wantBoardUntil = 0L
    @Volatile private var tabletMode = "markers"   // what the tablet page should show: "markers" or "board"
    @Volatile private var tabletSeenMs = 0L        // last time the tablet page asked
    @Volatile private var residualFault: Pair<Fault, Long>? = null

    private class Status(val fault: Fault, val severity: String, val blocks: Boolean)

    fun install(a: Application) = a.routing {
        intercept(ApplicationCallPipeline.Plugins) {
            val h = call.response.headers
            h.append("X-Content-Type-Options", "nosniff"); h.append("Referrer-Policy", "no-referrer")
            h.append("Content-Security-Policy", "default-src 'self'; script-src 'self' 'unsafe-eval'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'")
            val bearer = call.request.headers["Authorization"]?.removePrefix("Bearer ")
            val query = call.request.queryParameters["token"]
            val cookie = call.request.cookies["chalk_token"]
            fun ok(t: String?) = t != null && MessageDigest.isEqual(t.toByteArray(), token.toByteArray())
            if (!ok(bearer) && !ok(query) && !ok(cookie)) {
                call.respondText("""{"code":"unauthorized","message":"Token missing or wrong","action":"open the URL from the phone"}""",
                    ContentType.Application.Json, HttpStatusCode.Unauthorized)
                finish()
            } else if (ok(query) && call.request.httpMethod == HttpMethod.Get) {
                // remember the token in a cookie and drop it from the URL
                call.response.cookies.append("chalk_token", token, path = "/", maxAge = 30 * 24 * 3600, httpOnly = true, extensions = mapOf("SameSite" to "Lax"))
                val rest = call.request.queryParameters.entries().filter { it.key != "token" }.flatMap { (k, vs) -> vs.map { "$k=${it.encodeURLParameter()}" } }
                call.respondRedirect(call.request.path() + (if (rest.isEmpty()) "" else "?" + rest.joinToString("&")))
                finish()
            } else if (!ok(bearer) && !ok(query) && call.request.httpMethod != HttpMethod.Get && !sameOrigin(call)) {
                call.respondText("""{"code":"forbidden","message":"Cross-site request refused","action":"use the Chalk page"}""",
                    ContentType.Application.Json, HttpStatusCode.Forbidden)
                finish()
            }
        }
        get("/status") {
            if (call.request.queryParameters["board"] != null) wantBoardUntil = System.currentTimeMillis() + 5000
            json(status())
        }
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
        get("/tablet/mode") { tabletSeenMs = System.currentTimeMillis(); json(buildJsonObject { put("mode", tabletMode) }) }
        put("/tablet/mode") { setTabletMode() }
        get("/layout") { store.layout()?.let { json(it) } ?: notFound() }
        post("/layout") { saveLayout() }
        get("/settings/edge") { json(buildJsonObject { put("mm", store.edgeOffsetMm()) }) }
        put("/settings/edge") {
            val mm = try { Json.parseToJsonElement(call.receiveText()).jsonObject["mm"]?.jsonPrimitive?.doubleOrNull } catch (e: Exception) { null }
            if (mm == null || mm !in 0.0..0.5) fail(HttpStatusCode.BadRequest, Fault("bad_edge", "Edge compensation must be 0 to 0.5 mm", "enter mm per edge"))
            else { store.saveEdgeOffset(mm); call.respond(HttpStatusCode.NoContent) }
        }
        put("/layout/scale") { saveScale() }
        post("/layout/scale/card") { scaleFromCard() }
        post("/layout/selfcheck") { selfCheck() }
        delete("/layout") { store.deleteLayout(); call.respond(HttpStatusCode.NoContent) }
        delete("/calib/frames") { store.clearFrames(); call.respond(HttpStatusCode.NoContent) }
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

    /** Cookie-authenticated writes must come from our own page: same Origin and Host, or X-Requested-With. */
    private fun sameOrigin(call: ApplicationCall): Boolean {
        val r = call.request
        if (r.headers["X-Requested-With"] != null) return true
        val origin = r.headers["Origin"] ?: return false
        return runCatching { URI(origin).authority == r.headers["Host"] }.getOrDefault(false)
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
        val bytes = if (name.contains("..") || name.startsWith("/") || name.contains('\\') || name.contains('\u0000')) null
        else javaClass.classLoader.getResourceAsStream("web/$name")?.use { it.readBytes() }
        if (bytes == null) return notFound()
        call.respondBytes(bytes, ContentType.parse(MIME[name.substringAfterLast('.')] ?: "application/octet-stream"))
    }

    private fun metaJson(shot: Shot, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("timeMs", shot.timeMs); put("width", shot.settings.width); put("height", shot.settings.height)
        put("settings", settingsJson(shot.settings)); extra()
    }

    // ---- status -----------------------------------------------------------------------------

    /** Markers seen in the latest preview, null if the camera gave none. Computed at most once per second. */
    @Synchronized private fun seen(): Set<Int>? {
        val now = System.currentTimeMillis()
        if (now - seenAt > 1000) {
            val p = camera.preview()
            seenCache = p?.let { scanner.markersSeen(it) }
            // Board corners only while calibrating (no valid calibration): helps to line the board up.
            val cal = calibrator
            boardCorners = if (p != null && cal != null && (now < wantBoardUntil || store.calib()?.settings != camera.settings))
                runCatching { cal.cornerCount(p) }.getOrDefault(0) else 0
            seenAt = now
        }
        return seenCache
    }

    private fun faults(seen: Set<Int>?): List<Status> {
        val out = ArrayList<Status>()
        val calib = store.calib()
        if (seen == null) out += Status(Fault("camera_unavailable", "Camera not responding", "check the phone: reopen the Chalk app"), "warn", true)
        else CORNERS.keys.firstOrNull { it !in seen }?.let { out += Status(markerFault(it), "warn", true) }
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
        val seen = seen()
        val fs = faults(seen)
        faultSince.keys.retainAll(fs.map { it.fault.code }.toSet())
        fs.forEach { faultSince.putIfAbsent(it.fault.code, now) }
        val calib = store.calib()
        val d = probe.read()
        val last = store.lastScan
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
                put("rms", calib?.rms ?: 0.0); put("frames", calib?.frames ?: store.frameCount()); put("pending", store.frameCount())
                put("cameraId", calib?.settings?.cameraId ?: "")
                put("ageS", if (calib == null) 0 else store.calibAgeS())
            })
            put("boardCorners", boardCorners)
            put("markersSeen", JsonArray((seen ?: emptySet()).sorted().map { JsonPrimitive(it) }))
            put("settingsLocked", calib != null && calib.settings == camera.settings)
            put("edgeOffsetMm", store.edgeOffsetMm())
            put("tablet", buildJsonObject { put("mode", tabletMode); put("connected", System.currentTimeMillis() - tabletSeenMs < 5000) })
            put("layout", store.layout()?.let { l -> buildJsonObject { put("name", l["name"]!!); put("canvasPx", l["canvasPx"]!!); put("mmPerPx", store.scale()?.get("mmPerPx") ?: JsonNull); put("scaleSource", store.scale()?.get("source") ?: JsonNull); put("shapes", (store.layout()?.get("shapes") as? JsonArray)?.isNotEmpty() == true) } } ?: JsonNull)
            put("lastScan", last?.let { buildJsonObject { put("id", it.first); put("timeMs", it.second) } } ?: JsonNull)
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
            // Height of the part's plane above the marker sheet (e.g. a part on a tablet): results are rescaled to it.
            val height = call.request.queryParameters["height"]?.toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: 0.0
            var backlit = call.request.queryParameters["backlit"]?.let { it == "1" || it == "true" } ?: false
            var layout = Layout.A4
            if (call.request.queryParameters["layout"] == "tablet") {
                layout = tabletLayout() ?: return gate(if (store.layout() == null) Fault("layout_missing", "Tablet pattern is not showing", "open the tablet pattern in Setup")
                    else Fault("scale_missing", "Screen scale not calibrated", "calibrate the screen scale in Setup"), false)
                backlit = true   // the lit screen is the working area
            }
            val options = ScanOptions(height, backlit, layout, store.edgeOffsetMm())
            // The marker residual is noisy near its limit (screen glare, a smudge beside a marker): retake the photo up to
            // twice before reporting it. Only that fault is retried; a missing marker or part would fail again.
            var shot2 = shot
            var r = scanner.scan(shot2, calib, options)
            var tries = 1
            while (tries < MAX_RESIDUAL_TRIES && (r as? ScanOutcome.Failed)?.fault?.code?.startsWith("residual") == true) {
                shot2 = camera.capture(); tries++
                if (calib.settings != shot2.settings) return gate(settingsFault(calib.settings), false)
                r = scanner.scan(shot2, calib, options)
            }
            when (r) {
                is ScanOutcome.Failed -> gate(r.fault, r.fault.code.startsWith("residual"))
                is ScanOutcome.Ok -> if (r.residualMm > MAX_RESIDUAL_MM) {
                    gate(Fault("residual", String.format(Locale.ROOT, "Residual %.2f mm > %.2f limit", r.residualMm, MAX_RESIDUAL_MM),
                        "flatten the sheet, check the light"), true)
                } else {
                    val id = store.nextId()
                    store.saveScan(id, shot2.jpeg, metaJson(shot2) { put("id", id); put("residualMm", r.residualMm); put("partHeightMm", height); put("backlit", backlit); put("layout", layout.name); put("tries", tries) }, withScanId(r.files, id))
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

    /** The tablet screen as a marker layout in mm, or null if the page is not showing or the pixel pitch is unknown. */
    private fun tabletLayout(): Layout? = store.scale()?.get("mmPerPx")?.jsonPrimitive?.doubleOrNull?.let { screenLayout(it) }

    private fun screenLayout(mm: Double): Layout? {
        val l = store.layout() ?: return null
        val c = l["canvasPx"]!!.jsonArray.map { it.jsonPrimitive.int }
        val m = l["markersPx"]!!.jsonObject.entries.associate { (id, pts) ->
            id.toInt() to pts.jsonArray.map { p -> p.jsonArray[0].jsonPrimitive.double to p.jsonArray[1].jsonPrimitive.double }
        }
        return Layout.screen("tablet", c[0] to c[1], m, mm)
    }

    private suspend fun RoutingContext.setTabletMode() {
        val m = try { Json.parseToJsonElement(call.receiveText()).jsonObject["mode"]?.jsonPrimitive?.contentOrNull } catch (e: Exception) { null }
        if (m != "markers" && m != "board" && m != "shapes") return fail(HttpStatusCode.BadRequest, Fault("bad_mode", "Mode must be markers, board or shapes", "choose one of them"))
        tabletMode = m
        call.respond(HttpStatusCode.NoContent)
    }

    private suspend fun RoutingContext.saveScale() {
        val mm = try { Json.parseToJsonElement(call.receiveText()).jsonObject["mmPerPx"]?.jsonPrimitive?.doubleOrNull } catch (e: Exception) { null }
        if (mm == null || mm !in 0.01..1.0) return fail(HttpStatusCode.BadRequest, Fault("bad_scale", "mmPerPx must be between 0.01 and 1", "enter the screen's pixel pitch in mm"))
        store.saveScale(buildJsonObject { put("mmPerPx", mm); put("source", "manual"); put("timeMs", System.currentTimeMillis()) })
        call.respond(HttpStatusCode.NoContent)
    }

    /**
     * Pixel pitch from a bank card lying on the screen: three shots, each measured in screen pixels (the layout at 0.1 mm/px makes
     * one rectified pixel one screen pixel), averaged, then solved for scale and edge bias together.
     */
    private suspend fun RoutingContext.scaleFromCard() {
        val calib = store.calib() ?: return gate(Fault("calib_missing", "Not calibrated", "calibrate in Setup"), false)
        val layout = screenLayout(0.1) ?: return fail(HttpStatusCode.UnprocessableEntity, Fault("layout_missing", "Tablet pattern is not showing", "open the tablet pattern in Setup"))
        if (!busy.tryLock()) return fail(HttpStatusCode.Conflict, Fault("busy", "Camera is busy", "try again in a moment"))
        try {
            val sizes = ArrayList<Pair<Double, Double>>()
            repeat(3) {
                val shot = camera.capture()
                if (calib.settings != shot.settings) return fail(HttpStatusCode.UnprocessableEntity, settingsFault(calib.settings))
                when (val r = scanner.measureCard(shot, calib, layout)) {
                    is CardOutcome.Failed -> return fail(HttpStatusCode.UnprocessableEntity, r.fault)
                    is CardOutcome.Ok -> sizes += r.lengthPx to r.widthPx
                }
            }
            val l = sizes.map { it.first }.average(); val w = sizes.map { it.second }.average()
            val fit = ScaleFit.fromCard(l, w) ?: return fail(HttpStatusCode.UnprocessableEntity,
                Fault("not_a_card", "The measured shape is not a bank card", "use an ID-1 card (85.6 x 54 mm) lying flat"))
            if (Math.abs(fit.lengthMmPerPx / fit.widthMmPerPx - 1) > 0.005) return fail(HttpStatusCode.UnprocessableEntity,
                Fault("card_inconsistent", "Card length and width disagree by more than 0.5 %", "lay the card flat and square on the screen"))
            val spreadPx = sizes.maxOf { it.first } - sizes.minOf { it.first }
            store.saveScale(buildJsonObject {
                put("mmPerPx", fit.mmPerPx); put("edgeBiasMm", fit.edgeBiasMm); put("source", "card")
                put("lengthPx", l); put("widthPx", w); put("timeMs", System.currentTimeMillis())
            })
            json(buildJsonObject { put("mmPerPx", fit.mmPerPx); put("edgeBiasMm", fit.edgeBiasMm); put("lengthPx", l); put("widthPx", w); put("spreadPx", spreadPx) })
        } finally { busy.unlock() }
    }

    /**
     * Known-shape check: the tablet draws discs and bright holes with exact pixel sizes; three shots are measured with the part
     * pipeline and compared with the drawn sizes (drawn px x the screen's mm per px). Needs the pattern in shapes mode and the scale.
     */
    private suspend fun RoutingContext.selfCheck() {
        val calib = store.calib() ?: return gate(Fault("calib_missing", "Not calibrated", "calibrate in Setup"), false)
        val l = store.layout()
        val shapes = (l?.get("shapes") as? JsonArray)?.map { it.jsonObject }.orEmpty()
        if (shapes.isEmpty()) return fail(HttpStatusCode.UnprocessableEntity, Fault("shapes_missing", "Test shapes are not on the tablet", "press Show test shapes and clear the screen"))
        val mm = store.scale()?.get("mmPerPx")?.jsonPrimitive?.doubleOrNull
            ?: return fail(HttpStatusCode.UnprocessableEntity, Fault("scale_missing", "Screen scale not calibrated", "calibrate the screen scale in Setup"))
        val layout = screenLayout(mm)!!
        val cells = shapes.map { sh ->
            val cx = sh["cxPx"]!!.jsonPrimitive.double; val cy = sh["cyPx"]!!.jsonPrimitive.double; val half = sh["windowHalfPx"]!!.jsonPrimitive.double
            ShapeCell(sh["kind"]!!.jsonPrimitive.content == "hole", listOf((cx - half) * mm, (cy - half) * mm, (cx + half) * mm, (cy + half) * mm))
        }
        if (!busy.tryLock()) return fail(HttpStatusCode.Conflict, Fault("busy", "Camera is busy", "try again in a moment"))
        try {
            val runs = ArrayList<List<Double?>>()
            repeat(3) {
                val shot = camera.capture()
                if (calib.settings != shot.settings) return fail(HttpStatusCode.UnprocessableEntity, settingsFault(calib.settings))
                when (val r = scanner.measureShapes(shot, calib, layout, cells)) {
                    is ShapesOutcome.Failed -> return fail(HttpStatusCode.UnprocessableEntity, r.fault)
                    is ShapesOutcome.Ok -> runs += r.diametersMm
                }
            }
            json(buildJsonObject {
                put("mmPerPx", mm)
                put("rows", buildJsonArray {
                    shapes.forEachIndexed { i, sh ->
                        val vals = runs.mapNotNull { it[i] }
                        val drawnMm = sh["dPx"]!!.jsonPrimitive.double * mm
                        add(buildJsonObject {
                            put("kind", sh["kind"]!!); put("drawnPx", sh["dPx"]!!); put("drawnMm", drawnMm)
                            if (vals.isEmpty()) { put("measuredMm", JsonNull); put("diffMm", JsonNull) }
                            else { val m = vals.average(); put("measuredMm", m); put("diffMm", m - drawnMm); put("spreadMm", vals.max() - vals.min()) }
                        })
                    }
                })
            })
        } finally { busy.unlock() }
    }

    /** The tablet page reports where its four markers are, in screen pixels. Checked for shape, then stored. */
    private suspend fun RoutingContext.saveLayout() {
        val j = try { Json.parseToJsonElement(call.receiveText()).jsonObject } catch (e: Exception) { null }
        fun pt(e: JsonElement?) = (e as? JsonArray)?.takeIf { it.size == 2 }?.map { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { v -> v.all { it != null } }
        val canvas = (j?.get("canvasPx") as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull }
        val markers = j?.get("markersPx") as? JsonObject
        val ok = j != null && canvas != null && canvas.size == 2 && canvas.all { it != null && it in 100..20000 } &&
            markers != null && listOf("44", "45", "46", "47").all { id -> (markers[id] as? JsonArray)?.let { c -> c.size == 4 && c.all { pt(it) != null } } == true }
        if (!ok) return fail(HttpStatusCode.BadRequest, Fault("bad_layout", "Layout is not valid", "reload the tablet page"))
        store.saveLayout(j!!)
        call.respond(HttpStatusCode.NoContent)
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
            val c = try { cal.solve(store.frameJpegs(), camera.settings) } catch (e: chalk.core.FaultException) {
                return fail(HttpStatusCode.UnprocessableEntity, e.fault)
            }
            if (c.rms > MAX_CALIB_RMS) return fail(HttpStatusCode.UnprocessableEntity, Fault("calib_rms",
                String.format(Locale.ROOT, "Calibration error %.2f px > %.1f limit", c.rms, MAX_CALIB_RMS), "retake frames, hold the board flat"))
            store.saveCalib(c); store.clearFrames()
            json(buildJsonObject { put("rms", c.rms); put("frames", c.frames) })
        } finally { busy.unlock() }
    }
}

/** The scanner does not know the store's id: stamp it into measurements.json. */
private fun withScanId(files: Map<String, ByteArray>, id: String): Map<String, ByteArray> {
    val m = files["measurements.json"] ?: return files
    val o = Json.parseToJsonElement(m.decodeToString()).jsonObject
    return files + ("measurements.json" to JsonObject(o + ("id" to JsonPrimitive(id))).toString().encodeToByteArray())
}
