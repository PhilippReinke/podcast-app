# Podcasts

A native Android podcast app built with Kotlin, Jetpack Compose, and Material 3.
German interface, light and dark themes, no account or backend.

- Podcast search and RSS subscriptions
- Offline downloads and background playback
- Saved playback positions, bookmarks, and sleep timer

## Build and run

Requires JDK 17, global Gradle 9.8.2 or 9.9.x, Android SDK 36 with Build Tools
36.0.0, and `just`. Set `ANDROID_HOME` and add the SDK's `platform-tools` and
`emulator` directories to `PATH`. There is no Gradle wrapper; SDK auto-download
is disabled.

Create an Android virtual device named `dev_phone`, then:

```sh
just emu     # Keep running in a separate terminal
just run     # Build, install, and launch on the emulator
```

Also available: `just build`, `just install`, and `just clean`.
Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Install on a phone

Enable USB debugging, connect your phone, and accept its debugging prompt.

```sh
gradle :app:assembleRelease
adb -d install -r app/build/outputs/apk/release/app-release.apk
adb -d shell am start -W -n com.example.counter/.MainActivity
```

The optimized release build currently uses the local debug signing key.

## Checks

```sh
gradle :app:assembleDebug :app:lintDebug
```
