# HTTP API (Ktor CIO, 0.0.0.0, token auth)

Auth: `Authorization: Bearer <token>` or `?token=<token>` (the UI stores it from the QR/URL once, then uses a cookie). 401 otherwise.
Errors are JSON `{ "code": "marker_missing", "message": "Marker 46 (bottom-right) not found", "action": "move the sheet or the light" }` with HTTP 422 (gate) / 409 (busy) / 404.

| Method + path | Returns |
|---|---|
| `GET /status` | `{ chip: "ok"\|"caution"\|"warn", faults: [Fault], calibration: {state:"ok"\|"missing"\|"stale", rms, frames, ageS}, markersSeen: [44,45,46,47], settingsLocked: bool, lastScan: {id,timeMs}\|null, device: {batteryPct,tempC,url}, updatedMs }` |
| `GET /capture.jpg` | one locked full-res JPEG (also writes meta.json); `X-Chalk-Meta` header = meta json |
| `GET /preview.mjpg` | multipart MJPEG, low-res |
| `POST /calib/frame` | adds a frame: `{accepted: bool, corners: n, total: n, reason?}` (reject < 20 corners) |
| `POST /calib/solve` | writes calib.json `{matrix, distortion, rms, frames, settings}`; 422 if rms > 0.7 px or < 20 frames |
| `POST /scan` | runs capture + scan; `{id}` on success, Fault (422) on gate failure (no DXF) |
| `GET /scans` | `[{id, timeMs, widthMm, heightMm, holes, residualMm}]` newest first |
| `GET /scans/{id}/{shape.dxf\|shape.svg\|measurements.json\|overlay.png\|rectified.png\|raw.jpg\|meta.json}` | the file |
| `DELETE /scans/{id}` | 204 |

Gates for `/scan`: all 4 markers (44 TL, 45 TR, 46 BR, 47 BL), marker residual <= 0.30 mm, capture settings == calibration settings.
Gate messages (exact wording style): "Marker 46 (bottom-right) not found" / "move the sheet or the light"; "Residual 0.41 mm > 0.30 limit" / "flatten the sheet, check the light"; "Focus changed since calibration" / "recalibrate".
Static UI is served at `/` (index = Scan) from `web/`; pages: `/` Scan, `/result.html?id=`, `/history.html`, `/setup.html`.
Scan files: DXF in mm, origin top-left of sheet, LWPOLYLINE/CIRCLE/ARC. `measurements.json`: `{id, sheetMm:[210,297], pxPerMm:10, outline:{widthMm,heightMm,areaMm2}, holes:[{cxMm,cyMm,dMm}], residualMm}`.

## Decisions made in review
- DXF: units mm, origin at the sheet's top-left, **y points up** (y' = -y), so CAD shows the part upright. SVG and measurements.json stay y-down, sheet-mm viewBox 0 0 210 297.
- Gate order: resolution (different image size than calibration), markers, residual, settings.
- Extra fault codes: `part_missing` ("No part found on the sheet" / "place the part inside the markers"), `part_touches_border` ("Part touches the edge of the usable area" / "move the part inside the markers"), `camera_unavailable` ("Camera not responding" / "check the phone: reopen the Chalk app"), `calib_unavailable`.
- Residual faults clear after 30 s and do not block the button; marker, settings and calibration faults do.
- Arcs: outline arcs are not emitted yet (polylines + CIRCLE for round holes).
- Calibration UI support: `DELETE /calib/frames` (204) discards collected frames; `/status` `calibration` has `pending` (frames waiting for a solve) and `cameraId`; `GET /status?board=1` makes the server count ChArUco corners on the preview for the next 5 s (`boardCorners`), also done automatically while there is no valid calibration.
- Part height: `POST /scan?height=<mm>` (0 to 100, default 0) is the height of the part's plane above the marker sheet (a part on a tablet or other raised surface). The scanner finds the camera position from the marker corners (solvePnP) and rescales outline, holes, DXF, SVG and measurements about the camera's nadir by (H - h) / H, where H is the camera height above the sheet. overlay.png and rectified.png stay as the camera saw them. `measurements.json` then also has `partHeightMm` and `cameraHeightMm`; `meta.json` has `partHeightMm`. A height not below the camera gives the fault `part_height_invalid`. The Scan page has a "Part height above the sheet" field remembered in the browser.
- Backlit: `POST /scan?backlit=1` (combine with `height`): the part lies on a lit screen. The working area is the biggest bright region on the sheet (shrunk 4 mm); the part is the dark shape on it and holes are bright. Fault `backlight_missing` if no lit screen is found. A round contour (RMS <= 0.06 mm, no point > 0.15 mm from its fitted circle) is reported as a circle; non-round holes must be >= 8 mm2.
- Tablet pattern: `GET /tablet.html` draws markers 44 (TL), 45 (TR), 46 (BR), 47 (BL) on the tablet's physical pixel grid and posts `POST /layout` `{name:"tablet", canvasPx:[w,h], dpr, cellPx, markersPx:{id:[[x,y] x4, TL TR BR BL]}}` (pixel-edge coordinates). `GET /layout` returns it (404 if none), `DELETE /layout` removes it; `/status` has `layout: {name, canvasPx}` or null. `?info=1` shows a readout, `?test=1` draws 1-pixel stripe strips to check the 1:1 mapping by eye.
- Tablet layout in scans: `POST /scan?layout=tablet` uses the markers the tablet page reported (screen px) and the screen's `mmPerPx` (stored by `PUT /layout/scale {"mmPerPx":0.1019}` or by the card calibration); it implies `backlit`. Faults `layout_missing` and `scale_missing`. `/status` `layout` is `{name, canvasPx, mmPerPx|null}`; scans record `layout` in `meta.json`.
- Screen scale from a card: `POST /layout/scale/card` takes 3 shots of an ID-1 bank card lying on the tablet screen, measures its length and width between the straight edges in screen pixels (the rounded corners are skipped), averages, and solves scale and edge bias together (measured = scale * true + bias). Stores `{mmPerPx, edgeBiasMm, source:"card"}`; returns them with `lengthPx, widthPx, spreadPx`. Faults: `layout_missing`, `card_missing`, `card_not_clear` (a hand or a bent card), `not_a_card`, `card_inconsistent`. A failed attempt leaves the stored scale untouched.
- Tablet remote: `GET /tablet/mode` (polled by the tablet page about every 1.2 s, which also marks it connected) returns `{mode:"markers"|"board"}`; `PUT /tablet/mode {"mode":...}` sets it. `/status` has `tablet: {mode, connected}` (connected = the page asked within 5 s). Setup has buttons for both; starting the lens-calibration frames switches a connected tablet to the board, a successful solve switches it back. A page opened with `?board=1` or `?markers=1` ignores the phone's choice.
- Known-shape self-check: tablet mode `shapes` (`PUT /tablet/mode`) draws dark discs (40, 70, 100 px) and bright holes (20, 50, 100 px in a 300 px dark patch) at exact pixel sizes and reports them in the layout (`shapes`). `POST /layout/selfcheck` takes 3 shots, measures each with the part pipeline and returns `rows: [{kind, drawnPx, drawnMm, measuredMm, diffMm, spreadMm}]`. Faults: `shapes_missing`, `scale_missing`. `/status` `layout.shapes` is true while the shapes are showing.
- Edge compensation: `GET/PUT /settings/edge {"mm":0.10}` (0 to 0.5, default 0.10) is applied to every scan: each boundary moves this far toward the bright side (dark outlines grow, bright holes shrink by 2 x mm in diameter). Fitted on five ground drill-bit shanks (scan - caliper = -0.23 mm of width, no size trend); `measurements.json` has `edgeOffsetMm`; `/status` has `edgeOffsetMm`. The known-shape self-check stays raw.
