# CircleToSearch (Android 13+)

A lightweight, low-latency (~150–200ms) **Circle to Search** implementation for Android 13+ using Android's `VoiceInteractionService` (Digital Assistant API).

## How it works
- **Trigger:** Long-press power button (mapped to Digital Assistant in Android Settings).
- **Capture:** Receives the screen `Bitmap` directly in RAM via `VoiceInteractionSession.onHandleScreenshot()` — nothing is ever saved to your Gallery.
- **Select & Search:** Draw a circle over anything on screen; on finger lift, the cropped region is sent to Google Lens via a private `cacheDir` `FileProvider` URI and the overlay immediately dismisses.
