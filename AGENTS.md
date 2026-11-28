# Chalk: rules for every agent

Android home/launcher app (Xiaomi Mi 6, LineageOS 22.2) that photographs a flat part on an A4 marker sheet,
rectifies to 10 px/mm, extracts the outline and serves DXF/SVG/JSON/PNG + a web UI over Wi-Fi. mm everywhere.
Read `API.md` (HTTP contract), `DESIGN.md` (UI), `core/.../Types.kt` and `server/.../CameraSource.kt` (shared types) first.

## Layout and ownership (one worker per row; do not edit other rows)
| Path | Owner | What |
|---|---|---|
| `core/` | vision | JVM-only Kotlin: markers, undistort, homography, segment, contours, DXF/SVG/JSON, calib solve. Implements `Scanner`. |
| `server/` (src/main) + `server/src/main/resources/web/` + `e2e/` | web | Ktor CIO routes per API.md, static UI, fake camera, Playwright tests |
| `app/` | android | Android app: manifest, MainActivity (HOME), FGS camera service, Camera2 `CameraSource`, wiring |
| `ref/` | nobody | Python oracle and sheet params. Read-only. |
| `AGENTS.md API.md DESIGN.md Types.kt CameraSource.kt settings.gradle.kts` | orchestrator | Contract. Propose changes in your report, do not edit. |

## Rules
- Keep code small and plain: no speculative abstractions, no extra libraries, short files. Kotlin only (Android + JVM). minSdk 24, arm64-v8a.
- OpenCV: Android uses `org.opencv:opencv` (Maven Central, latest 4.x = 4.14.0). The PC/JVM `core` tests may use `org.openpnp:opencv` for natives (same API); say so in the PR.
- Output must match the Python oracle `ref/rectify_sheet.py` within 0.05 mm (marker corner positions after rectification).
- Never hardcode image size: read it from the camera/JPEG.
- UI: Pico CSS, htmx, Alpine.js, Panzoom, inline SVG, all vendored under `web/vendor/`, no CDN, no build step. One CSS file < ~300 lines, one small JS file per page.
- Fonts (OFL, vendored): **Patrick Hand only for the "Chalk" wordmark**; everything else **Atkinson Hyperlegible** (dyslexia-friendly, readable on screens); numbers use **Atkinson Hyperlegible Mono** with tabular figures.
- Colour = state only (see DESIGN.md). No raw hex outside `tokens.css`.
- Tests: JUnit/kotlin.test for core and server. UI tests: Playwright against the JVM-hosted server with a fake camera, DOM/text assertions only (status chip state, alert text, link targets). No screenshot iteration.
- Log to logcat on Android (tag `Chalk`). Never print or write secrets (token only in memory/prefs, never in git).
- Hardware: the only approved device is the Mi 6. A Pixel 10 Pro may show in `adb devices`: never install on it. Workers do not use any device; the orchestrator does.
- Commits: small, imperative; end each with `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. PR bodies end with `🤖 Generated with [Claude Code](https://claude.com/claude-code)`.
- Report (<= 15 lines): what exists, test results, what you could not run, wiring needed on merge.
