# Mine Player

Android local-music player built around the original Acoustic Elevation & Spatial Air DSP engine.

## Engine preservation
The original root file `AcousticElevation (1).h` remains unchanged. The Android JNI bridge includes that file directly; it does not fork or reimplement the DSP.

## Current app layer
- Local MediaStore music library and playback controls.
- Native C++ DSP processing through Media3's PCM audio processor path.
- One Spatial Air control (0–100%).
- Dark Material 3 interface.
- Android 8.0+; arm64-v8a, armeabi-v7a and x86_64 builds.

## Build
Run `gradle assembleDebug` with JDK 17, Android SDK 35, NDK 27.2.12479018 and CMake 3.22.1.

GitHub Actions builds a debug APK on pushes to `android-player` and uploads it as `mine-player-debug-apk`.

## Remaining production work
This first shell currently plays while its Activity is alive. A persistent MediaSessionService, queue persistence, playlists, search, artwork presentation, seek/progress UI, robust decoder-format coverage, automated DSP tests and release signing remain. The native engine processes stereo float PCM; encoded passthrough is not processed.
