# OpenBoat protocol research

Working notes recovered by static reverse engineering of the boAt Wearables app
for the TouchGUI / TouchElx watch family, with a focus on the **Wave Magma**
(`k622b`, 240 × 282). This file is the running log; the stable write-ups live in
[docs/PROTOCOL-TOUCHGUI.md](docs/PROTOCOL-TOUCHGUI.md) and
[docs/PROTOCOL-APEX.md](docs/PROTOCOL-APEX.md).

No vendor code is reproduced here, only wire facts and data-layout facts needed
for an independent implementation. All templates are read on-device from the
user's own copy of the app and are never bundled or uploaded by OpenBoat.

## Artifacts examined

| Artifact | SHA-256 |
|----------|---------|
| `com.coveiot.android.boat_5.6.9.xapk` | `7b9c18b4…d18fef5` |
| base APK `com.coveiot.android.boat.apk` | `4e7444e1…7b67a` |
| `assets/touchwatchface/config.json` | `9c080dd8…79bc4f0` |
| `k622b/cfg_res.watch` (Wave Magma) | `8114e54f…636b87a` |

Decompiled with JADX (single-DEX, in pieces): `classes12.dex` (watch-face UI),
`classes9.dex` (TouchSDK), `classes5.dex` (layout model).

## TouchGUI transport (summary)

The on-air stack is described in [docs/PROTOCOL-TOUCHGUI.md](docs/PROTOCOL-TOUCHGUI.md):
service `0x27f0` (commands on `0x27f1`, file transfer on `0x27f6`), frames
`[command, subCommand, …payload]` little-endian, handshake `02 01` → `02 09`,
dials via `03/0E` commands and file transfer via `D1`. `cfg_res.watch` is sent
with file type **19**.

## Vendor photo-dial pipeline

### 1. Device → template project

`FragmentWatchFaceBackgroundTouchElx.initData()` maps the connected device type
to a template project name:

| Device type string | Project | Panel |
|--------------------|---------|-------|
| `wave_magma`, `wave_call_2_plus` | `k622b` | 240 × 282 |
| `xtend_call_plus`, `storm_connect_plus` | `k602l` | 240 × 282 |
| `wave_call_plus`, `wave_connect_plus` | `oy50` | 368 × 448 |
| `lunar_call`, `lunar_connect` | `k802l` | 240 × 240 |
| `lunar_call_plus`, `lunar_connect_plus` | `oy70` | 466 × 466 |
| `wave_neo` | `oy22` | (field, no text-colour picker) |
| `lunar_embrace`, `chrome_horizon` | `oy82` / `oy82b` | 466 × 466 |
| `wave_spectra` | `oy80` | 368 × 448 |

### 2. `assets/touchwatchface/config.json`

A JSON array; each entry becomes a `TouchDialConfig` and is matched to the
device's project by name (case-insensitive). Wave Magma's entry:

```json
{
  "id": 10, "name": "", "project": "k622b",
  "shape": 0, "width": 240, "height": 282,
  "corner": 0, "preview_corner": 50,
  "style": [1, 3, 4, 5, 7]
}
```

`style` is the list of selectable time layouts (`TouchDialStyle.timePosition`);
it becomes the five style radio buttons. `change_color` and `default_bg` are
optional (`k622b` omits both). Nearby entries: `k602l` (id 9, same geometry and
styles), `oy50` (368 × 448), `oy80`/`oy82` (368/466), `oy22`, `oy70` (466),
`k802l` (round 240).

### 3. Project bundle

`assets/touchwatchface/<project>.zip` contains a `.watch` template plus a
`position.json`:

| Project | Template files | Manifest |
|---------|----------------|----------|
| `k622b` | single `cfg_res.watch` | binary E1 container |
| `k602l`, `oy50`, `oy80`, `oy82` | `cfg_res1/2/3/5/7.watch` | scene-JSON container |
| `oy22` | `cfg_res1.watch`, `cfg_res2.watch` | scene-JSON container |

`position.json` maps a `TimePosition` to the file that implements it, and may
carry a `Location` array:

```json
[
  { "TimePosition": 1, "WatchFile": "cfg_res.watch" },
  …
]
```

`Location` (present on `oy50`/`oy80`/`oy82`/`k602l`, absent on `k622b`) lists the
`LargeWatch` / `SmallWatch` render boxes for `TIME`, `WDAY_D`, `MDAY`/`WDAY`
labels. The vendor app serialises it back to JSON and hands it to the SDK as the
opaque `timePosition` string.

### 4. Style / position model

Three different values travel through the vendor code; only some reach the
watch:

| Vendor field | Meaning | Wave Magma values |
|--------------|---------|-------------------|
| `mTextStyle` | index used to look up `position.json` | 1, 3, 4, 5, 7 |
| `mStylePosition` | passed to the SDK as `timeStyle` | 1, 3, 4, 5, 7 |
| `timePosition` | `Location` JSON string (may be `""`) | `""` |
| text colour | `watchFaceLayoutInfo.textColor` → `0xRRGGBB` | from the accent picker |

For the Wave Magma all three integer values coincide. On `wave_neo` the first
two styles instead set `mTextStyle` to 10/11 while `mStylePosition` stays 1/3.

The UI radio buttons map as:

| Tile | `R.string` | `stylePosition` | `TimePosition` |
|------|-----------|-----------------|----------------|
| STYLE 1 | `textstyle_1` | 1 | 1 |
| STYLE 2 | `textstyle_2` | 3 | 3 |
| STYLE 3 | `textstyle_3` | 4 | 4 |
| STYLE 4 | `textstyle_4` | 5 | 5 |
| STYLE 5 | `textstyle_5` | 7 | 7 |

### 5. Request chain on save

`saveDiyWatchface()`:

1. Unzip the project bundle to `cache/tmp`.
2. Read `position.json`, pick the entry whose `TimePosition == mTextStyle`.
3. Take its `WatchFile`, and its `Location` array as a string (or `""`).
4. `watchFaceLayoutInfo.timePosition = <Location string>`.
5. `WatchFaceBackgroundViewModel.sendTouchWatchFaceBackgroundToWatch(location, layoutInfo, bitmap, watchFilePath)`
   → builds a `CustomWatchFaceLayoutChangeRequest`
   (`textColor = RGB`, `timePosition`, `stylePosition = mStylePosition`) wrapped
   in a `CustomWatchFaceBackgroundChangeRequest` (photo bitmap + template path).
6. `TouchELXBaseBleImpl` converts that to the SDK's photo dial:
   `TGDialOptions.photoDial()` with `setColor`, `setTimePosition`,
   `setTimeStyle`, `setBackground`, `setPreview`, `setFilePath`,
   `setOutputDialFile`, `setDialId`, `setReplacedDialId`, then `syncDial()`.
7. The SDK packs the `.watch` and uploads it as a DIY dial (`03/0xE4` +
   `D1` file transfer).

Text colour is stripped of alpha before reaching the SDK
(`Integer.toHexString(c).substring(2)`), i.e. the wire value is `0xRRGGBB`.

## `.watch` container variants

### Variant A — binary E1 (Wave Magma / `k622b`)

Decoded `k622b/cfg_res.watch` (217 315 bytes):

```
0      u32 head = 0x00000a3f (2623)
4      info block E1 (148 bytes)
152    config blob (35 875 bytes)
36027  image 0 entry  (4-byte head + LE RGB565 pixels)    size 135 364
171391 image 1 entry                                      size  45 924
217315 EOF
```

Info block (little-endian), decoded values in brackets:

```
+0    u32  type | (style << 3) | (maxSizeKb << 7) | (pictureCount << 28)
           [0x2000a009 = type 1, style 1, maxSizeKb 320, pictureCount 2]
+4    u32  time colour, bytes [alpha, red, green, blue]   [0xffffffff]
+8    u32  offset[16]   offset[i] = file offset of image i's pixels
           [offset[0] = 36031, offset[1] = 171395, rest 0]
+72   u32  size[16]     size[i] = full entry size incl. 4-byte head
           [size[0] = 135364, size[1] = 45924, rest 0]
+136  u16  screenWidth, screenHeight     [240, 282]
+140  u16  thumbnailWidth, thumbnailHeight [140, 164]
+144  u32  [observed 4; purpose unconfirmed]
```

Each image entry is `u32 head | raw pixels` with
`head = format | (width << 10) | (height << 21)`:

| Image | head | format | width | height | payload |
|-------|------|--------|-------|--------|---------|
| 0 (background) | `0x2343c004` | 4 (LE RGB565) | 240 | 282 | 135 360 B |
| 1 (list preview) | `0x14823004` | 4 (LE RGB565) | 140 | 164 | 45 920 B |

`size[i] = 4 + width*height*2`, so `36027 + Σ size[i] == file size`.

The config blob (152 … 36026) is binary, not JSON. Partial decode:

```
+0    label record: time   (format string at +52: "%02d:%02d")
+84   label record: date   (format string at +120: "%s %02d")
+480  seven u32 resource sizes:
        5856, 15496, 4788, 1912, 3984, 1360, 104  (sum 33,500)
+2373 resource 0: "0123456789: " + localised weekday/month strings
      resource 1:  +8229
      resource 2: +23725
      resource 3: +28513
      resource 4: +30425
      resource 5: +34409
      resource 6: +35769
```

Each label record has the same 36-byte field block before its format string:

```
+20  u32 colour, stored as "00 RR GG BB"     (both shipped labels: 00 ff ff ff)
+24  u16 y, 8.8 fixed point                  (time 24.78, date 112.78)
+26  u16 x, 8.8 fixed point                  (both 32.00)
+28  u16 font size, 8.8 fixed point          (both 12.02)
+30  u16 spacing/scale, 8.8 fixed point      (1.375 / 4.875)
```

The `c8 ?? ?? 20` signature occurs exactly twice in the blob, once per label.
The y/x/size interpretation is a hypothesis from the fixed-point values; only
the colour field has been confirmed by its `00 ff ff ff` value. The resources
are sprite/bitmap data (one starts with a filled rounded rectangle, another with
a diagonal stroke), but their stride/compression was not identified: plain
row-major 1/2/4/8-bpp renders did not produce glyphs, so the watch's text
engine may use a native or separately packed font.

The `style` nibble selects which definition the firmware uses, which is why one
file serves all seven `TimePosition` values.

OpenBoat now rewrites both the E1 colour and the two per-label colours when an
accent is chosen; the vendor SDK receives the accent separately from the E1
header, so keeping only the E1 field in sync may leave the watch text white.
Accent changes have been confirmed on a Wave Magma.

The TouchGUI panel also exposes **Clock X/Y offset** fields. They add whole
pixels to the `(y, x)` values at `+24/+26` of both label records. This is the
live test for whether those fields are really the clock's position: a positive
Y should move the time/date down, a positive X to the right. If it works, the
same fields are the hook for aligning a native clock to an imported
Pebble/LVGL/Framer layout.

### Cloud dial (same binary engine, richer scene)

A real cloud dial for the 240x282 family (190,433 bytes) uses the **same
engine** as the photo template but a scene config with four elements instead of
one clock block:

```
0      u32 = 1205                (scene block size; exact meaning unconfirmed)
4..143 reserved (zero)
148    u32 = 4
152    config: 16-byte header, then 68-byte element records
```

Elements (record start relative to config):

| Element | Start | Format | Colour | Position |
|---------|-------|--------|--------|----------|
| hour | +16 | `%02d` | `00 ff ff ff` | y 184.27, x 32.00 |
| minute | +84 | `%02d` | `00 ff ff ff` | y 184.27, x 32.00 |
| date | +152 | `%s %02d` | `00 ff ff ff` | y 92.27, x 32.00 |
| steps | +220 | `%d` | sprite ref (not RGB) | y 120.31, x 32.75 |

Each record:

```
+0   u32  type / marker
+12  u32  marker
+20  u32  colour (text elements) or sprite reference (numeric)
+24  u16  y, 8.8 fixed point
+26  u16  x, 8.8 fixed point
+28  u32  16.16 value (font/metric; differs per element)
+36  cstr format string
```

After the records: a ~7.9 KB glyph/font block, then the character table
`0123456789: ` and the English weekday names. Image size table near `+1040`:

```
16424, 135364, 45924
```

Image 0 (background, 240x282 RGB565) at file offset **9145**; image 1 is the
vendor's **composited preview** (140x164) at **144509**. The preview shows
`10`/`09`/`Wed 23`/step count, which confirms the firmware/engine draws the
elements at runtime and the background image carries no clock.

The top-level header differs from the local photo template (the E1 block here
is zeroed), so a cloud dial is not directly parseable by `WatchTemplate.parse`;
its scene records are the valuable part.

#### Five cloud samples (same container)

| Sample | Elements | Formats | Notes |
|--------|----------|---------|-------|
| autumn | 4 | `%02d`, `%02d`, `%s %02d`, `%d` | steps complication |
| flip clock | 4 | `%02d`, `%02d`, `%02d/%02d`, `%s` | date + weekday |
| colour X | 4 | `%02d`, `%02d`, `%02d/%02d  %s`, `%d` | complication |
| ornate | 4 | `%02d`, `%02d`, `%02d`, `%s` | decorative background |
| analog | 5 | `%02d`, `%s`, `%d`, `%d`, `%d` | analog hands + 3 gauges |

Container: `u32 sceneSize` at 0, 140 reserved bytes, **`u32 at 148 = element
count`**, config at 152. Records are 68 bytes; the first starts at `config+16`
for 4 elements and `config+44` for 5.

The engine renders digital, flip-clock, **analog hands**, and numeric
complications (battery, steps, calories, heart) over a 240x282 background with
a 140x164 composited preview.

Open question: hour and minute often share the `+24` candidate y/x, so the
exact position encoding is not yet pinned down — the metric word at `+28`
differs per element. The clock-offset test in the app is meant to resolve this.

### Format lineage: the Actions / CMF scene format

The Variant B resources are **not** vendor-invented: they are the Actions (ATS)
scene format documented publicly for the CMF/Nothing Watch family. Verified by
parsing a boAt `.sty`/`.res` with the documented structure:

* `cloud_watch.sty` — scene table + node tree:
  `u32 scene_count | u32 | scene[36 B] | nodes`.
  Scene record: type, canvas, alpha, item count, first item, scene id,
  `0x00010000`.
  Node record: `u32 type | u32 id | u32 next` then type fields.
  * type 4 image (40 B): pic index, x/y, w/h, bpp, format, res offset+length.
  * type 2 text (36 B): text index, x/y, w/h, packed style, two colours.
  * types 1/3 container/list with inline children.
* `cloud_watch.res` — `RES\x19` picture pool; 16-byte entries
  (`len`, type, name, end offset), pool at `0x10 + count*16`. Pictures are
  LZ4-compressed RGB565 (entry type 14), matching the public codec table.
* `cloud_watch.enG` / `zhC` — `RES\x19` string pools (type 3 entries) indexed
  by the text nodes.
* `config` — the JSON **source** scene (`dsc`, `LargeWatch`, `SmallWatch`).

This matches `cmf.arnv.dev` / `fmctools/fmc` byte-for-byte in structure, so the
public spec and tooling (`fwkit`, `fmc`) apply to boAt Variant B dials.

The Variant A (Wave Magma) image header is the **same formula** as the Actions
WFDL resource header, `(cf & 0x1F) | (width << 10) | (height << 21)`, and the
WFDL widget vocabulary (`0x30` image, `0x60` number with a format string, `0x70`
rotating hand, live-data ids 0x01 hour / 0x0B minute / 0x19 steps / 0x1A HR)
matches the Variant A cloud faces. Variant A is therefore the same engine
family in a different, vendor-compiled container.

The Amazfit `.bin` files (magic `UIHH`, protobuf descriptors) are a **different**
family and are not related to boAt.

### Variant B — scene-JSON container (`k602l`, `oy50`, `oy80`, `oy82`, `oy22`)

Structure:

```
u32   ASCII decimal length N of the manifest (e.g. "512\0" = 0x00000200)
N     JSON manifest, NUL-padded to length N
      resources, at offset 4 + N, laid out by the manifest's `offset`/`size`
```

Manifest example (`k602l/cfg_res1.watch`):

```json
{
  "scene_name": "Scene200", "photo": 1, "dynamic": 0, "custom": 0,
  "eco": 0, "built_in": 0,
  "pic01_size": [240, 282], "pic02_size": [140, 164],
  "file": [
    { "name": "cloud_watch.enG", "size": 204,   "offset": 0 },
    { "name": "cloud_watch.res", "size": 68668, "offset": 204 },
    { "name": "cloud_watch.sty", "size": 448,   "offset": 68872 },
    { "name": "cloud_watch.zhC", "size": 224,   "offset": 69320 },
    { "name": "config",          "size": 932,   "offset": 69544 }
  ]
}
```

* `cloud_watch.enG` / `.zhC` — localised day/month strings (`STR1…STR9`,
  `FriMon…`, `TES…`).
* `cloud_watch.res` — the image resources.
* `cloud_watch.sty` — style table (STR ids, day names, per-style flags).
* `config` — a JSON scene description with `dsc` (scene id, font and text ids,
  `photo`, `img`) plus `LargeWatch` / `SmallWatch` render boxes for each label:

```json
"LargeWatch": { "label": [
  { "type": "TIME",   "xy": [22, 222], "color": [255,255,255], "font": 1 },
  { "type": "WDAY_D", "xy": [26, 192], "color": [255,255,255], "font": 0 }
] }
```

These `xy` positions mirror the `Location` array in `position.json`. The SDK
consumes the manifest/resources directly; this variant is **not** handled by
OpenBoat's parser yet (see below).

## OpenBoat mapping

* The app implements the TouchGUI handshake, dial list/install, and the `D1`
  file transfer for `cfg_res.watch` (type 19).
* `WatchTemplate.kt` parses and patches **Variant A** only: it replaces image 0
  (photo) and image 1 (preview), can rewrite the style nibble (bits 3–6 of the
  E1 first word) and the colour bytes at E1 + 4, and refreshes the total-length
  word.
* `BoAtTemplateSource.kt` picks the project from the device name (`k622b` for
  Wave Magma / Wave Call 2 Plus, `k602l` for Storm Connect / Xtend Call Plus)
  or by panel size, then returns the first `.watch` in the bundle.
* CUSTOM STYLE 1–3 in the library are **preview-only**; they do not change the
  uploaded style bits.

### Known gaps

* `k602l` and the larger projects ship **Variant B**; `BoAtTemplateSource` will
  extract `cfg_res1.watch`, but `WatchTemplate.parse` currently expects Variant A
  and throws on the scene-JSON container. The `k602l` path needs a Variant B
  reader/writer before it can be claimed as supported.
* Variant A's trailing info word (`E1 + 144`, observed `4`) is undocumented.
* The exact bytes the SDK writes for `timeStyle` / `timePosition` when patching
  a template were not fully decompiled; OpenBoat reproduces the observable
  result (style nibble + colour + images) that is confirmed working on hardware.

## Open questions

1. Does the firmware read the per-style layout from the config blob using only
   the E1 style nibble, or does it also need the install metadata's style byte?
2. What does the `Location` string change inside the SDK packer when present?
3. What are `maxSizeKb` (320) and the `E1 + 144` word used for?
4. Is `change_color` in `config.json` enforced anywhere, or is the accent always
   applied for photo dials?
