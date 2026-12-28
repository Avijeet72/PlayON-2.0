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
