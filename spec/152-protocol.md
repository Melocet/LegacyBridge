# Minecraft Java 1.5.2 wire protocol (pre-Netty, protocol 61)

Target: a server-side bridge that talks to a real, unmodified 1.5.2 client.

## 0. Sources and how to read this document

Reference: `C:\we\legacybridge\ref` (ViaLegacy, commit `61e8e58`, GPLv3). Paths below are relative to
`ref/src/main/java/net/raphimc/vialegacy/`. Short names used in citations:

| Tag | File |
|---|---|
| `CB152` | `protocol/release/r1_5_2tor1_6_1/packet/ClientboundPackets1_5_2.java` (1.5.2 S->C id list and byte-skipping reader per id) |
| `SB152` | `protocol/release/r1_5_2tor1_6_1/packet/ServerboundPackets1_5_2.java` (1.5.2 C->S id list and reader per id) |
| `P152` | `protocol/release/r1_5_2tor1_6_1/Protocolr1_5_2Tor1_6_1.java` (the 1.5.2 vs 1.6.1 differences, field by field) |
| `P1501` | `protocol/release/r1_5_0_1tor1_5_2/Protocolr1_5_0_1Tor1_5_2.java` (empty: 1.5/1.5.1 and 1.5.2 have the same wire format) |
| `P147` | `protocol/release/r1_4_6_7tor1_5_0_1/Protocolr1_4_6_7Tor1_5_0_1.java` (what 1.5 added over 1.4.7) |
| `P161` | `protocol/release/r1_6_1tor1_6_2/Protocolr1_6_1Tor1_6_2.java` |
| `P164` | `protocol/release/r1_6_4tor1_7_2_5/Protocolr1_6_4Tor1_7_2_5.java` (most field-level layouts; the 1.6.4 layouts equal 1.5.2 except where `P152` changes them) |
| `P176` | `protocol/release/r1_7_6_10tor1_8/Protocolr1_7_6_10Tor1_8.java` (field names/semantics of packets that pass through 1.6.4->1.7 unchanged) |
| `P131` | `protocol/release/r1_3_1_2tor1_4_2/Protocolr1_3_1_2Tor1_4_2.java` |
| `P125` | `protocol/release/r1_2_4_5tor1_3_1_2/Protocolr1_2_4_5Tor1_3_1_2.java` |
| `PNT` | `api/splitter/PreNettyTypes.java` |
| `T164` | `protocol/release/r1_6_4tor1_7_2_5/types/` (`StringType`, `Types1_6_4`, `EntityDataTypes1_6_4`) |
| `T176` | `protocol/release/r1_7_6_10tor1_8/types/` (`ItemType`, `NbtType`, `ChunkType`, `BulkChunkType`, `BlockChangeRecordArrayType`, `IntArrayType`, `ItemArrayType`, `BlockPositionVarYType`) |
| `EBS` | `protocol/release/r1_7_6_10tor1_8/model/ExtendedBlockStorage.java` |
| `LEN` | `netty/PreNettyLengthPrepender.java`, `netty/PreNettyLengthRemover.java` |
| `VV` | ViaVersion API, not in the ref repo, local copy at `C:\we\vv\api\src\main\java\com\viaversion\viaversion\api\` (`type/types/entitydata/OldEntityDataType.java`, `minecraft/chunks/NibbleArray.java`, `minecraft/chunks/ChunkSection.java`) |

How the layouts were derived: ViaLegacy only spells out fields for packets it rewrites. For every 1.5.2 packet,
the byte count comes from the `CB152`/`SB152` reader, which is what ViaLegacy uses to find packet boundaries.
Field names and order come from the handler that parses the same layout: `P152` where 1.5.2 differs from 1.6,
otherwise `P164` (1.6.4 pre-netty), `P176`, `P147`, `P131` or `P125`. Every layout below was checked against the
`CB152`/`SB152` byte count.

Marking:
- **[ref]**: stated directly by the cited ref file.
- **[not in ref]**: not in the ref repo. This is my knowledge of the vanilla 1.5.2 client/server and is not
  verified here. Test it against a real client before relying on it.
- **UNCLEAR**: the ref is ambiguous or contradicts itself. The note says how.

All multi-byte values are **big-endian** (Java `DataInput`/`DataOutput`, Netty `ByteBuf` default).

---

## 1. Framing and primitive types

### 1.1 Packet framing  [ref: `LEN`, `CB152`, `SB152`]

- A packet on the wire is **`[ubyte packetId][fields...]`**. There is no length prefix, no VarInt and no compression wrapper.
- The receiver finds where a packet ends only by knowing the field list for that id in that direction.
  `PreNettyLengthPrepender.decode` reads `readUnsignedByte()` as the id and looks up the reader for that id
  (`CB152`/`SB152`). The reader consumes exactly the packet's fields, and the number of bytes consumed is the packet length.
  If the buffer runs out (`IndexOutOfBoundsException`), the decoder rewinds to the id byte and waits for more data.
- An **unknown id is fatal**. ViaLegacy logs "Encountered undefined packet" and closes the channel. [not in ref] The
  vanilla 1.5.2 client also fails, with "Bad packet id N", and disconnects. So the bridge must **never send an id
  in a direction the client does not accept** (see section 2's direction column). A wrong field length desyncs
  the whole stream from that point on.
- The id is one unsigned byte, 0x00-0xFF (`PreNettyLengthRemover` writes `id & 255`).
- Encryption (section 3) encrypts the raw byte stream, ids included, once it is switched on. There is no other framing layer.

Implementation hint for the bridge (server side, reading C->S): either a blocking `DataInputStream` that reads
field by field (what vanilla does), or a non-blocking parser that tries a full parse and rewinds on underflow
(what ViaLegacy does). Both are valid because the format has no length prefix.

### 1.2 Primitive types  [ref: `PNT`, `T164`, `T176`]

| Name used here | Bytes | Encoding |
|---|---|---|
| `byte` | 1 | signed 8-bit (`readByte`) |
| `ubyte` | 1 | unsigned 8-bit (`readUnsignedByte`); same bits as `byte`, only the interpretation differs |
| `bool` | 1 | `0x00` = false, `0x01` = true (`readBoolean`: any non-zero reads as true) |
| `short` | 2 | signed 16-bit BE |
| `ushort` | 2 | unsigned 16-bit BE |
| `int` | 4 | signed 32-bit BE |
| `long` | 8 | signed 64-bit BE |
| `float` | 4 | IEEE-754 single, BE |
| `double` | 8 | IEEE-754 double, BE |
| `string16` | 2 + 2n | see 1.3 |
| `slot` | 2 or 5+2+k | see 1.5 |
| `metadata` | variable | see 1.6 |

### 1.3 `string16`  [ref: `T164/StringType.java`, `PNT.readString`]

```
short  n            // number of UTF-16 code units (Java chars), NOT bytes
n x  ushort char    // each char written with writeChar = UTF-16BE code unit
```
- `StringType.write`: `writeShort(s.length())`, then `writeChar(c)` for each `char`. Characters outside the BMP are
  sent as two surrogate code units (that is how Java `char` works, no special handling).
- The length is a signed short. `PNT.readString` loops `for i < s`, so a negative length would read 0 chars.
  Never send a negative length.
- There is no terminator and no modified-UTF-8.
- Formatting codes use the section sign `\u00A7` (`§`), sent as the code unit `0x00A7`.
- [not in ref] Vanilla 1.5.2 enforces maximum lengths on read and disconnects if a string exceeds them. Known limits:
  username 16, chat C->S 100, chat S->C 119, sign line 15, plugin channel 16 (20 in later versions). Keep under
  these. The exact per-packet maxima are **not** in the ref.

Example `"§1"` as string16: `00 02 00 A7 00 31`.

### 1.4 Byte arrays and their length prefixes

There is no generic byte-array type. Each packet defines its own length prefix:

| Where | Length prefix | Source |
|---|---|---|
| 0xFC / 0xFD key/token arrays | `short` (signed) length, then that many bytes | `PNT.readByteArray`, `Types.SHORT_BYTE_ARRAY` in `P164` |
| 0xFA plugin message data | `short` (signed) length, then data. A negative length means no data (`P164` treats `length < 0` as empty) | `CB152`/`SB152`, `P164` |
| 0x83 map data | `ushort` length in `CB152` (`readUnsignedShort`). `P164` reads it as a signed-short array. Identical for length < 32768 | `CB152`, `P164` |
| 0x33 chunk data | `int` compressed length | `CB152`, `T176/ChunkType` |
| 0x38 bulk chunk data | `int` compressed length | `CB152`, `T176/BulkChunkType` |
| 0x34 multi block change | `short` record count (read as `ushort`) **and** `int` data byte length | `T176/BlockChangeRecordArrayType` |
| 0x1D destroy entities | count byte, then `count x int` | `CB152` (reads `ubyte`), `T176/IntArrayType` (reads signed `byte`). **UNCLEAR** whether the count is signed; keep count <= 127 |
| 0x3C explosion records | `int` count, then `count x 3 bytes` | `CB152`, `P164` |
| NBT blob (slot, 0x84) | `short` length, `-1` = absent, else that many bytes of GZIP data | `T176/NbtType`, `PNT.readTag` |

### 1.5 Item slot (`slot`)  [ref: `T176/ItemType.java`, `T176/NbtType.java`, `PNT.readItemStack1_3_1`]

```
short id
if id >= 0:                // ItemType: id < 0 => empty (null). Write exactly -1 for empty.
    byte  count
    short damage           // metadata / durability
    short nbtLength        // -1 = no NBT
    if nbtLength >= 0:
        byte[nbtLength]    // GZIP-compressed (java.util.zip.GZIPOutputStream, RFC 1952) NBT
```
- **Every** non-empty slot carries the `nbtLength` short, whatever the item. This has been true since 1.3.1 (`readItemStack1_3_1`),
  unlike 1.0-1.2 where only some items had it (`readItemStack1_0`).
- The NBT inside the GZIP stream is a **named root tag** (`NBTIO.writeTag(out, nbt, true)`, a compound). [not in ref]
  Vanilla writes the root with an empty name `""`.
- `NbtType.write` with a null tag writes `-1`. To send "no NBT" send `FF FF`. Do not send `00 00`: an
  empty GZIP stream is not a valid tag.
- Empty slot on the wire: `FF FF` (2 bytes total).
- Slot arrays (0x68): `short count` then `count x slot` (`T176/ItemArrayType`).

### 1.6 Entity metadata (`metadata`)  [ref: `PNT.readEntityDataList1_4_4`, `T164/EntityDataTypes1_6_4.java`, `VV OldEntityDataType`]

A sequence of entries terminated by the byte `0x7F`:
```
loop:
    ubyte key
    if key == 0x7F: end
    type  = (key & 0xE0) >> 5      // top 3 bits
    index =  key & 0x1F            // low 5 bits (0..31)
    value according to type
```
Writing: `key = ((type << 5) | (index & 0x1F)) & 0xFF`, then the value, then finally `0x7F` (`VV OldEntityDataType`,
`EntityDataListType.write` always appends the terminator). Note that type 3 with index 31 would encode as 0x7F and
is therefore unusable.

| type | value | layout |
|---|---|---|
| 0 | byte | `byte` |
| 1 | short | `short` |
| 2 | int | `int` |
| 3 | float | `float` |
| 4 | string | `string16` |
| 5 | item | `slot` (1.5 format above, **with** the NBT short; `readEntityDataList1_4_4` calls `readItemStack1_3_1`) |
| 6 | position | `int x, int y, int z` (`Types.VECTOR` = 3 ints) |

An empty metadata list is the single byte `7F`.

1.5.2 metadata indexes **that differ from 1.6+** [ref: `protocol/release/r1_5_2tor1_6_1/data/EntityDataIndex1_5_2.java`,
constructor `(entityType, oldIndex(1.5.2), oldType, [newIndex], newType)`]:

| Entity | 1.5.2 index | 1.5.2 type | meaning |
|---|---|---|---|
| living base | 5 | string | name tag |
| living base | 6 | byte | name tag visibility |
| living base | 8 | int | potion effect colour |
| living base | 9 | byte | potion effect ambient |
| living base | 10 | byte | arrows in body |
| player | 17 | byte | absorption hearts (float in 1.6) |
| boat, minecart | 19 | int | damage taken (float in 1.6) |
| wither, ender dragon | 16 | int | health |
| wolf | 18 | int | health |

Unchanged indexes, from `protocol/release/r1_7_6_10tor1_8/data/EntityDataIndex1_7_6.java` (by inference: they are not
in the 1.5.2 rewrite table, so they are the same in 1.5.2): 0 = entity flags byte, 1 = air short; dropped item
entity: index 10 = item slot (`ITEM_ITEM`; `Protocolr1_4_4_5Tor1_4_6_7` spawns items as object type 2 plus metadata
index 10). There is **no** health float at index 6 in 1.5.2. Player health is only sent through 0x08.

### 1.7 Coordinate conventions

- Entity absolute positions (0x14, 0x17, 0x18, 0x22, 0x47, 0x1A) are `int` = block coordinate x 32 (fixed point).
  [ref: `P125` ADD_PLAYER handler divides by `32.0D`]
- Relative moves (0x1F, 0x21) are `byte` deltas in 1/32 block. [not in ref for 1.5.2 specifically]
- Velocities (0x17 extra, 0x18, 0x1C) are `short` = blocks/tick x 8000. [ref: `Protocolr1_4_4_5Tor1_4_6_7` converts old byte
  motion with `/128F*8000F`]
- Named sound coordinates (0x3E) are `int` = block coordinate x 8. Pitch `ubyte` = pitch x 63. [ref:
  `protocol/release/r1_2_4_5tor1_3_1_2/storage/EntityTracker.java` lines ~157-174]
- Angles (`byte` yaw/pitch/head yaw) are degrees x 256/360. [not in ref]
- Block position types [ref: `T176/BlockPositionVarYType`]: always `int x`, then Y in the packet-specific width, then `int z`.
  Y widths used: `byte` (0x11), `ubyte` (0x35, 0x3D, 0x0E, 0x0F), `short` (0x36, 0x82, 0x84), `int` (0x06, 0x19, 0x37).

### 1.8 Chunk data: 0x33 Map Chunk and 0x38 Map Chunk Bulk  [ref: `T176/ChunkType.java`, `T176/BulkChunkType.java`, `EBS`, `VV NibbleArray/ChunkSection`]

#### Compression
- Both packets use **zlib** (`java.util.zip.Deflater`/`Inflater` defaults = RFC 1950 zlib stream with header and
  Adler-32). This is not raw deflate and not GZIP (GZIP is only for NBT).
- The length field is the **compressed** length.

#### 0x33 Map Chunk (S->C)
```
int     chunkX
int     chunkZ
bool    groundUpContinuous     // "fullChunk"; true => includes biome array
ushort  primaryBitMask         // bit i set => section i (y = 16*i .. 16*i+15) present
ushort  addBitMask             // bit i set => section i has an "add" (block id bits 8..11) array
int     compressedSize
byte[compressedSize] zlibData
```
13 + 4 + compressedSize bytes (`CB152`: `skipBytes(13)`, then `readInt`). In 1.5.2 there is **no** extra unused int
(`ChunkType.readUnusedInt` is empty here; only `Types1_2_4` overrides it).

**Sky light presence is not signalled in 0x33.** It depends on the current dimension: overworld (0) has sky light,
nether (-1) and end (1) do not. [ref: `Types1_7_6.getChunk(Environment)` picks `CHUNK_WITH_SKYLIGHT` only for
`Environment.NORMAL`; `P164` takes the environment from 0x01/0x09] A mismatch makes the client misparse the
decompressed buffer.

**Unload a chunk**: `groundUp = true`, `primaryBitMask = 0`, `addBitMask = 0` (`ChunkType.read` returns early for
this case). The ref still inflates into a buffer of `getSize(0,0,true,..)` = 256 bytes. [not in ref] Vanilla 1.5.2
sends the zlib of a 256-byte biome array here. Sending `deflate(256 zero bytes)` is the safe choice. Whether a
zero-length payload is accepted by the 1.5.2 client is **UNCLEAR**.

#### Decompressed layout (shared by 0x33 and each chunk in 0x38)
For `n = bitCount(primaryBitMask)` and `m = bitCount(addBitMask)`, sections in ascending order (i = 0..15), each
array covering **all** present sections before the next array starts (`ChunkType.deserialize`/`serialize`):

1. Block ID LSB: for each section in primary: 4096 bytes (`byte` = low 8 bits of block id)
2. Block metadata: for each section in primary: 2048 bytes (nibbles)
3. Block light: for each section in primary: 2048 bytes (nibbles)
4. Sky light: **only if the dimension/flag has sky light**, for each section in primary: 2048 bytes
5. Add (block id bits 8-11, "MSB"): for each section in **addBitMask**: 2048 bytes (nibbles)
6. Biomes: **only if groundUpContinuous**: 256 bytes, one `ubyte` biome id per column

Total size (`ChunkType.getSize`): `n*(4096+2048+2048) + (skylight ? n*2048 : 0) + m*2048 + (groundUp ? 256 : 0)`.

Index inside a 4096-entry section array: `index = (y << 8) | (z << 4) | x` with x,y,z in 0..15 (`VV ChunkSection.index`).
Nibble arrays: byte `index >> 1`; **even index = low nibble, odd index = high nibble** (`VV NibbleArray.get/set`).
Full block id = `lsb[index] & 0xFF | (add.get(index) << 8)` (`EBS.getBlockId`). In 1.5.2 all block ids are below 256
(see section 4.6), so `addBitMask` can always be 0.
Biome array index: [not in ref] `z * 16 + x`. The ref copies the 256 bytes as they are.

When `groundUp = false`, only the sections in `primaryBitMask` are replaced and there are no biomes.

#### 0x38 Map Chunk Bulk (S->C)
```
short   chunkCount
int     compressedSize
bool    skyLightSent            // applies to ALL chunks in this packet
byte[compressedSize] zlibData   // ONE zlib stream: concatenation of every chunk's decompressed data (layout above)
chunkCount x {
    int    chunkX
    int    chunkZ
    ushort primaryBitMask
    ushort addBitMask
}
```
(`CB152`: `readShort`, `readInt`, `readBoolean`, data, then `chunkCount x 12` bytes. `BulkChunkType.read/write`.)
- Order: the compressed data comes **before** the per-chunk meta array.
- Each chunk in the bulk is implicitly `groundUp = true`, so **each one includes its 256 biome bytes**
  (`BulkChunkType.read` calls `getSize(..., true, hasSkyLight)` and `deserialize(..., true, ...)`).
- Chunks are concatenated in the same order as the meta array.
- Unlike 0x33, sky-light presence is the explicit `bool` here. (1.4.4/1.4.5 lacked this bool,
  `Protocolr1_4_4_5Tor1_4_6_7`. 1.5.2 has it.)

---

## 2. Packet table (every id used in 1.5.2)

Direction: **S->C** = server to client (`CB152`), **C->S** = client to server (`SB152`). An id listed for only one
direction must never be sent the other way. "Fixed size" = bytes after the id byte, from the `CB152`/`SB152` reader
(`+str` = plus `string16`s, `+slot`, `+meta`, `+var`). Field-name sources are in the last column.

`1.5.2 vs 1.6` notes are from `P152`.

| ID | Dir | Name | Fields, in order | Fixed size | Source |
|---|---|---|---|---|---|
| 0x00 | both | Keep Alive | `int id` | 4 | CB152/SB152, P176 ("key") |
| 0x01 | S->C | Login Request | `int entityId, string16 levelType, byte gameMode, byte dimension, byte difficulty, byte worldHeight(unused), byte maxPlayers` | 4+str+5 | P152, P164 |
| 0x01 | C->S | (Login) | same layout as S->C. **UNCLEAR**: listed in SB152 but no handler maps it. [not in ref] The 1.3+ client does not send it. Accept and ignore | 4+str+5 | SB152 |
| 0x02 | C->S | Handshake | `ubyte protocolVersion (61), string16 username, string16 serverHost, int serverPort` | 1+str+str+4 | SB152, P164 (`CLIENT_PROTOCOL`), P125 |
| 0x03 | both | Chat Message | `string16 message`. Plain legacy text with `§` codes, **not JSON** (P152 converts it to 1.6 JSON) | str | P152, P164 |
| 0x04 | S->C | Time Update | `long worldAge, long timeOfDay`. A negative timeOfDay freezes the day cycle on the client | 16 | CB152, P131 (`time`, `time % 24000`), `protocol/alpha/a1_0_16_2toa1_0_17_1_0_17_4/task/TimeLockTask.java` (negative = locked) |
| 0x05 | S->C | Entity Equipment | `int entityId, short slot, slot item`. [not in ref] slot: 0 held, 1 boots, 2 leggings, 3 chestplate, 4 helmet | 6+slot | P164, P176 |
| 0x06 | S->C | Spawn Position | `int x, int y, int z` | 12 | P176 (`BLOCK_POSITION_INT`) |
| 0x07 | C->S | Use Entity | `int userEntityId (own player id), int targetEntityId, byte mouseButton`: 0 = interact (right click), 1 = attack (left click) | 9 | P164 (writes player id first), P176 (mode 0/1) |
| 0x08 | S->C | Update Health | `short health` (half hearts, 0..20), `short food, float saturation`. **1.5.2: health is short**, 1.6 made it float | 8 | P152 |
| 0x09 | S->C | Respawn | `int dimension, byte difficulty, byte gameMode, short worldHeight, string16 levelType` | 8+str | P164, P125 |
| 0x09 | C->S | (Respawn) | same layout. **UNCLEAR**: listed in SB152 but unused. The 1.5.2 client respawns with 0xCD | 8+str | SB152 |
| 0x0A | both | Player (on ground) | `bool onGround` | 1 | P164 |
| 0x0B | C->S | Player Position | `double x, double y (feet), double stance (= y + 1.62), double z, bool onGround` | 33 | P164, P176 (stance = y + 1.62) |
| 0x0B | S->C | Player Position | `double x, double stance (eye/`y+1.62`), double y (feet), double z, bool onGround`. **Order of the 2nd/3rd doubles is swapped relative to C->S**, see note N1 | 33 | P164 (`x, stance, y, z`) |
| 0x0C | both | Player Look | `float yaw, float pitch, bool onGround` | 9 | P164 |
| 0x0D | C->S | Player Position & Look | `double x, double y (feet), double stance, double z, float yaw, float pitch, bool onGround` | 41 | P164, P176 |
| 0x0D | S->C | Player Position & Look | `double x, double stance (eyes), double y (feet), double z, float yaw, float pitch, bool onGround` (note N1) | 41 | P164 |
| 0x0E | C->S | Player Digging | `ubyte status, int x, ubyte y, int z, ubyte face`. status 0-5 maps 1:1 to 1.8 (0 start, 1 cancel, 2 finish, 3 drop stack, 4 drop item, 5 release use item, e.g. shoot bow or finish eating) | 11 | SB152, P176 (`PLAYER_ACTION`, direct mapping) |
| 0x0F | C->S | Player Block Placement | `int x, ubyte y, int z, ubyte direction, slot heldItem, ubyte cursorX, ubyte cursorY, ubyte cursorZ`. direction 255 = "use item, no block" (P161 tests `direction != 255`). [not in ref] Then x=y=z=-1. cursor = hit offset x 16 | 10+slot+3 | P164, P161 |
| 0x10 | both | Held Item Change | `short slot` (0..8 hotbar) | 2 | P164 (`SHORT` -> 1.7 `BYTE`) |
| 0x11 | S->C | Use Bed | `int entityId, byte unknown (send 0; P164 drops the packet if != 0), int x, byte y, int z` | 14 | P164 (`BLOCK_POSITION_BYTE`) |
| 0x12 | both | Animation | `int entityId, byte animation`. C->S: 1 = swing arm. S->C: 0 none, 1 swing arm, 2 damage, 3 leave bed, 5 eat food, 6 critical, 7 magic critical (4 is ignored by the ref) | 5 | P164 (`ANIMATE` remap), P176 (swing = 1) |
| 0x13 | C->S | Entity Action | `int entityId, byte actionId`: 1 crouch, 2 uncrouch, 3 leave bed, 4 start sprint, 5 stop sprint. **1.5.2 has no trailing int** (1.6 added a jump-boost int) | 5 | SB152, P152 (`read(INT)` removed, `> 5` cancelled), P176 (`action + 1`) |
| 0x14 | S->C | Spawn Named Entity | `int entityId, string16 playerName, int x, int y, int z, byte yaw, byte pitch, short currentItem (item id, 0 = none; read as ushort), metadata` | 4+str+16+meta | P152, P164 |
| 0x16 | S->C | Collect Item | `int collectedEntityId, int collectorEntityId` | 8 | P152, P176 |
| 0x17 | S->C | Spawn Object/Vehicle | `int entityId, byte type, int x, int y, int z, byte pitch, byte yaw, int data`, then **if data > 0**: `short velX, short velY, short velZ` | 23 (+6) | CB152 (`if (i > 0) skip 6`), P164, P147. See note N2 |
| 0x18 | S->C | Spawn Mob | `int entityId, ubyte type, int x, int y, int z, byte yaw, byte pitch, byte headYaw, short velX, short velY, short velZ, metadata` | 26+meta | P152, P164 |
| 0x19 | S->C | Spawn Painting | `int entityId, string16 title, int x, int y, int z, int direction` | 4+str+16 | P152, P164 |
| 0x1A | S->C | Spawn Experience Orb | `int entityId, int x, int y, int z, short count` | 18 | P152, P164 |
| 0x1C | S->C | Entity Velocity | `int entityId, short velX, short velY, short velZ` | 10 | P176 |
| 0x1D | S->C | Destroy Entity | `byte count, count x int entityId` | 1+4n | CB152, T176/IntArrayType (signedness UNCLEAR, see 1.4) |
| 0x1E | S->C | Entity | `int entityId` | 4 | P176 |
| 0x1F | S->C | Entity Relative Move | `int entityId, byte dx, byte dy, byte dz` | 7 | P176 |
| 0x20 | S->C | Entity Look | `int entityId, byte yaw, byte pitch` | 6 | P176 |
| 0x21 | S->C | Entity Look and Relative Move | `int entityId, byte dx, byte dy, byte dz, byte yaw, byte pitch` | 9 | P176 |
| 0x22 | S->C | Entity Teleport | `int entityId, int x, int y, int z, byte yaw, byte pitch` | 18 | P176 |
| 0x23 | S->C | Entity Head Look | `int entityId, byte headYaw` | 5 | P176 |
| 0x26 | S->C | Entity Status | `int entityId, byte status` | 5 | P125 |
| 0x27 | S->C | Attach Entity | `int ridingEntityId, int vehicleEntityId` (-1 = detach). **1.5.2 has no leash byte** (1.6 adds `ubyte`) | 8 | P152 (`create(UNSIGNED_BYTE)`), P125 (detach = -1) |
| 0x28 | S->C | Entity Metadata | `int entityId, metadata` | 4+meta | P152, P164 |
| 0x29 | S->C | Entity Effect | `int entityId, byte effectId, byte amplifier, short duration` | 8 | P176 |
| 0x2A | S->C | Remove Entity Effect | `int entityId, byte effectId` | 5 | P176 |
| 0x2B | S->C | Set Experience | `float experienceBar, short level, short totalExperience` | 8 | P176 |
| 0x33 | S->C | Map Chunk | see 1.8 | 17+var | CB152, T176/ChunkType |
| 0x34 | S->C | Multi Block Change | `int chunkX, int chunkZ, short recordCount, int dataSize (= recordCount*4), records`: each record `short pos = (x<<12)|(z<<8)|y` (x,z 0..15 within the chunk, y 0..255), `short block = (blockId<<4)|meta` | 14+var | CB152, T176/BlockChangeRecordArrayType (`IdAndData.fromRawData`) |
| 0x35 | S->C | Block Change | `int x, ubyte y, int z, short blockId (read as ushort), ubyte metadata` | 12 | P164 |
| 0x36 | S->C | Block Action | `int x, short y, int z, byte byte1, byte byte2, short blockId` | 14 | P164 |
| 0x37 | S->C | Block Break Animation | `int entityId, int x, int y, int z, byte destroyStage` | 17 | P164 |
| 0x38 | S->C | Map Chunk Bulk | see 1.8 | 7+var+12n | CB152, T176/BulkChunkType |
| 0x3C | S->C | Explosion | `double x, double y, double z, float radius, int recordCount, recordCount x (byte dx, byte dy, byte dz), float motionX, float motionY, float motionZ` | 28+3n+12 | P164 |
| 0x3D | S->C | Sound/Particle Effect | `int effectId, int x, ubyte y, int z, int data, bool disableRelativeVolume`. For effect 2001 (block break) data = `blockId & 4095 | (meta << 12)` | 18 | P164 |
| 0x3E | S->C | Named Sound Effect | `string16 soundName (1.5.2 names, e.g. those mapped in rewriter/SoundRewriter), int x*8, int y*8, int z*8, float volume, ubyte pitch(*63)` | str+17 | P152, P164, `r1_5_2tor1_6_1/rewriter/SoundRewriter.java` |
| 0x3F | S->C | Particle | `string16 name, float x, float y, float z, float offsetX, float offsetY, float offsetZ, float speed, int count`. Block particles use the names `tilecrack_<id>_<meta>` | str+32 | P164 (added in 1.5: P147 enum diff) |
| 0x46 | S->C | Change Game State | `byte reason, byte value`. reason 1 = begin rain, 2 = end rain, 3 = change game mode (value = mode). [not in ref] 0 = invalid bed, 4 = enter credits | 2 | P164, P176 |
| 0x47 | S->C | Spawn Global Entity (thunderbolt) | `int entityId, byte type (1 = lightning), int x, int y, int z` | 17 | P164 |
| 0x64 | S->C | Open Window | `ubyte windowId, ubyte inventoryType, string16 title, ubyte slotCount, bool useProvidedTitle`. Types 0 chest, 1 workbench, 2 furnace, 3 dispenser, 4 enchanting, 5 brewing, 6 villager, 7 beacon, 8 anvil, 9 hopper, 10 dropper (11 = horse is 1.6 only and would add an int) | 2+str+2 | P147 (added `useProvidedTitle` in 1.5), P164, P176 (type list) |
| 0x65 | both | Close Window | `byte windowId` | 1 | P164 |
| 0x66 | C->S | Click Window | `byte windowId, short slot, byte button, short actionNumber, byte mode, slot clickedItem`. mode 0 click, 1 shift-click, 2 number key, 3 middle click, 4 drop (Q) (button 0 = one, 1 = stack), 5 drag (button 0 start, 1 add slot, 2 end, slot -999 for start/end), 6 double click. slot -999 = outside the window | 7+slot | P147 (mode semantics 4/5), P164, P176. [not in ref] meanings of 0-3 and 6 |
| 0x67 | S->C | Set Slot | `byte windowId, short slot, slot item`. windowId -1 + slot -1 = cursor item [not in ref] | 3+slot | P164, P176 |
| 0x68 | S->C | Set Window Items | `byte windowId, short count, count x slot` | 3+var | P164 |
| 0x69 | S->C | Update Window Property | `ubyte windowId, short property, short value` | 5 | P176 |
| 0x6A | both | Confirm Transaction | `byte windowId, short actionNumber, bool accepted` | 4 | CB152/SB152 sizes. Names [not in ref] (no handler names the fields) |
| 0x6B | both | Creative Inventory Action | `short slot, slot item` | 2+slot | P164, P176 |
| 0x6C | C->S | Enchant Item | `byte windowId, byte enchantment (0..2)` | 2 | SB152 size. Names [not in ref] |
| 0x82 | both | Update Sign | `int x, short y, int z, string16 line1..line4` | 10+4str | P164, P176 |
| 0x83 | S->C | Item Data (map) | `short itemId, short itemDamage (map id), ushort length, byte[length] data`. data[0] = 0: column `(byte startX, byte startY, pixels...)`. data[0] = 1: icons, 3 bytes each `(nibbles, x, z)`. data[0] = 2: `byte scale`. See note N4 | 6+var | CB152, P164, P176 |
| 0x84 | S->C | Update Tile Entity | `int x, short y, int z, byte action, short nbtLength, byte[nbtLength] gzippedNbt` (-1 = none) | 11+2+var | P164, PNT.readTag |
| 0xC8 | S->C | Increment Statistic | `int statisticId, byte amount`. **1.5.2: byte** (1.6: int) | 5 | P152 |
| 0xC9 | S->C | Player List Item | `string16 playerName, bool online, short ping` | str+3 | P164 |
| 0xCA | both | Player Abilities | `byte flags, byte flyingSpeed, byte walkingSpeed`. flags: 1 invulnerable, 2 flying, 4 allow flying, 8 creative. Speeds are `(byte)(f * 255)`. Defaults fly 0.05 gives 12, walk 0.1 gives 25. **1.5.2: bytes** (1.6: floats) | 3 | P152, P125 |
| 0xCB | both | Tab-complete | C->S: `string16 text` (the chat line so far). S->C: `string16 matches`, all matches joined with `\0` (U+0000) | str | P164 (`split("\0")`) |
| 0xCC | C->S | Client Settings | `string16 locale, byte viewDistance (0 far, 1 normal, 2 short, 3 tiny), byte chatFlags, byte difficulty, bool showCape`. chatFlags = `chatVisibility (0 full, 1 commands only, 2 hidden) | (colors ? 1 : 0) << 3` | str+4 | P164, P131 |
| 0xCD | C->S | Client Status | `byte payload`: 0 = initial spawn (sent once after login), 1 = respawn after death | 1 | P164 (writes 0 after login, writes 1 for respawn), P125 |
| 0xCE | S->C | Scoreboard Objective | `string16 objectiveName, string16 displayText, byte mode` (0 create, 1 remove, 2 update text) | 2str+1 | CB152, P164 (scoreboard added in 1.5: P147 enum diff). Mode meanings [not in ref] |
| 0xCF | S->C | Update Score | `string16 itemName (player), byte mode`. **if mode != 1**: `string16 objectiveName, int value`. mode 0 = create/update, 1 = remove | str+1(+str+4) | CB152 (`b != 1`). P164 uses `mode == 0`, which only differs for modes other than 0/1; send only 0 or 1 |
| 0xD0 | S->C | Display Scoreboard | `byte position (0 list, 1 sidebar, 2 below name), string16 objectiveName` | 1+str | CB152, P164. Positions [not in ref] |
| 0xD1 | S->C | Teams | `string16 teamName, byte mode`. **if mode 0 or 2**: `string16 displayName, string16 prefix, string16 suffix, byte friendlyFire`. **if mode 0, 3 or 4**: `short playerCount, playerCount x string16`. mode 0 create, 1 remove, 2 update info, 3 add players, 4 remove players | var | CB152, P164. Mode/flag meanings [not in ref]: friendlyFire bit0 = friendly fire on, bit1 = see invisible teammates |
| 0xFA | both | Plugin Message | `string16 channel, short length, byte[length] data` | str+2+n | CB152/SB152, P152, P164 |
| 0xFC | C->S | Encryption Key Response | `short secretLength, byte[] encryptedSharedSecret, short tokenLength, byte[] encryptedVerifyToken` | 4+var | SB152, P164 |
| 0xFC | S->C | Encryption Key Response (ack) | same layout, **both arrays empty**: `00 00 00 00` | 4 | CB152, P164 (reads two arrays and discards them), P125 (writes two empty arrays) |
| 0xFD | S->C | Encryption Key Request | `string16 serverId, short pubKeyLength, byte[] publicKey, short tokenLength, byte[] verifyToken` | str+4+var | CB152, P164 |
| 0xFE | C->S | Server List Ping | `byte magic` (always 1) | 1 | SB152, P152 (writes `byte 1`). See 3.1 |
| 0xFF | both | Disconnect/Kick | `string16 reason` (plain text, not JSON) | str | CB152/SB152, P164 (client sends "Quitting" on close) |

All other ids are **not defined in 1.5.2**. In particular these exist in other versions and must **not** be sent to a
1.5.2 client: 0x15 (removed in 1.4.6), 0x1B (1.6 steer vehicle), 0x2C (1.6 entity properties), 0x85 (1.6.2
sign-editor open; the 1.5.2 client opens the sign GUI itself when placing a sign, which is why `P161` synthesises
0x85 only for newer clients).

### Notes

**N1, position Y/stance order.** [ref: `P164` S->C handlers read `x, "stance", "y", z` and keep the 2nd double as
the 1.7 eye-level Y; `P176`/`P164` C->S send `x, y, stance, z` with `stance = y + 1.62`.]
- C->S 0x0B/0x0D: `x, feetY, stance(=feetY+1.62), z`.
- S->C 0x0B/0x0D: `x, eyeY(=feetY+1.62), feetY, z`.
[not in ref] The 1.5.2 client answers a S->C 0x0D by echoing its position back as a C->S 0x0D. Vanilla
servers kick for "Illegal stance" if `stance - y` is outside about [0.1, 1.65].

**N2, 0x17 pitch/yaw label.** `P164` names the two bytes `pitch, yaw`. `P147` names the same bytes `yaw, pitch`.
The ref is inconsistent. The byte layout (two bytes after z) is not in doubt. [not in ref] Vanilla 1.5.2 writes
pitch first. The `data` field is object-specific: falling block = `blockId | (meta << 16)` (`P164`); minecart subtype
via data (`P147`); for projectiles, the thrower entity id. Velocity shorts follow **only** when `data > 0`
(strictly positive; 0 and negative mean no velocity).

**N3, 0xFA payloads seen in the ref** (all with the outer `short length` covering the whole payload):
- `MC|TPack` S->C: UTF-8 bytes `"<url>\0<resolution>"` (P152 splits on `\0` and accepts only resolution `"16"`).
- `MC|TrList` S->C: `int windowId, ubyte count`, then per trade: `slot input1, slot output, bool hasSecondInput,
  [slot input2], bool disabled` (P164).
- `MC|BEdit` / `MC|BSign` C->S: one `slot` (the book) (P164).
- `MC|AdvCdm` C->S: `int x, int y, int z` + command string. **UNCLEAR**: the ref passes the newer string through
  unchanged and does not show its 1.5.2 encoding. [not in ref] Vanilla 1.5.2 reads it as `string16`.
- [not in ref] Other 1.5.2 vanilla channels: `MC|Beacon`, `MC|ItemName`, `MC|TrSel`, `REGISTER`.

**N4, map icons.** The icon byte packs two nibbles. `P176` names them `direction<<4 | type`. [not in ref] My
understanding of vanilla is high nibble = icon type, low nibble = rotation. The ref passes the byte through, so the
layout is not in doubt but the **naming is UNCLEAR**. Verify against a client.

---

## 3. Server list ping, login and encryption

### 3.1 0xFE server list ping  [ref: `SB152`, `P152`, `P131`, `P164`]

What a 1.5.2 client sends: **`FE 01`** (2 bytes) on a fresh TCP connection. `SB152.SERVER_PING` reads exactly 1 byte
after the id, and `P152` rewrites the 1.6 ping to the single byte `1`. There is no `MC|PingHost` plugin message (that
is 1.6+, see `ServerboundPackets1_6_4.SERVER_PING` and `P164`). For robustness, also accept a bare `FE` with nothing
after it (older clients). The ref does not show this case for 1.5.2.

What the server must answer: a single **0xFF kick** whose `string16` reason is
```
"§1" + "\0" + protocolVersion + "\0" + versionName + "\0" + motd + "\0" + onlinePlayers + "\0" + maxPlayers
```
- Exact construction: `P131` line ~73: `"§1\0" + version + "\0" + name + "\0" + motd + "\0" + online + "\0" + max`.
- Field positions as the consumer splits them on `"\0"` (U+0000): `[0]="§1"`, `[1]` protocol (decimal, `"61"`),
  `[2]` version name, `[3]` MOTD, `[4]` online (decimal), `[5]` max (decimal) (`P164` STATUS_RESPONSE parsing).
- For 1.5.2: protocol `61`, name `"1.5.2"` (`api/LegacyProtocolVersion.java`: `registerLegacy(RELEASE_INITIAL, 61, "1.5.2")`).
- `\0` is the code unit `0x0000` inside the string16. `§` is `0x00A7`.
- Then close the socket.
- [not in ref] The vanilla 1.5.2 client shows the version name in red (incompatible) when field [1] != 61.
  A reason **without** the `§1` prefix is read as the pre-1.4 format `motd§online§max` (see `P131`, which converts that
  format). MOTD must not contain `\0`, and for the old format also not `§`.

Byte example (MOTD "A", 0/20):
```
FF  00 12
00 A7 00 31 00 00  00 36 00 31 00 00  00 31 00 2E 00 35 00 2E 00 32 00 00
00 41 00 00  00 30 00 00  00 32 00 30
```
(18 chars = `0x0012`.)

### 3.2 Login sequence

Order on the wire (C = client, S = bridge):

| # | Dir | Packet | Notes |
|---|---|---|---|
| 1 | C->S | **0x02 Handshake** `ubyte 61, string16 username, string16 host, int port` | [ref: SB152, P164 `CLIENT_PROTOCOL` writes `protocol id, user name, hostname, port`]. [not in ref] If protocol != 61, vanilla kicks with 0xFF ("Outdated client!"/"Outdated server!") |
| 2 | S->C | **0xFD Encryption Request** `string16 serverId, short len + publicKey, short len + verifyToken` | [ref: CB152, P164]. `serverId == "-"` means "no authentication": ViaLegacy sets `authenticate = !serverHash.equals("-")` (P164). [not in ref] Online mode: `serverId` = random string (vanilla `Long.toString(random.nextLong(), 16)`). publicKey = X.509 SubjectPublicKeyInfo DER of a 1024-bit RSA key (162 bytes). verifyToken = 4 random bytes |
| 3 | C->S | **0xFC Encryption Response** `short len + RSA(sharedSecret), short len + RSA(verifyToken)` | [ref: SB152, P176 maps the 1.8 key packet straight to two short arrays]. [not in ref] RSA/ECB/PKCS1Padding with the server key, so each is 128 bytes. The shared secret is 16 random bytes. The server must decrypt the token and compare it with what it sent |
| 4 | S->C | **0xFC Encryption Response ack** `00 00 00 00` (two empty arrays) | [ref: P125 writes `SHORT_BYTE_ARRAY new byte[0]` twice; P164 reads and discards both] |
| 5 | C->S | **0xCD Client Status** `byte 0` | [ref: P164 SHARED_KEY handler: when the client side has received S->C 0xFC it enables decryption and sends `CLIENT_COMMAND byte 0`]. Encrypted |
| 6 | S->C | **0x01 Login Request** `int entityId, string16 levelType, byte gameMode, byte dimension, byte difficulty, byte worldHeight, byte maxPlayers` | [ref: P152, P164]. Encrypted. See 3.4 |
| 7 | S->C | world setup | see 3.5 |

#### AES/CFB8 switch points
[ref, partial] ViaLegacy enables **decryption of S->C** at the moment it receives the server's 0xFC (`P164` SHARED_KEY
handler calls `EncryptionProvider.enableDecryption` and then sends 0xCD). The actual cipher lives in an abstract provider
(`protocol/release/r1_6_4tor1_7_2_5/provider/EncryptionProvider.java`), so the details below are **[not in ref]**
(vanilla 1.5.2 `TcpConnection` behaviour):

- **C->S**: plaintext up to and including the client's 0xFC (step 3). The client switches its output to encrypted
  immediately after writing that packet. The first encrypted byte the server reads is the 0xCD id (step 5).
  The server must enable input decryption **right after it has parsed the client's 0xFC**.
- **S->C**: plaintext up to and including the server's empty 0xFC ack (step 4). The server switches its output to
  encrypted immediately after writing it. The client enables input decryption right after reading it.
- Cipher: `AES/CFB8/NoPadding`, key = the 16-byte shared secret, **IV = the same 16 bytes**. One cipher instance per
  direction, running continuously over the whole stream. It is never reset per packet.
- Encryption is part of the vanilla 1.5.2 flow **even in offline mode** (serverId `"-"`). ViaLegacy has a fallback
  for servers that skip 0xFD and send 0x01 directly ("Server skipped LOGIN state", P164). **UNCLEAR** whether a
  vanilla 1.5.2 client accepts that. Do the full exchange.

#### Server hash and checkserver.jsp  [not in ref]
The ref has no 1.3+ session-verification code: `P164` only flags `authenticate`, and the old `OldAuthProvider` is
pre-1.3 and not present as source. My understanding of vanilla 1.5.2:
```
digest = SHA-1( serverId.getBytes(ISO_8859_1) || sharedSecret(16 bytes, decrypted) || publicKey.getEncoded() )
hash   = new java.math.BigInteger(digest).toString(16)   // signed two's complement, may start with '-', no zero padding
```
- Client (when `serverId != "-"`) calls `http://session.minecraft.net/game/joinserver.jsp?user=<name>&sessionId=<session>&serverId=<hash>`.
- Server calls `http://session.minecraft.net/game/checkserver.jsp?user=<urlencoded username>&serverId=<urlencoded hash>`,
  and the body `YES` means verified. Anything else: kick ("Failed to verify username!").
- These legacy endpoints are very likely gone today (not verified). For a bridge, plan on **offline mode**: send
  serverId `"-"` and skip the HTTP call.

### 3.3 Kick at any time
`0xFF string16 reason`, then close. Plain text. Can be sent before encryption (e.g. ping response, bad protocol) or
after (encrypted like everything else).

### 3.4 0x01 Login Request field values
[ref: types from P152/P164. Values marked otherwise]
- `entityId`: the client's own entity id. Use the same id in 0x07, 0x13 and so on.
- `levelType`: [not in ref] `"default"`, `"flat"`, `"largeBiomes"`, `"default_1_1"`.
- `gameMode`: [not in ref] 0 survival, 1 creative, 2 adventure; bit 0x08 = hardcore.
- `dimension`: -1 nether, 0 overworld, 1 end. This decides whether 0x33 chunks carry sky light (1.8).
- `difficulty`: 0..3.
- `worldHeight`: ignored by the ref ("world height", read and dropped). [not in ref] Vanilla sends `(byte)256 = 0`.
- `maxPlayers`: shown in the tab list layout.

### 3.5 After login  [not in ref; vanilla 1.5.2 order]
Typical vanilla sequence after 0x01: 0x06 spawn position, 0xCA abilities, 0x10 held slot, scoreboard 0xCE-0xD1, 0x04
time (plus 0x46 reason 1 if raining), 0x0D position & look, 0xC9 player list, 0x68 inventory, chunks 0x38/0x33.
The client sits on "Downloading terrain" until it receives an S->C **0x0D**, and it echoes 0x0D back. Send the
chunk the player stands in **before** the 0x0D, otherwise the player falls into an unloaded chunk.

---

## 4. Special packets and rules

### 4.1 Keep-alive 0x00  [ref: CB152/SB152 `skipBytes(4)`, P176 `INT` "key"]
The id is an `int` (4 bytes, signed). The server sends a random int and the client replies with the same int. [not
in ref] Vanilla sends one about every second (every 20 ticks) and a client drops the connection after about 60 s
without receiving anything. Send keep-alives and/or other traffic regularly.

### 4.2 Disconnect 0xFF
`string16 reason`, both directions. C->S: the client sends it when quitting (`P164` sends `"Quitting"` on close).
S->C: kick. The ping response (3.1) is also an 0xFF.

### 4.3 Plugin message 0xFA
`string16 channel, short length, byte[length]`. The length is signed. Treat a negative length as no data
(`P164`). Known channels: note N3.

### 4.4 Tab complete 0xCB
C->S `string16` (current chat input). S->C a single `string16` with all candidates joined by `\0`. [not in ref] Vanilla
sends the reply even when there are no matches (empty string).

### 4.5 Client settings 0xCC
`string16 locale, byte viewDistance, byte chatFlags, byte difficulty, bool showCape` (`P164` builds
`mask = chatVisibility | colors<<3`. `P131` is the reverse). Fixed 4 bytes after the string (SB152).

### 4.6 Scoreboard 0xCE-0xD1
Added in 1.5 (`P147`: `ClientboundPackets1_4_6` lacks ids 206-209 that `CB152` has). Layouts are in the table.
Conditionals (from `CB152`, which decides packet boundaries and so is authoritative here):
- 0xCF: the extra `string16 + int` is present iff `mode != 1`.
- 0xD1: `displayName, prefix, suffix, byte` iff `mode == 0 || mode == 2`; `short count + names` iff `mode == 0 || 3 || 4`.

### 4.7 Block and item ids (numeric, no namespaced ids, no flattening)
[ref: `protocol/release/r1_5_2tor1_6_1/rewriter/ItemRewriter.java` (ids that do NOT exist in 1.5.2),
`protocol/release/r1_4_6_7tor1_5_0_1/rewriter/ItemRewriter.java` (ids added in 1.5), `api/data/BlockList1_6.java`,
`api/data/ItemList1_6.java`]
- Blocks/terrain: id 0-255 range, metadata 0-15. **Highest block id in 1.5.2 = 158 (dropper).** 146-158 were added in
  1.5 (trapped chest, gold/iron pressure plates, comparator 149/150, daylight sensor, redstone block, nether quartz ore,
  hopper, quartz block, quartz stairs, activator rail, dropper). **159 (stained clay) and 170-173 (hay, carpet,
  hardened clay, coal block) do not exist** (1.6). 160-169 do not exist either (1.7+). Wire block ids are always < 256,
  so no "add" nibbles are needed.
- Items: **regular items 256-408. Highest = 408 (hopper minecart).** 404-408 were added in 1.5 (comparator, nether brick
  item, nether quartz, TNT minecart, hopper minecart). **417-421 (horse armour, lead, name tag) do not exist** (1.6), and
  nor does spawn egg damage 100 (horse) for item 383. Records: **2256-2267**.
- Block/item variants 43:7 and 44:7 are on the 1.5 rewriter's "not in 1.4.7" list, so they were added in 1.5 and
  **do** exist in 1.5.2. [not in ref] They are the quartz double slab and quartz slab.
- Sending an id the client does not know: [not in ref] vanilla rendering/inventory code may crash or show nothing.
  Map everything to the ranges above.

### 4.8 1.5.2 vs 1.6 differences (frequent pitfalls)  [ref: `P152`]
| Packet | 1.5.2 | 1.6.x |
|---|---|---|
| 0x08 health | `short` | `float` |
| 0x13 entity action | `int, byte` | `int, byte, int jumpBoost` |
| 0x1B steer vehicle | does not exist | exists |
| 0x27 attach | `int, int` | `int, int, ubyte leash` |
| 0x2C entity properties | does not exist | exists |
| 0xC8 statistic | `int, byte` | `int, int` |
| 0xCA abilities | `byte, byte, byte` | `byte, float, float` |
| 0xFE ping | `FE 01` | `FE 01 FA "MC|PingHost" ...` |
| 0x03 chat | plain string | JSON |
| `MC|TPack` / `MC|RPack` | `MC|TPack` with `"url\0res"` | `MC|RPack` with url |
