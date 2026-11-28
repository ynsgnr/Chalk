package app.chalk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import chalk.server.startServer
import kotlin.concurrent.thread

/**
 * Foreground service (type camera): owns the camera and (once merged) the HTTP server.
 * Not sticky: MainActivity's tick restarts it, so a failed start cannot loop in the background.
 */
class CameraService : Service() {
    @Volatile private var camera: Camera2Source? = null
    private var wake: PowerManager.WakeLock? = null
    @Volatile private var server: chalk.server.ChalkServer? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (camera != null) return START_NOT_STICKY
        try {
            startInForeground()
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            stopSelf(); return START_NOT_STICKY
        }
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chalk:service").apply { acquire() }
        val cam = Camera2Source(this, Prefs.lockConfig(this)) { Log.w(TAG, "camera lost"); stopSelf() }
        camera = cam
        val diag = intent?.getBooleanExtra("diag", false) == true || Prefs.flag(this, "diag")
        thread(name = "chalk-init") {
            try {
                cam.start()
                AppState.serviceUp = true
                check(org.opencv.android.OpenCVLoader.initLocal()) { "OpenCV native load failed" }
                server = startServer(
                    camera = cam, scanner = chalk.core.ChalkScanner(), probe = deviceProbe(this),
                    dataDir = filesDir, token = Prefs.token(this), port = PORT, calibrator = CoreCalibrator(),
                )
                Log.i(TAG, "server up on $PORT")
                if (diag) Diagnostics.run(applicationContext) // Phase 0 only, after the camera is up
            } catch (e: Exception) {
                Log.e(TAG, "camera start failed", e)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        val b = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("chalk", "Chalk", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "chalk")
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = b.setContentTitle("Chalk").setContentText(serverUrl()).setSmallIcon(android.R.drawable.ic_menu_camera).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) else startForeground(1, n)
    }

    override fun onDestroy() {
        AppState.serviceUp = false
        server?.stop(); server = null
        camera?.close(); camera = null
        wake?.release(); wake = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Chalk"
        fun start(c: Context) {
            val i = Intent(c, CameraService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
    }
}
