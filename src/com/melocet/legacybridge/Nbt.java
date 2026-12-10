package com.melocet.legacybridge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Just enough NBT to fix what newer servers put in items and block entities that a 1.5.2 client
 * can't read: a player head's owner is a compound since 1.7.6 (SkullOwner {Name, Id, Properties})
 * but a plain name string in 1.5; the skull block's Owner compound was ExtraType there.
 */
final class Nbt {

    private Nbt() {}

    record Tag(int type, Object value) {}

    /** Gzipped item NBT as 1.5.2 wants it; the same bytes when nothing needs changing, null if unreadable. */
    static byte[] fixItem(byte[] gz) {
        try {
            Object[] root = read(gz);
            @SuppressWarnings("unchecked") Map<String, Tag> c = (Map<String, Tag>) ((Tag) root[1]).value();
            boolean changed = false;
            Tag owner = c.get("SkullOwner");
            if (owner != null && owner.type() == 10) {                 // player head owner: compound -> name
                String name = nameOf(owner);
                if (name == null) c.remove("SkullOwner"); else c.put("SkullOwner", new Tag(8, name));
                changed = true;
            }
            changed |= fixFireworks(c);
            return changed ? write((String) root[0], (Tag) root[1]) : gz;
        } catch (Exception e) {
            return null;                                              // unreadable: send the item without NBT
        }
    }

    /** Fireworks and firework stars: 1.5.2 reads Type, Flicker, Trail and Flight as bytes. */
    @SuppressWarnings("unchecked")
    private static boolean fixFireworks(Map<String, Tag> c) {
        boolean changed = false;
        Tag fw = c.get("Fireworks");
        if (fw != null && fw.type() == 10) {
            Map<String, Tag> f = (Map<String, Tag>) fw.value();
            changed |= toByte(f, "Flight");
            Tag ex = f.get("Explosions");
            if (ex != null && ex.type() == 9) {
                Object[] l = (Object[]) ex.value();
                if ((Integer) l[0] == 10) for (Object o : (List<Object>) l[1]) changed |= fixExplosion((Map<String, Tag>) o);
            }
        }
        Tag star = c.get("Explosion");
        if (star != null && star.type() == 10) changed |= fixExplosion((Map<String, Tag>) star.value());
        return changed;
    }

    private static boolean fixExplosion(Map<String, Tag> e) {
        return toByte(e, "Type") | toByte(e, "Flicker") | toByte(e, "Trail");
    }

    private static boolean toByte(Map<String, Tag> m, String key) {
        Tag t = m.get(key);
        if (t == null || t.type() == 1 || !(t.value() instanceof Number n)) return false;
        m.put(key, new Tag(1, (byte) n.intValue()));
        return true;
    }

    /** Gzipped skull block entity: Owner compound -> ExtraType name. */
    static byte[] fixSkull(byte[] gz) {
        try {
            Object[] root = read(gz);
            @SuppressWarnings("unchecked") Map<String, Tag> c = (Map<String, Tag>) ((Tag) root[1]).value();
            Tag owner = c.remove("Owner");
            if (owner == null) owner = c.remove("SkullOwner");
            if (owner == null) return gz;
            String name = owner.type() == 8 ? (String) owner.value() : nameOf(owner);
            if (name != null && !c.containsKey("ExtraType")) c.put("ExtraType", new Tag(8, name));
            return write((String) root[0], (Tag) root[1]);
        } catch (Exception e) {
            return null;
        }
    }

    /** The mob a spawner shows (EntityId), or null. */
    static String spawnerMob(byte[] gz) {
        try {
            @SuppressWarnings("unchecked") Map<String, Tag> c = (Map<String, Tag>) ((Tag) read(gz)[1]).value();
            Tag t = c.get("EntityId");
            return t != null && t.type() == 8 ? (String) t.value() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Item NBT without the enchantments min..max (1.0 has no bow enchantments); the same bytes when there are none. */
    @SuppressWarnings("unchecked")
    static byte[] stripEnchantments(byte[] gz, int min, int max) {
        try {
            Object[] root = read(gz);
            Map<String, Tag> c = (Map<String, Tag>) ((Tag) root[1]).value();
            Tag ench = c.get("ench");
            if (ench == null || ench.type() != 9) return gz;
            List<Object> l = (List<Object>) ((Object[]) ench.value())[1];
            boolean changed = l.removeIf(o -> o instanceof Map<?, ?> m && m.get("id") instanceof Tag t
                    && t.value() instanceof Number n && n.intValue() >= min && n.intValue() <= max);
            if (!changed) return gz;
            if (l.isEmpty()) c.remove("ench");
            return c.isEmpty() ? null : write((String) root[0], (Tag) root[1]);
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static String nameOf(Tag compound) {
        Tag n = ((Map<String, Tag>) compound.value()).get("Name");
        return n != null && n.type() == 8 ? (String) n.value() : null;
    }

    // ---- reading / writing ----

    private static Object[] read(byte[] gz) throws IOException {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(gz)))) {
            int type = in.readUnsignedByte();
            if (type != 10) throw new IOException("root is not a compound");
            String name = in.readUTF();
            return new Object[]{name, new Tag(10, payload(in, 10, 0))};
        }
    }

    private static Object payload(DataInputStream in, int type, int depth) throws IOException {
        if (depth > 64) throw new IOException("NBT too deep");
        switch (type) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: { byte[] b = new byte[in.readInt()]; in.readFully(b); return b; }
            case 8: return in.readUTF();
            case 9: {
                int et = in.readUnsignedByte(), n = in.readInt();
                List<Object> l = new ArrayList<>(Math.max(0, n));
                for (int i = 0; i < n; i++) l.add(payload(in, et, depth + 1));
                return new Object[]{et, l};
            }
            case 10: {
                Map<String, Tag> m = new LinkedHashMap<>();
                while (true) {
                    int t = in.readUnsignedByte();
                    if (t == 0) return m;
                    String k = in.readUTF();
                    m.put(k, new Tag(t, payload(in, t, depth + 1)));
                }
            }
            case 11: { int n = in.readInt(); int[] a = new int[n]; for (int i = 0; i < n; i++) a[i] = in.readInt(); return a; }
            case 12: { int n = in.readInt(); long[] a = new long[n]; for (int i = 0; i < n; i++) a[i] = in.readLong(); return a; }
            default: throw new IOException("bad NBT type " + type);
        }
    }

    /** Gzipped NBT for an item with a display name and lore lines, as 1.4-1.6 read it. */
    static byte[] named(String name, List<String> lore) {
        Map<String, Tag> display = new LinkedHashMap<>();
        display.put("Name", new Tag(8, name));
        display.put("Lore", new Tag(9, new Object[]{8, new java.util.ArrayList<Object>(lore)}));
        Map<String, Tag> root = new LinkedHashMap<>();
        root.put("display", new Tag(10, display));
        try {
            return write("", new Tag(10, root));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] write(String name, Tag root) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bo))) {
            out.writeByte(10);
            out.writeUTF(name);
            writePayload(out, root.type(), root.value());
        }
        return bo.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static void writePayload(DataOutputStream out, int type, Object v) throws IOException {
        switch (type) {
            case 1 -> out.writeByte((Byte) v);
            case 2 -> out.writeShort((Short) v);
            case 3 -> out.writeInt((Integer) v);
            case 4 -> out.writeLong((Long) v);
            case 5 -> out.writeFloat((Float) v);
            case 6 -> out.writeDouble((Double) v);
            case 7 -> { byte[] b = (byte[]) v; out.writeInt(b.length); out.write(b); }
            case 8 -> out.writeUTF((String) v);
            case 9 -> {
                Object[] p = (Object[]) v;
                int et = (Integer) p[0];
                List<Object> l = (List<Object>) p[1];
                // 1.5 has no long arrays; a list of them can't appear in item data it reads anyway
                out.writeByte(et);
                out.writeInt(l.size());
                for (Object o : l) writePayload(out, et, o);
            }
            case 10 -> {
                for (Map.Entry<String, Tag> e : ((Map<String, Tag>) v).entrySet()) {
                    if (e.getValue().type() == 12) continue;               // long arrays don't exist in 1.5
                    out.writeByte(e.getValue().type());
                    out.writeUTF(e.getKey());
                    writePayload(out, e.getValue().type(), e.getValue().value());
                }
                out.writeByte(0);
            }
            case 11 -> { int[] a = (int[]) v; out.writeInt(a.length); for (int i : a) out.writeInt(i); }
            default -> throw new IOException("can't write NBT type " + type);
        }
    }
}
