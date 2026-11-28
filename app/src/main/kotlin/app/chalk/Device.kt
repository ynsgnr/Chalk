package app.chalk

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import chalk.server.DeviceInfo
import chalk.server.DeviceProbe
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

const val PORT = 8080

/** Token lives in app-private prefs only; never logged. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("chalk", Context.MODE_PRIVATE)

    @Synchronized fun token(c: Context): String = sp(c).getString("token", null) ?: run {
        val b = ByteArray(12).also { SecureRandom().nextBytes(it) }
        b.joinToString("") { "%02x".format(it) }.also { sp(c).edit().putString("token", it).apply() }
    }

    fun flag(c: Context, key: String, def: Boolean = false) = sp(c).getBoolean(key, def)
    fun setFlag(c: Context, key: String, v: Boolean) = sp(c).edit().putBoolean(key, v).apply()

    /** Optional tuning (adb shell run-as app.chalk ...): keys distance_m, exposure_ms, iso, tele. */
    fun lockConfig(c: Context): Camera2Source.LockConfig {
        val s = sp(c); val d = Camera2Source.LockConfig()
        return Camera2Source.LockConfig(
            distanceM = s.getFloat("distance_m", d.distanceM), exposureMs = s.getFloat("exposure_ms", d.exposureMs.toFloat()).toDouble(),
            iso = s.getInt("iso", d.iso), tele = s.getBoolean("tele", d.tele),
        )
    }
}

/** State the server wiring updates and the status page reads. */
object AppState {
    @Volatile var lastScan: String = "none"
    @Volatile var calibration: String = "unknown"
    @Volatile var serviceUp: Boolean = false
}

fun localIp(): String? = runCatching {
    val ifs = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
    fun v4(l: List<NetworkInterface>) = l.flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress
    v4(ifs.filter { it.name == "wlan0" }) ?: v4(ifs)
}.getOrNull()

fun serverUrl() = "http://${localIp() ?: "<no-wifi>"}:$PORT"

fun deviceProbe(c: Context) = DeviceProbe {
    val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    DeviceInfo(
        batteryPct = if (level < 0) -1 else level * 100 / scale,
        tempC = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0,
        url = serverUrl(),
    )
}
