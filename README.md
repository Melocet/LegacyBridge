# LegacyBridge

Lets **Minecraft 1.4.2 to 1.6.4** clients join a modern server. One plugin, for **Paper** or **Velocity**.

Old players use the normal server address and port. There is no extra port, no mod and no client download: a stock 1.5.2 or 1.6.4 launcher profile just connects.

> **For the most stable game, keep play between y=0 and y=255.** Old clients only know that range. Put a bedrock floor at y=0 so nobody goes below it, and don't let players build or fly above 255. Then old and new players see the same world and old players run into no problems. Ideal for minigame servers and lobbies. [More below](#best-results-keep-play-between-y0-and-y255).

| Version | Protocol |
| ------- | -------- |
| 1.4.2   | 47       |
| 1.4.5   | 49       |
| 1.4.7   | 51       |
| 1.5.2   | 61       |
| 1.6.1   | 73       |
| 1.6.2   | 74       |
| 1.6.4   | 78       |

## Why this exists

Minecraft 1.7 rewrote the network protocol. Everything before it (the "pre-Netty" protocol) is a different language, and the usual tools don't speak it: ViaVersion, ViaBackwards and ViaRewind go down to 1.7.2 clients, and ViaProxy and ViaLegacy go the other way (new clients on old servers) and also start at 1.7. Nothing let a 1.6.4 or 1.5.2 client onto a current server.

LegacyBridge fills that gap. It turns an old client into a 1.7.2 client, and the Via plugins do the rest.

## How it works

1. A tiny gate sits at the front of every new connection on the server port. A pre-1.7 client starts with byte `0x02` (login) or `0xFE` (server list ping); every 1.7+ client starts with a packet length. Old clients go to the bridge. Everything else is left alone, so modern players don't notice anything.
2. The bridge speaks the old protocol to the player: server list, encryption and login. It checks the player with Mojang through the old session server old clients still log in with, then looks up their real UUID and skin.
3. The bridge logs in to the server for the player, inside the same process, as a Minecraft 1.7.2 client. ViaVersion, ViaBackwards and ViaRewind take 1.7.2 up to the server's version, like for any other old client.
4. From then on every packet is translated both ways: chunks, blocks and items (newer ones become the closest old ones), entities, inventories, chat, sounds, weather, signs, scoreboards.

Players keep their real UUID, skin, ranks, bans and data, the same as on a modern client.

### Security

The server must let the bridge's own login skip the server's Mojang check (the bridge already did it), and no one else's.

- **Paper:** the bridge logs in over an in-memory Netty channel. Paper never asks an in-memory connection for encryption, and nothing outside the server process can open one. Every TCP player still goes through online mode as usual.
- **Velocity:** the bridge logs in over loopback, and its pre-login event lets that one login through in offline mode.

Both check a **one-time random token** that the bridge puts in the login's handshake. Tokens live only in memory, work once and expire after 20 seconds. A login that carries a fake or used token is refused with "Invalid bridge login".

The player's real IP reaches the server too, so IP bans, logs and rate limits keep working.

## Install

You need Java 21 or newer, and **ViaVersion, ViaBackwards and ViaRewind** on the same server as LegacyBridge. LegacyBridge stays off and says so in the console if one of them is missing.

### Paper (no proxy)

1. Put `LegacyBridge-1.2.0.jar`, `ViaVersion`, `ViaBackwards` and `ViaRewind` in `plugins/`.
2. Restart the server.

### Velocity

1. Put `LegacyBridge-1.2.0.jar`, `ViaVersion`, `ViaBackwards` and `ViaRewind` in the **proxy's** `plugins/`. The backends need nothing new.
2. Restart the proxy.

Velocity needs the Via plugins on the proxy itself: with modern forwarding it turns away clients older than 1.13, and it can't pass a 1.7.2 client on to the backends without them.

Don't install LegacyBridge on Paper servers behind a proxy. It notices the proxy settings and stays off.

Tested on Paper 26.4 and Velocity 4.3.2 (Minecraft 26.4).

## Config

`plugins/LegacyBridge/config.yml` on Paper, `plugins/legacybridge/config.yml` on Velocity. Changes need a restart.

```yaml
# Which old versions may join.
versions: [1.4.2, 1.4.5, 1.4.7, 1.5.2, 1.6.1, 1.6.2, 1.6.4]

# Check old clients with Mojang. auto: do what the server does (online-mode).
online-mode: auto

# Also take old clients on this extra port (0 = off). The normal port always works.
extra-port: 0
extra-host: 0.0.0.0

# The host the bridge logs in with. Empty: the address the player typed, so forced hosts work.
virtual-host: ""

# The server list line old clients see. Empty: the server's own MOTD, cut to one line.
motd: ""

# The version old clients see in the server list when theirs is not allowed.
version-name: ""

messages:
  unsupported-version: "&cThis server takes Minecraft {versions}, or 1.7 and newer."
  outdated-client: "&cOutdated client! Please use {versions}, or 1.7 and newer."
  login-failed: "Failed to verify username!"
  no-account: "Couldn't find your Mojang account."
  invalid-name: "Invalid username"
  server-unreachable: "&cCouldn't reach the server, please try again."
  no-vehicles: "&7Boats, minecarts and horses don't work with your Minecraft version."

debug: false
```

## Skins

Old clients download skins from `skins.minecraft.net`, which Mojang shut down, so on their screen everyone looks like Steve. That happens on the player's PC, so a server can't fix it.

[minecraft-legacy-skin-proxy](https://github.com/Melocet/minecraft-legacy-skin-proxy) fixes it on the player's side: a small Windows service that brings skins and capes back to 1.7.5 and older. Point your old-version players to it.

Everyone else sees old players with their real skin, because the server gets it from Mojang.

## Best results: keep play between y=0 and y=255

Old clients only know a world from y=0 to y=255. For the most stable game, build your server so nobody goes outside that range:

- **Bedrock at y=0:** put a bedrock floor at y=0 so nobody can dig or fall below it. ViaBackwards' `bedrock-at-y-0` option only draws a fake floor for old players; a real one also stops modern players from going down there.
- **Nothing above 255:** don't let players build or fly above y=255 (a world border plugin, a region plugin, or a custom dimension with `min_y: 0` and `height: 256` does it).

Then old and new players see the same world and old players run into no problems. That makes LegacyBridge a great fit for minigame servers, lobbies and other maps built in that range.

## Possible problems

- **Old players can't chat on an online-mode Paper server.** Paper's `enforce-secure-profile=true` wants signed chat, and old clients can't sign. Set `enforce-secure-profile=false` in `server.properties`.
- **Old players see only y=0 to 255.** ViaBackwards drops everything below y=0 for clients older than 1.17, so caves under 0 look empty to old players. Superflat worlds made in 1.18 or newer sit at y=-64 to -61, which means old players see no world there at all. Use maps with their ground above 0. The bridge logs a warning when an old player is put below 0.
- **Old players can't ride boats, minecarts or horses.** Since 1.9 a boat or horse is moved by its rider's own game, which old clients can't do, and riding never worked well through Via for them. So LegacyBridge keeps old players off boats, rideable minecarts and horses and tells them why (`messages.no-vehicles`). Chest, furnace and hopper minecarts still open.
- **Newer blocks' screens.** Old versions have no smithing table, loom, stonecutter or crafter screen (and 1.4 has no hopper). LegacyBridge opens those as a chest: the block's slots first, then a "What goes where" paper that says what each slot is. On a stonecutter or loom, two arrows pick the recipe or pattern. Shulker boxes open as a normal chest.
- **Chests side by side.** On 1.4 to 1.6 two chests next to each other are always one double chest. On Paper, when an old player places a chest next to a single chest, LegacyBridge joins them, so everyone sees the same double chest. Behind Velocity it can't, and a chest placed while sneaking stays single on the server while the old player sees a double one.
- **Use an address without SRV.** Old clients don't look up SRV records. Give old players an address that points straight at the server (an A record), with the port if it isn't 25565.
- **1.4.x and 1.5.2 may say "Press Refresh" in the list.** 1.4 and 1.5 send the exact same ping and only enable Join when the server answers their exact version, so the bridge answers each version in turn. Press Refresh until Join lights up; after one login the list remembers your version.
- **Behind a TCP proxy that sends a PROXY header** (some DDoS shields), the gate can't read the first byte on the main port. Set `extra-port` and send old players there.
- **ViaVersion's `block-versions`** must not block 1.7.2, since every old player arrives as 1.7.2.

## Very old versions (experimental)

1.0, 1.1, 1.2.1 to 1.2.5 and 1.3.2 work too, but they are off by default: turn them on with `experimental-versions: true`. They are tested with a strict test client, not yet much with real clients. These games are missing things a modern server uses, so expect:

- **1.0 and 1.1 see only y=0 to 127.** Their worlds are 128 blocks high: anything above y=127 is invisible to them. 1.2 and newer see y=0 to 255 like the other old clients. If you want 1.0 and 1.1 players, keep play below y=128.
- **No item names or lore before 1.4.2.** Custom names and lore came with the anvil in 1.4.2, so on 1.0 to 1.3.2 every item shows its plain name. Menus made of named items (server pickers, shops, GUIs) can't be read there.
- **Fewer mobs on 1.0 and 1.1.** Mobs they don't have show as the closest one they do (an ocelot as a wolf, an iron golem as a snow golem); ones with no stand-in aren't shown.
- **No adventure mode before 1.3.** Players in adventure mode see survival.
- **Their own sounds on 1.2.5 and older.** These clients play block and mob sounds themselves, so sounds the server sends (plugins, newer blocks) aren't heard.

## Build

```
./build.sh
```

It compiles against a local Velocity jar and a Paper server folder (run Paper once so it unpacks its libraries); set `VELOCITY=...` and `PAPER=...` to point at yours. The result is one jar for both platforms: it carries both `paper-plugin.yml` and `velocity-plugin.json`.

## Test

`test/TestClient152.java` is a strict old-version test client. It pings, logs in (offline), parses every packet with the old layouts, checks block and item ids and chunk sizes, chats, walks, and reports anything wrong.

```
PROTO=78 java test/TestClient152.java <host> <port> <name> <seconds>
```

`PROTO` is the protocol from the table above (default 61, 1.5.2). Set `online-mode: false` in the bridge's config.yml for this, since the test client can't log in to Mojang.

`test/LoginProbe.java` logs in as a 1.7.2 (or `PROTO=<n>`) client and prints what the server answers. Use it to check that normal players still get online mode, and that a forged bridge token is refused:

```
java test/LoginProbe.java <host> <port> <name> 'localhost\0LegacyBridge\0deadbeef'
```

## Metrics

On Paper, LegacyBridge sends anonymous usage numbers (server count, versions) to [bStats](https://bstats.org). Turn it off for every plugin with `enabled: false` in `plugins/bStats/config.yml`.

## Credits

The protocol notes in `spec/` were worked out from the source of [ViaLegacy](https://github.com/ViaVersion/ViaLegacy) (GPL-3.0), which translates the same old protocols in the other direction.

## License

GPL-3.0
