package chalk.server

import chalk.core.CardOutcome
import chalk.core.Fault
import kotlinx.serialization.json.*
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import kotlin.test.*

class RoutesTest {
    private val camera = FakeCamera()
    private val scanner = FakeScanner()
    private val dir = Files.createTempDirectory("chalk-test").toFile()
    private val port = ServerSocket(0).use { it.localPort }
    private val calibrator = FakeCalibrator()
    private var server = startServer(camera, scanner, FAKE_PROBE, dir, "secret", port, calibrator)
    private val http = HttpClient.newHttpClient()

    @AfterTest fun stop() { server.stop(); dir.deleteRecursively() }

    private fun call(method: String, path: String, auth: Boolean = true): HttpResponse<ByteArray> {
        val b = HttpRequest.newBuilder(URI("http://localhost:$port$path")).method(method, HttpRequest.BodyPublishers.noBody())
        if (auth) b.header("Authorization", "Bearer secret")
        return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
    }
    private fun call(method: String, path: String, body: String): HttpResponse<ByteArray> =
        http.send(HttpRequest.newBuilder(URI("http://localhost:$port$path")).method(method, HttpRequest.BodyPublishers.ofString(body))
            .header("Authorization", "Bearer secret").header("Content-Type", "application/json").build(), HttpResponse.BodyHandlers.ofByteArray())
    private fun json(r: HttpResponse<ByteArray>) = Json.parseToJsonElement(String(r.body()))
    private fun calibrate() { repeat(20) { call("POST", "/calib/frame") }; assertEquals(200, call("POST", "/calib/solve").statusCode()) }

    @Test fun authRequiredAndAcceptedAsHeaderQueryOrCookie() {
        assertEquals(401, call("GET", "/status", auth = false).statusCode())
        assertEquals(401, call("GET", "/status?token=nope", auth = false).statusCode())
        val q = call("GET", "/history.html?token=secret&x=1", auth = false)
        assertEquals(302, q.statusCode())
        assertEquals("/history.html?x=1", q.headers().firstValue("Location").get())
        val cookie = q.headers().firstValue("Set-Cookie").get()
        assertTrue(cookie.startsWith("chalk_token=secret") && cookie.contains("Max-Age=2592000"), cookie)
        assertEquals(200, call("GET", "/status").statusCode())
    }

    @Test fun staticPagesAreServed() {
        val r = call("GET", "/")
        assertEquals(200, r.statusCode())
        assertTrue(String(r.body()).contains("Chalk it!"))
        assertEquals(404, call("GET", "/nope.html").statusCode())
        assertEquals(404, call("GET", "/../build.gradle.kts").statusCode())
    }

    @Test fun uncalibratedIsCautionAndBlocksScan() {
        val s = json(call("GET", "/status")).jsonObject
        assertEquals("caution", s["chip"]!!.jsonPrimitive.content)
        assertEquals("calib_missing", s["faults"]!!.jsonArray[0].jsonObject["code"]!!.jsonPrimitive.content)
        assertEquals(422, call("POST", "/scan").statusCode())
    }

    @Test fun framesCanBeDiscardedAndAreCountedAsPending() {
        repeat(3) { call("POST", "/calib/frame") }
        assertEquals(3, Json.parseToJsonElement(String(call("GET", "/status").body())).jsonObject["calibration"]!!.jsonObject["pending"]!!.jsonPrimitive.int)
        assertEquals(204, call("DELETE", "/calib/frames").statusCode())
        assertEquals(0, Json.parseToJsonElement(String(call("GET", "/status").body())).jsonObject["calibration"]!!.jsonObject["pending"]!!.jsonPrimitive.int)
    }

    @Test fun partHeightIsPassedToTheScannerAndRecorded() {
        calibrate()
        assertEquals(200, call("POST", "/scan").statusCode()); assertEquals(0.0, scanner.lastHeight)
        val r = call("POST", "/scan?height=8.5"); assertEquals(200, r.statusCode()); assertEquals(8.5, scanner.lastHeight)
        val id = Json.parseToJsonElement(String(r.body())).jsonObject["id"]!!.jsonPrimitive.content
        val meta = Json.parseToJsonElement(String(call("GET", "/scans/$id/meta.json").body())).jsonObject
        assertEquals(8.5, meta["partHeightMm"]!!.jsonPrimitive.double)
        call("POST", "/scan?height=-3"); assertEquals(0.0, scanner.lastHeight)   // out of range falls back to 0
        call("POST", "/scan?height=abc"); assertEquals(0.0, scanner.lastHeight)
        call("POST", "/scan?backlit=1"); assertTrue(scanner.lastBacklit)
        call("POST", "/scan"); assertFalse(scanner.lastBacklit)
    }

    private fun layoutJson(w: Int = 1000, h: Int = 700, drop: String? = null): String {
        val c = 25; val s = 150
        val at = mapOf("44" to (c to c), "45" to (w - c - s to c), "46" to (w - c - s to h - c - s), "47" to (c to h - c - s)).filterKeys { it != drop }
        fun corners(p: Pair<Int, Int>) = "[[${p.first},${p.second}],[${p.first + s},${p.second}],[${p.first + s},${p.second + s}],[${p.first},${p.second + s}]]"
        return """{"name":"tablet","canvasPx":[$w,$h],"dpr":2,"cellPx":25,"markersPx":{${at.entries.joinToString(",") { "\"${it.key}\":${corners(it.value)}" }}}}"""
    }

    @Test fun tabletLayoutIsValidatedStoredAndReported() {
        assertEquals(404, call("GET", "/layout").statusCode())
        assertEquals(400, call("POST", "/layout", "not json").statusCode())
        assertEquals(400, call("POST", "/layout", layoutJson(drop = "46")).statusCode())
        assertEquals(400, call("POST", "/layout", layoutJson(w = 50)).statusCode())
        assertEquals(204, call("POST", "/layout", layoutJson()).statusCode())
        val got = Json.parseToJsonElement(String(call("GET", "/layout").body())).jsonObject
        assertEquals("tablet", got["name"]!!.jsonPrimitive.content)
        val st = Json.parseToJsonElement(String(call("GET", "/status").body())).jsonObject["layout"]!!.jsonObject
        assertEquals(1000, st["canvasPx"]!!.jsonArray[0].jsonPrimitive.int)
        assertEquals(204, call("DELETE", "/layout").statusCode())
        assertEquals(404, call("GET", "/layout").statusCode())
    }

    @Test fun tabletLayoutScanNeedsThePatternAndTheScale() {
        calibrate()
        val a = call("POST", "/scan?layout=tablet"); assertEquals(422, a.statusCode())
        assertEquals("layout_missing", json(a).jsonObject["code"]!!.jsonPrimitive.content)
        assertEquals(204, call("POST", "/layout", layoutJson()).statusCode())
        val b = call("POST", "/scan?layout=tablet"); assertEquals(422, b.statusCode())
        assertEquals("scale_missing", json(b).jsonObject["code"]!!.jsonPrimitive.content)
        assertEquals(400, call("PUT", "/layout/scale", """{"mmPerPx":5}""").statusCode())
        assertEquals(204, call("PUT", "/layout/scale", """{"mmPerPx":0.1019}""").statusCode())
        val st = json(call("GET", "/status")).jsonObject["layout"]!!.jsonObject
        assertEquals(0.1019, st["mmPerPx"]!!.jsonPrimitive.double)
        val ok = call("POST", "/scan?layout=tablet"); assertEquals(200, ok.statusCode())
        assertEquals("tablet", scanner.lastLayout); assertTrue(scanner.lastBacklit)
        val id = json(ok).jsonObject["id"]!!.jsonPrimitive.content
        assertEquals("tablet", json(call("GET", "/scans/$id/meta.json")).jsonObject["layout"]!!.jsonPrimitive.content)
        call("POST", "/scan"); assertEquals("A4", scanner.lastLayout)
    }

    @Test fun cardGivesTheScreenScale() {
        calibrate()
        assertEquals("layout_missing", json(call("POST", "/layout/scale/card")).jsonObject["code"]!!.jsonPrimitive.content)
        call("POST", "/layout", layoutJson())
        val ok = call("POST", "/layout/scale/card"); assertEquals(200, ok.statusCode())
        val mm = json(ok).jsonObject["mmPerPx"]!!.jsonPrimitive.double
        assertEquals(0.1019, mm, 0.0004)
        val st = json(call("GET", "/status")).jsonObject["layout"]!!.jsonObject
        assertEquals(mm, st["mmPerPx"]!!.jsonPrimitive.double); assertEquals("card", st["scaleSource"]!!.jsonPrimitive.content)
        scanner.card = CardOutcome.Failed(Fault("card_not_clear", "The card's edges are not clear", "keep hands off"))
        val bad = call("POST", "/layout/scale/card"); assertEquals(422, bad.statusCode())
        assertEquals("card_not_clear", json(bad).jsonObject["code"]!!.jsonPrimitive.content)
        scanner.card = CardOutcome.Ok(900.0, 529.0)
        assertEquals("not_a_card", json(call("POST", "/layout/scale/card")).jsonObject["code"]!!.jsonPrimitive.content)
        assertEquals(mm, st["mmPerPx"]!!.jsonPrimitive.double)   // a failed attempt did not overwrite the stored scale
        assertEquals(mm, json(call("GET", "/status")).jsonObject["layout"]!!.jsonObject["mmPerPx"]!!.jsonPrimitive.double)
    }

    @Test fun tabletModeIsSetByTheServerAndTheTabletIsSeen() {
        fun tablet() = json(call("GET", "/status")).jsonObject["tablet"]!!.jsonObject
        assertEquals(false, tablet()["connected"]!!.jsonPrimitive.boolean)
        assertEquals("markers", json(call("GET", "/tablet/mode")).jsonObject["mode"]!!.jsonPrimitive.content)   // the tablet page asks
        assertEquals(true, tablet()["connected"]!!.jsonPrimitive.boolean)
        assertEquals(400, call("PUT", "/tablet/mode", """{"mode":"nope"}""").statusCode())
        assertEquals(204, call("PUT", "/tablet/mode", """{"mode":"board"}""").statusCode())
        assertEquals("board", json(call("GET", "/tablet/mode")).jsonObject["mode"]!!.jsonPrimitive.content)
        assertEquals("board", tablet()["mode"]!!.jsonPrimitive.content)
        assertEquals(204, call("PUT", "/tablet/mode", """{"mode":"markers"}""").statusCode())
    }

    @Test fun selfCheckComparesDrawnAndMeasuredShapes() {
        calibrate()
        assertEquals("shapes_missing", json(call("POST", "/layout/selfcheck")).jsonObject["code"]!!.jsonPrimitive.content)
        val cells = """[{"kind":"disc","cxPx":400,"cyPx":300,"dPx":40,"windowHalfPx":240},{"kind":"hole","cxPx":400,"cyPx":700,"dPx":50,"windowHalfPx":240}]"""
        call("POST", "/layout", layoutJson().dropLast(1) + ""","shapes":$cells}""")
        assertEquals("scale_missing", json(call("POST", "/layout/selfcheck")).jsonObject["code"]!!.jsonPrimitive.content)
        call("PUT", "/layout/scale", """{"mmPerPx":0.1}""")
        assertEquals(true, json(call("GET", "/status")).jsonObject["layout"]!!.jsonObject["shapes"]!!.jsonPrimitive.boolean)
        scanner.shapeBiasMm = 0.1
        val rows = json(call("POST", "/layout/selfcheck")).jsonObject["rows"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, rows.size)
        assertEquals(4.0, rows[0]["drawnMm"]!!.jsonPrimitive.double, 1e-9)      // 40 px at 0.1 mm
        assertEquals(-0.1 + 0.0, rows[0]["diffMm"]!!.jsonPrimitive.double, 1e-9) // fake: disc 3.9 vs drawn 4.0
        assertEquals(5.0, rows[1]["drawnMm"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(-0.9, rows[1]["diffMm"]!!.jsonPrimitive.double, 1e-9)      // fake hole 4.1 vs drawn 5.0
    }

    @Test fun edgeCompensationDefaultsAndIsPassedToTheScanner() {
        calibrate()
        assertEquals(0.10, json(call("GET", "/settings/edge")).jsonObject["mm"]!!.jsonPrimitive.double, 1e-9)
        call("POST", "/scan"); assertEquals(0.10, scanner.lastEdge, 1e-9)
        assertEquals(400, call("PUT", "/settings/edge", """{"mm":0.9}""").statusCode())
        assertEquals(204, call("PUT", "/settings/edge", """{"mm":0.06}""").statusCode())
        call("POST", "/scan"); assertEquals(0.06, scanner.lastEdge, 1e-9)
        assertEquals(0.06, json(call("GET", "/status")).jsonObject["edgeOffsetMm"]!!.jsonPrimitive.double, 1e-9)
    }

    @Test fun aResidualSpikeIsRetriedButNotMoreThanTwice() {
        calibrate()
        scanner.scanCalls.set(0); scanner.residualFailuresLeft = 2
        val ok = call("POST", "/scan"); assertEquals(200, ok.statusCode()); assertEquals(3, scanner.scanCalls.get())     // two spikes, third photo passes
        val id = json(ok).jsonObject["id"]!!.jsonPrimitive.content
        assertEquals(3, json(call("GET", "/scans/$id/meta.json")).jsonObject["tries"]!!.jsonPrimitive.int)
        scanner.scanCalls.set(0); scanner.residualFailuresLeft = 5
        val bad = call("POST", "/scan"); assertEquals(422, bad.statusCode()); assertEquals(3, scanner.scanCalls.get())     // gives up after 3 photos
        assertEquals("residual_high", json(bad).jsonObject["code"]!!.jsonPrimitive.content)
        scanner.residualFailuresLeft = 0
        scanner.missing = setOf(46); scanner.scanCalls.set(0)
        call("POST", "/scan"); assertEquals(0, scanner.scanCalls.get())   // a missing marker is not retried
        scanner.missing = emptySet()
    }

    @Test fun calibrationThenOkChip() {
        calibrate()
        val s = json(call("GET", "/status")).jsonObject
        assertEquals("ok", s["chip"]!!.jsonPrimitive.content)
        assertEquals("ok", s["calibration"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        assertEquals(4, s["markersSeen"]!!.jsonArray.size)
    }

    @Test fun missingMarkerIsWarnAndGatesScanWithoutFiles() {
        calibrate(); scanner.missing = setOf(46)
        assertEquals("warn", json(call("GET", "/status")).jsonObject["chip"]!!.jsonPrimitive.content)
        val r = call("POST", "/scan")
        assertEquals(422, r.statusCode())
        val e = json(r).jsonObject
        assertEquals("Marker 46 (bottom-right) not found", e["message"]!!.jsonPrimitive.content)
        assertEquals("move the sheet or the light", e["action"]!!.jsonPrimitive.content)
        assertEquals(0, json(call("GET", "/scans")).jsonArray.size)
    }

    @Test fun residualOverLimitGatesScan() {
        calibrate(); scanner.residualMm = 0.41
        val r = call("POST", "/scan")
        assertEquals(422, r.statusCode())
        assertEquals("Residual 0.41 mm > 0.30 limit", json(r).jsonObject["message"]!!.jsonPrimitive.content)
        assertEquals(0, json(call("GET", "/scans")).jsonArray.size)
    }

    @Test fun changedFocusGatesScanAndIsCaution() {
        calibrate(); camera.settings = FAKE_SETTINGS.copy(focusDiopters = 3f)
        val r = call("POST", "/scan")
        assertEquals(422, r.statusCode())
        assertEquals("Focus changed since calibration", json(r).jsonObject["message"]!!.jsonPrimitive.content)
        assertEquals("caution", json(call("GET", "/status")).jsonObject["chip"]!!.jsonPrimitive.content)
    }

    @Test fun scanHistoryFilesAndDelete() {
        calibrate()
        val id = json(call("POST", "/scan")).jsonObject["id"]!!.jsonPrimitive.content
        val h = json(call("GET", "/scans")).jsonArray
        assertEquals(1, h.size)
        assertEquals(id, h[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(2, h[0].jsonObject["holes"]!!.jsonPrimitive.int)
        for (f in listOf("shape.dxf", "shape.svg", "measurements.json", "overlay.png", "rectified.png", "raw.jpg", "meta.json"))
            assertEquals(200, call("GET", "/scans/$id/$f").statusCode(), f)
        assertEquals(404, call("GET", "/scans/$id/secret.txt").statusCode())
        assertEquals(id, json(call("GET", "/status")).jsonObject["lastScan"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(204, call("DELETE", "/scans/$id").statusCode())
        assertEquals(0, json(call("GET", "/scans")).jsonArray.size)
        assertEquals(404, call("DELETE", "/scans/$id").statusCode())
        assertEquals(404, call("DELETE", "/scans/..").statusCode())
    }

    @Test fun captureReturnsJpegAndMeta() {
        val r = call("GET", "/capture.jpg")
        assertEquals(200, r.statusCode())
        assertTrue(r.headers().firstValue("X-Chalk-Meta").isPresent)
        assertEquals(0xFF, r.body()[0].toInt() and 0xFF)
    }

    @Test fun solveNeedsTwentyFrames() {
        call("POST", "/calib/frame")
        assertEquals(422, call("POST", "/calib/solve").statusCode())
    }

    @Test fun everythingNeedsAToken() {
        for (p in listOf("/", "/vendor/alpine.min.js", "/preview.mjpg", "/capture.jpg", "/scans", "/scans/0001/raw.jpg"))
            assertEquals(401, call("GET", p, auth = false).statusCode(), p)
        assertEquals(401, call("POST", "/scan", auth = false).statusCode())
    }

    @Test fun securityHeaders() {
        val h = call("GET", "/").headers()
        assertEquals("nosniff", h.firstValue("X-Content-Type-Options").get())
        assertEquals("no-referrer", h.firstValue("Referrer-Policy").get())
        assertTrue(h.firstValue("Content-Security-Policy").get().startsWith("default-src 'self'"))
    }

    @Test fun cookieWritesNeedSameOriginOrHeader() {
        calibrate()
        fun post(vararg hs: String): Int {
            val b = HttpRequest.newBuilder(URI("http://localhost:$port/scan")).POST(HttpRequest.BodyPublishers.noBody())
            b.header("Cookie", "chalk_token=secret"); if (hs.isNotEmpty()) b.headers(*hs)
            return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray()).statusCode()
        }
        assertEquals(403, post())
        assertEquals(403, post("Origin", "http://evil.example"))
        assertEquals(200, post("Origin", "http://localhost:$port"))
        assertEquals(200, post("X-Requested-With", "fetch"))
    }

    @Test fun traversalIsRefused() {
        for (path in listOf("/%2e%2e/build.gradle.kts", "/..%2fbuild.gradle.kts", "/%2e%2e%2f%2e%2e%2fetc/passwd", "/vendor/..%5c..%5cx", "/scans/%2e%2e/raw.jpg")) {
            java.net.Socket("localhost", port).use { sock ->
                sock.getOutputStream().write("GET $path HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer secret\r\nConnection: close\r\n\r\n".toByteArray())
                val reply = String(sock.getInputStream().readBytes())
                assertTrue(reply.startsWith("HTTP/1.1 404") || reply.startsWith("HTTP/1.1 400"), "$path -> ${reply.lineSequence().first()}")
                assertFalse(reply.contains("plugins {"), path)
            }
        }
    }

    @Test fun secondScanWhileBusyIs409() {
        calibrate(); camera.captureDelayMs = 600
        fun async() = http.sendAsync(HttpRequest.newBuilder(URI("http://localhost:$port/scan")).header("Authorization", "Bearer secret")
            .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofByteArray())
        val a = async(); Thread.sleep(150); val b = async()
        assertEquals(listOf(200, 409), listOf(a.get().statusCode(), b.get().statusCode()).sorted())
        assertEquals(1, json(call("GET", "/scans")).jsonArray.size)
    }

    @Test fun calibrationRejectsFewCornersAndHighRms() {
        calibrator.corners = 12
        val r = json(call("POST", "/calib/frame")).jsonObject
        assertEquals(false, r["accepted"]!!.jsonPrimitive.boolean)
        assertEquals(0, r["total"]!!.jsonPrimitive.int)
        calibrator.corners = 40; calibrator.rms = 0.9
        repeat(20) { call("POST", "/calib/frame") }
        val s = call("POST", "/calib/solve")
        assertEquals(422, s.statusCode())
        assertEquals("calib_rms", json(s).jsonObject["code"]!!.jsonPrimitive.content)
        assertEquals("missing", json(call("GET", "/status")).jsonObject["calibration"]!!.jsonObject["state"]!!.jsonPrimitive.content)
    }

    @Test fun dataSurvivesRestartAndIdsNeverRepeat() {
        calibrate()
        val first = json(call("POST", "/scan")).jsonObject["id"]!!.jsonPrimitive.content
        call("DELETE", "/scans/$first")
        server.stop()
        val port2 = ServerSocket(0).use { it.localPort }
        server = startServer(camera, scanner, FAKE_PROBE, dir, "secret", port2, calibrator)
        fun get(p: String) = http.send(HttpRequest.newBuilder(URI("http://localhost:$port2$p")).header("Authorization", "Bearer secret").build(), HttpResponse.BodyHandlers.ofByteArray())
        assertEquals("ok", Json.parseToJsonElement(String(get("/status").body())).jsonObject["calibration"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        val again = http.send(HttpRequest.newBuilder(URI("http://localhost:$port2/scan")).header("Authorization", "Bearer secret").POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofByteArray())
        val second = Json.parseToJsonElement(String(again.body())).jsonObject["id"]!!.jsonPrimitive.content
        assertTrue(second.toInt() > first.toInt(), "$first then $second")
        val hist = Json.parseToJsonElement(String(get("/scans").body())).jsonArray
        assertEquals(listOf(second), hist.map { it.jsonObject["id"]!!.jsonPrimitive.content })
    }

    @Test fun deadCameraIsABlockingFault() {
        calibrate(); camera.previewOn = false
        val s = json(call("GET", "/status")).jsonObject
        assertEquals("warn", s["chip"]!!.jsonPrimitive.content)
        val f = s["faults"]!!.jsonArray[0].jsonObject
        assertEquals("Camera not responding", f["message"]!!.jsonPrimitive.content)
        assertEquals("check the phone: reopen the Chalk app", f["action"]!!.jsonPrimitive.content)
        assertTrue(f["blocks"]!!.jsonPrimitive.boolean)
    }

    @Test fun statusRunsTheMarkerCheckAtMostOncePerSecond() {
        calibrate()
        repeat(5) { call("GET", "/status") }
        assertEquals(1, scanner.seenCalls.get())
    }
}
