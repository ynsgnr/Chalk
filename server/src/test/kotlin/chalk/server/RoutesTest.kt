package chalk.server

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
    private val server = startServer(camera, scanner, FAKE_PROBE, dir, "secret", port, FakeCalibrator())
    private val http = HttpClient.newHttpClient()

    @AfterTest fun stop() { server.stop(); dir.deleteRecursively() }

    private fun call(method: String, path: String, auth: Boolean = true): HttpResponse<ByteArray> {
        val b = HttpRequest.newBuilder(URI("http://localhost:$port$path")).method(method, HttpRequest.BodyPublishers.noBody())
        if (auth) b.header("Authorization", "Bearer secret")
        return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray())
    }
    private fun json(r: HttpResponse<ByteArray>) = Json.parseToJsonElement(String(r.body()))
    private fun calibrate() { repeat(20) { call("POST", "/calib/frame") }; assertEquals(200, call("POST", "/calib/solve").statusCode()) }

    @Test fun authRequiredAndAcceptedAsHeaderQueryOrCookie() {
        assertEquals(401, call("GET", "/status", auth = false).statusCode())
        assertEquals(401, call("GET", "/status?token=nope", auth = false).statusCode())
        val q = call("GET", "/status?token=secret", auth = false)
        assertEquals(200, q.statusCode())
        assertTrue(q.headers().firstValue("Set-Cookie").get().startsWith("chalk_token=secret"))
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
}
