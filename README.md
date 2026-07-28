# Solitare Bot — Solitaire Cash Automation

Native Android bot that plays **Solitaire Cash** on a real device (Accessibility + CV + gestures).  
In-app Klondike demo remains available.

## Architecture

```
controller/   BotSetupActivity, BotAccessibilityService, OverlayService, BotSession
capture/      MediaProjection ScreenCaptureService (+ a11y screenshot fallback)
vision/       BoardDetector, CashVisionEngine, TemplateBank, VictoryDetector
bridge/       RecognizedBoard → BoardMapper → BoardState
automation/   GestureExecutor + HumanTiming
solver/       KlondikeSolver (reveal-first)
```

## Loop

```
frame → board-ready? → recognize cards → BoardState
  → KlondikeSolver.getNextMove()
  → dispatchGesture (tap/drag)
  → wait → re-capture → verify / re-sync / retry≤2
  → win → Submit tap → STOP (no new game)
```

## Docs

- [Installation Guide](docs/INSTALL.md)
- [Configuration Guide](docs/CONFIGURATION.md)
- Templates: `app/src/main/assets/card_templates/` (52 faces + BACK) · Submit: `ui_templates/submit.png`

## Build

```bash
./gradlew :app:assembleDebug
./gradlew test
```

minSdk 24 · targetSdk 35 · OpenCV 4.9 · Kotlin
