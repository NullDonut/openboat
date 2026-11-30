# OpenBoat

An independent, open-source companion for **boAt / FitCloud Pro** smartwatches
(Lunar, Ultima, Wave, TouchElx — the `com.apex.bluetooth` "EastApex" stack).

Version 0.1 focuses on the two things you need first:

* **Scan and connect** to a watch over BLE.
* **Build and upload a custom watch face** from your own photo, with generated
  hour, minute and second hands.

The wire format and the custom-dial `.bin` layout were recovered by static
reverse engineering of the vendor app and are documented in
[`docs/PROTOCOL-APEX.md`](docs/PROTOCOL-APEX.md). No proprietary code is
included; everything here is an independent implementation of the on-air
format.

## Status

* Protocol layer (`app/src/main/java/com/openboat/app/protocol`) is pure JVM
  and covered by unit tests.
* Android layer implements scanning, GATT connection and the `user_wf` OTA
  upload.
* **Not yet verified against physical hardware.** Watch-specific values (panel
  size, pixel format, hand geometry) are entered manually in v0.1.

## Building

All builds run on GitHub Actions; the APK is attached to each workflow run as
`openboat-debug-<sha>`. Pushing a `v*` tag also publishes a GitHub release.

To build locally (requires Android SDK 35 and JDK 17):

```bash
gradle :app:testDebugUnitTest :app:assembleDebug
```

## Using the app

1. Install the debug APK from the latest Actions run.
2. Tap **Scan for watches**, grant Bluetooth permissions and wait ~12 s.
3. Pick your watch from the list.
4. Choose a photo, set the panel size and pixel format, then tap
   **Build & upload watch face**.

### Finding the right panel settings

The panel size and pixel format differ per model. The three formats follow the
vendor SDK:

| Format | Encoding |
|--------|----------|
| `0` | RGB565 big-endian, alpha after the colour |
| `1` | 20-byte header, RGBA or little-endian RGB565 |
| `2` | RGB565 big-endian, alpha before the colour |

If a face uploads but displays wrongly, try the other formats. The app remembers
the last used values.

## Layout

```
app/src/main/java/com/openboat/app/
  protocol/   frame codec, CRC, protobuf, dial builder, OTA state machine
  ble/        GATT transport and BLE scanner
  face/       photo -> background/hand layers
  MainActivity.kt
docs/PROTOCOL-APEX.md   recovered protocol notes
```

## Disclaimer

This is an unofficial project, not affiliated with boAt or the FitCloud Pro
vendors. Flashing a malformed watch face can require a factory reset, so keep
a backup face on the watch. Use at your own risk.