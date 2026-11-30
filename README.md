# OpenBoat

An independent, open-source companion for **boAt smartwatches**. Two protocol
families are supported and detected automatically:

* **Apex / FitCloud Pro** (Lunar, Ultima, older Wave — the
  `com.apex.bluetooth` "EastApex" stack), using the `user_wf` OTA dial format.
* **TouchGUI / TouchElx** (Wave Magma and related models — the
  `com.touchgui.sdk` stack), using the `.watch` template format.

Version 0.1 focuses on the two things you need first:

* **Scan and connect** to a watch over BLE.
* **Upload a custom watch face** built from your own photo.

The wire formats were recovered by static reverse engineering of the vendor app.
No proprietary code or vendor watch-face templates are included; everything here
is an independent implementation of the on-air format.

## Status

* Protocol layers (`app/src/main/java/com/openboat/app/protocol`) are pure JVM
  and covered by unit tests.
* Android layer implements scanning, GATT connection, the Apex `user_wf` OTA
  upload, and the TouchGUI handshake/dial/file-transfer upload.
* **Not yet verified against physical hardware.** The Apex panel size and pixel
  format are entered manually; see [docs/PROTOCOL-APEX.md](docs/PROTOCOL-APEX.md)
  and [docs/PROTOCOL-TOUCHGUI.md](docs/PROTOCOL-TOUCHGUI.md).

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
3. Pick your watch from the list. OpenBoat detects the stack from the
   advertised services/manufacturer data.
4. **Apex watches:** choose a photo, set the panel size and pixel format, then
   tap **Build & upload watch face**.
5. **TouchGUI watches (Wave Magma):** choose a photo, then either import a
   `.watch` template or tap **Use template from boAt app** to read a matching
   template out of your own boAt Wearables installation. Finish with **Upload
   photo watch face**; OpenBoat patches your photo into the template and
   uploads it.

### Apex panel settings

The panel size and pixel format differ per model. The three formats follow the
vendor SDK:

| Format | Encoding |
|--------|----------|
| `0` | RGB565 big-endian, alpha after the colour |
| `1` | 20-byte header, RGBA or little-endian RGB565 |
| `2` | RGB565 big-endian, alpha before the colour |

If a face uploads but displays wrongly, try the other formats. The app remembers
the last used values.

### TouchGUI templates

TouchGUI photo dials are built by patching a vendor template, and the vendor's
`.watch` files are copyrighted, so OpenBoat does not ship any. Two ways to get
one:

* Tap **Use template from boAt app** while connected. OpenBoat opens your
  installed boAt Wearables APK, reads `assets/touchwatchface/config.json`,
  selects the project for your watch (`k622b` for the Wave Magma / Wave Call 2
  Plus, `k602l` for the Storm Connect Plus / Xtend Call Plus) and extracts the
  `.watch` from it. The file stays in memory and is never uploaded or shared.
* Or **Choose .watch template** and pick a `.watch` file (or a ZIP containing
  one) you already have.

The template is reused for every photo. The parser is documented in
[docs/PROTOCOL-TOUCHGUI.md](docs/PROTOCOL-TOUCHGUI.md).

## Layout

```
app/src/main/java/com/openboat/app/
  protocol/   frame codecs, CRC, Apex dial builder, TouchGUI protocol, .watch patcher
  ble/        GATT transports (Apex OTA + TouchGUI) and BLE scanner
  template/   reads a vendor template from the installed boAt app
  face/       photo -> background/hand layers
  MainActivity.kt
docs/PROTOCOL-APEX.md       Apex / user_wf notes
docs/PROTOCOL-TOUCHGUI.md   TouchGUI / .watch notes
```

## Disclaimer

This is an unofficial project, not affiliated with boAt or the FitCloud Pro
vendors. Flashing a malformed watch face can require a factory reset, so keep
a backup face on the watch. Use at your own risk.