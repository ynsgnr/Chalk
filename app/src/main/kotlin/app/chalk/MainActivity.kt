package app.chalk

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** HOME activity: dark status page. The phone is a headless scanner; the real UI is the web page. */
class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var body: TextView
    private lateinit var qr: ImageView
    private var qrFor = ""

    private val tick = object : Runnable {
        override fun run() {
            render()
            if (!AppState.serviceUp && hasCamera()) CameraService.start(this@MainActivity) // restart if dead
            ui.postDelayed(this, 3000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.01f } // as dark as the OS allows
        body = TextView(this).apply {
            setTextColor(Color.rgb(200, 200, 200)); textSize = 16f; typeface = Typeface.MONOSPACE
        }
        qr = ImageView(this).apply { // tap the screen: full brightness for 30 s so a phone camera can read the QR
            scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = "QR code for the web page"
        }
        val root = LinearLayout(this).apply {
            setOnClickListener { setBrightness(1f); ui.postDelayed({ setBrightness(0.01f) }, 30_000) }
            setBackgroundColor(Color.BLACK); gravity = Gravity.TOP; setPadding(48, 48, 48, 48)
            orientation = LinearLayout.VERTICAL
            val side = (resources.displayMetrics.widthPixels * 0.42).toInt() // about 42 % of the width, centred at the top
            addView(qr, LinearLayout.LayoutParams(side, side).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = 48 })
            addView(body)
            // Android 15 enforces edge-to-edge for targetSdk 35: keep content out of the system bars.
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(48 + insets.systemWindowInsetLeft, 48 + insets.systemWindowInsetTop, 48 + insets.systemWindowInsetRight, 48 + insets.systemWindowInsetBottom)
                insets
            }
        }
        setContentView(root)
        if (!hasCamera()) requestPermissions(permissionsWanted(), 1) else askBatteryExemption()
        maybeLockTask()
    }

    override fun onResume() { super.onResume(); immersive(); ui.post(tick) }
    override fun onPause() { ui.removeCallbacks(tick); super.onPause() }
    override fun onWindowFocusChanged(f: Boolean) { super.onWindowFocusChanged(f); if (f) immersive() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); render() } // singleTask: HOME presses land here

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        if (hasCamera()) CameraService.start(this)
        askBatteryExemption() // chained after the permission dialogs so the two prompts do not collide
    }

    private fun permissionsWanted() =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.CAMERA, Manifest.permission.POST_NOTIFICATIONS)
        else arrayOf(Manifest.permission.CAMERA)

    private fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun immersive() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName) || !hasCamera()) return
        // Asked again on the next launch until the user answers yes (the system dialog gives no result to record).
        runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
    }

    /** Kiosk pin only when opted in (`kiosk` pref) AND the device owner allowlisted us; never traps a normal install. */
    private fun maybeLockTask() {
        if (!Prefs.flag(this, "kiosk")) return
        val dpm = getSystemService(DevicePolicyManager::class.java)
        if (dpm.isLockTaskPermitted(packageName)) runCatching { startLockTask() }
    }

    private fun setBrightness(b: Float) { window.attributes = window.attributes.apply { screenBrightness = b } }

    private fun render() {
        val d = deviceProbe(this).read()
        val link = "${d.url}/?token=${Prefs.token(this)}"
        if (link != qrFor && AppState.serviceUp) { // OpenCV natives are loaded by the service
            runCatching { qr.setImageBitmap(qrBitmap(link)); qrFor = link }
        }
        body.text = buildString {
            appendLine("Chalk")
            appendLine()
            appendLine("URL    ${d.url}")
            appendLine("token  ${Prefs.token(this@MainActivity)}")
            appendLine("       tap the screen for bright QR (30 s)")
            appendLine()
            appendLine("service      ${if (AppState.serviceUp) "running" else "not running"}")
            appendLine("last scan    ${AppState.lastScan}")
            appendLine("calibration  ${AppState.calibration}")
            appendLine("battery      ${d.batteryPct}%")
            appendLine("temperature  ${"%.1f".format(d.tempC)} C")
            if (!hasCamera()) appendLine("\nCamera permission missing")
        }
    }
}
