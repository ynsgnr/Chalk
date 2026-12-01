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

## Phase 2 (lens calibration, on the Mi 6)
- 38 ChArUco frames taken through POST /calib/frame (all accepted, 53-54 corners each; frames with < 20 corners are rejected).
- First fit: RMS 0.78 px > 0.7 limit. The server answered 500 (core fault not mapped): fixed, now 422.
- Solver now drops the worst-fitting eighth and refits (never below 20 frames) and fixes K3. On the phone: RMS 0.661 px, 27 frames used.
- calib.json holds matrix, distortion (k1 k2 p1 p2), rms, frames and the capture settings; a scan whose settings differ is rejected ("Focus changed since calibration").

## Edge compensation (dark outlines read small, holes read big)
- Five ground wood-bit shanks (caliper 3.893 / 4.963 / 5.933 / 7.860 / 9.897 mm, three readings each within 0.01), tablet layout, height d/2: scan - caliper = -0.10 / -0.24 / -0.28 / -0.28 / -0.22 mm, mean -0.224, no clear size trend (not a scale error).
- Offset sweep on the same photos (mm per edge -> mean error): 0.00 -> -0.224, 0.05 -> -0.125, 0.08 -> -0.065, 0.10 -> -0.025, 0.12 -> +0.014. Held out: M3/M6 nut flats (caliper 5.37 / 9.85, standard thickness applied) -0.21/-0.18 raw -> -0.006/+0.018 at 0.10.
- Default 0.10 mm per edge (`/settings/edge`, Setup > Edge compensation). Consistent with the screen self-check (dark -0.2, bright +0.13 to +0.2 in diameter).
- Not explained by it: the riser frame's outer width (+0.26) and one early washer scan (-0.04). Threaded nut bores read +0.3 to +0.5 on top (glare off shiny threads): not a fair hole reference.
