# TouchGUI protocol notes

Recovered by static analysis of the vendor SDK (`com.touchgui.sdk`) shipped with
boAt Wearables 5.6.9. This is an independent description of the on-air format;
no vendor code is reproduced.

The boAt Wave Magma (`MAGMA_*`, manufacturer id `0x4241`) speaks this stack.

## GATT layout

Service `0x27f0`:

| Characteristic | Properties | Purpose |
|----------------|-----------|---------|
| `0x27f1` | W / w | command channel (channel 2) |
| `0x27f2` | N | command notifications |
| `0x27f6` | W / w | file-transfer channel (channel 1) |
| `0x27f7` | N | file-transfer notifications |

Service `0x2760` (optional):

| Characteristic | Properties | Purpose |
|----------------|-----------|---------|
| `0x2761` | W / w | channel 3 writes |
| `0x2762` | N | channel 3 notifications |
| `0x2763` | W / w / N | channel 4 |
| `0x2764` | N | channel 4 notifications |

Legacy devices may expose `0x0af0`/`0x0af1`/`0x0af6` instead. The vendor SDK
maps channel 1 to `0x27f6` (file transfer) and channel 2 to `0x27f1`
(commands); channel 3/4 go to `0x2761`/`0x2763`.

Writes use `WRITE_TYPE_NO_RESPONSE` and are paced. A notification is matched to
a command by its `[command, subCommand]` prefix, not by the characteristic it
arrives on.

## Framing

```
[command:u8][subCommand:u8][payload...]
```

Multi-byte integers are little-endian. There is no length or checksum field on
the frame itself; the GATT write boundary is the packet boundary.

## Handshake

1. `02 01` - request device info. The reply is parsed as:

   ```
   u16 id, u8 versionCode, u8 runMode, u8 batteryStatus, u8 energy,
   u8 pairFlag, u8 rebootFlag, u8 hasDetailVersion, u8 bindConfirm,
   u8 platform, u8 resFlag, u16 protocolVersion, u8 btStatus, u8 shape,
   u16 screenWidth, u16 screenHeight, u8 cornerRadius
   ```

2. Init: `02 09` when `protocolVersion >= 777`, otherwise `02 02`.
3. If `pairFlag == 1`, bind with `04 01 F3 00 00 00`.

The Wave Magma reports platform `60`, a `240 x 282` panel, shape `0` and
`protocolVersion` around `806`.

## Dial management

All dial commands use channel 2.

```
0E 02                          list dials
0E 01 <count> {u32 id,u8 flag}...   set chosen dials
03 E6 <u32 id>                 apply dial
03 E4 <mode> <u32 id> [metadata]    install / delete / finish
```

`mode`: `1` begin, `2` delete, `3` finish, `4` replace.

Metadata is appended when the protocol version is known:

```
u8  type      // photo dials: 3 for <=800, (1<<1) for >800
u32 fileSize
u32 replacedDialId
[u8 nameLen][name]   // optional
```

Success for install is status `1`; the dial list reply is
`[0E,02,count,{u32 id,u8 flag}...]`. For `protocolVersion <= 800` the flag byte
packs a mode in bits 2-3 (mode 3 -> flag |= 8, mode 2 -> flag |= 4, plus the
low two bits); newer firmware returns the flag directly.

Photo dials are installed as: install(mode 1) -> file transfer -> install(mode
3). No separate apply is needed.

## File transfer

File commands use channel 1.

```
D1 01 <type> <u32 size> 00 <name>   start
D1 05 <batch>                       set batch size (acks every N packets)
D1 02 00 <chunk>                    data
D1 03 <u32 checksum> <md5hex>       end (commit)
D1 04 <u32 checksum> <u32 offset>   resume
D1 07 <u32 size> <u32 0>            announce total size
```

`cfg_res.watch` uses `type = 19`. The checksum is the 32-bit wrapping sum of all
unsigned file bytes; the MD5 is 32 lower-case hex characters. The payload chunk
is `min(mtu, 247) - 6` bytes.

Each data reply is:

```
D1 02 <status> <u32 checksum> <u32 offset>
```

* `0` - ok; `offset` is the number of bytes received and `checksum` the running
  sum. The watch acknowledges once per batch.
* `126` - transfer complete (no end packet required).
* `127` - broken transfer; resume at `offset` with `D1 04`.
* anything else - error.

The end packet (`D1 03`) is sent after the final batch is acknowledged with
status `0`; its reply status must be `0`.

## `.watch` template layout

```
u32 head
148-byte info block (E1)
config blob
image 0: u32 head + pixels
image 1: u32 head + pixels
... up to pictureCount images
optional trailing blobs
```

Info block (all little-endian):

```
u32  type | (style << 3) | (maxSizeKb << 7) | (pictureCount << 28)
u32  time colour, stored as bytes [alpha, red, green, blue]
u32  offset[16]     // offset[0] = file offset of image 0 pixels
u32  size[16]       // size[i] = full image entry size, including the head
u16  screenWidth, screenHeight, thumbnailWidth, thumbnailHeight
```

Each image head is `format | (width << 10) | (height << 21)`; `format == 4`
means little-endian RGB565, which is what the Wave Magma uses. `offset[15]` is
refreshed with the total file length after packing.

For a photo dial, OpenBoat keeps the template's structure, replaces image 0
(main background) and image 1 (list preview) with RGB565 pixels, and optionally
rewrites the style and time colour. The panel size, preview size and offsets are
read from the template, so no model table is required.