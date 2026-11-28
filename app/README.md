# Chalk Android app

Package `app.chalk`, Kotlin, minSdk 24, arm64-v8a only. HOME activity (`MainActivity`) shows a dark status page and starts
`CameraService` (foreground, type camera), which owns `Camera2Source` (a `chalk.server.CameraSource`).

## targetSdk 35
LineageOS 22.2 is Android 15 (API 35), so the app targets what it runs on. Consequences:
- Camera foreground service: needs `FOREGROUND_SERVICE_CAMERA` and the runtime CAMERA grant before `startForeground`, else a
  SecurityException. Android 14+ also forbids starting a camera FGS from BOOT_COMPLETED, so there is no boot receiver: as HOME,
  the activity is launched by the system at boot and starts the service.
- Edge-to-edge is enforced: the root view applies window insets as padding.
- Android 13+: POST_NOTIFICATIONS is requested with CAMERA (the FGS notification).
- Cleartext HTTP is allowed (LAN server).

## Tuning (SharedPreferences `chalk`, via `run-as`)
`distance_m` (0.35), `exposure_ms` (10), `iso` (200), `tele` (false), `kiosk` (false), `diag` (false).
Diagnostics (Phase 0) run only with `--ez diag true` on the service intent or pref `diag`, after the camera is up. Log tag `Chalk`.

## Commands for the orchestrator (Mi 6 only)
```
./gradlew :app:assembleDebug
adb -s <MI6_SERIAL> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <MI6_SERIAL> shell pm grant app.chalk android.permission.CAMERA
adb -s <MI6_SERIAL> shell cmd package set-home-activity app.chalk/.MainActivity
adb -s <MI6_SERIAL> shell dumpsys deviceidle whitelist +app.chalk
adb -s <MI6_SERIAL> shell dpm set-device-owner app.chalk/<AdminReceiver>   # attempt; fails unless no accounts; app has no admin receiver yet, so expect failure
adb -s <MI6_SERIAL> shell am start-foreground-service -n app.chalk/.CameraService --ez diag true
adb -s <MI6_SERIAL> logcat -s Chalk
```
Optional ArUco probe image: `adb push diag.jpg /data/local/tmp/ && run-as app.chalk cp /data/local/tmp/diag.jpg files/diag.jpg`.

## Verified vs unverified
Verified: `:app:assembleDebug` builds (see PR); JVM unit tests for pure logic (focus clamp, NV21 packing, meta.json).
Unverified (never run on a device): everything Camera2 (session combo, manual lock, tele physical id, 12 MP JPEG size, preview),
foreground service start, HOME behaviour, OpenCV load on device, ArUco/warp timings, lock-task, battery prompt, QR (not implemented),
`startServer` wiring (TODO in CameraService).
