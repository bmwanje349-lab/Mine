# Mine Player

A local Android music player built around the original **Acoustic Elevation & Spatial Air** C++ engine in `AcousticElevation (1).h`.

## Engine preservation

- The root `AcousticElevation (1).h` is the original engine source and is not edited by the app integration.
- JNI includes that header directly; DSP math is not copied, rewritten or replaced.
- The single listener control is **Spatial Air (0–100%)**.
- The engine's sample rate is configured from the decoder's actual PCM sample rate.
- The app enables the engine's built-in automatic loudness matching and optional soft peak guard.

## Player features

- Local music discovery through Android MediaStore.
- Search by song title, artist or album.
- Full-library playback queue with previous/next, shuffle and repeat off/all/one.
- Background playback through Media3 `MediaSessionService`, including system media notification and headset controls.
- Playback progress and seeking.
- Spatial Air DSP in the PCM path, supporting stereo PCM16 and float PCM input.
- Android 8.0+ (API 26+); arm64-v8a, armeabi-v7a and x86_64.

## Build

Use JDK 17, Gradle 8.9, Android SDK 35, NDK 27.2.12479018 and CMake 3.22.1:

```sh
gradle --no-daemon :app:assembleDebug
```

GitHub Actions builds `app/build/outputs/apk/debug/app-debug.apk` on pushes to `android-player` and uploads it as `mine-player-debug-apk`.

## Not included in this first player build

- Persistent user-created playlists and editable queue management.
- In-app album-art rendering (artwork URI is attached to media metadata for system surfaces where available).
- Lyrics display, tag editing, folder browsing and sorting options.
- A full equalizer or additional DSP controls; the original Spatial Air engine remains the sole effect exposed here.
- Signed release APK / Play Store signing configuration.
