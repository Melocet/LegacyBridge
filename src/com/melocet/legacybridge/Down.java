package com.melocet.legacybridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The last step for 1.3.x (39), 1.2.4-1.2.5 (29), 1.2.1-1.2.3 (28), 1.1 (23) and 1.0 (22) clients: the {@link Translator} writes the
 * 1.4.2 stream, this rewrites each 1.4.2 packet into the client's own format (spec/142-to-10.md).
 * Block and item ids are already the client's (Remap.blockOld/itemOld); this changes layouts, drops what the
 * client lacks (an unknown packet id kills these clients) and rebuilds chunks.
 */
final class Down {

    private final Session client;
    private final int cp;
    private final long seed;
    private int dimension;
    private int playerEid;
    /** Columns the client has loaded (1.2.5 and older need a 0x32 first). */
    private final Set<Long> loaded = new HashSet<>();
    /** Entities the client can't show; every packet about them is dropped. */
    private final Set<Integer> hidden = ConcurrentHashMap.newKeySet();
    /** Metadata filter per entity: 1 = keep 0/1/8 only (replaced mob), 2 = no index 18 (ocelot as wolf), 3 = player. */
    private final Map<Integer, Integer> filter = new ConcurrentHashMap<>();

    /** The characters the pre-1.3 font draws (font.txt); anything else becomes '?'. */
    private static final String FONT = " !\"#$%&'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\]^_'abcdefghijklmnopqrstuvwxyz{|}~⌂"
            + "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜø£Ø×ƒ"
            + "áíóúñÑªº¿®¬½¼¡«»`§";

    Down(Session client, int cp, long seed) {
        this.client = client;
        this.cp = cp;
        this.seed = seed;
    }

    private static Buf.Out pk(int id) { return new Buf.Out().byt(id); }

    private void out(byte[] p) throws IOException { client.write(p); }

    /** Text the client can draw: its font only, and the colour codes it knows. */
    String text(String s) {
        if (cp > 29) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' && i + 1 < s.length() && cp <= 23) {
                char code = Character.toLowerCase(s.charAt(i + 1));
                if (code == 'r') { b.append("§f"); i++; continue; }
                if (code >= (cp == 22 ? 'k' : 'l') && code <= 'o') { i++; continue; }
            }
            b.append(FONT.indexOf(c) >= 0 ? c : '?');
        }
        return b.toString();
    }

    /** One 1.4.2 packet to the client. */
    void send(byte[] p) throws IOException {
        Buf b = new Buf(p);
        int id = b.readUByte();
        switch (id) {
            case 0x05, 0x1C, 0x1E, 0x1F, 0x20, 0x21, 0x22, 0x23, 0x26, 0x28, 0x29, 0x2A -> {
                if (hidden.contains(intAt(p, 1))) return;
            }
            case 0x16, 0x27 -> {
                if (hidden.contains(intAt(p, 1)) || hidden.contains(intAt(p, 5))) return;
            }
            default -> {}
        }
        byte[] r = convert(id, b, p);
        if (r != null) out(r);
    }

    private byte[] convert(int id, Buf b, byte[] p) throws IOException {
        switch (id) {
            case 0x01: { // login: int eid, str levelType, byte gm, byte dim, byte diff, byte height, byte max
                int eid = b.readInt(); String lt = b.readStr16(); int gm = b.readByte(), dim = b.readByte(), diff = b.readByte(); b.readByte(); int max = b.readUByte();
                playerEid = eid; dimension = dim; loaded.clear(); hidden.clear(); filter.clear();
                if (cp == 39) return p;
                int g = (gm & 7) == 1 ? 1 : 0;
                Buf.Out o = pk(0x01).int32(eid).str16("");
                if (cp >= 28) return o.str16(lt).int32(g).int32(dim).byt(diff).byt(0).byt(max).done();
                o.int64(seed);
                if (cp == 23) o.str16(lt);
                return o.int32(g).byt(dim).byt(diff).byt(128).byt(max).done();
            }
            case 0x03: return pk(0x03).str16(text(b.readStr16())).done();
            case 0x04: { b.readLong(); return pk(0x04).int64(b.readLong()).done(); }   // just the time of day
            case 0x05: { // equipment
                if (cp == 39) return p;
                int eid = b.readInt(), slot = b.readShort(); Slot s = slot(b);
                return pk(0x05).int32(eid).shrt(slot).shrt(s.id).shrt(s.id < 0 ? 0 : s.damage).done();
            }
            case 0x09: { // respawn: int dim, byte diff, byte gm, short height, str levelType
                int dim = b.readInt(), diff = b.readByte(), gm = b.readByte(), h = b.readShort(); String lt = b.readStr16();
                if (dim != dimension) loaded.clear();
                dimension = dim; hidden.clear(); filter.clear();
                if (cp == 39) return p;
                int g = (gm & 7) == 1 ? 1 : 0;
                if (cp >= 28) return pk(0x09).int32(dim).byt(diff).byt(g).shrt(h).str16(lt).done();
                Buf.Out o = pk(0x09).byt(dim).byt(diff).byt(g).shrt(128).int64(seed);
                if (cp == 23) o.str16(lt);
                return o.done();
            }
            case 0x14: { // named entity: int eid, str name, int x,y,z, byte yaw, pitch, short item, meta
                int eid = b.readInt(); String name = b.readStr16(); int x = b.readInt(), y = b.readInt(), z = b.readInt(); int yaw = b.readByte(), pitch = b.readByte(), item = b.readShort();
                filter.put(eid, 3);
                Buf.Out o = pk(0x14).int32(eid).str16(name).int32(x).int32(y).int32(z).byt(yaw).byt(pitch).shrt(item);
                if (cp == 39) { meta(b, o, 3); return o.done(); }
                // 1.2.5 and older: no metadata here; flags (sneaking, burning) follow as 0x28
                Buf.Out m = new Buf.Out(); meta(b, m, 4);
                out(o.done());
                byte[] md = m.done();
                return md.length > 1 ? pk(0x28).int32(eid).bytes(md).done() : null;
            }
            case 0x15: { // dropped item: int eid, slot (with NBT), int x,y,z, 3 bytes
                int eid = b.readInt(); Slot s = slot(b);
                return pk(0x15).int32(eid).shrt(s.id).byt(s.count).shrt(s.damage).bytes(b.readRest()).done();
            }
            case 0x17: { // object: int eid, byte type, int x,y,z, int data, [3 shorts]
                int eid = b.readInt(); int type = b.readUByte(); int x = b.readInt(), y = b.readInt(), z = b.readInt(); int data = b.readInt();
                int vx = 0, vy = 0, vz = 0;
                if (data > 0) { vx = b.readShort(); vy = b.readShort(); vz = b.readShort(); }
                if (type == 71) { hidden.add(eid); return null; }               // item frame (1.4.2)
                if (type == 66) type = 64;                                      // wither skull -> small fireball
                if (type == 75 && cp <= 23) type = 61;                          // xp bottle (1.2) -> snowball
                if (type == 70 && cp <= 29) {                                   // 1.2.5: one type per falling block
                    int blk = data & 0xFFFF;
                    type = blk == 13 ? 71 : blk == 122 ? 74 : 70;
                    data = 0;
                }
                Buf.Out o = pk(0x17).int32(eid).byt(type).int32(x).int32(y).int32(z).int32(data);
                if (data > 0) o.shrt(vx).shrt(vy).shrt(vz);
                if (data <= 0 && (vx | vy | vz) != 0) { out(o.done()); return pk(0x1C).int32(eid).shrt(vx).shrt(vy).shrt(vz).done(); }
                return o.done();
            }
            case 0x18: { // mob: int eid, ubyte type, int x,y,z, byte yaw, pitch, head, short vx,vy,vz, meta
                int eid = b.readInt(); int type = b.readUByte(); int x = b.readInt(), y = b.readInt(), z = b.readInt();
                int yaw = b.readByte(), pitch = b.readByte(), head = b.readByte(); int vx = b.readShort(), vy = b.readShort(), vz = b.readShort();
                int mode = 0;
                switch (type) {
                    case 64 -> { type = 61; mode = 1; }                         // wither -> blaze
                    case 65 -> { hidden.add(eid); return null; }                // bat
                    case 66 -> { type = 120; mode = 1; }                        // witch -> villager
                    case 98 -> { if (cp <= 23) { type = 95; mode = 2; } }       // ocelot (1.2) -> wolf
                    case 99 -> { if (cp <= 23) { type = 97; mode = 1; } }       // iron golem (1.2) -> snow golem
                    default -> {}
                }
                if (mode != 0) filter.put(eid, mode); else filter.remove(eid);
                Buf.Out o = pk(0x18).int32(eid).byt(type).int32(x).int32(y).int32(z).byt(yaw).byt(pitch);
                if (cp >= 28) o.byt(head);
                if (cp == 39) o.shrt(vx).shrt(vy).shrt(vz);
                meta(b, o, mode);
                if (cp < 39 && (vx | vy | vz) != 0) { out(o.done()); return pk(0x1C).int32(eid).shrt(vx).shrt(vy).shrt(vz).done(); }
                return o.done();
            }
            case 0x19: { // painting: int eid, str title, int x,y,z, int dir
                int eid = b.readInt(); String t = b.readStr16(); int x = b.readInt(), y = b.readInt(), z = b.readInt(), dir = b.readInt();
                if (t.equals("Wither")) t = "SkullAndRoses";
                return pk(0x19).int32(eid).str16(t).int32(x).int32(y).int32(z).int32(dir == 0 ? 2 : dir == 2 ? 0 : dir).done();
            }
            case 0x1D: { // destroy
                int n = b.readUByte(); int[] ids = new int[n];
                for (int i = 0; i < n; i++) { ids[i] = b.readInt(); filter.remove(ids[i]); }
                if (cp == 39) { for (int e : ids) hidden.remove(e); return p; }
                for (int e : ids) { if (!hidden.remove(e)) out(pk(0x1D).int32(e).done()); }
                return null;
            }
            case 0x23: return cp <= 23 ? null : p;                              // head look (1.2)
            case 0x28: { int eid = b.readInt(); Buf.Out o = pk(0x28).int32(eid); meta(b, o, filter.getOrDefault(eid, 0)); return o.done(); }
            case 0x29: { int eid = b.readInt(); int eff = b.readByte(); return eff == 20 ? null : p; }   // wither effect (1.4.2)
            case 0x2A: { int eid = b.readInt(); int eff = b.readByte(); return eff == 20 ? null : p; }
            case 0x33: return chunk(b);
            case 0x34: return multi(b, p);
            case 0x35: { // block change: int x, ubyte y, int z, short id, ubyte meta
                int x = b.readInt(), y = b.readUByte(), z = b.readInt(), blk = b.readShort(), m = b.readUByte();
                if (cp == 39) return p;
                if (cp <= 23 && y >= 128) return null;
                if (!loaded.contains(key(x >> 4, z >> 4))) return null;
                return pk(0x35).int32(x).byt(y).int32(z).byt(blk).byt(m).done();
            }
            case 0x36: { // block action: int x, short y, int z, byte, byte, short block
                int x = b.readInt(), y = b.readShort(), z = b.readInt(), b1 = b.readByte(), b2 = b.readByte(), blk = b.readShort();
                if (cp == 39) return p;
                if (blk == 0 || (cp <= 23 && y >= 128)) return null;
                return pk(0x36).int32(x).shrt(y).int32(z).byt(b1).byt(b2).done();
            }
            case 0x37: return cp == 39 ? p : null;                              // break animation (1.3)
            case 0x38: return bulk(b, p);
            case 0x3C: { // explosion: 3 doubles, float r, int n, 3n bytes, 3 floats (player knockback)
                if (cp == 39) return p;
                double x = b.readDouble(), y = b.readDouble(), z = b.readDouble(); float r = b.readFloat(); int n = b.readInt(); byte[] rec = b.readBytes(n * 3);
                float kx = b.readFloat(), ky = b.readFloat(), kz = b.readFloat();
                out(pk(0x3C).dbl(x).dbl(y).dbl(z).flt(r).int32(n).bytes(rec).done());
                if (kx == 0 && ky == 0 && kz == 0) return null;
                return pk(0x1C).int32(playerEid).shrt(vel(kx)).shrt(vel(ky)).shrt(vel(kz)).done();
            }
            case 0x3D: { // effect: int id, int x, ubyte y, int z, int data, bool global
                int e = b.readInt(), x = b.readInt(), y = b.readUByte(), z = b.readInt(), data = b.readInt();
                switch (e) {
                    case 1009 -> e = cp <= 23 ? 1009 : 1008;                    // fireball
                    case 1008 -> { if (cp <= 23) e = 1009; }
                    case 1010, 1011, 1012 -> { if (cp <= 23) return null; }     // zombie on doors (1.2)
                    case 1014, 1015, 1016, 1017, 1020, 1021, 1022 -> { return null; }   // wither, bat, zombie villager, anvil
                    case 2001 -> { if (cp <= 23) data = (data & 0xFFF) | ((data >>> 12 & 15) << 8); }
                    default -> {}
                }
                return pk(0x3D).int32(e).int32(x).byt(y).int32(z).int32(data).done();
            }
            case 0x3E: { // named sound
                if (cp < 39) return null;                                       // 1.2.5 and older make their own sounds
                String name = sound13(b.readStr16());
                return name == null ? null : pk(0x3E).str16(name).bytes(b.readRest()).done();
            }
            case 0x46: { int reason = b.readUByte(), v = b.readUByte();
                if (reason > (cp == 39 ? 5 : 4)) return null;
                if (reason == 3 && cp < 39) v = v == 1 ? 1 : 0;
                return pk(0x46).byt(reason).byt(v).done(); }
            case 0x64: { // window: ubyte id, ubyte type, str title, ubyte slots
                int wid = b.readUByte(), type = b.readUByte(); String title = text(b.readStr16()); int slots = b.readUByte();
                if (type > (cp == 39 ? 6 : 5)) { client.upstreamCloseWindow(wid); return null; }   // beacon, anvil (1.4.2); villager (1.3)
                int max = cp <= 23 ? 16 : 32;
                if (title.length() > max) title = title.substring(0, max);
                return pk(0x64).byt(wid).byt(type).str16(title).byt(slots).done();
            }
            case 0x67: { if (cp == 39) return p; int w = b.readByte(), s = b.readShort(); Buf.Out o = pk(0x67).byt(w).shrt(s); oldSlot(o, slot(b)); return o.done(); }
            case 0x68: { if (cp == 39) return p; int w = b.readByte(), n = b.readShort(); Buf.Out o = pk(0x68).byt(w).shrt(n);
                for (int i = 0; i < n; i++) oldSlot(o, slot(b));
                return o.done(); }
            case 0x6B: { if (cp == 39) return p; int s = b.readShort(); Buf.Out o = pk(0x6B).shrt(s); oldSlot(o, slot(b)); return o.done(); }
            case 0x82: { Buf.Out o = pk(0x82).int32(b.readInt()).shrt(b.readShort()).int32(b.readInt());
                for (int i = 0; i < 4; i++) o.str16(text(b.readStr16()));
                return o.done(); }
            case 0x83: { // map: short item, short map, ubyte len, data; icons are rot << 4 | type before 1.4
                int item = b.readShort(), map = b.readShort(), len = b.readUByte(); byte[] d = b.readBytes(len);
                if (len > 0 && d[0] == 1) for (int i = 1; i < len; i += 3) d[i] = (byte) ((d[i] & 0x0F) << 4 | (d[i] >> 4 & 0x0F));
                return pk(0x83).shrt(item).shrt(map).byt(len).bytes(d).done();
            }
            case 0x84: { // tile entity: int x, short y, int z, byte action, short len, NBT
                int x = b.readInt(), y = b.readShort(), z = b.readInt(), action = b.readUByte(); int len = b.readShort();
                if (action != 1 || cp <= 23) return null;                       // only spawners; none at all before 1.2
                if (cp == 39) return p;
                String mob = len > 0 ? Nbt.spawnerMob(b.readBytes(len)) : null;
                return pk(0x84).int32(x).shrt(y).int32(z).byt(1).int32(mobId(mob)).int32(0).int32(0).done();
            }
            case 0xCA: { // abilities: byte flags, byte fly, byte walk
                if (cp == 39) return p;
                if (cp <= 28) return null;                                      // abilities: 1.2.4
                int f = b.readByte();
                return pk(0xCA).bool((f & 1) != 0).bool((f & 2) != 0).bool((f & 4) != 0).bool((f & 8) != 0).done();
            }
            case 0xCB: return cp == 39 ? p : null;                              // tab complete (1.3)
            case 0xFA: { // plugin message
                if (cp == 22) return null;
                String ch = b.readStr16(); int len = b.readShort(); byte[] d = len > 0 ? b.readBytes(len) : new byte[0];
                if (cp < 39) return ch.startsWith("MC|") ? null : p;
                if (!ch.equals("MC|TrList")) return p;
                byte[] nd = trades(d);
                return nd == null ? null : pk(0xFA).str16(ch).shrt(nd.length).bytes(nd).done();
            }
            case 0xFC, 0xFD: return null;
            default: return p;
        }
    }

    private static int intAt(byte[] p, int i) {
        return p.length < i + 4 ? Integer.MIN_VALUE : (p[i] & 0xFF) << 24 | (p[i + 1] & 0xFF) << 16 | (p[i + 2] & 0xFF) << 8 | (p[i + 3] & 0xFF);
    }

    private static int vel(float v) { return Math.max(-32768, Math.min(32767, Math.round(v * 8000))); }

    // ---- slots and metadata ----

    private record Slot(int id, int count, int damage, byte[] nbt) {}

    /** A 1.4.2 slot (NBT after every item). */
    private static Slot slot(Buf b) throws IOException {
        int id = b.readShort();
        if (id < 0) return new Slot(-1, 0, 0, null);
        int count = b.readByte(), damage = b.readShort(), n = b.readShort();
        return new Slot(id, count, damage, n > 0 ? b.readBytes(n) : null);
    }

    /** 1.2.5 and older: the NBT only follows damageable items. */
    private void oldSlot(Buf.Out o, Slot s) {
        o.shrt(s.id);
        if (s.id < 0) return;
        o.byt(s.count).shrt(s.damage);
        if (!Remap.oldNbt(s.id)) return;
        byte[] nbt = s.nbt;
        if (nbt != null && cp == 22) nbt = Nbt.stripEnchantments(nbt, 48, 51);   // 1.0 has no bow enchantments
        if (nbt == null) o.shrt(-1); else o.shrt(nbt.length).bytes(nbt);
    }

    /**
     * 1.4.2 metadata to the b1.5 form all four use (items always 5 bytes).
     * mode 1: keep 0, 1, 8 only; 2: drop 18; 3: player, drop 16; 4: index 0 only, and only when it's set.
     */
    private static void meta(Buf b, Buf.Out o, int mode) throws IOException {
        while (true) {
            int key = b.readUByte();
            if (key == 0x7F) break;
            int type = key >> 5, idx = key & 31;
            Buf.Out v = new Buf.Out();
            switch (type) {
                case 0 -> v.byt(b.readByte());
                case 1 -> v.shrt(b.readShort());
                case 2 -> v.int32(b.readInt());
                case 3 -> v.flt(b.readFloat());
                case 4 -> v.str16(b.readStr16());
                case 5 -> { int id = b.readShort(); if (id < 0) v.shrt(-1).byt(0).shrt(0); else v.shrt(id).byt(b.readByte()).shrt(b.readShort()); }
                case 6 -> v.int32(b.readInt()).int32(b.readInt()).int32(b.readInt());
                default -> throw new IOException("bad metadata type " + type);
            }
            byte[] val = v.done();
            boolean keep = switch (mode) {
                case 1 -> idx == 0 || idx == 1 || idx == 8;
                case 2 -> idx != 18;
                case 3 -> idx != 16;
                case 4 -> idx == 0 && type == 0 && val[0] != 0;
                default -> true;
            };
            if (keep) o.byt(key).bytes(val);
        }
        o.byt(0x7F);
    }

    /** MC|TrList for 1.3: no "disabled" flag per trade. */
    private static byte[] trades(byte[] d) {
        try {
            Buf b = new Buf(d);
            Buf.Out o = new Buf.Out().int32(b.readInt());
            int n = b.readUByte(); o.byt(n);
            for (int i = 0; i < n; i++) {
                copySlot(b, o); copySlot(b, o);
                boolean two = b.readBool(); o.bool(two);
                if (two) copySlot(b, o);
                b.readBool();
            }
            return o.done();
        } catch (IOException e) {
            return null;
        }
    }

    private static void copySlot(Buf b, Buf.Out o) throws IOException {
        Slot s = slot(b);
        o.shrt(s.id);
        if (s.id < 0) return;
        o.byt(s.count).shrt(s.damage);
        if (s.nbt == null) o.shrt(-1); else o.shrt(s.nbt.length).bytes(s.nbt);
    }

    private static int mobId(String name) {
        if (name == null) return 90;
        return switch (name) {
            case "Creeper" -> 50; case "Skeleton" -> 51; case "Spider" -> 52; case "Giant" -> 53; case "Zombie" -> 54;
            case "Slime" -> 55; case "Ghast" -> 56; case "PigZombie" -> 57; case "Enderman" -> 58; case "CaveSpider" -> 59;
            case "Silverfish" -> 60; case "Blaze" -> 61; case "LavaSlime" -> 62; case "EnderDragon" -> 63;
            case "Sheep" -> 91; case "Cow" -> 92; case "Chicken" -> 93; case "Squid" -> 94; case "Wolf" -> 95;
            case "MushroomCow" -> 96; case "SnowMan" -> 97; case "Ozelot" -> 98; case "VillagerGolem" -> 99; case "Villager" -> 120;
            default -> 90;
        };
    }

    // ---- sounds (1.3 only; older clients make their own) ----

    private static final Map<String, String> SOUNDS_13 = Map.ofEntries(
            Map.entry("damage.hit", "damage.hurtflesh"),
            Map.entry("mob.chicken.say", "mob.chicken"), Map.entry("mob.chicken.hurt", "mob.chickenhurt"), Map.entry("mob.chicken.plop", "mob.chickenplop"),
            Map.entry("mob.cow.say", "mob.cow"), Map.entry("mob.cow.hurt", "mob.cowhurt"),
            Map.entry("mob.creeper.say", "mob.creeper"), Map.entry("mob.creeper.death", "mob.creeperdeath"),
            Map.entry("mob.pig.say", "mob.pig"), Map.entry("mob.pig.death", "mob.pigdeath"),
            Map.entry("mob.sheep.say", "mob.sheep"),
            Map.entry("mob.skeleton.say", "mob.skeleton"), Map.entry("mob.skeleton.death", "mob.skeletondeath"), Map.entry("mob.skeleton.hurt", "mob.skeletonhurt"),
            Map.entry("mob.slime.small", "mob.slime"), Map.entry("mob.slime.big", "mob.slime"), Map.entry("mob.slime.attack", "mob.slimeattack"),
            Map.entry("mob.spider.say", "mob.spider"), Map.entry("mob.spider.death", "mob.spiderdeath"),
            Map.entry("mob.zombie.say", "mob.zombie"), Map.entry("mob.zombie.death", "mob.zombiedeath"), Map.entry("mob.zombie.hurt", "mob.zombiehurt"),
            Map.entry("mob.ghast.affectionate_scream", "mob.ghast.affectionate scream"), Map.entry("random.wood_click", "random.wood click"),
            Map.entry("random.anvil_land", "random.break"));

    private static String sound13(String n) {
        String r = SOUNDS_13.get(n);
        if (r != null) return r;
        if (n.startsWith("dig.")) return "step." + n.substring(4);
        if (n.startsWith("fireworks.") || n.startsWith("minecart.") || n.startsWith("mob.bat.") || n.startsWith("mob.wither.")
                || n.startsWith("mob.enderdragon.") || n.startsWith("mob.zombie.infect") || n.startsWith("mob.zombie.remedy")
                || n.startsWith("mob.zombie.unfect") || n.endsWith(".step") || n.startsWith("random.anvil") || n.equals("liquid.swim")
                || n.equals("mob.sheep.shear") || n.equals("random.classic_hurt") || n.equals("random.successful_hit") || n.equals("step.ladder")) return null;
        return n;
    }

    // ---- chunks ----

    private static long key(int cx, int cz) { return (long) cx << 32 | (cz & 0xFFFFFFFFL); }

    /** 1.4.2 0x33: int cx, int cz, bool groundUp, ushort primary, ushort add (0), int size, zlib (sky light always there). */
    private byte[] chunk(Buf b) throws IOException {
        int cx = b.readInt(), cz = b.readInt(); boolean g = b.readBool(); int primary = b.readUShort(); b.readUShort(); int len = b.readInt();
        byte[] z = b.readBytes(len);
        if (cp == 39) return pk(0x33).int32(cx).int32(cz).bool(g).shrt(primary).shrt(0).int32(len).bytes(z).done();
        long k = key(cx, cz);
        if (g && primary == 0) { if (loaded.remove(k)) out(pk(0x32).int32(cx).int32(cz).bool(false).done()); return null; }
        if (!loaded.contains(k)) {
            if (!g) return null;                                                // update for a column the client doesn't have
            out(pk(0x32).int32(cx).int32(cz).bool(true).done());
            loaded.add(k);
        }
        if (cp >= 28) return pk(0x33).int32(cx).int32(cz).bool(g).shrt(primary).shrt(0).int32(len).int32(0).bytes(z).done();
        cuboids(cx, cz, g, primary, inflate(z), 0);
        return null;
    }

    /** 1.4.2 0x38 (no sky flag, sky light always): one 0x33 per column for 1.2.5 and older. */
    private byte[] bulk(Buf b, byte[] p) throws IOException {
        if (cp == 39) return p;
        int n = b.readShort(); int len = b.readInt(); byte[] d = inflate(b.readBytes(len));
        int off = 0;
        for (int i = 0; i < n; i++) {
            int cx = b.readInt(), cz = b.readInt(), primary = b.readUShort(); b.readUShort();
            int size = Integer.bitCount(primary) * 10240 + 256;
            long k = key(cx, cz);
            if (!loaded.contains(k)) { out(pk(0x32).int32(cx).int32(cz).bool(true).done()); loaded.add(k); }
            if (off + size > d.length) break;
            if (cp >= 28) {
                byte[] z = deflate(java.util.Arrays.copyOfRange(d, off, off + size));
                out(pk(0x33).int32(cx).int32(cz).bool(true).shrt(primary).shrt(0).int32(z.length).int32(0).bytes(z).done());
            } else {
                cuboids(cx, cz, true, primary, d, off);
            }
            off += size;
        }
        return null;
    }

    /**
     * 1.1/1.0: the column as 128-high cuboids (x << 11 | z << 7 | y order); a full column for groundUp, else one
     * cuboid per run of sent sections below y 128. Everything above 127 is gone.
     */
    private void cuboids(int cx, int cz, boolean g, int primary, byte[] d, int off) throws IOException {
        int n = Integer.bitCount(primary);
        int ids = off, metas = ids + n * 4096, bl = metas + n * 2048, sl = bl + n * 2048;
        int[] sec = new int[16];
        int k = 0;
        for (int s = 0; s < 16; s++) sec[s] = (primary & (1 << s)) != 0 ? k++ : -1;
        int from = 0;
        while (from < 8) {
            int to;
            if (g) { from = 0; to = 8; }
            else {
                while (from < 8 && sec[from] < 0) from++;
                if (from >= 8) break;
                to = from;
                while (to < 8 && sec[to] >= 0) to++;
            }
            int ys = (to - from) * 16, ybase = from * 16, cells = 256 * ys;
            byte[] o = new byte[cells * 5 / 2];
            int mo = cells, lo = mo + cells / 2, so = lo + cells / 2;
            int emptySky = dimension == 0 ? 15 : 0;
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int yy = 0; yy < ys; yy++) {
                int y = ybase + yy, s = y >> 4, j = (y & 15) << 8 | z << 4 | x, i = (x * 16 + z) * ys + yy;
                int si = sec[s];
                if (si >= 0) {
                    o[i] = d[ids + si * 4096 + j];
                    setNib(o, mo, i, nib(d, metas + si * 2048, j));
                    setNib(o, lo, i, nib(d, bl + si * 2048, j));
                    setNib(o, so, i, nib(d, sl + si * 2048, j));
                } else {
                    setNib(o, so, i, emptySky);
                }
            }
            byte[] z = deflate(o);
            out(pk(0x33).int32(cx * 16).shrt(ybase).int32(cz * 16).byt(15).byt(ys - 1).byt(15).int32(z.length).bytes(z).done());
            if (g) break;
            from = to;
        }
    }

    /** 1.4.2 0x34 -> 1.1/1.0: positions, then ids, then metas; nothing above y 127. */
    private byte[] multi(Buf b, byte[] p) throws IOException {
        if (cp >= 28) return p;
        int cx = b.readInt(), cz = b.readInt(), n = b.readUShort(); b.readInt();
        if (!loaded.contains(key(cx, cz))) return null;
        int[] pos = new int[n], blk = new int[n]; int m = 0;
        for (int i = 0; i < n; i++) {
            int ps = b.readUShort(), bk = b.readUShort();
            if ((ps & 255) >= 128) continue;
            pos[m] = ps; blk[m] = bk; m++;
        }
        if (m == 0) return null;
        Buf.Out o = pk(0x34).int32(cx).int32(cz).shrt(m);
        for (int i = 0; i < m; i++) o.shrt(pos[i]);
        for (int i = 0; i < m; i++) o.byt(blk[i] >> 4);
        for (int i = 0; i < m; i++) o.byt(blk[i] & 15);
        return o.done();
    }

    private static int nib(byte[] a, int base, int i) { int v = a[base + (i >> 1)]; return (i & 1) == 0 ? v & 15 : v >> 4 & 15; }

    private static void setNib(byte[] a, int base, int i, int v) {
        int k = base + (i >> 1);
        a[k] = (byte) ((i & 1) == 0 ? (a[k] & 0xF0) | (v & 15) : (a[k] & 0x0F) | (v & 15) << 4);
    }

    private static byte[] inflate(byte[] z) throws IOException {
        Inflater inf = new Inflater();
        inf.setInput(z);
        ByteArrayOutputStream o = new ByteArrayOutputStream(z.length * 4);
        byte[] buf = new byte[65536];
        try {
            while (!inf.finished()) {
                int r = inf.inflate(buf);
                if (r == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                o.write(buf, 0, r);
            }
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException(e);
        } finally {
            inf.end();
        }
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
}
