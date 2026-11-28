package app.chalk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * On boot, bring the activity up (it starts the service). A camera foreground service cannot be started
 * directly from BOOT_COMPLETED on Android 14+, so the service is started from the activity instead.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        runCatching { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w("Chalk", "boot: activity start blocked: $it") }
    }
}
