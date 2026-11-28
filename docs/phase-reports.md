# Phase reports (Mi 6, LineageOS 22.2, Android 15, arm64)

## Phase 0
- Builds with Gradle 8.14.3 wrapper, AGP 8.13.2, Kotlin 2.1.21; APK is arm64-v8a only (27 MB); installed over Wi-Fi ADB.
- Camera: HARDWARE_LEVEL_3. Rear main cam id 0 (f=3.82 mm, sensor 5.07x3.81 mm, min focus 11.1 diopters = 9 cm, OIS modes 0/1). No physical camera IDs: the 2x tele is its own id 2 (f=6.06 mm, sensor 4.73x3.51 mm, min focus 2.0 diopters = 50 cm).
- Full-res JPEG 4032x3016 (landscape as reported by the sensor).
- OpenCV Java and native 4.14.0 load OK. 12 MP warpPerspective to 2100x2970: 66 ms, peak native heap 62 MB.
- Marker check: the phone's detector sees 44-47 on a real sheet; the Python oracle rectifies the full-res photo with marker residual mean 0.195 mm, max 0.471 mm before lens calibration (limit 0.30, expected to drop after Phase 2).
- Found on device: OpenCV natives must be loaded (`OpenCVLoader.initLocal()`) before core code runs.

## Phase 1
- GET /capture.jpg x10: all 200, identical settings in meta.json (4032x3016, ISO 200, 10 ms, focus 2.857 diopters, OIS off, WB daylight).
- Home key: Chalk stays the resumed activity (set-home-activity applied).
- Reboot with no touch: server was back after 339 s (down to up), over the 2 min target; a second run was inconclusive. Not proven. Skipped by the user's decision.
- 1 h idle log: see the log file in the PR that adds it (battery 74 % -> 62 % over the first 30 min, 31-34 C).
- `adb root` works but drops the Wi-Fi ADB connection; Wireless debugging also switches off at every reboot.
- dpm set-device-owner: reported "already an admin"; lock-task pinning not verified.
