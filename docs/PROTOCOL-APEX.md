# boAt / Apex (FitCloud Pro) BLE protocol — recovered notes

This document describes the over‑the‑air protocol used by the boAt Wearables app
(`com.coveiot.android.boat`, v5.6.9) to talk to smartwatches built on the
**Apex / FitCloud Pro** stack. It is the result of static reverse engineering of
the shipped APK; no proprietary code is redistributed here, only the wire
format needed for interoperable, independent implementations.

Device family: Lunar / Ultima / Wave / TouchElx watches that use the
`com.apex.bluetooth` SDK (internally "EastApex") and the
`com.coveiot.android.fitcloudprosdk` transport.

> All facts below were recovered from the decompiled APK. The relevant original
> classes are listed per section for traceability. Decompiled sources live in
> `work/out*` while reversing and are intentionally not committed.

---

## 1. GATT layout

The watch exposes a vendor service that contains four logical channels. All
UUIDs use the standard Bluetooth base (`0000xxxx-0000-1000-8000-00805f9b34fb`).

| Service | Characteristic | Role |
|---------|----------------|------|
| `0x8800` | `0x8801` | Channel 1 — command / control (write + notify) |
| `0x8800` | `0x8802` | Channel 2 — active report / response (write + notify) |
| `0x8800` | `0x8803` | Channel 3 — big data / workout (write + notify) |
| `0x9900` | `0x9901` | OTA command (write + notify) |
| `0x9900` | `0x9902` | OTA data stream (write) |

After service discovery the SDK enables notifications on each channel in the
order `8801 → 8802 → 8803 → 9901 → 9902` and only then reports
`STATE_CONNECTED`. For a *watch‑face upload* only the `0x9900` service is
required: subscribe to notifications on `0x9901`, write framed commands to
`0x9901`, and stream raw face bytes to `0x9902`.

Evidence: `com/apex/bluetooth/core/eastChar.java` (`eastDo(String,String)`,
`eastIf()`, `onServicesDiscovered`/`onCharacteristicWrite` in
`com/apex/bluetooth/core/eastIf.java`).

### MTU

The SDK requests an ATT MTU of 256 (`EABleBluetoothOption.eastFor`) but its OTA
writer keeps the payload chunk size fixed at **20 bytes**
(`EABleBluetoothOption.eastDo = eastIf = 20` on connect, and
`eastDo(eastChar,int)` uses `max(...)` of the two). There is no `onMtuChanged`
path that enlarges it, so 20-byte writes work regardless of the negotiated MTU.

---

## 2. Frame format (framed channels)

Framed channels (`8801/8802/8803/9901`) use a simple length‑prefixed frame:

```
+------+--------+--------+--------+--------+ ... +------+
| 0xEA | len LE | len LE | cmd LE | cmd LE | data | 0xEF |
+------+--------+--------+--------+--------+ ... +------+
  0      1        2        3        4       5..     last
```

* `0xEA` (`a.E2`) — start of frame.
* `len` — little‐endian `uint16` = **2 + data length**
  (= command bytes + payload, *excluding* `0xEA`, `len` and `0xEF`). A complete
  frame is `4 + len` bytes, and the SDK validates `len == frame.length - 4`.
* `cmd` — little‑endian `uint16` command/opcode (see below).
* `data` — protobuf or binary payload.
* `0xEF` (`a.H2`) — end of frame.

Frames may be split across several BLE notifications; reassemble using the
`len` field (the SDK accepts both complete frames and partial buffers).

Evidence: `eastFor/eastIf.java` (encode:
`[0xEA][len][payload][0xEF]`), `com/apex/bluetooth/core_utils/eastIf.java`
(`eastDo(byte[])` — checks `bArr[0] == 0xEA`, tail `0xEF`, `len == length-4`),
`com/topstep/fitcloud/sdk/v2/protocol/a.java` (`E2 = -22 (0xEA)`,
`H2 = -17 (0xEF)`).

> The unframed **data channel `0x9902` stream is not framed** — see §4.

---

## 3. OTA command opcodes

| cmd | direction | payload |
|-----|-----------|---------|
| `9000` | watch → phone | OTA status (protobuf, see §5) |
| `9001` | phone → watch | OTA start request (protobuf, see §5) |

`9003` appears as metadata on the data packets inside the SDK
(`data_package.eastDo` field) but is **not** written on the wire; data chunks
are written raw to `0x9902`.

Evidence: `eastInt/eastDo.java` (`eastDo(EABleOtaRequest)` calls
`eastDo(proto, 9001)`), `core_utils/eastIf.java` (parses `cmd == 9000`),
`com/apex/bluetooth/core/eastChar.java` (`eastFor()` and
`eastDo(eastChar,int)`).

---

## 4. Watch‑face (`user_wf`) upload sequence

1. **Open the OTA channel.** Subscribe to `0x9901` notifications.
2. **Send the start request** as a framed command on `0x9901`:

   ```
   0xEA | len | 9001 | <OtaStart protobuf> | 0xEF
   ```

   It is split into 20-byte writes; the receiver reassembles by `len`.
3. **Wait for a status frame on `0x9901`** (`cmd = 9000`). If status is
   `accept (0)` or `proceed (3)`, the `receive_bytes` field tells the phone how
   many *content* bytes the watch already has.
4. **Stream the next window.** The SDK sends at most **2048 content bytes**
   per status round‑trip. It copies `file[offset .. offset+2048)` and writes it
   **raw (unframed)** to `0x9902`, split into 20-byte chunks. The watch ACKs and
   sends another status frame.
5. Repeat step 3–4 until the watch reports `complete (5)`.

Offset semantics: for `user_wf`, the phone streams `file[ receive_bytes + 4 ]`
because the first 4 bytes of the generated `.bin` are a resource header that is
**not** part of the transferred content. The same 4 bytes are excluded from the
declared size and CRC.

Evidence: `com/apex/bluetooth/core/eastChar.java`
(`eastFor()` builds `EABleOtaRequest` with `current_size = byteSize - 4`,
`res_addr = LE32(file[0..4])`, `crc = crc16(file, size, skip4=true)`;
`eastDo(eastChar,int)` slices `file[offset .. offset+2048]` and queues raw
chunks; `eastDo.OTA-status` handler calls `eastDo(this, receive_bytes + 4)`).

### Progress / timeouts

Progress = `(completed_bytes + receive_bytes) * 100 / total_size`. A status
round‑trip is expected within 10 s (25 s when the SDK is in a "slow" mode);
timeouts abort the upload.

---

## 5. Protobuf messages

The SDK uses protobuf v3 messages. Fields are standard `tag = (field<<3)|type`
(varint = 0, length‑delimited = 2). Zero‑valued scalar fields are omitted.

### 5.1 OTA start request (`cmd 9001`)

| # | name | type | notes |
|---|------|------|-------|
| 1 | `e_type` | enum/varint | `user_wf = 7` |
| 2 | `version` | string | omit for custom faces |
| 3 | `total_size` | uint32 | total content bytes = Σ(size − 4) |
| 4 | `current_size` | uint32 | this file's content bytes (= size − 4) |
| 5 | `crc` | uint32 | CRC over content (see §6) |
| 6 | `res_addr` | uint32 | little‑endian u32 of the first 4 file bytes |
| 7 | `wait_bytes` | uint32 | `2048` |
| 8 | `pop_up_interface` | uint32 | `1` (show progress UI) |
| 9 | `is_test_mode` | uint32 | `1` |
| 10 | `customDialStyle` | uint32 | `0` |
| 11 | `his_res_id` | uint32 | `0` |
| 12 | `his_file_num` | uint32 | `0` |

`OtaRequestType` enum: `apollo 0, stm32 1, res 2, tp 3, hr 4, gps 5, agps 6,
user_wf 7, his_res_json 8, his_res 9`.

Evidence: `eastTry/eastChar.java` (`eastDo` message `writeTo` /
`getSerializedSize`, nested `eastFor` enum), `eastInt/eastDo.java`
(`eastDo(EABleOtaRequest)`), `com/apex/bluetooth/model/EABleOtaRequest.java`.

### 5.2 OTA status (`cmd 9000`)

| # | name | type | notes |
|---|------|------|-------|
| 1 | `request_id` | uint32 | echoed request id |
| 2 | `status` | enum/varint | see below (default `accept`) |
| 3 | `receive_bytes` | uint32 | content bytes the watch has |
| 4 | `his_json_req_id` | bytes | pairs of LE16; usually empty |

`OtaStatus` enum: `accept 0, reject 1, reject_version_error 2, proceed 3,
crc_error 4, complete 5, his_json_req 6`.

Evidence: `eastTry/eastChar.java` (response message `eastIf`, nested enum
`eastFor`), `core_utils/eastIf.java` (`eastDo(byte[], listener.eastIf)`),
`com/apex/bluetooth/model/EABleOtaInfo.java`.

---

## 6. Checksum

`crc` is **CRC‑16/CCITT‑FALSE** (poly `0x1021`, init `0xFFFF`, no reflection,
no final XOR). The reference implementation in the SDK leaves the intermediate
high bits unmasked in the returned `int`; only the low 16 bits are the actual
CRC. For `user_wf`/`res` the CRC is computed over `content = file[4..size)`.

Reference (exact SDK behaviour):

```java
int crc(byte[] b, int len, boolean skip4) {
    int crc = 0xFFFF;
    for (int i = skip4 ? 4 : 0; i < len; i++) {
        int c = crc & 0xFFFF;
        int t = ((c << 8) | (c >> 8)) ^ (b[i] & 0xFF);
        t ^= (t & 0xFF) >> 4;
        t ^= (t & 0xFFFF) << 12;
        t ^= (t & 0xFF) << 5;
        crc = t;
    }
    return crc; // low 16 bits are CRC-16/CCITT-FALSE
}
```

Reference vectors: `crc("123456789") = 0x021829B1` (low16 `0x29B1`).

Evidence: `com/apex/bluetooth/core_utils/eastDo.java`.

---

## 7. Custom watch‑face `.bin` format (`user_wf`)

Generated by `com.example.custom_dial` (`NewRGBApointUtils`,
`ImageHeadUtils`, `ImageTransformUtils`) and sent as the `user_wf` file.

```
offset      size     content
0           4        resource header
4           8        zero
12          6        zero
18          90       type/name block  ("5526" at [18..21] when pixelType==1)
108         32       ASCII epoch millis of build time (zero padded)
140         4        zero
144         40       face type descriptor (point dial)
184         8192     element descriptor table (zero filled)
8376        N        concatenated image blob
```

### 7.1 Resource header (`[0..3]`)

| pixelType | bytes |
|-----------|-------|
| `0` or `2` | `00 00 A0 06` |
| otherwise  | `00 00 00 00` |

`res_addr` in the OTA start request is these 4 bytes as little‐endian u32
(`0x06A00000` for the common case). The 4 bytes are skipped by size/CRC.

### 7.2 Face type block (`[144..183]`)

* Point dial (rotating hands): `[1, 2, 2, 2, 0, …]`
* Time‑text dial: `[1, 6, 6, 1, 6, 6, 5, 5, 5, 0, …]`

### 7.3 Element descriptor table (`[184..8375]`, 8192 bytes, zero padded)

Four records, little‑endian:

**Background record — 12 bytes**
```
[0]=1  [1]=0  [2..3]=x  [4..5]=y  [6..7]=0  [8..11]=imageOffset
```

**Hand record (hour/minute/second) — 24 bytes**
```
[0]=2  [1]=id(1=hour,2=minute,3=second)
[2..3]=x  [4..5]=y        position of element top-left on the face
[6..7]=0
[8..11]=imageOffset       absolute offset of this element in the blob
[12..13]=height  [14..15]=width     element size, LE16 each
[16..17]=0
[18]=104 (0x68)           marker
[19]=1
[20..21]=centerX          rotation pivot X within element (= w/2)
[22..23]=centerY          rotation pivot Y within element (= screenCenterY - y)
```

Note the unusual field order: the height is written at `[12]` and the width at
`[14]` (see the literal arrays in `NewRGBApointUtils.p/q/r`).

For a normal hand whose bottom sits at the screen centre:
`y = screenH/2 - handH`, `centerY = screenH/2 - y = handH`, `centerX = w/2`.

### 7.4 Image blob

Images are appended in this order; descriptor offsets point at each image's
first byte:

1. **preview** (thumbnail for the watch face list) — `z=false`
2. **background** — `z=true`
3. **hour hand** — `z=true`
4. **minute hand** — `z=true`
5. **second hand** — `z=true`

Each image is encoded by `ImageTransformUtils.imageConvertRgb565(bitmap, z,
pixelType, dataOffset)`.

#### pixelType == 1 (20‑byte header)

```
u32 LE header = (h << 21) | (w << 10) | flags     flags = z ? 4 : 21
u32 LE payloadSize = w*h*(z ? 4 : 2)
u32 LE dataOffset  = dataOffset + 20
payload...
```

* `z == false` → RGB565, **little‑endian**, 2 bytes/pixel.
* `z == true`  → RGBA, 4 bytes/pixel, order `R,G,B,A`.

(Note: the 20‑byte header path uses different byte order than the 4‑byte path.)

#### pixelType == 0 or 2 (4‑byte header)

```
u32 LE header = ((w << 10) | (h << 21)) & 0xFFFFFF00 | (z ? 5 : 4)
payload...
```

* `pixelType == 0`
  * `z == false` → RGB565 **big‑endian**, 2 bytes/pixel.
  * `z == true`  → `[R5G6B5_hi, R5G6B5_lo, alpha]`, 3 bytes/pixel.
* `pixelType == 2`
  * `z == false` → RGB565 **big‑endian**, 2 bytes/pixel.
  * `z == true`  → `[alpha, R5G6B5_hi, R5G6B5_lo]`, 3 bytes/pixel.

RGB565 packing: `((R>>3)&0x1F)<<11 | ((G>>2)&0x3F)<<5 | ((B>>3)&0x1F)`.

The watch reports its `lcd_pixel_type` in the watch‑info response; the app
chooses `pixelType` from it (0/1/2). `pixelType == 2` means the panel supports
alpha (RGBA‑style elements).

Evidence: `com/example/custom_dial/NewRGBApointUtils.java` (`f/g/h/i/j/l/p/q/r`),
`ImageHeadUtils.java` (`getFixHeaderInfo`),
`ImageTransformUtils.java` (`a/b/c/d/imageConvertRgb565`),
`com/crrepa/e/a.java` (`e1 = 104`),
`com/coveiot/android/bleabstract/bleimpl/EastApexBaseBleApiImpl.java`
(`getLcd_pixel_type()` → pixelType).

---

## 8. Minimal upload recipe

```
connect
discover services (0x9900)
requestMtu(247)
enable notify on 0x9901

face = buildDialBin(background, hands, preview, pixelType)

content = face[4..]
total   = content.length
start   = proto{ e_type:7, total_size:total, current_size:total,
                crc:crc16(content), res_addr:le32(face[0..4]),
                wait_bytes:2048, pop_up_interface:1, is_test_mode:1 }
write(0x9901, frame(9001, start), chunked to 20 B)

loop:
  status = awaitStatusFrame(0x9901)         # cmd 9000
  if status == complete: done
  if status in {accept, proceed}:
      off = status.receive_bytes            # content offset
      window = content[off .. off+2048]
      writeRaw(0x9902, window, chunked to 20 B)
  else: fail(status)
```

---

## 9. Known limitations / open questions

* The SDK performs additional post‑connect handshakes for some models (time
  sync, feature query). `user_wf` upload may require a bonded/paired device
  and an initial time sync on some firmware. The recovered code path itself
  only needs the OTA channel once connected.
* `pixelType` is device specific; it is read from the watch‑info response.
* Only the "point dial" generator was fully reproduced here; the text‑dial
  variant (`NewRGBAPlatformDiffTxtUtils`) is a follow‑up.
* CRC high bits are replicating the SDK's unmasked int, not a standard
  truncation; if the watch compares only the low 16 bits either value works.