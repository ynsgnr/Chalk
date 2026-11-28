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
import kotlin.concurrent.thread

/** Foreground service (type camera): owns the camera, diagnostics and (once merged) the HTTP server. */
class CameraService : Service() {
    private var camera: Camera2Source? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (camera != null) return START_STICKY
        startInForeground()
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chalk:service").apply { acquire() }
        camera = Camera2Source(this, Prefs.lockConfig(this))
        thread(name = "chalk-init") {
            Diagnostics.run(applicationContext)
            try {
                camera!!.start()
                AppState.serviceUp = true
                // TODO(wire on merge of :server): call the server entry point here, e.g.
                //   startServer(port = PORT, token = Prefs.token(this), camera = camera!!, scanner = <core Scanner>,
                //               device = deviceProbe(this), dataDir = filesDir)
                // and update AppState.lastScan / AppState.calibration from its status.
            } catch (e: Exception) {
                Log.e(TAG, "camera start failed", e)
            }
        }
        return START_STICKY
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
        camera?.close(); camera = null
        wake?.release()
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
