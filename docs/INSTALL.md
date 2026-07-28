# Installation Guide — Solitare Bot (Solitaire Cash)

## Requirements

- Android 8.0+ (API 26), preferably API 30+ for Accessibility screenshots
- Solitaire Cash installed separately
- This APK: Solitare Bot

## Install

1. Build: Android Studio → **Build → Build APK(s)** or `./gradlew :app:assembleDebug`
2. APK path: `app/build/outputs/apk/debug/app-debug.apk`
3. Install on device (enable Unknown sources if needed)

## First-run permissions

1. Open **Solitare Bot**
2. **Enable Accessibility** → find **Solitare Bot Gestures** → turn ON
3. **Grant overlay** (Display over other apps)
4. **Request screen capture** → Allow (MediaProjection)
5. Templates load from APK assets automatically (52 faces + BACK + submit). Optional: replace with device crops for max accuracy — see Configuration Guide.
6. Tap **Show floating controls**
7. Open **Solitaire Cash** → start a game manually → wait until cards are dealt
8. Tap floating **Start**

## Stop

- Floating **Stop**, or disable Accessibility / force-stop the bot app
- On win: bot taps **Submit** (if detected) and **stops** — it does **not** start a new game

## Notes

- You must start each Solitaire Cash game yourself
- Layout calibrated for typical portrait Cash UI — adjust insets if needed (Configuration Guide)
