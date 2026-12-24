# PlayON Android

Android application wrapper for the live PlayON 2.0 website.

## Interface and playback
- Loads the same live website used by desktop and mobile browsers: https://playon-2-0.pages.dev/
- Uses the website's own responsive layout, channel grid, playlist manager, favourites, settings, Stream Monitor and PlayON Remote.
- Keeps the website's HLS, MPEG-TS and DASH playback logic in one shared codebase.
- Supports Android WebView media playback and JavaScript storage for saved preferences and playlists.

## Fullscreen and landscape
- The website player fullscreen control is handled by Android WebChromeClient.
- Entering fullscreen switches the app to landscape and hides system bars.
- Exiting fullscreen restores the normal app orientation and system bars.
- Device rotation remains enabled outside fullscreen.

## Build
Open this directory in Android Studio or run:

```bash
gradle assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`

The app requires an internet connection because it loads the live PlayON website and its stream sources.
