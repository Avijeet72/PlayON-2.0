# PlayON Android

Native Android application for PlayON 2.0. This project is isolated under `android-app/`; it does not modify the existing web player.

## Targets
- Android phones and tablets
- Android TV / Google TV (Leanback launcher and D-pad navigation)
- Native playback with AndroidX Media3 ExoPlayer
- PlayON's dark navy, teal and blue visual identity

## Build
Open this `android-app` directory in Android Studio, or run:

```bash
gradle assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`

## Playlist
The initial default playlist URL mirrors the current PlayON main playlist source. Users can also paste another M3U/M3U8 URL in the app. Only use streams and playlists that you are authorized to access.

## Scope
This is the first native foundation. The web application's HTML, CSS, JavaScript, Cloudflare Worker and proxy are not modified by this project.
