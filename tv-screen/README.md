# TV Screen View

See an Android TV's screen on your phone, where the remote's focus is, and tap, move
and type on it. Useful when you're not in front of the TV.

A standalone prototype, to be merged into Remote Plus later.

## How it works

It uses the TV's **ADB** (Android Debug Bridge) connection over Wi-Fi, the same thing
`adb connect <tv-ip>` uses, with a small ADB client written for this app
(`adb/Adb.kt`, from AOSP's protocol description; no extra libraries):

- **Picture:** `screencap -p` in a loop, as fast as the TV can produce it.
- **Focus box:** `uiautomator dump` describes what's on screen. The smallest focused
  element is the highlighted item, and its outline is drawn on the picture.
- **Tap to select:** taps on the picture become `input tap x y` on the TV.
- **Keys and typing:** `input keyevent …` (D-pad, OK, Back, Home, ⌫, Enter) and `input text …`.

The first time, the TV asks **"Allow USB debugging?"** for this phone's key
(an RSA key kept in the app's private storage).

## TV setup (once)

1. Settings → Device Preferences → About → tap **Build** 7 times.
2. Settings → Device Preferences → Developer options → **USB debugging** on
   (and network/ADB debugging if listed).
3. Connect in the app with the TV's IP address (or `IP:port`), then tap **Allow** on the TV.

## Limits

- Protected video (Netflix, Prime… playback) shows black: Android blocks capturing it.
  Menus, search and settings show normally.
- Snapshots, not video. On a TV expect a few updates per second at most.
- Google TV devices on Android 12+ may need wireless-debugging pairing, which isn't
  supported yet. Classic `adb connect` on port 5555 is.

## Build

```
./gradlew assembleRelease      # app/build/outputs/apk/release/
./gradlew testDebugUnitTest    # ADB client vs a fake adbd, key format, layout parsing
```

Release builds are signed with Remote Plus's upload key if `../tv-remote/keystore.properties`
exists, otherwise with the debug key.
