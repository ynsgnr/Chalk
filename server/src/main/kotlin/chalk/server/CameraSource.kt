package chalk.server

import chalk.core.CaptureSettings
import chalk.core.Shot

/** Real (Camera2) on the phone, fake on the PC for tests. */
interface CameraSource {
    val settings: CaptureSettings
    suspend fun capture(): Shot
    /** Latest low-res preview JPEG, or null if none yet. */
    fun preview(): ByteArray?
}

/** Device facts shown on the status page; the Android app fills it in, the PC fake returns fixed values. */
data class DeviceInfo(val batteryPct: Int, val tempC: Double, val url: String)
fun interface DeviceProbe { fun read(): DeviceInfo }
