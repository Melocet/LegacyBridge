package com.melocet.legacybridge;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The two directions of play: 1.7.2 packets from the proxy become 1.5.2 packets for the client,
 * and 1.5.2 packets from the client become 1.7.2 packets for the proxy. Layouts and the reasons
 * for each conversion are in spec/152-protocol.md and spec/172-to-164.md.
 */
final class Translator {

    private final Session client;
    private final Upstream up;

    /** Current dimension: single chunk packets carry sky light only in the overworld (0). */
    private volatile int dimension;
    private volatile int playerEid;
    private volatile String lastKick;
    private boolean rainFlag, rainShown;
    private int moves;
    private volatile float lastHealth = 20, lastSat = 5;
    private volatile int lastFood = 20, lastGameMode;
    private volatile long lastRespawn, lastDig;
    private volatile double lastX = Double.NaN, lastEye, lastZ;
    private volatile int digX = Integer.MIN_VALUE, digY, digZ;
    private float rainLevel = -1;
    /** Where this player's feet are (from its own moves), and other players' feet in 1/32 blocks: for attack sounds. */
    private volatile double myX = Double.NaN, myY, myZ;
    private final Map<Integer, int[]> playerPos = new java.util.concurrent.ConcurrentHashMap<>();

    /** Map ids the client has data for: old clients crash drawing a map they have no data for. */
    private final java.util.Set<Integer> knownMaps = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Boats and rideable minecarts in view, which old players are kept out of; when they were last told. */
    private final java.util.Set<Integer> rideable = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile long vehicleNote;

    /** The vehicle this player rides (-1 none), and whether it is sneaking: for 1.5 steering. */
    private volatile int vehicle = -1;
    private volatile boolean sneaking;

    /** When the last chat line went to the client. */
    private volatile long lastChat;

    /** The player's own inventory (window 0) as last sent to the client, in the client's slot format. */
    private final byte[][] inv = new byte[45][];

    /** Blocks the client just tried to place, for their sound: x, y, z, clicked x, y, z, block id, time. */
    private final java.util.Deque<long[]> placing = new java.util.concurrent.ConcurrentLinkedDeque<>();
    /** Logged the "below y=0" warning for this player. */
    private boolean warnedLow;

    /** What each entity is, for metadata: > 0 mob type, PLAYER, or OBJECT + object type. */
    private static final int PLAYER = -1;
    private static final int OBJECT = -1000;
    private final Map<Integer, Integer> kinds = new ConcurrentHashMap<>();

    /** 1.6.x client (protocol 73/74/78): closer to 1.7, different from 1.5.2 in a handful of packets. */
    private final boolean six;
    /** 1.6.2+ : entity properties with modifiers, and the server opens the sign editor. */
    private final boolean sixTwo;
    /** The client's protocol; 47/49/51 are 1.4.2/1.4.5/1.4.7: no particles, scoreboard or 1.5 blocks. */
    private final int proto;
    /** The client's real protocol: below 47 (1.3.2 down to 1.0) we write 1.4.2 and {@link Down} rewrites it. */
    private final int cp;
    private volatile float lastFly = 0.05f, lastWalk = 0.1f;
    private final boolean four;
    /** 1.4.2-1.4.5: short spawn-object packet, dropped items as 0x15, chunks always carry sky light, no S->C held slot. */
    private final boolean fourOld;
    /** The hotbar slot the client last chose (1.4.2-1.4.5 can't be told to change it). */
    private volatile int heldSlot;
    /** 1.4.2-1.4.5 dropped items waiting for their item metadata: x, y, z, vx, vy, vz. */
    private final Map<Integer, int[]> pendingItems = new ConcurrentHashMap<>();
    /** The item metadata entry meta() took out for a pending dropped item. */
    private byte[] metaItem;

    Translator(Session client, Upstream up) {
        this.client = client;
        this.up = up;
        this.six = client.protocol >= 73;
        this.sixTwo = client.protocol >= 74;
        this.cp = client.protocol;
        this.proto = Math.max(47, cp);
        this.four = proto < 61;
        this.fourOld = proto < 51;
    }

    String lastKick() { return lastKick; }

    private void dbg(String what) {
        if (LegacyBridge.DEBUG) LegacyBridge.LOG.info("[debug " + client.name + "] " + what);
    }

    // =====================================================================================
    // proxy (1.7.2) -> client (1.5.2)
    // =====================================================================================

    void pumpUpstream() throws Exception {
        while (true) {
            Upstream.Packet p = up.read();
            Buf b = new Buf(p.body());
            byte[] out = toClient(p.id(), b);
            if (out != null) client.send(out);
        }
    }

    private static Buf.Out pk(int id) { return new Buf.Out().byt(id); }

    /** Where the server opened a sign editor (1.6.2+), until the client sends the sign back. */
    private int[] signEdit;
    private boolean closeSign;
    private long signEditAt;

    /**
     * The sign under an open editor was taken away. Modern clients close the editor then (servers use
     * that: a mod check opens a sign only one player sees and removes it), 1.6 doesn't and keeps it on
     * screen. A close window does it: the editor closes and sends its lines, like a modern client.
     */
    private boolean signGone(int x, int y, int z, int block) {
        if (signEdit != null && System.currentTimeMillis() - signEditAt > 30000) signEdit = null;   // long done, or never answered
        if (signEdit == null || signEdit[0] != x || signEdit[1] != y || signEdit[2] != z) return false;
        int id = block >> 4;
        if (id == 63 || id == 68) return false;
        signEdit = null;
        return true;
    }

    private int blk(int id, int meta) {
        int r = Remap.block(id, meta, six);
        if (four) r = Remap.block14(r, proto);
        return cp < 47 ? Remap.blockOld(r, cp) : r;
    }

    private int itm(int id, int damage) {
        int r = Remap.item(id, damage, six);
        if (four) r = Remap.item14(r, proto);
        return cp < 47 ? Remap.itemOld(r, cp) : r;
    }

    /** One 1.7.2 play packet as 1.5.2 bytes, or null to drop it. */
    private byte[] toClient(int id, Buf b) throws Exception {
        if (four && (id == 0x2A || (id >= 0x3B && id <= 0x3E))) return null;   // particles, scoreboard: 1.5+
        switch (id) {
            case 0x00: return pk(0x00).int32(b.readInt()).done();
            case 0x01: { // join game
                int eid = b.readInt(); int gm = b.readUByte(); int dim = b.readByte(); int diff = b.readUByte(); int max = b.readUByte();
                String lt = levelType(b.readString());
                playerEid = eid; dimension = dim; lastGameMode = gm & 7; kinds.clear(); playerPos.clear(); rideable.clear(); vehicle = -1; knownMaps.clear(); columns.clear(); kinds.put(eid, PLAYER); rainFlag = rainShown = false; rainLevel = -1;
                return pk(0x01).int32(eid).str16(lt).byt(gm).byt(dim).byt(diff).byt(0).byt(Math.min(max, 127)).done();
            }
            case 0x02: { // chat
                String raw = b.readString(); if (LegacyBridge.DEBUG) dbg("chat " + raw);
                // Paper's fallback when Via cancelled a chat packet it had already sent its own version of
                long now = System.currentTimeMillis();
                if (raw.contains("Can't deliver chat message, check server logs") && now - lastChat < 250) return null;
                lastChat = now;
                String text = Chat.toLegacy(raw);
                if (six) { client.send(pk(0x03).str16(cut(Chat.jsonText(text), 32767)).done()); return null; }   // 1.6: JSON, one message
                for (String line : chatLines(text)) client.send(pk(0x03).str16(line).done());
                return null;
            }
            case 0x03: { long age = b.readLong(), time = b.readLong();
                // 1.7 freezes the clock with a negative time; 1.5.2 only understands positive (it ticks on by itself, the next update resets it)
                return pk(0x04).int64(age).int64(time < 0 ? -time : time).done(); }
            case 0x04: { Buf.Out o = pk(0x05).int32(b.readInt()).shrt(b.readShort()); slot(b, o); return o.done(); }
            case 0x05: return pk(0x06).int32(b.readInt()).int32(b.readInt()).int32(b.readInt()).done();
            case 0x06: { float hp = b.readFloat(); int food = b.readShort(); float sat = b.readFloat();
                dbg("health " + hp);
                // the server respawned the player itself (round over -> lobby) and the death's health 0 arrives
                // late: 1.5.2 would sit on the death screen while the server sees a living player
                if (hp <= 0 && System.currentTimeMillis() - lastRespawn < 3000) { dbg("stray health 0 after respawn dropped"); return null; }
                lastHealth = hp; lastFood = food; lastSat = sat;
                if (six) return pk(0x08).flt(hp).shrt(food).flt(sat).done();
                return pk(0x08).shrt(hp <= 0 ? 0 : Math.max(1, Math.round(hp))).shrt(food).flt(sat).done(); }
            case 0x07: { int dim = b.readInt(); int diff = b.readUByte(); int gm = b.readUByte(); String lt = levelType(b.readString());
                dbg("respawn dim=" + dim + " gm=" + gm);
                lastGameMode = gm & 7;
                boolean wasRaining = rainShown;
                lastRespawn = System.currentTimeMillis();
                dimension = dim; kinds.clear(); playerPos.clear(); rideable.clear(); vehicle = -1; knownMaps.clear(); kinds.put(playerEid, PLAYER); rainFlag = rainShown = false; rainLevel = -1; knownBlocks.clear(); columns.clear();
                client.send(pk(0x09).int32(dim).byt(diff).byt(gm).shrt(256).str16(lt).done());
                // 1.5.2 keeps its world (and weather) on a respawn into the same dimension: stop old rain
                if (wasRaining) client.send(pk(0x46).byt(2).byt(0).done());
                return null; }
            case 0x08: { double x = b.readDouble(), eye = b.readDouble(), z = b.readDouble(); float yaw = b.readFloat(), pitch = b.readFloat(); boolean og = b.readBool();
                // Riding: old clients seat the player on the vehicle themselves. Modern servers move a
                // rider with a teleport every tick the vehicle moves, which would yank the camera back.
                // The teleport still has to be answered like the client would (Via waits for each one in
                // order and holds every later move until then), so answer it here.
                if (vehicle >= 0) {
                    lastX = x; lastEye = eye; lastZ = z;
                    up.send(0x06, new Buf.Out().dbl(x).dbl(eye - 1.62).dbl(eye).dbl(z).flt(yaw).flt(pitch).bool(og).done());
                    return null;
                }
                dbg(String.format("server teleport -> %.2f %.2f %.2f", x, eye - 1.62, z));
                if (eye - 1.62 < 0 && !warnedLow) {
                    warnedLow = true;
                    LegacyBridge.LOG.warning(client.name + " was put at y=" + Math.round(eye - 1.62) + ". Old clients only see y=0 to 255: ViaBackwards drops"
                            + " everything below 0, so this spot looks empty to them. Superflat worlds made in 1.18+ sit at y=-64 to -61.");
                }
                lastX = x; lastEye = eye; lastZ = z;
                return pk(0x0D).dbl(x).dbl(eye).dbl(eye - 1.62).dbl(z).flt(yaw).flt(pitch).bool(og).done(); }
            case 0x09: { int slot = b.readByte();
                // 1.4.2-1.4.5 have no such packet: keep the server on the client's slot instead
                if (fourOld) { up.send(0x09, new Buf.Out().shrt(heldSlot).done()); return null; }
                heldSlot = slot;
                return pk(0x10).shrt(slot).done(); }
            case 0x0A: return pk(0x11).int32(b.readInt()).byt(0).int32(b.readInt()).byt(b.readUByte()).int32(b.readInt()).done();
            case 0x0B: { int eid = b.readVarInt(); int anim = b.readUByte();
                int a = switch (anim) { case 0 -> 1; case 1 -> 2; case 2 -> 3; case 3 -> 5; case 4 -> 6; case 5 -> 7; default -> -1; };
                return a < 0 ? null : pk(0x12).int32(eid).byt(a).done(); }
            case 0x0C: { // spawn player
                int eid = b.readVarInt(); b.readString(); String name = cut(b.readString(), 16);
                int x = b.readInt(), y = b.readInt(), z = b.readInt(); byte yaw = b.readByte(), pitch = b.readByte(); int held = b.readShort();
                kinds.put(eid, PLAYER); playerPos.put(eid, new int[]{x, y, z});
                Buf.Out o = pk(0x14).int32(eid).str16(name).int32(x).int32(y).int32(z).byt(yaw).byt(pitch)
                        .shrt(held <= 0 ? 0 : itm(held, 0) >>> 16);
                meta(b, o, eid, true);
                return o.done();
            }
            case 0x0D: return pk(0x16).int32(b.readInt()).int32(b.readInt()).done();
            case 0x0E: { // spawn object
                int eid = b.readVarInt(); int type = b.readByte(); int x = b.readInt(), y = b.readInt(), z = b.readInt();
                byte pitch = b.readByte(), yaw = b.readByte(); int data = b.readInt();
                short vx = 0, vy = 0, vz = 0;
                if (data > 0) { vx = b.readShort(); vy = b.readShort(); vz = b.readShort(); }
                if (type == 60) dbg("arrow spawned, shooter " + (data - 1));
                if (type == 77 && !six) return null;                            // leash knot (1.6+)
                if (type == 70) { int r = blk(data & 0xFFFF, data >>> 16 & 15); data = (r >> 4) | (r & 15) << 16; }
                if (type == 10 && data > 5) data = 0;                           // command block minecart
                kinds.put(eid, OBJECT + type);
                y += vehicleLift(type);
                if (type == 1 || (type == 10 && data == 0)) rideable.add(eid); else rideable.remove(eid);
                if (four && type == 10) { type = data == 1 || data == 5 ? 11 : data == 2 ? 12 : 10; data = 0; }   // 1.4: one type per minecart
                if (fourOld && type == 76) return null;                         // firework rocket (1.4.6+)
                if (fourOld && type == 2) { pendingItems.put(eid, new int[]{x, y, z, vx, vy, vz}); return null; }   // sent as 0x15 with its item
                Buf.Out o = pk(0x17).int32(eid).byt(type).int32(x).int32(y).int32(z);
                if (!fourOld) o.byt(pitch).byt(yaw);
                o.int32(data);
                if (data > 0) o.shrt(vx).shrt(vy).shrt(vz);
                if (four && data == 0 && (vx | vy | vz) != 0) { client.send(o.done()); return pk(0x1C).int32(eid).shrt(vx).shrt(vy).shrt(vz).done(); }
                return o.done();
            }
            case 0x0F: { // spawn mob
                int eid = b.readVarInt(); int type = b.readUByte();
                kinds.put(eid, type);
                Buf.Out o = pk(0x18).int32(eid).byt(Remap.mob(type, six)).int32(b.readInt()).int32(b.readInt()).int32(b.readInt())
                        .byt(b.readByte()).byt(b.readByte()).byt(b.readByte()).shrt(b.readShort()).shrt(b.readShort()).shrt(b.readShort());
                meta(b, o, eid, true);
                return o.done();
            }
            case 0x10: { int eid = b.readVarInt(); kinds.put(eid, OBJECT + 9);
                return pk(0x19).int32(eid).str16(cut(b.readString(), 13)).int32(b.readInt()).int32(b.readInt()).int32(b.readInt()).int32(b.readInt()).done(); }
            case 0x11: { int eid = b.readVarInt(); kinds.put(eid, OBJECT + 2000);
                return pk(0x1A).int32(eid).int32(b.readInt()).int32(b.readInt()).int32(b.readInt()).shrt(b.readShort()).done(); }
            case 0x12: return pk(0x1C).int32(b.readInt()).shrt(b.readShort()).shrt(b.readShort()).shrt(b.readShort()).done();
            case 0x13: { // destroy entities, at most 127 per 1.5 packet
                int n = b.readUByte(); List<Integer> ids = new ArrayList<>();
                for (int i = 0; i < n; i++) { int e = b.readInt(); ids.add(e); kinds.remove(e); playerPos.remove(e); rideable.remove(e); pendingItems.remove(e); }
                for (int i = 0; i < ids.size(); i += 127) {
                    int c = Math.min(127, ids.size() - i);
                    Buf.Out o = pk(0x1D).byt(c);
                    for (int j = 0; j < c; j++) o.int32(ids.get(i + j));
                    client.send(o.done());
                }
                return null;
            }
            case 0x14: return pk(0x1E).int32(b.readInt()).done();
            case 0x15: { int eid = b.readInt(); byte dx = b.readByte(), dy = b.readByte(), dz = b.readByte(); moved(eid, dx, dy, dz);
                return pk(0x1F).int32(eid).byt(dx).byt(dy).byt(dz).done(); }
            case 0x16: return pk(0x20).int32(b.readInt()).byt(b.readByte()).byt(b.readByte()).done();
            case 0x17: { int eid = b.readInt(); byte dx = b.readByte(), dy = b.readByte(), dz = b.readByte(); moved(eid, dx, dy, dz);
                return pk(0x21).int32(eid).byt(dx).byt(dy).byt(dz).byt(b.readByte()).byt(b.readByte()).done(); }
            case 0x18: { int eid = b.readInt(), x = b.readInt(), y = b.readInt(), z = b.readInt(); if (playerPos.containsKey(eid)) playerPos.put(eid, new int[]{x, y, z});
                Integer vk = kinds.get(eid); if (vk != null && vk <= OBJECT + 200 && vk > OBJECT) y += vehicleLift(vk - OBJECT);
                return pk(0x22).int32(eid).int32(x).int32(y).int32(z).byt(b.readByte()).byt(b.readByte()).done(); }
            case 0x19: return pk(0x23).int32(b.readInt()).byt(b.readByte()).done();
            case 0x1A: return pk(0x26).int32(b.readInt()).byt(b.readByte()).done();
            case 0x1B: { int e = b.readInt(), v = b.readInt(); boolean leash = b.readBool();
                if (e == playerEid && !leash) { vehicle = v; dbg(v < 0 ? "dismounted" : "riding " + v); }
                if (six) return pk(0x27).int32(e).int32(v).bool(leash).done();
                return leash ? null : pk(0x27).int32(e).int32(v).done(); }
            case 0x1C: { int eid = b.readInt(); Buf.Out o = pk(0x28).int32(eid); metaItem = null; int n = meta(b, o, eid, false);
                int[] p = metaItem != null ? pendingItems.remove(eid) : null;
                if (p != null) {   // 1.4.2-1.4.5: a dropped item spawns with its item in one packet
                    client.send(pk(0x15).int32(eid).bytes(metaItem).int32(p[0]).int32(p[1]).int32(p[2])
                            .byt(motion(p[3])).byt(motion(p[4])).byt(motion(p[5])).done());
                }
                return n == 0 ? null : o.done(); }
            case 0x1D: { int e = b.readInt(); int eff = b.readByte(); int amp = b.readByte(); int dur = b.readShort();
                return eff < 1 || eff > (six ? 23 : 20) ? null : pk(0x29).int32(e).byt(eff).byt(amp).shrt(dur).done(); }   // 1.5.2 knows 1-20, 1.6 up to 23
            case 0x1E: { int e = b.readInt(); int eff = b.readByte(); return eff < 1 || eff > (six ? 23 : 20) ? null : pk(0x2A).int32(e).byt(eff).done(); }
            case 0x1F: return pk(0x2B).flt(b.readFloat()).shrt(b.readShort()).shrt(b.readShort()).done();
            case 0x20: { // entity properties: 1.6 has them (modifiers since 1.6.2), 1.5.2 doesn't
                if (!six) return null;
                Buf.Out o = pk(0x2C).int32(b.readInt());
                int n = b.readInt(); o.int32(n);
                for (int i = 0; i < n; i++) {
                    o.str16(cut(b.readString(), 64)).dbl(b.readDouble());
                    int m = b.readShort();
                    byte[] mods = b.readBytes(m * 25);
                    if (sixTwo) o.shrt(m).bytes(mods);
                }
                return o.done(); }
            case 0x21: return chunk(b);
            case 0x22: { // multi block change
                int cx = b.readInt(), cz = b.readInt(); int n = b.readUShort(); b.readInt();
                Buf.Out o = pk(0x34).int32(cx).int32(cz).shrt(n).int32(n * 4);
                for (int i = 0; i < n; i++) {
                    int pos = b.readUShort(), blk = b.readUShort();
                    if (System.currentTimeMillis() - lastDig < 5000) dbg("multi update " + (cx * 16 + (pos >> 12)) + "," + (pos & 255) + "," + (cz * 16 + (pos >> 8 & 15)) + " -> " + (blk >> 4) + ":" + (blk & 15));
                    int rb = carpet(blk >> 4, blk(blk >> 4, blk & 15), cx * 16 + (pos >> 12), pos & 255, cz * 16 + (pos >> 8 & 15));
                    known(cx * 16 + (pos >> 12), pos & 255, cz * 16 + (pos >> 8 & 15), rb);
                    o.shrt(pos).shrt(rb);
                    if (signGone(cx * 16 + (pos >> 12), pos & 255, cz * 16 + (pos >> 8 & 15), rb)) closeSign = true;
                }
                if (closeSign) { closeSign = false; client.send(o.done()); client.send(pk(0x65).byt(0).done()); return null; }
                return o.done();
            }
            case 0x23: { int x = b.readInt(); int y = b.readUByte(); int z = b.readInt(); int blk = b.readVarInt(); int meta = b.readUByte();
                if (System.currentTimeMillis() - lastDig < 5000) dbg("block update " + x + "," + y + "," + z + " -> " + blk + ":" + meta);
                int r = carpet(blk, blk(blk, meta), x, y, z);
                known(x, y, z, r);
                placeSound(x, y, z, r >> 4);
                byte[] change = pk(0x35).int32(x).byt(y).int32(z).shrt(r >> 4).byt(r & 15).done();
                if (!signGone(x, y, z, r)) return change;
                client.send(change);
                return pk(0x65).byt(0).done(); }
            case 0x24: { int x = b.readInt(); int y = b.readShort(); int z = b.readInt(); int b1 = b.readUByte(), b2 = b.readUByte(); int blk = b.readVarInt();
                return pk(0x36).int32(x).shrt(y).int32(z).byt(b1).byt(b2).shrt(blk(blk, 0) >> 4).done(); }
            case 0x25: return pk(0x37).int32(b.readVarInt()).int32(b.readInt()).int32(b.readInt()).int32(b.readInt()).byt(b.readByte()).done();
            case 0x26: return bulk(b);
            case 0x27: { // explosion
                float x = b.readFloat(), y = b.readFloat(), z = b.readFloat(), r = b.readFloat(); int n = b.readInt();
                Buf.Out o = pk(0x3C).dbl(x).dbl(y).dbl(z).flt(r).int32(n).bytes(b.readBytes(n * 3));
                return o.flt(b.readFloat()).flt(b.readFloat()).flt(b.readFloat()).done();
            }
            case 0x28: { int eff = b.readInt(); int x = b.readInt(); int y = b.readUByte(); int z = b.readInt(); int data = b.readInt(); boolean global = b.readBool();
                if (eff == 2001) { int r = blk(data & 4095, data >>> 12 & 15); data = (r >> 4) | (r & 15) << 12; }
                if (eff == 1013 || eff == 1018) return null;                    // wither spawn / dragon death sounds (global)
                if (four && eff == 2005) return null;                           // bone meal particles (1.5)
                if (four && eff == 1005 && data > 0) data = itm(data, 0) >>> 16; // records
                return pk(0x3D).int32(eff).int32(x).byt(y).int32(z).int32(data).bool(global).done(); }
            case 0x29: { String sraw = b.readString(); int sx = b.readInt(), sy = b.readInt(), sz = b.readInt(); float vol = b.readFloat(); int pitch = b.readUByte();
                if (LegacyBridge.DEBUG) dbg("sound " + sraw + " at " + sx / 8.0 + " " + sy / 8.0 + " " + sz / 8.0 + " vol " + vol + " pitch " + pitch + " (me " + Math.round(lastX) + " " + Math.round(lastEye) + " " + Math.round(lastZ) + ")");
                String name = Sounds.toLegacy(sraw, six); if (name == null || (fourOld && name.startsWith("fireworks."))) return null;
                if ((name.equals("random.bowhit") || name.equals("random.successful_hit")) && atPlayerFeet(sx, sy, sz)) return null;
                return pk(0x3E).str16(name).int32(sx).int32(sy).int32(sz).flt(vol).byt(pitch).done(); }
            case 0x2A: { String name = particle(b.readString()); if (name == null) return null;
                Buf.Out o = pk(0x3F).str16(name);
                for (int i = 0; i < 7; i++) o.flt(b.readFloat());
                return o.int32(b.readInt()).done(); }
            case 0x2B: { int reason = b.readUByte(); float v = b.readFloat();
                dbg("game state " + reason + " = " + v);
                if (reason == 3) lastGameMode = (int) v;
                // rain: newer servers keep "raining" on with rain level 0 and show it by level (7); 1.5.2 only has start/stop
                if (reason == 1 || reason == 2) { rainFlag = reason == 1; return rainUpdate(); }
                if (reason == 7) { rainLevel = v; return rainUpdate(); }
                return reason >= 7 ? null : pk(0x46).byt(reason).byt((int) v).done(); }
            case 0x2C: return pk(0x47).int32(b.readVarInt()).byt(b.readByte()).int32(b.readInt()).int32(b.readInt()).int32(b.readInt()).done();
            case 0x2D: { int wid = b.readUByte(), type = b.readUByte(); String rawTitle = b.readString(); String title = cut(Chat.entityKey(Chat.toLegacy(rawTitle)), 32); int slots = b.readUByte(); boolean use = b.readBool();
                if (type == 11 && six) return pk(0x64).byt(wid).byt(type).str16(title).byt(slots).bool(use).int32(b.readInt()).done();
                if (type == 11) b.readInt();
                // Wait for the items: only then is it clear whether the client can show this window as it is.
                pendingOpen.put(wid, new Opening(type, title, slots, use));
                chestified.remove(wid);
                return null; }
            case 0x2E: { int wid = b.readUByte(); pendingOpen.remove(wid); chestified.remove(wid); openWindows.remove(wid); enchanting.remove(wid); return pk(0x65).byt(wid).done(); }
            case 0x2F: { int wid = b.readByte(), sl = b.readShort(); Buf.Out it = new Buf.Out(); slot(b, it); byte[] item = it.done();
                if (wid == 0 && sl >= 0 && sl < 45) inv[sl] = item;
                if (pendingOpen.containsKey(wid)) return null;   // the window's items follow
                // the lapis slot's count after an enchant: Via passes it on as slot 1, the inventory's first slot
                if (sl == 1 && enchanting.contains(wid) && System.currentTimeMillis() - enchantedAt < 1500) return null;
                Chestified cw = chestified.get(wid);
                if (cw != null && sl >= 0) {
                    int c = cw.toChest(sl);
                    if (c < 0 || c >= cw.items.length) return null;
                    cw.slotChanged(sl, item);
                    cw.items[c] = item;
                    return pk(0x67).byt(wid).shrt(c).bytes(item).done();
                }
                return pk(0x67).byt(wid).shrt(sl).bytes(item).done(); }
            case 0x30: { int wid = b.readUByte(); int n = b.readShort();
                byte[][] items = new byte[n][];
                for (int i = 0; i < n; i++) { Buf.Out it = new Buf.Out(); slot(b, it); items[i] = it.done(); if (wid == 0 && i < 45) inv[i] = items[i]; }
                if (wid != 0) {
                    Opening op = pendingOpen.remove(wid);
                    if (op != null) openWindow(wid, op, n - 36);
                    if (op != null && op.type() == 4) { enchanting.add(wid); autoLapis(wid, items); }
                    else if (!chestified.containsKey(wid) && !openWindows.contains(wid)) openWindow(wid, null, n - 36);   // a window Via couldn't name
                    Chestified cw = chestified.get(wid);
                    if (cw != null) return cw.fill(wid, items);
                    if (!openWindows.contains(wid)) return null;
                }
                Buf.Out o = pk(0x68).byt(wid).shrt(n);
                for (byte[] item : items) o.bytes(item);
                return o.done(); }
            case 0x31: if (chestified.containsKey(b.data[b.pos] & 0xFF)) return null;   // furnace bars etc. of a window shown as a chest
                return pk(0x69).byt(b.readUByte()).shrt(b.readShort()).shrt(b.readShort()).done();
            case 0x32: return pk(0x6A).byt(b.readUByte()).shrt(b.readShort()).bool(b.readBool()).done();
            case 0x33: { Buf.Out o = pk(0x82).int32(b.readInt()).shrt(b.readShort()).int32(b.readInt());
                for (int i = 0; i < 4; i++) o.str16(cut(b.readString(), 15));
                return o.done(); }
            case 0x34: { int map = b.readVarInt(); int len = b.readShort(); knownMaps.add(map);
                byte[] d = b.readBytes(len);
                if (len > 3 && d[0] == 0) Remap.mapColors(d, 3);   // pixels: old clients know 14 colors and crash on the rest
                if (proto < 49)   // 1.4.2: one-byte length, no scale packets
                    return len > 255 || (len > 0 && d[0] == 2) ? null : pk(0x83).shrt(358).shrt(map).byt(len).bytes(d).done();
                return pk(0x83).shrt(358).shrt(map).shrt(len).bytes(d).done(); }
            case 0x35: { int x = b.readInt(); int y = b.readShort(); int z = b.readInt(); int action = b.readUByte(); int len = b.readShort();
                
                if (action == 5 || action > 4) return null;
                byte[] tag = len > 0 ? b.readBytes(len) : null;
                if (tag != null && action == 4) { tag = Nbt.fixSkull(tag); if (tag == null) return null; }
                Buf.Out o = pk(0x84).int32(x).shrt(y).int32(z).byt(action);
                if (tag == null) o.shrt(-1); else o.shrt(tag.length).bytes(tag);
                return o.done(); }
            case 0x36: { int sx = b.readInt(), sy = b.readInt(), sz = b.readInt();
                if (!sixTwo) return null;   // up to 1.6.1 the client opens it itself
                signEdit = new int[]{sx, sy, sz}; signEditAt = System.currentTimeMillis();
                return pk(0x85).byt(0).int32(sx).int32(sy).int32(sz).done(); }
            case 0x37: return null;                                             // statistics
            case 0x38: return pk(0xC9).str16(cut(b.readString(), 16)).bool(b.readBool()).shrt(b.readShort()).done();
            case 0x39: { int flags = b.readByte(); float fly = b.readFloat(), walk = b.readFloat(); lastFly = fly; lastWalk = walk;
                if (six) return pk(0xCA).byt(flags).flt(fly).flt(walk).done();
                return pk(0xCA).byt(flags).byt(Math.min(127, Math.round(fly * 255))).byt(Math.min(127, Math.round(walk * 255))).done(); }   // signed bytes in 1.5.2
            case 0x3A: { int n = b.readVarInt(); StringBuilder sb = new StringBuilder();
                for (int i = 0; i < n; i++) { if (i > 0) sb.append('\0'); sb.append(b.readString()); }
                return pk(0xCB).str16(cut(sb.toString(), 32000)).done(); }
            case 0x3B: return pk(0xCE).str16(cut(b.readString(), 16)).str16(cut(b.readString(), 32)).byt(b.readByte()).done();
            case 0x3C: { String item = cut(b.readString(), 16); int action = b.readByte(); Buf.Out o = pk(0xCF).str16(item).byt(action);
                if (action != 1) o.str16(cut(b.readString(), 16)).int32(b.readInt());
                return o.done(); }
            case 0x3D: return pk(0xD0).byt(b.readByte()).str16(cut(b.readString(), 16)).done();
            case 0x3E: { String team = cut(b.readString(), 16); int mode = b.readByte(); Buf.Out o = pk(0xD1).str16(team).byt(mode);
                if (mode == 0 || mode == 2) o.str16(cut(b.readString(), 32)).str16(cut(b.readString(), 16)).str16(cut(b.readString(), 16)).byt(b.readByte());
                if (mode == 0 || mode == 3 || mode == 4) { int n = b.readShort(); o.shrt(n); for (int i = 0; i < n; i++) o.str16(cut(b.readString(), 16)); }
                return o.done(); }
            case 0x3F: return plugin(b.readString(), b);
            case 0x40: { lastKick = Chat.toLegacy(b.readString()); client.kick(cut(lastKick, 256)); throw new IOException("kicked: " + Chat.strip(lastKick)); }
            default: return null;
        }
    }

    // ---- broken blocks the server didn't break ----
    // Since 1.19 a server answers a refused break only with an acknowledgement and lets the client put the
    // block back itself; older clients (and Via) don't, so the block would stay gone on a 1.5.2 screen.

    private record Known(int block, long at) {}
    private final Map<Long, Known> knownBlocks = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Known> e) { return size() > 4096; }
    });

    private static long key(int x, int y, int z) { return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF); }

    private void known(int x, int y, int z, int block) {
        knownBlocks.put(key(x, y, z), new Known(block, System.currentTimeMillis()));
        byte[][] col = columns.get(colKey(x >> 4, z >> 4));
        if (col != null && y >= 0 && y < 256) {
            byte[] sec = col[y >> 4];
            if (sec == null) col[y >> 4] = sec = new byte[4096 + 2048];
            int i = (y & 15) << 8 | (z & 15) << 4 | (x & 15);
            sec[i] = (byte) (block >> 4);
            int k = 4096 + (i >> 1);
            sec[k] = (byte) ((i & 1) == 0 ? (sec[k] & 0xF0) | (block & 15) : (sec[k] & 0x0F) | (block & 15) << 4);
        }
    }

    /** A closed bottom trapdoor: 3/16 high and solid on 1.4/1.5, unlike the pressure plate a carpet usually becomes. */
    private static final int HANGING_CARPET = 96 << 4;

    /**
     * Clients before 1.6 have no carpet and get a pressure plate, which has no collision. On a floor
     * that's fine (they stand on the floor, 1/16 lower), but a carpet over a button, torch or air
     * holds a modern player up while the old client falls through and the server keeps pulling it
     * back. Such a carpet becomes a trapdoor.
     */
    private int carpet(int serverId, int r, int x, int y, int z) {
        if (serverId != 171 || six || y <= 0) return r;
        int below = blockAt(x, y - 1, z);
        return below < 0 || floor(below) ? r : HANGING_CARPET;
    }

    /** Whether an old-client block (id << 4 | meta) is solid right up to its top, so a carpet on it is a floor. */
    private static boolean floor(int block) {
        int id = block >> 4, meta = block & 15;
        return switch (id) {
            case 0, 6, 8, 9, 10, 11, 26, 27, 28, 30, 31, 32, 37, 38, 39, 40, 50, 51, 55, 59, 60, 63, 64, 65, 66, 68, 69, 70,
                 71, 72, 75, 76, 77, 78, 83, 88, 90, 92, 93, 94, 96, 104, 105, 106, 111, 115, 117, 119, 122, 127, 131, 132,
                 140, 141, 142, 143, 144, 145, 147, 148, 149, 150, 151, 157 -> false;
            case 44, 126 -> (meta & 8) != 0;                                   // a top slab is a floor, a bottom one isn't
            default -> true;
        };
    }

    /**
     * Where the client says the player is, moved out of anything the server has solid there. Old clients
     * see many newer blocks as something with another shape (or none) and walk into what the server
     * thinks is solid, which pulls them back on every step. A low thing (up to a step high) is stood on,
     * anything taller pushes the player out sideways. With the server's own boxes (Paper) this covers every
     * block; elsewhere only the known cases below.
     */
    private double[] fixPosition(double x, double y, double z) {
        Platform pf = client.bridge.platform;
        String who = client.name;
        if (pf.serverBoxes(who, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)) == null) {
            double lift = carpetLift(x, y, z);
            double[] out = clampOut(x, y + lift, z);
            return new double[]{out[0], y + lift, out[1]};
        }
        double lift = 0;
        for (int pass = 0; pass < 2; pass++)
            for (int by = (int) Math.floor(y - 0.01); by <= (int) Math.floor(y + 1.79); by++)
                for (int bx = (int) Math.floor(x - 0.3); bx <= (int) Math.floor(x + 0.3); bx++)
                    for (int bz = (int) Math.floor(z - 0.3); bz <= (int) Math.floor(z + 0.3); bz++) {
                        double[][] boxes = pf.serverBoxes(who, bx, by, bz);
                        if (boxes == null) continue;
                        for (double[] b : boxes) {
                            double x0 = bx + b[0], y0 = by + b[1], z0 = bz + b[2], x1 = bx + b[3], y1 = by + b[4], z1 = bz + b[5];
                            if (x + 0.3 <= x0 + 1e-4 || x - 0.3 >= x1 - 1e-4 || z + 0.3 <= z0 + 1e-4 || z - 0.3 >= z1 - 1e-4) continue;
                            if (y + 1.8 <= y0 + 1e-4 || y >= y1 - 1e-4) continue;
                            if (y1 - y <= 0.6) { if (pass == 1) lift = Math.max(lift, y1 - y); continue; }   // a step: stand on it
                            if (pass == 1) continue;
                            double w = x + 0.3 - x0, e = x1 - (x - 0.3), n = z + 0.3 - z0, s = z1 - (z - 0.3);
                            double m = Math.min(Math.min(w, e), Math.min(n, s));
                            if (m > 0.3) continue;                       // deep inside: not a shape mix-up
                            if (m == w) x -= w + 0.001; else if (m == e) x += e + 0.001; else if (m == n) z -= n + 0.001; else z += s + 0.001;
                        }
                    }
        return new double[]{x, y + lift, z};
    }

    /**
     * Where an old client stands lower than the server's block shapes say, the server pulls the player up
     * on every step. 1.5.2 and older have no carpet (shown as a flat wooden pressure plate, meta 2): a
     * player on one is 1/16 up. The eye in an end portal frame is wider now (4-12/16 against 5-11/16): a
     * player on the frame whose box reaches over the modern eye stands on it, at the top of the block. A
     * campfire comes as fire, which old clients walk through: the server has the player on top, 7/16 up.
     */
    private double carpetLift(double x, double y, double z) {
        int by = (int) Math.floor(y);
        double over = y - by;
        if (over < -0.001) return 0;
        for (double dx = -0.3; dx <= 0.3; dx += 0.6)
            for (double dz = -0.3; dz <= 0.3; dz += 0.6) {
                int bx = (int) Math.floor(x + dx), bz = (int) Math.floor(z + dz);
                int b = blockAt(bx, by, bz);
                if (!six && over < 0.0625 && b == (72 << 4 | 2)) return 0.0625 - over;
                if (b >> 4 == 51 && over < 0.4375) return 0.4375 - over;   // a campfire, which Via shows as fire, is 7/16 high
                // snow layers: the server collides at (layers - 1) / 8, 1.4/1.5 clients not at all below 4 layers
                if (b >> 4 == 78 && over < (b & 7) / 8.0 - 0.001) return (b & 7) / 8.0 - over;
                if (b >> 4 == 120 && (b & 4) != 0 && Math.abs(over - 0.8125) < 0.002
                        && x + 0.3 > bx + 0.25 && x - 0.3 < bx + 0.75 && z + 0.3 > bz + 0.25 && z - 0.3 < bz + 0.75) return 1.0 - over;
            }
        return 0;
    }

    /**
     * Anvils (and grindstones, which Via shows as anvils): 1.5.2 collides with an anvil using whatever bounds
     * the last anvil it looked at had, so a player can walk up to 2/16 into one the server says is solid,
     * and gets pulled back. Report the player outside the anvil's whole block instead. Chains come as iron
     * bars, thinner than the chain: keep the player out of the chain's middle.
     */
    private double[] clampOut(double x, double y, double z) {
        for (int by = (int) Math.floor(y); by <= (int) Math.floor(y + 1.79); by++)
            for (int bx = (int) Math.floor(x - 0.3); bx <= (int) Math.floor(x + 0.3); bx++)
                for (int bz = (int) Math.floor(z - 0.3); bz <= (int) Math.floor(z + 0.3); bz++) {
                    int id = blockAt(bx, by, bz) >> 4;
                    if ((id != 145 && id != 101) || y >= by + 0.999) continue;
                    double lo = id == 145 ? 0 : 6.5 / 16, hi = id == 145 ? 1 : 9.5 / 16;   // iron bars: maybe a chain, 6.5-9.5/16 thick
                    double w = x + 0.3 - (bx + lo), e = bx + hi - (x - 0.3), n = z + 0.3 - (bz + lo), sth = bz + hi - (z - 0.3);
                    if (w <= 0 || e <= 0 || n <= 0 || sth <= 0) continue;
                    double m = Math.min(Math.min(w, e), Math.min(n, sth));
                    if (m > 0.25) continue;                       // deep inside: not a bounds mix-up, leave it to the server
                    if (m == w) x -= w + 0.001; else if (m == e) x += e + 0.001; else if (m == n) z -= n + 0.001; else z += sth + 0.001;
                }
        return new double[]{x, z};
    }

    /** What the 1.5.2 client was last told is at a spot (chunk data + later updates), id << 4 | meta, or -1. */
    private int blockAt(int x, int y, int z) {
        byte[][] col = columns.get(colKey(x >> 4, z >> 4));
        if (col == null || y < 0 || y > 255) return -1;
        byte[] sec = col[y >> 4];
        if (sec == null) return 0;
        int i = (y & 15) << 8 | (z & 15) << 4 | (x & 15);
        int meta = (i & 1) == 0 ? sec[4096 + (i >> 1)] & 15 : sec[4096 + (i >> 1)] >> 4 & 15;
        return (sec[i] & 0xFF) << 4 | meta;
    }

    /** Copy of what the client has per chunk: 16 sections of 4096 ids + 2048 meta nibbles (null = empty). */
    private final Map<Long, byte[][]> columns = new ConcurrentHashMap<>();

    private static long colKey(int cx, int cz) { return (long) cx << 32 | (cz & 0xFFFFFFFFL); }

    private void cacheColumn(int cx, int cz, byte[] col, int primary, int metaStart, boolean groundUp) {
        long k = colKey(cx, cz);
        if (groundUp && primary == 0) { columns.remove(k); return; }            // unloaded
        byte[][] secs = groundUp ? new byte[16][] : columns.computeIfAbsent(k, x -> new byte[16][]);
        int n = 0;
        for (int s = 0; s < 16; s++) {
            if ((primary & (1 << s)) == 0) { if (groundUp) secs[s] = null; continue; }
            byte[] sec = new byte[4096 + 2048];
            System.arraycopy(col, n * 4096, sec, 0, 4096);
            System.arraycopy(col, metaStart + n * 2048, sec, 4096, 2048);
            secs[s] = sec;
            n++;
        }
        if (columns.size() > 2500) columns.clear();                                // runaway guard
        columns.put(k, secs);
    }

    /** Half a second after a finished dig: no word from the server about that block means it's still there. */
    private void checkBreak(int x, int y, int z) {
        long finished = System.currentTimeMillis();
        Thread.ofVirtual().start(() -> {
            try { Thread.sleep(500); } catch (InterruptedException e) { return; }
            Known k = knownBlocks.get(key(x, y, z));
            if (k != null && k.at() >= finished) return;                            // the server answered
            int block = blockAt(x, y, z);
            if (block <= 0 || block >> 4 == 0) return;                              // unknown, or air anyway
            try {
                client.send(pk(0x35).int32(x).byt(y).int32(z).shrt(block >> 4).byt(block & 15).done());
                dbg("refused break at " + x + "," + y + "," + z + ": block " + (block >> 4) + " put back");
            } catch (IOException ignored) {}
        });
    }

    /** Start or stop rain on the 1.5.2 client when what the server shows changes. */
    private byte[] rainUpdate() {
        boolean on = rainFlag && (rainLevel < 0 || rainLevel > 0.01f);   // no level seen yet: trust the flag
        if (on == rainShown) return null;
        rainShown = on;
        return pk(0x46).byt(on ? 1 : 2).byt(0).done();
    }

    private static String levelType(String lt) {
        return switch (lt.toLowerCase()) { case "flat", "largebiomes", "default_1_1" -> lt; default -> "default"; };
    }

    private static String cut(String s, int max) { return s.length() > max ? s.substring(0, max) : s; }

    /** Chat as 1.5 lines of at most 119 characters, colors carried over to the next line. */
    private static List<String> chatLines(String text) {
        List<String> lines = new ArrayList<>();
        for (String raw : text.split("\n")) {
            String carry = "";
            String rest = raw;
            while (!rest.isEmpty()) {
                int room = 119 - carry.length();
                String part = rest.length() <= room ? rest : rest.substring(0, room);
                if (part.endsWith("§")) part = part.substring(0, part.length() - 1);
                if (part.isEmpty()) break;
                lines.add(carry + part);
                rest = rest.substring(part.length());
                carry = lastCodes(carry + part);
            }
            if (raw.isEmpty()) lines.add("");
        }
        return lines;
    }

    private static String lastCodes(String s) {
        StringBuilder codes = new StringBuilder();
        for (int i = 0; i < s.length() - 1; i++) {
            if (s.charAt(i) == '§') {
                char c = Character.toLowerCase(s.charAt(i + 1));
                if ("0123456789abcdefr".indexOf(c) >= 0) codes.setLength(0);
                codes.append('§').append(c);
                i++;
            }
        }
        return codes.length() > 12 ? codes.substring(codes.length() - 12) : codes.toString();
    }

    private String particle(String name) {
        if (name.startsWith("blockcrack_") || name.startsWith("blockdust_")) {
            String[] p = name.split("_");
            try { int r = blk(Integer.parseInt(p[1]), p.length > 2 ? Integer.parseInt(p[2]) : 0); return "tilecrack_" + (r >> 4) + "_" + (r & 15); }
            catch (NumberFormatException e) { return null; }
        }
        if (name.startsWith("iconcrack_")) {
            String[] p = name.split("_");
            try { return "iconcrack_" + (itm(Integer.parseInt(p[1]), 0) >>> 16); }
            catch (NumberFormatException e) { return null; }
        }
        return switch (name) { case "angryVillager", "happyVillager", "townaura", "fireworksSpark" -> name; default -> name.length() > 64 ? null : name; };
    }

    private byte[] plugin(String channel, Buf b) throws IOException {
        int len = b.readShort();
        byte[] data = len > 0 ? b.readBytes(len) : new byte[0];
        if (channel.length() > 16) return null;
        switch (channel) {
            case "MC|Brand", "MC|RPack": return null;
            case "MC|TrList": {
                Buf t = new Buf(data);
                Buf.Out o = new Buf.Out().int32(t.readInt());
                int n = t.readUByte(); o.byt(n);
                for (int i = 0; i < n; i++) {
                    slot(t, o); slot(t, o);
                    boolean second = t.readBool(); o.bool(second);
                    if (second) slot(t, o);
                    o.bool(t.readBool());
                }
                data = o.done();
                break;
            }
            default:
        }
        return pk(0xFA).str16(channel).shrt(data.length).bytes(data).done();
    }

    // ---- slots and metadata (1.7.2 and 1.5.2 share the binary layout, only ids change) ----

    private void slot(Buf b, Buf.Out o) throws IOException {
        int id = b.readShort();
        if (id < 0) { o.shrt(-1); return; }
        int count = b.readByte(); int damage = b.readShort(); int nbt = b.readShort();
        int r = itm(id, damage & 0xFFFF);
        if (r >>> 16 == 358) ensureMap(r & 0xFFFF);
        o.shrt(r >>> 16).byt(count).shrt((short) (r & 0xFFFF));
        if (nbt <= 0) { o.shrt(-1); return; }
        byte[] tag = Nbt.fixItem(b.readBytes(nbt));                     // player heads: owner compound -> name
        if (tag == null) o.shrt(-1); else o.shrt(tag.length).bytes(tag);
    }

    /**
     * 1.7 (same as 1.6) entity metadata to 1.5.2: living entities had their name tag, potion and
     * arrow entries moved and health added in 1.6; a few health/damage floats were ints before.
     * Returns how many entries it wrote. Old clients read an empty list as null, and their mob and
     * player spawn packets then crash the game on it, so {@code spawn} always writes at least one.
     */
    private int meta(Buf b, Buf.Out o, int eid, boolean spawn) throws IOException {
        Integer kind = kinds.get(eid);
        boolean living = kind != null && (kind == PLAYER || kind > 0);
        int mob = kind != null && kind > 0 ? kind : 0;
        Float health = null;
        List<Object[]> entries = new ArrayList<>();
        while (true) {
            int key = b.readUByte();
            if (key == 0x7F) break;
            int type = key >> 5, index = key & 31;
            Object v = switch (type) {
                case 0 -> b.readByte();
                case 1 -> b.readShort();
                case 2 -> b.readInt();
                case 3 -> b.readFloat();
                case 4 -> b.readString();
                case 5 -> { Buf.Out s = new Buf.Out(); slot(b, s); yield s.done(); }
                case 6 -> new int[]{b.readInt(), b.readInt(), b.readInt()};
                default -> throw new IOException("bad metadata type " + type);
            };
            if (living && !six) {
                if (index == 6 && type == 3) { health = (Float) v; continue; }
                if (mob == 100 && index >= 12) continue;                       // horse data, shown as a cow
                switch (index) {
                    case 7 -> index = 8;                                         // potion color
                    case 8 -> index = 9;                                         // potion ambient
                    case 9 -> index = 10;                                        // arrows
                    case 10 -> index = 5;                                        // name tag
                    case 11 -> index = 6;                                        // name tag visible
                    default -> {}
                }
                if (kind == PLAYER && index == 17 && type == 3) { type = 0; v = (byte) Math.min(127, Math.round((Float) v)); }
                if (mob == 95 && index == 18 && type == 3) { type = 2; v = Math.round((Float) v); }   // wolf health
            } else if (!six && kind != null && (kind == OBJECT + 1 || kind == OBJECT + 10) && index == 19 && type == 3) {
                type = 2; v = Math.round((Float) v);                             // boat / minecart damage
            }
            if (fourOld && kind != null && kind == OBJECT + 2 && index == 10 && type == 5) { metaItem = (byte[]) v; continue; }
            entries.add(new Object[]{type, index, v});
        }
        if (health != null && (mob == 63 || mob == 64)) entries.add(new Object[]{2, 16, Math.round(health)}); // dragon / wither bar
        if (entries.isEmpty() && spawn) entries.add(new Object[]{0, 0, (byte) 0});                     // entity flags: none set
        for (Object[] e : entries) {
            int type = (Integer) e[0], index = (Integer) e[1];
            o.byt((type << 5 | (index & 31)) & 0xFF);
            switch (type) {
                case 0 -> o.byt((Byte) e[2]);
                case 1 -> o.shrt((Short) e[2]);
                case 2 -> o.int32((Integer) e[2]);
                case 3 -> o.flt((Float) e[2]);
                case 4 -> o.str16(cut((String) e[2], 64));
                case 5 -> { byte[] it = (byte[]) e[2];
                    // 1.4.2 metadata items have no NBT: id, then count + damage
                    if (proto < 49) it = java.util.Arrays.copyOf(it, it[0] < 0 ? 2 : 5);
                    o.bytes(it); }
                case 6 -> { int[] p = (int[]) e[2]; o.int32(p[0]).int32(p[1]).int32(p[2]); }
                default -> {}
            }
        }
        o.byt(0x7F);
        return entries.size();
    }

    // ---- chunks ----

    private byte[] chunk(Buf b) throws Exception {
        int cx = b.readInt(), cz = b.readInt(); boolean groundUp = b.readBool(); int primary = b.readUShort(), add = b.readUShort();
        int len = b.readInt();
        byte[] data = inflate(b.readBytes(len));
        int[] off = {0};
        ByteArrayOutputStream raw = new ByteArrayOutputStream(data.length);
        remapColumn(data, off, raw, primary, add, dimension == 0, groundUp, cx, cz);
        byte[] z = deflate(raw.toByteArray());
        return pk(0x33).int32(cx).int32(cz).bool(groundUp).shrt(primary).shrt(four ? 0 : add).int32(z.length).bytes(z).done();
    }

    private byte[] bulk(Buf b) throws Exception {
        int n = b.readShort(); int len = b.readInt(); boolean sky = b.readBool();
        byte[] data = inflate(b.readBytes(len));
        int[][] meta = new int[n][4];
        for (int i = 0; i < n; i++) { meta[i][0] = b.readInt(); meta[i][1] = b.readInt(); meta[i][2] = b.readUShort(); meta[i][3] = b.readUShort(); }
        int[] off = {0};
        ByteArrayOutputStream raw = new ByteArrayOutputStream(data.length);
        for (int i = 0; i < n; i++) remapColumn(data, off, raw, meta[i][2], meta[i][3], sky, true, meta[i][0], meta[i][1]);
        byte[] z = deflate(raw.toByteArray());
        Buf.Out o = pk(0x38).shrt(n).int32(z.length);
        if (!fourOld) o.bool(sky);                                           // 1.4.2-1.4.5: no flag, sky light always there
        o.bytes(z);
        for (int[] m : meta) o.int32(m[0]).int32(m[1]).shrt(m[2]).shrt(four ? 0 : m[3]);
        return o.done();
    }

    /** One chunk column's section data: swap block ids/metas and biomes the 1.5 client lacks. */
    private void remapColumn(byte[] d, int[] off, ByteArrayOutputStream out, int primary, int add, boolean sky, boolean groundUp, int cx, int cz) {
        int n = Integer.bitCount(primary), m = Integer.bitCount(add);
        int start = off[0];
        int ids = start, metas = ids + n * 4096, light = metas + n * 2048, skyl = light + n * 2048;
        int adds = skyl + (sky ? n * 2048 : 0), biomes = adds + m * 2048;
        int end = biomes + (groundUp ? 256 : 0);
        if (end > d.length) end = d.length;
        byte[] col = java.util.Arrays.copyOfRange(d, start, end);
        int sec = 0, addSec = 0, prevBase = -1, prevMeta = -1;
        for (int s = 0; s < 16; s++) {
            if ((primary & (1 << s)) == 0) { prevBase = -1; continue; }
            int addBase = -1;
            if ((add & (1 << s)) != 0) { addBase = (adds - start) + addSec * 2048; addSec++; }
            int idBase = sec * 4096, metaBase = (metas - start) + sec * 2048;
            for (int i = 0; i < 4096; i++) {
                int id = col[idBase + i] & 0xFF;
                if (addBase >= 0) id |= nibble(col, addBase, i) << 8;
                int meta = nibble(col, metaBase, i);
                if (id < 95 && id != 3 && id != 5 && id != 6 && id != 12 && id != 38 && !(four && (id == 23 || id == 43 || id == 44)) && !(cp < 47 && Remap.touchedOld(id))) continue;   // fast path: most blocks unchanged
                int r = blk(id, meta);
                if (id == 171 && !six) {   // carpet: a solid trapdoor when nothing under it holds the player up
                    int below;
                    if (i >= 256) below = (col[idBase + i - 256] & 0xFF) << 4 | nibble(col, metaBase, i - 256);
                    else if (prevBase >= 0) below = (col[prevBase + 3840 + i] & 0xFF) << 4 | nibble(col, prevMeta, 3840 + i);
                    else below = 0;
                    if (!floor(below)) r = HANGING_CARPET;
                }
                col[idBase + i] = (byte) (r >> 4);
                if (addBase >= 0) setNibble(col, addBase, i, 0);
                setNibble(col, metaBase, i, r & 15);
            }
            prevBase = idBase; prevMeta = metaBase;
            sec++;
        }
        if (groundUp) for (int i = biomes - start; i < col.length; i++) col[i] = (byte) Remap.biome(col[i]);
        cacheColumn(cx, cz, col, primary, metas - start, groundUp);
        if (!four) out.writeBytes(col);
        else {
            // 1.4: no add arrays; 1.4.2-1.4.5 always read sky light, so a sky-less dimension gets zeros
            int lightEnd = Math.min(col.length, skyl - start);
            out.write(col, 0, lightEnd);
            if (sky) out.write(col, lightEnd, Math.min(col.length, adds - start) - lightEnd);
            else if (fourOld) out.writeBytes(new byte[n * 2048]);
            if (groundUp && biomes - start < col.length) out.write(col, biomes - start, col.length - (biomes - start));
        }
        off[0] = end;
    }

    /** A 1.7 velocity short as the byte a 1.4 0x15 carries. */
    private static int motion(int v) { return Math.max(-128, Math.min(127, Math.round(v * 128f / 8000f))); }

    private static int nibble(byte[] a, int base, int i) { int v = a[base + (i >> 1)]; return (i & 1) == 0 ? v & 15 : v >> 4 & 15; }

    private static void setNibble(byte[] a, int base, int i, int v) {
        int k = base + (i >> 1);
        a[k] = (byte) ((i & 1) == 0 ? (a[k] & 0xF0) | (v & 15) : (a[k] & 0x0F) | (v & 15) << 4);
    }

    private static byte[] inflate(byte[] z) throws DataFormatException {
        Inflater inf = new Inflater();
        inf.setInput(z);
        ByteArrayOutputStream o = new ByteArrayOutputStream(z.length * 4);
        byte[] buf = new byte[65536];
        while (!inf.finished()) {
            int r = inf.inflate(buf);
            if (r == 0 && (inf.needsInput() || inf.needsDictionary())) break;
            o.write(buf, 0, r);
        }
        inf.end();
        return o.toByteArray();
    }

    private static byte[] deflate(byte[] raw) {
        Deflater def = new Deflater(4);
        def.setInput(raw);
        def.finish();
        ByteArrayOutputStream o = new ByteArrayOutputStream(raw.length / 4 + 64);
        byte[] buf = new byte[65536];
        while (!def.finished()) o.write(buf, 0, def.deflate(buf));
        def.end();
        return o.toByteArray();
    }

    // =====================================================================================
    // client (1.5.2) -> proxy (1.7.2)
    // =====================================================================================

    void pumpClient() throws IOException {
        while (true) {
            DataInputStream in = client.in;
            int id = in.readUnsignedByte();
            for (var e : chestified.entrySet()) e.getValue().tick(e.getKey());
            switch (id) {
                case 0x00 -> up.send(0x00, new Buf.Out().int32(in.readInt()).done());
                case 0x03 -> up.send(0x01, new Buf.Out().str(Chat.clientChat(Buf.readStr16(in, 256))).done());
                case 0x07 -> { in.readInt(); int target = in.readInt(); int btn = in.readByte();
                    dbg("use entity " + target + (btn == 0 ? " (right click)" : " (attack)"));
                    // Boats, minecarts and horses can't be driven by old clients on 1.9+ servers (the rider's
                    // game moves them there), so don't let them get on. Horse-like mobs all reach 1.6 as 100.
                    Integer tk = kinds.get(target);
                    if (btn == 0 && (rideable.contains(target) || (tk != null && tk == 100))) {
                        long now = System.currentTimeMillis();
                        if (now - vehicleNote > 3000 && !client.bridge.msgNoVehicles.isEmpty()) client.send(pk(0x03).str16(six ? Chat.jsonText(client.bridge.msgNoVehicles) : client.bridge.msgNoVehicles).done());
                        vehicleNote = now;
                        break;
                    }
                    // Right click: since 26.1 servers only take an interaction with a click point (the old
                    // "interact at"), and ViaBackwards drops one without. Via carries the 1.7 mouse byte
                    // straight into the 1.8 action, so send action 2 with a point (centre of the entity),
                    // then the plain one for older servers, like modern clients do.
                    if (btn == 0) up.send(0x02, new Buf.Out().int32(target).byt(2).flt(0f).flt(0.5f).flt(0f).done());
                    up.send(0x02, new Buf.Out().int32(target).byt(btn).done()); }
                case 0x0A -> up.send(0x03, new Buf.Out().bool(in.readBoolean()).done());
                case 0x0B -> { double x = in.readDouble(), y = in.readDouble(), st = in.readDouble(), z = in.readDouble(); boolean og = in.readBoolean();
                    double[] fix = fixPosition(x, y, z); st += fix[1] - y; x = fix[0]; y = fix[1]; z = fix[2];
                    myX = x; myY = y; myZ = z;
                    if (++moves % 100 == 1) dbg(String.format("client pos %.2f %.2f (stance %.2f) %.2f ground=%s", x, y, st, z, og));
                    up.send(0x04, new Buf.Out().dbl(x).dbl(y).dbl(st).dbl(z).bool(og).done()); }
                case 0x0C -> up.send(0x05, new Buf.Out().flt(in.readFloat()).flt(in.readFloat()).bool(in.readBoolean()).done());
                case 0x0D -> { double x = in.readDouble(), y = in.readDouble(), st = in.readDouble(), z = in.readDouble();
                    if (y == -999 && st == -999) {   // riding: x and z are the player's motion; 1.5 sends no steer packet
                        float yaw = in.readFloat(), pitch = in.readFloat(); boolean og = in.readBoolean();
                        up.send(0x06, new Buf.Out().dbl(x).dbl(y).dbl(st).dbl(z).flt(yaw).flt(pitch).bool(og).done());
                        if (!six && vehicle >= 0) steer(x, z, yaw);
                        break;
                    }
                    double[] fix = fixPosition(x, y, z); st += fix[1] - y; x = fix[0]; y = fix[1]; z = fix[2];
                    myX = x; myY = y; myZ = z;
                    if (++moves % 100 == 1) dbg(String.format("client pos+look %.2f %.2f (stance %.2f) %.2f", x, y, st, z));
                    up.send(0x06, new Buf.Out().dbl(x).dbl(y).dbl(st).dbl(z).flt(in.readFloat()).flt(in.readFloat()).bool(in.readBoolean()).done()); }
                case 0x0E -> { int st = in.readUnsignedByte(), x = in.readInt(), y = in.readUnsignedByte(), z = in.readInt(), face = in.readUnsignedByte();
                    if (st == 5) dbg("release use item (bow) " + x + "," + y + "," + z + " face " + face);
                    if (st == 0 || st == 2) { digX = x; digY = y; digZ = z; lastDig = System.currentTimeMillis(); dbg("dig " + (st == 0 ? "start" : "finish") + " at " + x + "," + y + "," + z); }
                    if (st == 2 || (st == 0 && lastGameMode == 1)) checkBreak(x, y, z);   // creative breaks at once and sends only the start
                    up.send(0x07, new Buf.Out().byt(st).int32(x).byt(y).int32(z).byt(face).done());
                    if (st == 3 || st == 4) dropped(st == 3); }
                case 0x0F -> { int px = in.readInt(), py = in.readUnsignedByte(), pz = in.readInt(), dir = in.readUnsignedByte();
                    if (dir == 255) dbg("use item in air at " + px + "," + py + "," + pz);
                    Buf.Out o = new Buf.Out().int32(px).byt(py).int32(pz).byt(dir);
                    int held = clientSlot(in, o);
                    if (dir <= 5 && held > 0 && held < 256) {
                        int tx = px + (dir == 4 ? -1 : dir == 5 ? 1 : 0), ty = py + (dir == 0 ? -1 : dir == 1 ? 1 : 0), tz = pz + (dir == 2 ? -1 : dir == 3 ? 1 : 0);
                        placing.addLast(new long[]{tx, ty, tz, px, py, pz, held, System.currentTimeMillis()});
                        while (placing.size() > 16) placing.pollFirst();
                    }
                    if (cp <= 29) { int c = dir == 255 ? 0 : 8; o.byt(c).byt(c).byt(c); }   // 1.2.5 and older: no cursor, use the block centre
                    else o.byt(in.readUnsignedByte()).byt(in.readUnsignedByte()).byt(in.readUnsignedByte());
                    up.send(0x08, o.done()); }
                case 0x10 -> { int slot = in.readShort(); heldSlot = slot; up.send(0x09, new Buf.Out().shrt(slot).done()); }
                case 0x12 -> up.send(0x0A, new Buf.Out().int32(in.readInt()).byt(in.readByte()).done());
                case 0x13 -> { int eid = in.readInt(); int action = in.readByte(); int jump = six ? in.readInt() : 0;
                    if (action == 1) sneaking = true; else if (action == 2) sneaking = false;
                    // 1.5 and older get off a vehicle by sneaking; newer servers want the steer packet's dismount flag
                    if (action == 1 && !six && vehicle >= 0) up.send(0x0C, new Buf.Out().flt(0f).flt(0f).bool(false).bool(true).done());
                    if (action >= 1 && action <= (six ? 7 : 5)) up.send(0x0B, new Buf.Out().int32(eid).byt(action).int32(jump).done()); }
                case 0x1B -> { if (cp == 22) { Buf.readFully(in, 18); break; }        // 1.0's unused position packet
                    if (!six) throw new IOException("0x1b from a 1.5 client");
                    up.send(0x0C, new Buf.Out().flt(in.readFloat()).flt(in.readFloat()).bool(in.readBoolean()).bool(in.readBoolean()).done()); }
                case 0x65 -> { int wid = in.readByte(); chestified.remove(wid & 255); openWindows.remove(wid & 255); enchanting.remove(wid & 255); up.send(0x0D, new Buf.Out().byt(wid).done()); }
                case 0x66 -> { int wid = in.readByte(), sl = in.readShort(), btn = in.readByte(), act = in.readShort(), mode = in.readByte();
                    Buf.Out it = new Buf.Out(); clientSlot(in, it);
                    Chestified cw = chestified.get(wid & 255);
                    if (cw != null && sl >= 0) {
                        int server = cw.toServer(sl);
                        if (server == PREV || server == NEXT) { cw.press(wid & 255, server == NEXT); cw.refresh(wid); break; }
                        if (server < 0) { cw.refresh(wid); break; }   // a filler or the info item: put everything back
                        sl = server;
                    }
                    up.send(0x0E, new Buf.Out().byt(wid).shrt(sl).byt(btn).shrt(act).byt(mode).bytes(it.done()).done()); }
                case 0x6A -> up.send(0x0F, new Buf.Out().byt(in.readByte()).shrt(in.readShort()).bool(in.readBoolean()).done());
                case 0x6B -> {   // creative slot: old servers sent the slot back, and old clients wait for that (Destroy Item)
                    int slot = in.readShort(); Buf.Out it = new Buf.Out(); clientSlot(in, it); byte[] item = it.done();
                    up.send(0x10, new Buf.Out().shrt(slot).bytes(item).done());
                    if (slot >= 0 && slot < 45) { inv[slot] = item; client.send(pk(0x67).byt(0).shrt(slot).bytes(item).done()); } }
                case 0x6C -> { int wid = in.readByte(); if (enchanting.contains(wid & 255)) enchantedAt = System.currentTimeMillis();
                    up.send(0x11, new Buf.Out().byt(wid).byt(in.readByte()).done()); }
                case 0x82 -> { signEdit = null;
                    Buf.Out o = new Buf.Out().int32(in.readInt()).shrt(in.readShort()).int32(in.readInt());
                    for (int i = 0; i < 4; i++) o.str(Buf.readStr16(in, 64));
                    up.send(0x12, o.done()); }
                case 0xCA -> { if (cp <= 29) {   // 1.2.5: invulnerable, flying, may fly, creative
                        int f = (in.readBoolean() ? 1 : 0) | (in.readBoolean() ? 2 : 0) | (in.readBoolean() ? 4 : 0) | (in.readBoolean() ? 8 : 0);
                        up.send(0x13, new Buf.Out().byt(f).flt(lastFly).flt(lastWalk).done()); break; }
                    int flags = in.readByte();
                    if (six) { up.send(0x13, new Buf.Out().byt(flags).flt(in.readFloat()).flt(in.readFloat()).done()); break; }
                    int fly = in.readUnsignedByte(), walk = in.readUnsignedByte();
                    up.send(0x13, new Buf.Out().byt(flags).flt(fly / 255f).flt(walk / 255f).done()); }
                case 0xCB -> up.send(0x14, new Buf.Out().str(Buf.readStr16(in, 256)).done());
                case 0xCC -> { String locale = Buf.readStr16(in, 16); int view = in.readByte(), chat = in.readByte(), diff = in.readByte(); boolean cape = cp == 39 || in.readBoolean();   // 1.3: no cape flag
                    int chunks = switch (view) { case 0 -> 16; case 1 -> 8; case 2 -> 4; default -> 2; };
                    up.send(0x15, new Buf.Out().str(locale).byt(chunks).byt(chat & 7).bool((chat & 8) != 0).byt(diff).bool(cape).done()); }
                case 0xCD -> { int st = in.readByte(); dbg("client status " + st);
                    if (st == 1) respawnClicked(); }
                case 0x09 -> { if (cp <= 29) {   // 1.2.5 and older ask to respawn with a respawn packet
                        if (cp >= 28) { in.readInt(); in.readByte(); in.readByte(); in.readShort(); Buf.readStr16(in, 32); }
                        else { in.readByte(); in.readByte(); in.readByte(); in.readShort(); in.readLong(); if (cp == 23) Buf.readStr16(in, 32); }
                        respawnClicked(); break; }
                    in.readInt(); in.readByte(); in.readByte(); in.readShort(); Buf.readStr16(in, 32); }
                case 0xFA -> clientPlugin(Buf.readStr16(in, 32), in);
                case 0xFF -> { Buf.readStr16(in, 256); return; }
                case 0xFE -> in.readByte();
                case 0x01 -> { in.readInt(); Buf.readStr16(in, 32); in.readByte(); in.readByte(); in.readByte(); in.readByte(); in.readByte(); }
                default -> throw new IOException("unknown packet 0x" + Integer.toHexString(id) + " from " + client.name);
            }
        }
    }

    /** The client asked to respawn (0xCD 1, or 0x09 from 1.2.5 and older). */
    private void respawnClicked() throws IOException {
        up.send(0x16, new Buf.Out().varInt(0).done());
        if (lastHealth > 0) {
            // the server already respawned us: close 1.5.2's death screen ourselves
            // (a respawn into the same dimension keeps the world, then health and position)
            dbg("respawn clicked while alive: fixing the client");
            client.send(pk(0x09).int32(dimension).byt(2).byt(lastGameMode > 2 ? 2 : lastGameMode).shrt(256).str16("default").done());
            client.send(pk(0x08).shrt(Math.max(1, Math.round(lastHealth))).shrt(lastFood).flt(lastSat).done());
            if (!Double.isNaN(lastX)) client.send(pk(0x0D).dbl(lastX).dbl(lastEye).dbl(lastEye - 1.62).dbl(lastZ).flt(0).flt(0).bool(false).done());
        }
    }

    /** Copies a slot from the client (same layout in 1.7.2; 1.2.5 and older: NBT only after damageable items); returns its item id, -1 = empty. */
    private int clientSlot(DataInputStream in, Buf.Out o) throws IOException {
        int id = in.readShort();
        o.shrt(id);
        if (id < 0) return id;
        o.byt(in.readByte()).shrt(in.readShort());
        if (cp <= 29 && !Remap.oldNbt(id)) { o.shrt(-1); return id; }
        int nbt = in.readShort();
        o.shrt(nbt);
        if (nbt > 0) o.bytes(Buf.readFully(in, nbt));
        return id;
    }

    /**
     * Q / Ctrl+Q: old clients leave the held stack alone and wait for the server to send it back,
     * modern servers expect the client to have taken the item off already. Send the new stack.
     */
    private void dropped(boolean stack) throws IOException {
        int s = 36 + Math.max(0, Math.min(8, heldSlot));
        byte[] it = inv[s];
        if (it == null || it.length < 3 || (short) ((it[0] & 255) << 8 | it[1] & 255) < 0) return;
        int count = it[2];
        byte[] now;
        if (stack || count <= 1) now = new byte[]{-1, -1};
        else { now = it.clone(); now[2] = (byte) (count - 1); }
        inv[s] = now;
        client.send(pk(0x67).byt(0).shrt(s).bytes(now).done());
    }

    /** Before a map item reaches the client, give it an (empty) map so holding it can't crash the game. */
    private void ensureMap(int map) throws IOException {
        if (!knownMaps.add(map)) return;
        Buf.Out o = pk(0x83).shrt(358).shrt(map);
        if (proto < 49) o.byt(1); else o.shrt(1);
        client.send(o.byt(1).done());   // an icon update with no icons: creates the map on the client
    }

    /**
     * Old clients put a boat's or minecart's position in its middle, modern servers at its bottom:
     * lift them by half their height (boat 0.6, minecart 0.7) in 1/32 blocks, or they sink.
     */
    private static int vehicleLift(int type) {
        return type == 1 ? 10 : type == 10 ? 11 : 0;
    }

    /** Turns a 1.5 rider's motion into the steer packet newer servers drive boats and minecarts with. */
    private void steer(double mx, double mz, float yaw) throws IOException {
        double r = Math.toRadians(yaw);
        double fwd = -Math.sin(r) * mx + Math.cos(r) * mz, side = Math.cos(r) * mx + Math.sin(r) * mz;
        float f = Math.abs(fwd) < 0.003 ? 0f : fwd > 0 ? 0.98f : -0.98f;
        float sd = Math.abs(side) < 0.003 ? 0f : side > 0 ? 0.98f : -0.98f;
        up.send(0x0C, new Buf.Out().flt(sd).flt(f).bool(false).bool(sneaking).done());
    }

    /** A window the server opened; shown when its items arrive. */
    private record Opening(int type, String title, int slots, boolean use) {}

    /**
     * A window old clients can't show (a newer block, or one with more slots than their version
     * has), shown as a chest: the block's slots first, then empty slots with an info item in the
     * last one, then the player's inventory.
     */
    private static final int PREV = -2, NEXT = -3;

    private final class Chestified {
        final int container, rows;
        final byte[] info;
        final byte[][] items;
        /**
         * Stonecutter (2 slots) and loom (4, shared with the smithing table, which Via can't tell apart): the
         * recipe or pattern is picked with a window button, which old clients have no way to press. Two items
         * in the free slots press it: the next or previous one, from the first.
         */
        final boolean buttons;
        /** The picked recipe or pattern, -1 for none; the input item it was picked for. */
        int pick = -1, inputId = -1;
        /** When "next" was pressed and no new result has come yet: past the last recipe the server ignores it. */
        long nextAt;

        Chestified(int container, byte[] info) {
            this.container = container;
            this.rows = container / 9 + 1;
            this.info = info;
            this.items = new byte[rows * 9 + 36][];
            this.buttons = container == 2 || container == 4;
        }

        int toChest(int server) { return server < container ? server : server - container + rows * 9; }

        int toServer(int chest) {
            if (buttons && chest == rows * 9 - 3) return PREV;
            if (buttons && chest == rows * 9 - 2) return NEXT;
            if (chest < container) return chest;
            if (chest < rows * 9) return -1;
            return chest - rows * 9 + container;
        }

        byte[] fill(int wid, byte[][] server) {
            java.util.Arrays.fill(items, new byte[]{-1, -1});
            for (int i = 0; i < server.length; i++) { int c = toChest(i); if (c >= 0 && c < items.length) items[c] = server[i]; }
            items[rows * 9 - 1] = info;
            if (buttons) {
                items[rows * 9 - 3] = button("\u00a7e<< Previous", "\u00a77Picks the previous recipe", "\u00a77(stonecutter) or pattern (loom)");
                items[rows * 9 - 2] = button("\u00a7eNext >>", "\u00a77Picks the next recipe", "\u00a77(stonecutter) or pattern (loom)");
            }
            Buf.Out o = pk(0x68).byt(wid).shrt(items.length);
            for (byte[] item : items) o.bytes(item);
            return o.done();
        }

        /** A server slot changed: a new kind of input clears the pick, a result answers a "next". */
        void slotChanged(int server, byte[] item) {
            if (!buttons) return;
            if (server == 0) {
                int id = item.length >= 2 ? (item[0] << 8 | item[1] & 255) : -1;
                if (id != inputId) { inputId = id; pick = -1; nextAt = 0; }
            }
            if (server == container - 1 && item.length >= 2 && (item[0] << 8 | item[1] & 255) >= 0) nextAt = 0;
        }

        void press(int wid, boolean next) throws IOException {
            pick = next ? pick + 1 : Math.max(0, pick - 1);
            nextAt = next ? System.currentTimeMillis() : 0;
            up.send(0x11, new Buf.Out().byt(wid).byt(pick).done());
        }

        /** "Next" past the last recipe changed nothing: start again from the first. */
        void tick(int wid) throws IOException {
            if (nextAt == 0 || System.currentTimeMillis() - nextAt < 400) return;
            nextAt = 0;
            if (pick <= 0) return;
            pick = 0;
            up.send(0x11, new Buf.Out().byt(wid).byt(0).done());
        }

        void refresh(int wid) throws IOException {
            Buf.Out o = pk(0x68).byt(wid).shrt(items.length);
            for (byte[] item : items) o.bytes(item == null ? new byte[]{-1, -1} : item);
            client.send(o.done());
            client.send(pk(0x67).byt(-1).shrt(-1).shrt(-1).done());   // empty the cursor
        }
    }

    private final Map<Integer, Opening> pendingOpen = new ConcurrentHashMap<>();
    private final Map<Integer, Chestified> chestified = new ConcurrentHashMap<>();
    private final java.util.Set<Integer> openWindows = ConcurrentHashMap.newKeySet();
    /** Open enchanting tables, and when an enchant button was last pressed. */
    private final java.util.Set<Integer> enchanting = ConcurrentHashMap.newKeySet();
    private volatile long enchantedAt;

    /** Container slots each old window type has; -1 when this client has no such window. */
    private int slotsOf(int type) {
        return switch (type) {
            case 1 -> 10; case 2 -> 3; case 3 -> 9; case 4 -> 1; case 5 -> 4;
            case 6 -> cp < 39 ? -3 : 3;                                       // villager trading: 1.3, and no use as a chest
            case 7 -> cp < 47 ? -1 : 1; case 8 -> cp < 47 ? -1 : 3;           // beacon, anvil: 1.4
            case 9 -> four ? -1 : 5; case 10 -> four ? 9 : 9; case 11 -> six ? -2 : -1;
            default -> -1;
        };
    }

    /** Opens window {@code wid} on the client as the server meant it, or as a chest when it can't show that. */
    private void openWindow(int wid, Opening op, int container) throws IOException {
        if (container < 0) container = 0;
        if (op != null) {
            int want = op.type() == 0 ? (container % 9 == 0 && container >= 9 && container <= 54 ? container : -1) : slotsOf(op.type());
            if (want == -3) { up.send(0x0D, new Buf.Out().byt(wid).done()); return; }
            if (want == container || want == -2) {
                int type = op.type(); String title = op.title();
                if (four && type == 10) { type = 3; if (!op.use()) title = "container.dispenser"; }   // dropper -> dispenser, same slots
                Buf.Out o = pk(0x64).byt(wid).byt(type).str16(title).byt(container);
                if (!four) o.bool(op.use());
                client.send(o.done());
                openWindows.add(wid);
                return;
            }
            if (container % 9 == 0 && container >= 9 && container <= 54 && op.type() != 10 && op.type() != 11) {   // e.g. a shulker box: a plain chest
                Buf.Out o = pk(0x64).byt(wid).byt(0).str16(op.title()).byt(container);
                if (!four) o.bool(true);
                client.send(o.done());
                openWindows.add(wid);
                return;
            }
        }
        if (container == 0 || container > 53) { up.send(0x0D, new Buf.Out().byt(wid).done()); return; }   // nothing to show
        String title = op != null ? op.title() : container == 2 ? "Stonecutter" : container == 4 ? "Smithing Table / Loom" : "Workstation";
        Chestified cw = new Chestified(container, infoItem(op, container));
        chestified.put(wid, cw);
        Buf.Out o = pk(0x64).byt(wid).byt(0).str16(cut(title, 32)).byt(cw.rows * 9);
        if (!four) o.bool(true);
        client.send(o.done());
    }

    /**
     * Enchanting tables want lapis since 1.8, and Via hides that slot from 1.7 (and so from old clients). A
     * shift-click on lapis in the inventory puts it there, so do that for the player when the table opens;
     * the server gives it back when the table closes.
     */
    private void autoLapis(int wid, byte[][] items) throws IOException {
        for (int i = 1; i < items.length && i <= 36; i++) {
            byte[] it = items[i];
            if (it == null || it.length < 5) continue;
            int id = (it[0] & 255) << 8 | it[1] & 255, damage = (it[3] & 255) << 8 | it[4] & 255;
            if (id != 351 || damage != 4) continue;
            up.send(0x0E, new Buf.Out().byt(wid).shrt(i).byt(0).shrt(-1000).byt(1).shrt(-1).done());
            dbg("lapis from slot " + i + " put in the enchanting table");
            return;
        }
    }

    /** An arrow named as a button, in the client's slot format. */
    private static byte[] button(String name, String... lore) {
        byte[] nbt = Nbt.named(name, java.util.List.of(lore));
        return new Buf.Out().shrt(262).byt(1).shrt(0).shrt(nbt.length).bytes(nbt).done();
    }

    /** A paper that tells what the chest's slots are, in the client's slot format. */
    private byte[] infoItem(Opening op, int container) {
        List<String> lore = new ArrayList<>();
        lore.add("\u00a77Your Minecraft version has no");
        lore.add("\u00a77screen for this, so it shows");
        lore.add("\u00a77as a chest. Slots, in order:");
        String t = op == null ? "" : Chat.strip(op.title()).toLowerCase(java.util.Locale.ROOT);
        if (op != null && op.type() == 11) { lore.add("\u00a7f1: saddle, 2: armor"); lore.add("\u00a7frest: the horse's chest"); }
        else if (t.contains("crafter") || (op != null && op.type() == 10 && container == 10)) { lore.add("\u00a7f1-9: crafting grid"); lore.add("\u00a7f10: result"); }
        else if (op != null && op.type() == 9) lore.add("\u00a7f1-5: hopper");
        else if (op == null && container == 4) { lore.add("\u00a7fSmithing: 1 template, 2 item,"); lore.add("\u00a7f3 material, 4 result"); lore.add("\u00a7fLoom: 1 banner, 2 dye,"); lore.add("\u00a7f3 pattern, 4 result"); lore.add("\u00a7fArrows: pick the pattern"); }
        else if (op == null && container == 2) { lore.add("\u00a7f1: input, 2: result"); lore.add("\u00a7fArrows: pick the recipe"); }
        else lore.add("\u00a7f1-" + container + ": the block's slots");
        lore.add("\u00a77This paper and the empty");
        lore.add("\u00a77slots do nothing.");
        byte[] nbt = Nbt.named("\u00a7eWhat goes where", lore);
        return new Buf.Out().shrt(339).byt(1).shrt(0).shrt(nbt.length).bytes(nbt).done();
    }

    private void moved(int eid, byte dx, byte dy, byte dz) {
        int[] p = playerPos.get(eid);
        if (p != null) playerPos.put(eid, new int[]{p[0] + dx, p[1] + dy, p[2] + dz});
    }

    /**
     * Modern servers play an attack sound where the attacker stands, which Via turns into the old
     * arrow-hit tick or ding. Old versions had no attack sound, so drop those right at a player's feet.
     */
    private boolean atPlayerFeet(int sx, int sy, int sz) {
        double x = sx / 8.0, y = sy / 8.0, z = sz / 8.0;
        if (!Double.isNaN(myX) && near(x, y, z, myX, myY, myZ)) return true;
        for (int[] p : playerPos.values()) if (near(x, y, z, p[0] / 32.0, p[1] / 32.0, p[2] / 32.0)) return true;
        return false;
    }

    private static boolean near(double x, double y, double z, double px, double py, double pz) {
        return Math.abs(x - px) < 0.3 && Math.abs(z - pz) < 0.3 && Math.abs(y - py) < 0.3;
    }

    /**
     * Old clients don't play the sound of a block they place: their server sent it to everyone,
     * placer included. Modern servers leave the placer out, so play it when the server confirms
     * a block at the spot the client just placed on.
     */
    private void placeSound(int x, int y, int z, int oldId) throws IOException {
        if (oldId == 0 || placing.isEmpty()) return;
        long now = System.currentTimeMillis();
        long[] hit = null;
        for (java.util.Iterator<long[]> it = placing.iterator(); it.hasNext(); ) {
            long[] p = it.next();
            if (now - p[7] > 1500) { it.remove(); continue; }
            // the new block's spot, or the clicked block itself when the new one replaced it (tall grass, snow)
            if ((x == p[0] && y == p[1] && z == p[2]) || (x == p[3] && y == p[4] && z == p[5] && oldId == p[6])) { hit = p; it.remove(); break; }
        }
        if (hit == null) return;
        Sounds.Place s = Sounds.place(oldId);
        client.send(pk(0x3E).str16(s.name()).int32((int) ((x + 0.5) * 8)).int32((int) ((y + 0.5) * 8)).int32((int) ((z + 0.5) * 8))
                .flt(s.volume()).byt(Math.min(255, Math.round(s.pitch() * 63))).done());
    }

    private void clientPlugin(String channel, DataInputStream in) throws IOException {
        int len = in.readShort();
        byte[] data = len > 0 ? Buf.readFully(in, len) : new byte[0];
        if (channel.equals("MC|AdvCdm") && data.length >= 14) {
            // 1.5: ints x, y, z + string16 command; 1.7: type byte 0, ints, UTF-8 command
            DataInputStream d = new DataInputStream(new java.io.ByteArrayInputStream(data));
            int x = d.readInt(), y = d.readInt(), z = d.readInt();
            String cmd = Buf.readStr16(d, 32767);
            data = new Buf.Out().byt(0).int32(x).int32(y).int32(z).str(cmd).done();
        }
        up.send(0x17, new Buf.Out().str(channel).shrt(data.length).bytes(data).done());
    }
}
