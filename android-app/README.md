# PlayON Android

Android application for the PlayON 2.0 interface.

## Interface and playback
- Loads the same PlayON 2.0 website used by desktop and mobile browsers: https://playon-2-0.pages.dev/
- Keeps the website's responsive layout, channel grid, playlist manager, favourites, settings, Stream Monitor and PlayON Remote.
- Android playback is being migrated from WebView media playback to a native AndroidX Media3 / ExoPlayer engine.
- The WebView remains responsible for the existing PlayON interface and channel/playlist logic.
- The native engine uses Media3 HLS and DASH modules with an OkHttp data source. The current bridge is an initial implementation and must be verified on physical devices before being treated as production-ready.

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
