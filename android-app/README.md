# PlayON Native Android

PlayON Android 2.0 is a native Android application. It does not load the PlayON website and does not use WebView.

## Native stack
- Android Activity and native Android Views for the app UI.
- AndroidX Media3 ExoPlayer for playback.
- Media3 HLS and DASH modules for live streams.
- Native PlayerView controls and fit-to-screen video rendering.
- PlaylistRepository downloads and parses the Active-PlayON M3U playlist.
- Ordered source URLs are retained per channel; ExoPlayer advances to the next URL when a source errors.
- Channel list supports search and touch / D-pad selection.

## Playlist
Default playlist:
https://raw.githubusercontent.com/Avijeet72/my-playlist/main/Active-PlayON.m3u

## Build
Open this directory in Android Studio or run:

```bash
gradle assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`


## Fast connect and adaptive source intelligence

The native player uses a local playback history keyed by a SHA-256 hash of each stream URL.
History is scoped to the device model and current network transport (Wi-Fi, cellular, Ethernet,
or other) and is never uploaded by the app.

For each source, PlayON records:
- Startup attempts and first-frame successes.
- First-frame time samples and average.
- Startup failures, stall count, and total stall duration.
- A temporary exponential cooldown after repeated failures.

Source selection keeps the playlist's STRONG → MEDIUM → SLOW → WEAK tiers and the
AynaOTT-before-Akash provider preference, while using cooldown and observed performance
to choose between available candidates. If every candidate is cooling down, PlayON still
tries the one whose cooldown expires first.

The Stream Monitor shows the current source's history and the active device/network profile.
Fast-start tuning uses a short connection timeout, a small initial buffer, a 480p startup cap,
and quick fallback. Quality can rise after playback remains stable.
