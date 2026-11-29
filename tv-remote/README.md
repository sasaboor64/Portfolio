# Remote Plus: ad-free TV remote

Two apps are built from this code (Gradle product flavors):

| Edition | Package | What it is |
|---|---|---|
| **Remote Plus** (`tv`) | `com.redemption.remoteplus` | TV remote only. This is the Play Store listing. |
| **Remote Plus + Fan** (`fan`) | `com.redemption.remoteplus.fan` | TV remote + Atomberg fan + Panasonic AC (infrared). |

Files in `release/`: `remote-plus.apk` / `.aab` (TV-only) and `remote-plus-fan.apk` / `.aab` (with fan).

An ad-free Android phone app that controls Android TV / Google TV devices over Wi-Fi.
It contains no ads, no analytics and no third-party SDKs, and it only talks to your TV.

## Features

- **Menu button**: opens the TV's own menu, like the button on a physical remote. By
  default it holds Home, which opens the Google TV / Android TV quick panel (picture,
  sound, settings). TVs differ, so ⚙ lets you choose the Settings key, the TV menu key,
  or the in-app options key instead.
- **App shortcuts**: one-tap YouTube, Netflix, Prime Video and more. Add any app by package
  name or link, and reorder or remove them. On a Sony Bravia, import the exact app list from the TV.
- **Sony Bravia extras** (with IP control on): Menu opens Sony's Action Menu / Quick Settings
  bar, and apps launch through Sony's own app control.
- **Atomberg fan**: a TV | Fan switch at the top. Power, speed 1–5 and Boost, sleep, timer and light,
  over Wi-Fi (Atomberg's official developer API, with your own API key) or the phone's IR blaster,
  using the original remote's codes. "Fan follows TV" turns the fan on (and optionally off) with the TV
  while the app is open.
- **IR power for the TV**: on phones with an IR blaster, an IR button in the header switches the TV on or
  off even when it's fully off (Sony, Samsung, LG codes). On the Fan page, "TV + Fan on/off" switches both,
  using exact on/off codes where possible.
- **Panasonic AC** (combo edition, IR blaster): power, 16–30 °C, mode, fan speed, air direction,
  powerful / quiet. Sends the full state like the real remote; remote type (DKE, JKE, CKP, NKE, RKR)
  is selectable in settings. Protocol written from IRremoteESP8266's documentation and checked
  against real captured messages.
- **Trackpad**: swipe to move, tap for OK, hold for a long-press OK. Switch to a classic
  D-pad with the chip in its corner or in ⚙.
- Back, Home, Power, Input
- VOL and CH rockers like a physical remote. The VOL rocker shows the TV's volume, and
  the phone's own volume buttons also control the TV.
- Mute, play/pause, rewind, fast-forward
- **Live keyboard**: when a text box opens on the TV, a keyboard bar pops up on the phone and
  every keystroke shows on the TV as you type. The keyboard button opens it by hand.
- Finds TVs on the network automatically, or you can enter the IP address by hand
- Remembers the paired TV and reconnects on launch

## Install

Download `release/remote-plus.apk` (or `remote-plus-fan.apk`) onto your phone and open it. Allow
"Install unknown apps" when Android asks. Requires Android 8.0 or newer.

The first time you connect, the TV shows a 6-character code. Type it into the app to pair.

## Build

Release builds read the upload key from `keystore.properties` (not committed):

```
storeFile=upload-keystore.jks
storePassword=...
keyAlias=upload
keyPassword=...
```

Without that file, release builds are signed with the debug key.

```
cd tv-remote
./gradlew assembleRelease        # both editions -> app/build/outputs/apk/{tv,fan}/release/
./gradlew bundleTvRelease        # AAB for the Play listing (TV-only)
./gradlew bundleFanRelease       # AAB for Remote Plus + Fan
./gradlew testTvDebugUnitTest    # unit tests (fake TV, Sony, Atomberg, keyboard, trackpad, IR)
```

The release APK is signed with the debug key so it can be sideloaded. Use your own
signing key before distributing it.

## How it works

The app speaks the Android TV Remote protocol v2, the same one Google's own remote uses:

- **Pairing (port 6467):** TLS with a self-signed client certificate made on first
  launch. The TV shows a code, and the app proves it saw the code by sending
  SHA-256(client key, TV key, code).
- **Remote (port 6466):** protobuf messages for key presses, text input, volume and
  power state. Key presses use standard Android key codes (Menu = 82).

Code layout:

- `protocol/`: plain Kotlin with no Android dependencies, covered by `FakeTvTest`
- `protocol/AtombergCloud.kt`, `protocol/AtombergIr.kt`, `FanController.kt`: Atomberg fan control
  (IR codes from the MIT-licensed github.com/dasshubham762/atomberg-integration)
- `protocol/PanasonicAc.kt`, `AcController.kt`: Panasonic AC infrared
- `protocol/SwipeStepper.kt`: trackpad swipe-to-step logic
- `protocol/SonyBravia.kt`: Sony IP control (Action Menu, app list, app launch)
- `AppShortcuts.kt`: app presets and storage
- `TrackpadView.kt`: the swipe trackpad
- `TvDiscovery.kt`: mDNS discovery of `_androidtvremote2._tcp`
- `MainActivity.kt`: the UI

Known limitation: the TV uses a self-signed certificate, so the app accepts any
certificate on the local network. Pairing the TV with its on-screen code is what
establishes trust.

## Google Play

Store listing text, graphics, Data safety answers and release steps are in [`store/PLAY_STORE.md`](store/PLAY_STORE.md).
