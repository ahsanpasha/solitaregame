# Configuration Guide

## Speed

Floating control cycles: **Slow → Normal → Fast → Turbo**  
Affects gesture duration and delays via `HumanTiming` multipliers.

### Drag reliability (gesture layer)

| Setting | Value |
|---------|-------|
| Press-and-hold before drag | **300–500 ms** (floor ~280 ms even on Turbo) |
| Pickup point | Card **center ±5 px** |
| Drag duration | **≥600–900 ms**, scales with distance |
| Pre-drop pause | **~120 ms** at destination before lift |
| Post-drop verify wait | **400–600 ms** then re-capture |
| Retries | Up to **4** (longer hold / slower drag each time) |
| Final fallback | Tap source → tap destination |
| Debug overlay | Green **START**, yellow **path**, red **END** |

Drop targets: foundation = pile center; empty tableau = slot center; occupied tableau = upper third of top card.  
Coordinates keep float precision via `ScreenCoordinateMapper.toScreenF`.


## Board layout (Solitaire Cash)

File: `BoardLayoutProfile.solitaireCash()`

| Field | Default | Meaning |
|-------|---------|---------|
| `topInsetFraction` | 0.112 | Crop score/timer HUD |
| `bottomInsetFraction` | 0.055 | Crop bottom chrome |
| `sideInsetFraction` | 0.026 | Left/right padding |
| `gapXFraction` | 0.011 | Column gap |
| `cardAspect` | 1.34 | Card height / width |
| `faceOffsetFractionOfCardH` | 0.20 | Tableau peek spacing |
| `tableauGapFractionOfCardH` | 0.58 | Gap under foundation row (also tries 0.95 / 1.45) |

Board lock scans **widely** below the foundation row (up to ~3× card height) and
picks the **topmost** strong 7-column band so mid-stack edges do not win.
Depth is derived from contiguous card height (`peeks + full card`), not by
stepping `faceOffset` inside a single face (that inflated columns to 6–11).

Tune after capturing a Cash screenshot if columns misalign.

## Card templates

1. Preferred: `app/src/main/assets/card_templates/` (`AH.png`…`KS.png`, `BACK.png`) — 210×300 Cash-style faces
2. Runtime: `filesDir/card_templates/` (generated synthetics or your device crops)

Matching (`TemplateBank`): fused full-card + corner ROI + red/black suit filter.

OpenCV thresholds:

- Face (bundled / asset templates): ≥ **0.42** combined confidence
- Face (synthetic bootstrap): ≥ **0.34**
- Near-miss with strong margin: ≥ **0.28** face + margin ≥ **0.06**
- Back: ≥ **0.45**
- Minimum margin between best/second-best face match: **0.04**

Layout (1080×2400 Cash measured): topInset **0.246**, sideInset ~**0**, cardW ~**148**, tableau tops ~**Y=955**.

Target after replacing with device-cropped Cash art: **≥95%** face-up accuracy.

### Gesture targets

| Target | Hit point |
|--------|-----------|
| Pickup (single) | Upper-middle of source card (~42% down) |
| Pickup (multi-stack) | Bottom card of moving run (~38% down) |
| Foundation drop | Pile center |
| Empty tableau drop | Empty-slot center |
| Occupied tableau drop | Upper third of destination top card (~32% down) |

Coordinates keep sub-pixel precision via `ScreenCoordinateMapper.toScreenF`.

## Submit button template

Bundled: `app/src/main/assets/ui_templates/submit.png`  
Detection order: template → ML Kit OCR → color heuristic.  
Replace with a crop from your Cash victory screen for best results.

## Auto-calibration

Board layout is auto-detected via OpenCV edge/contour analysis when confidence ≥ 0.50.
If auto-cal fails, fixed ratios from `BoardLayoutProfile.solitaireCash()` are used.

## Session logs

Bot writes to `filesDir/bot_logs.txt` — moves, confidence, failures, calibration.

## Solitaire Cash version note

Tested against typical portrait Klondike layout (foundations left, stock/waste right, 7 tableau).  
If Cash updates UI chrome (ads, banners), update `topInsetFraction` / `bottomInsetFraction` and re-crop templates.

## Demo game

Setup screen → **Open in-app demo game** — optional Klondike with in-app auto-play (no Accessibility needed for that path).
