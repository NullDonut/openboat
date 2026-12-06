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
* The TouchGUI path (including template extraction from the boAt app and the
  photo upload) is confirmed working on a **boAt Wave Magma**. The Apex panel
  size and pixel format are still entered manually and are not yet verified on
  hardware; see [docs/PROTOCOL-APEX.md](docs/PROTOCOL-APEX.md) and
  [docs/PROTOCOL-TOUCHGUI.md](docs/PROTOCOL-TOUCHGUI.md).
* The UI is a four-screen shell — **HOME / HEALTH / FACES / DEVICE** — with a
  near-black theme, edge-to-edge system bars and iOS-style motion. The clock
  previews, the FACES library tiles and the health chart are drawn on-device
  with Android `Canvas`; no fonts, vendor templates or artwork are bundled.
  Health and battery values are sample data.

## Building

All builds run on GitHub Actions; the APK is attached to each workflow run as
`openboat-debug-<sha>`. Pushing a `v*` tag also publishes a GitHub release.

To build locally (requires Android SDK 35 and JDK 17):

```bash
gradle :app:testDebugUnitTest :app:assembleDebug
```

## Using the app

1. Install the debug APK from the latest Actions run.
2. Open the **DEVICE** tab, tap **Scan for watches**, grant Bluetooth permissions
   and wait ~12 s.
3. Pick your watch from the list. OpenBoat detects the stack from the
   advertised services/manufacturer data.
4. **Apex watches:** choose a photo, set the panel size and pixel format, then
   tap **Build & upload watch face** (in **FACES**).
5. **TouchGUI watches (Wave Magma):** choose a photo, then either import a
   `.watch` template or tap **Use template from boAt app** to read a matching
   template out of your own boAt Wearables installation. Pick one of the five
   real TouchGUI time layouts from **LIBRARY** and an **ACCENT** colour, then tap
   **Apply to watch**; OpenBoat patches your photo into the template and uploads
   it.

**HOME** shows the local time as a stacked pixel clock, sample battery/steps and
**Sync now** / **Find watch** shortcuts. **HEALTH** shows sample day/week/month
statistics with a dot chart. **FACES** holds the live preview, the style
library and the accent picker. **DEVICE** holds scanning, the template picker,
the Apex panel settings and the log.

The preview on **FACES** is live: it shows the selected photo (or a black face)
with the chosen time layout and accent. **LIBRARY** tiles are mini previews of
the five real TouchGUI layouts — `TimePosition` 1, 3, 4, 5 and 7, which are the
only time styles the watch firmware exposes — plus three OpenBoat-only preview
styles. The real layouts are not invented clock designs:

| Tile | `TimePosition` | Layout |
|------|----------------|--------|
| STYLE 1 | `1` | time and date in the upper left |
| STYLE 2 | `3` | time and date centred near the top |
| STYLE 3 | `4` | date above, time in the lower half |
| STYLE 4 | `5` | time and date in the upper right |
| STYLE 5 | `7` | thin stacked hour and minute, date below |

The three extra tiles (CUSTOM STYLE 1–3) are preview-only: a minimal
single-line clock, a digital clock over an accent pill, and a simple analogue
dial. They are drawn in code and do not change the style bits uploaded to the
watch; the upload still uses the selected real `TimePosition`, or the
template's own style when **Keep template style** is selected.

The geometry follows the vendor's own style previews; the artwork itself is
redrawn in code. Both the library and **ACCENT** update the preview immediately
with a cross-fade and are applied on the next upload. The app also animates tab
changes, the bottom-nav indicator, button presses and accent colours, and it
respects the system "remove animations" setting.

The window is edge-to-edge on modern Android: content is padded by the real
status-bar, navigation-bar and display-cutout insets, so the clock is no longer
hidden under the status bar and the nav is clear of the gesture pill.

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
  ui/         Canvas watch preview, pixel font, accent swatches, motion helpers
  MainActivity.kt
docs/PROTOCOL-APEX.md       Apex / user_wf notes
docs/PROTOCOL-TOUCHGUI.md   TouchGUI / .watch notes
protocol.md                 Running reverse-engineering log (both .watch variants)
```

## Disclaimer

This is an unofficial project, not affiliated with boAt or the FitCloud Pro
vendors. Flashing a malformed watch face can require a factory reset, so keep
a backup face on the watch. Use at your own risk.