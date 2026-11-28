# Chalk Outline UI

Mocks: `mock/index.html` (phone, 360 px), `mock/desktop.html` (rail + canvas + inspector). They are the visual spec. Fonts differ from the first mock: see below.
Principles: quiet by default, one green chip when all is well, details only on fault or when opened, colour = state, never colour alone (icon + text), alerts say what is wrong and what to do.

## Tokens (in `web/tokens.css`, nothing else holds colour)
| Token | Role |
|---|---|
| `--bg --panel --line` | neutral surfaces, borders |
| `--chalk --dim` | text, outline strokes |
| `--accent` | interactive controls only (white fill) |
| `--measure` (chalk yellow) | measurement values and dimension arrows only |
| `--ok --caution --warn` | status only, always with ✓ ▲ ■ and text |

## Fonts (vendored, OFL, `web/vendor/fonts/` + their OFL.txt)
Patrick Hand: the "Chalk" wordmark only. Atkinson Hyperlegible: all other text and buttons. Atkinson Hyperlegible Mono: numbers (`font-variant-numeric: tabular-nums`).

## Responsive
< 800 px: phone layout (bottom nav, 48+ px targets). >= 800 px: left rail (nav + recent scans), centre canvas, right inspector on Result only.

## Relevance (every element needs a row)
| Element | Show when | Hide when | Level |
|---|---|---|---|
| Status chip | always | never | L1 |
| Chalk it! | always (disabled + reason when faulted) | never | L1 |
| Live preview | Scan | other pages | L1 |
| Alert (what, where, since, action) | fault exists | cleared | L1 |
| Outline, dimension arrows | Result | no scan | L2 |
| Chalk toggle, Measure (2 clicks), Reset view | Result | elsewhere | L2 |
| Downloads DXF SVG JSON PNG | Result | scan failed | L2 |
| History list / "Nothing chalked yet" | History (+ rail on desktop) | never | L2 |
| URL, token/QR, battery, temp, last scan | Setup opened, or battery/temp out of range | collapsed when fine | L3 |
| Calibrate (n/20) | calibration missing/stale | calibration ok | L3 |

Copy: button "Chalk it!", progress "Chalking...", empty history "Nothing chalked yet". No animation loops; honour prefers-reduced-motion.
