# CircleLens

[![Download APK](https://img.shields.io/badge/Download-CircleLens%20APK-1A73E8?style=for-the-badge&logo=android&logoColor=white)](https://github.com/mrduhlol/CircleLens/releases/latest)

A lightweight, low-latency (~150–200ms) **Circle to Search** app for Android 13+ powered by Android's `VoiceInteractionService` (Digital Assistant API).

## Features
- **Instant trigger:** Long-press the power button (mapped to Digital Assistant in Android Settings).
- **Zero gallery clutter:** Full-screen screenshot stays strictly in RAM (`onHandleScreenshot`). Only the cropped region is written to a single temporary file in the app's private `cacheDir` (invisible to Gallery/Photos) and deleted/overwritten automatically.
- **Fast native overlay:** Lightweight Kotlin `Canvas` view—draw a circle around anything on screen, lift your finger, and it immediately opens Google Lens and dismisses itself.

## Setup on Android 13+
1. Build and install the APK (`./gradlew assembleDebug`).
2. Open **CircleLens** and tap **Set as Digital Assistant** → choose **CircleLens**.
3. In Android Settings → **System → Gestures → Press & hold power button**, select **Digital assistant**.
4. Long-press the power button on any screen, circle what you want to search, and lift your finger.
