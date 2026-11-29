package chalk.server

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files

/**
 * Runs the server on the PC with fakes. CHALK_PORT (8080), CHALK_TOKEN (demo), CHALK_CALIBRATED (1).
 * Test-only knob server on localhost:PORT+1: /knob?marker=46 (missing marker), /knob?residual=0.41,
 * /knob?focus=3.0 (changed focus), /knob?reset=1, /knob?uncalibrate=1, /knob?calrms=0.9, /knob?corners=10.
 */
fun main() {
    val port = System.getenv("CHALK_PORT")?.toInt() ?: 8080
    val token = System.getenv("CHALK_TOKEN") ?: "demo"
    val dir = Files.createTempDirectory("chalk-demo").toFile()
    val camera = FakeCamera(); val scanner = FakeScanner()
    if (System.getenv("CHALK_CALIBRATED") != "0") Store(dir).saveCalib(FakeCalibrator().solve(List(20) { ByteArray(0) }, camera.settings))
    val calibrator = FakeCalibrator()
    startServer(camera, scanner, FAKE_PROBE, dir, token, port, calibrator)

    HttpServer.create(InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), port + 1), 0).apply {
        createContext("/knob") { ex ->
            val q = (ex.requestURI.query ?: "").split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            q["marker"]?.let { scanner.missing = setOf(it.toInt()) }
            q["residual"]?.let { scanner.residualMm = it.toDouble() }
            q["focus"]?.let { camera.settings = FAKE_SETTINGS.copy(focusDiopters = it.toFloat()) }
            q["card"]?.let { scanner.card = if (it == "hand") chalk.core.CardOutcome.Failed(chalk.core.Fault("card_not_clear", "The card's edges are not clear", "keep hands and other things off the card and lay it flat")) else chalk.core.CardOutcome.Ok(839.3, 529.0) }
            q["calrms"]?.let { calibrator.rms = it.toDouble() }
            q["corners"]?.let { calibrator.corners = it.toInt() }
            q["uncalibrate"]?.let { java.io.File(dir, "calib.json").delete() }
            if (q["reset"] != null) {
                scanner.missing = emptySet(); scanner.residualMm = 0.12; calibrator.rms = 0.35; calibrator.corners = 40; scanner.card = chalk.core.CardOutcome.Ok(839.3, 529.0); camera.settings = FAKE_SETTINGS
                Store(dir).saveCalib(FakeCalibrator().solve(List(20) { ByteArray(0) }, FAKE_SETTINGS))
                // a good scan clears the remembered residual fault
                (java.net.URL("http://localhost:$port/scan?token=$token").openConnection() as java.net.HttpURLConnection).apply { requestMethod = "POST"; responseCode }
            }
            ex.sendResponseHeaders(204, -1); ex.close()
        }
        start()
    }
    println("Chalk demo: http://localhost:$port/?token=$token")
    Thread.currentThread().join()
}
