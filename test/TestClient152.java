import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.Socket;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.zip.Inflater;

/**
 * A strict 1.5.2 test client: logs in through the bridge (offline), parses every server packet with
 * the 1.5.2 layouts from spec/152-protocol.md, checks block/item ids and chunk sizes, answers the
 * spawn teleport, says something in chat and reports what it saw.
 *   java TestClient152.java host port name seconds
 */
public class TestClient152 {

    static DataInputStream in;
    static DataOutputStream out;
    static final Map<Integer, Integer> seen = new TreeMap<>();
    static final List<String> problems = new ArrayList<>();
    static final List<String> chat = new ArrayList<>();
    static int dimension;
    static double px, py, pz;
    static boolean spawned, placed, opened, closed, cleared; static int drops; static long openedAt; static int lastClick; static boolean chestPlaced; static int kicks; static int rideTicks, teleports; static long lastRide; static boolean movedAfter;
    static long chatAt;
    static final java.util.Set<Integer> maps = new java.util.HashSet<>(); static int mapPackets;
    static boolean dug; static Object[] editor; static java.util.Map<String, String[]> signs = new java.util.HashMap<>(); static int moved = 0; static int uses = 0; static int openWid = -1, action = 0, mobEid = 0, hits = 0; static long hitAt;
    static java.util.List<Integer> clicks = new java.util.ArrayList<>(java.util.Arrays.stream(System.getenv().getOrDefault("CLICKS", "").split(",")).filter(x -> !x.isEmpty()).map(Integer::valueOf).toList());
    static int proto = Integer.parseInt(System.getenv().getOrDefault("PROTO", "61"));
    static boolean six() { return proto >= 73; }
    static boolean four() { return proto < 61; }
    static boolean fourOld() { return proto < 51; }
    static boolean old() { return proto < 47; }
    static boolean pre13() { return proto < 39; }
    static final java.util.Set<Long> cols = new java.util.HashSet<>();
    static int maxBlock() { return six() ? 173 : proto == 39 ? 136 : (proto == 29 || proto == 28) ? 124 : proto < 28 ? 122 : four() ? 145 : 158; }
    static boolean oldNbt(int id) { return (id >= 256 && id <= 259) || id == 261 || (id >= 267 && id <= 279) || (id >= 283 && id <= 286) || (id >= 290 && id <= 294) || (id >= 298 && id <= 317) || id == 346 || id == 359; }

    public static void main(String[] a) throws Exception {
        String host = a[0]; int port = Integer.parseInt(a[1]); String name = a[2]; int secs = Integer.parseInt(a[3]);
        // ping first
        try (Socket s = new Socket(host, port)) {
            DataOutputStream o = new DataOutputStream(s.getOutputStream()); DataInputStream i = new DataInputStream(s.getInputStream());
            if (old()) o.write(0xFE); else o.write(new byte[]{(byte) 0xFE, 1});
            if (six()) { o.writeByte(0xFA); o.writeShort(11); o.writeChars("MC|PingHost"); o.writeShort(7 + 2 * host.length() + 4); o.writeByte(proto); o.writeShort(host.length()); o.writeChars(host); o.writeInt(port); }
            o.flush();
            if (i.readUnsignedByte() != 0xFF) problems.add("ping: no 0xFF");
            String pr = str(i); System.out.println("PING: " + pr.replace('\0', '|'));
            if (old() && (pr.length() > 64 || pr.split("\u00a7").length != 3)) problems.add("old ping reply " + pr);
        }
        Socket s = new Socket(host, port);
        s.setSoTimeout(15000);
        in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
        int id;
        if (pre13()) {
            out.writeByte(0x02); wstr((proto == 29 || proto == 28) ? name + ";" + host + ":" + port : name); out.flush();
            id = in.readUnsignedByte(); if (id != 0x02) throw new IOException("expected 0x02, got " + id + (id == 0xFF ? " " + str(in) : ""));
            System.out.println("serverId=" + str(in));
            out.writeByte(0x01); out.writeInt(proto); wstr(name);
            if ((proto == 29 || proto == 28)) { wstr(""); out.writeInt(0); out.writeInt(0); out.write(new byte[3]); }
            else if (proto == 23) { out.writeLong(0); wstr(""); out.writeInt(0); out.write(new byte[4]); }
            else { out.writeLong(0); out.writeInt(0); out.write(new byte[4]); }
            out.flush();
        } else {
        out.writeByte(0x02); out.writeByte(proto); wstr(name); wstr(host); out.writeInt(port); out.flush();
        id = in.readUnsignedByte();
        if (id != 0xFD) throw new IOException("expected 0xFD, got " + id + (id == 0xFF ? " " + str(in) : ""));
        String serverId = str(in);
        byte[] pub = bytes(in.readShort()); byte[] token = bytes(in.readShort());
        System.out.println("encryption request, serverId=" + serverId);
        byte[] secret = new byte[16]; new SecureRandom().nextBytes(secret);
        PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(pub));
        Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsa.init(Cipher.ENCRYPT_MODE, key); byte[] es = rsa.doFinal(secret);
        rsa.init(Cipher.ENCRYPT_MODE, key); byte[] et = rsa.doFinal(token);
        out.writeByte(0xFC); out.writeShort(es.length); out.write(es); out.writeShort(et.length); out.write(et); out.flush();
        out = new DataOutputStream(new BufferedOutputStream(new CipherOutputStream(s.getOutputStream(), aes(Cipher.ENCRYPT_MODE, secret))));
        id = in.readUnsignedByte();
        if (id != 0xFC || in.readShort() != 0 || in.readShort() != 0) throw new IOException("bad 0xFC ack " + id);
        in = new DataInputStream(new BufferedInputStream(new CipherInputStream(s.getInputStream(), aes(Cipher.DECRYPT_MODE, secret))));
        out.writeByte(0xCD); out.writeByte(0); out.flush();
        }

        long end = System.currentTimeMillis() + secs * 1000L;
        boolean chatted = false;
        try {
            while (System.currentTimeMillis() < end) {
                id = in.readUnsignedByte();
                seen.merge(id, 1, Integer::sum);
                read(id);
                if (spawned && !chatted) {
                    out.writeByte(0x03); wstr(System.getenv().getOrDefault("CMD", "hello from a 1.5.2 test client")); out.flush();
                    // walk a little
                    for (int i = 0; i < 10; i++) { px += 0.2; out.writeByte(0x0B); out.writeDouble(px); out.writeDouble(py); out.writeDouble(py + 1.62); out.writeDouble(pz); out.writeBoolean(true); }
                    out.flush();
                    chatted = true;
                    chatAt = System.currentTimeMillis();
                }
                // PLACE=1: put a block (the server must have given this player dirt) next to the spawn point
                if (chatted && !placed && System.getenv("PLACE") != null && System.currentTimeMillis() - chatAt > 3000) {
                    int fx = (int) Math.floor(px), fy = (int) Math.floor(py), fz = (int) Math.floor(pz);
                    for (int[] d : new int[][]{{2, 0}, {0, 2}, {-2, 0}, {0, -2}}) {
                        out.writeByte(0x0F); out.writeInt(fx + d[0]); out.writeByte(fy - 1); out.writeInt(fz + d[1]); out.writeByte(1);
                        out.writeShort(3); out.writeByte(64); out.writeShort(0); if (proto > 29) out.writeShort(-1);
                        if (proto >= 39) { out.writeByte(8); out.writeByte(16); out.writeByte(8); }
                    }
                    out.flush();
                    System.out.println("PLACED 4 dirt around " + fx + "," + fy + "," + fz);
                    placed = true;
                }
                // CLEAR=36,37: creative "destroy" of those inventory slots, 3 s after joining
                if (chatted && !cleared && System.getenv("CLEAR") != null && System.currentTimeMillis() - chatAt > 3000) {
                    for (String c : System.getenv("CLEAR").split(",")) { out.writeByte(0x6B); out.writeShort(Integer.parseInt(c)); out.writeShort(-1); }
                    out.flush(); System.out.println("CLEARED " + System.getenv("CLEAR")); cleared = true;
                }
                // ATTACK=n: hit the first mob seen n times, one second apart, from 3 s after joining
                if (chatted && mobEid != 0 && System.getenv("ATTACK") != null && hits < Integer.parseInt(System.getenv("ATTACK")) && System.currentTimeMillis() - chatAt > 3000 && System.currentTimeMillis() - hitAt > 1000) {
                    out.writeByte(0x12); out.writeInt(0); out.writeByte(1); out.writeByte(0x07); out.writeInt(0); out.writeInt(mobEid); out.writeBoolean(System.getenv("RIGHT") == null); out.flush();
                    hits++; hitAt = System.currentTimeMillis(); System.out.println("HIT " + mobEid);
                }
                // DROP=n: press Q n times, 3 s after joining
                if (chatted && System.getenv("DROP") != null && drops < Integer.parseInt(System.getenv("DROP")) && System.currentTimeMillis() - chatAt > 3000 + drops * 500L) {
                    out.writeByte(0x0E); out.writeByte(4); out.writeInt(0); out.writeByte(0); out.writeInt(0); out.writeByte(0); out.flush(); drops++; System.out.println("Q");
                }
                // RIDE=1: after the right click, drive forward (yaw 0 = +z) for 4 s, then sneak to get off
                if (System.getenv("RIDE") != null && hits > 0 && System.currentTimeMillis() - hitAt > 500 && rideTicks < 40 && System.currentTimeMillis() - lastRide > 100) {
                    out.writeByte(0x0D); out.writeDouble(0); out.writeDouble(-999); out.writeDouble(-999); out.writeDouble(0.1); out.writeFloat(0); out.writeFloat(0); out.writeBoolean(false); out.flush();
                    rideTicks++; lastRide = System.currentTimeMillis();
                    if (rideTicks == 40) { out.writeByte(0x13); out.writeInt(0); out.writeByte(1); out.flush(); System.out.println("SNEAK"); }
                }
                // MOVEAFTER=1: 2 s after getting off, step one block east
                if (System.getenv("MOVEAFTER") != null && rideTicks >= 40 && !movedAfter && System.currentTimeMillis() - lastRide > 2000) {
                    px += 1; out.writeByte(0x0B); out.writeDouble(px); out.writeDouble(py); out.writeDouble(py + 1.62); out.writeDouble(pz); out.writeBoolean(true); out.flush();
                    movedAfter = true; System.out.println("MOVED to " + px + " " + py + " " + pz + " (answered " + teleports + " teleports)");
                }
                // PLACECHEST=x,y,z: sneak, then put a chest on top of that block (the server gave a chest)
                if (chatted && !chestPlaced && System.getenv("PLACECHEST") != null && System.currentTimeMillis() - chatAt > 3000) {
                    String[] c = System.getenv("PLACECHEST").split(",");
                    out.writeByte(0x13); out.writeInt(0); out.writeByte(1);
                    out.writeByte(0x0F); out.writeInt(Integer.parseInt(c[0])); out.writeByte(Integer.parseInt(c[1])); out.writeInt(Integer.parseInt(c[2])); out.writeByte(1);
                    out.writeShort(54); out.writeByte(1); out.writeShort(0); out.writeShort(-1); if (proto >= 39) { out.writeByte(8); out.writeByte(16); out.writeByte(8); }
                    out.writeByte(0x13); out.writeInt(0); out.writeByte(2); out.flush();
                    chestPlaced = true; System.out.println("PLACED CHEST sneaking on " + System.getenv("PLACECHEST"));
                }
                // MOVES=startMs;x,y,z;x,y,z...: send one position every 100 ms from startMs after joining
                if (chatted && System.getenv("MOVES") != null) { String[] mv = System.getenv("MOVES").split(";"); long t = System.currentTimeMillis() - chatAt - Long.parseLong(mv[0]);
                    if (t >= 0 && moved < mv.length - 1 && t >= moved * 100L) { String[] c = mv[moved + 1].split(","); double x = Double.parseDouble(c[0]), y = Double.parseDouble(c[1]), z = Double.parseDouble(c[2]);
                        out.writeByte(0x0B); out.writeDouble(x); out.writeDouble(y); out.writeDouble(y + 1.62); out.writeDouble(z); out.writeBoolean(true); out.flush(); moved++; System.out.println("MOVE " + x + " " + y + " " + z); } }
                // DIG=startMs;x,y,z: one dig start there (creative breaks with just that), like a creative left click
                if (chatted && !dug && System.getenv("DIG") != null) { String[] dg = System.getenv("DIG").split(";"); if (System.currentTimeMillis() - chatAt > Long.parseLong(dg[0])) { String[] c = dg[1].split(",");
                    out.writeByte(0x0E); out.writeByte(0); out.writeInt(Integer.parseInt(c[0])); out.writeByte(Integer.parseInt(c[1])); out.writeInt(Integer.parseInt(c[2])); out.writeByte(1); out.flush(); dug = true; System.out.println("DIG " + dg[1]); } }
                // USE=n: start using the held item (eat) n times, 2 s apart, 3 s after joining
                if (chatted && System.getenv("USE") != null && uses < Integer.parseInt(System.getenv("USE")) && System.currentTimeMillis() - chatAt > 3000 + uses * 2000L) {
                    out.writeByte(0x0F); out.writeInt(-1); out.writeByte(255); out.writeInt(-1); out.writeByte(255); out.writeShort(-1); out.writeByte(0); out.writeByte(0); out.writeByte(0); out.flush();
                    uses++; System.out.println("USE " + uses + " at " + (System.currentTimeMillis() - chatAt));
                }
                // CHEST=x,y,z: right-click that block 3 s after joining (CLICKS then picks slots in the window it opens)
                if (chatted && !opened && System.getenv("CHEST") != null && System.currentTimeMillis() - chatAt > 3000) {
                    String[] c = System.getenv("CHEST").split(",");
                    out.writeByte(0x0F); out.writeInt(Integer.parseInt(c[0])); out.writeByte(Integer.parseInt(c[1])); out.writeInt(Integer.parseInt(c[2])); out.writeByte(1);
                    out.writeShort(-1); if (proto >= 39) { out.writeByte(8); out.writeByte(8); out.writeByte(8); } out.flush();
                    System.out.println("RIGHT-CLICK " + System.getenv("CHEST"));
                    opened = true; openedAt = System.currentTimeMillis();
                }
                if (opened && openWid > 0 && !clicks.isEmpty() && clicks.get(0) >= 1000 && System.currentTimeMillis() - openedAt > 1000 * (lastClick + 1)) { int bt = clicks.remove(0) - 1000; lastClick++;   // 1000+n: window button n (0x6C)
                    out.writeByte(0x6C); out.writeByte(openWid); out.writeByte(bt); out.flush(); System.out.println("BUTTON " + openWid + " " + bt); }
                if (opened && openWid > 0 && !clicks.isEmpty() && System.currentTimeMillis() - openedAt > 1000 * (lastClick + 1)) { int c = clicks.remove(0); lastClick++; System.out.println("CLICK " + openWid + " slot " + c);
                    out.writeByte(0x66); out.writeByte(openWid); out.writeShort(Math.abs(c) == 999 ? 0 : Math.abs(c)); out.writeByte(0); out.writeShort(++action); out.writeByte(c < 0 ? 1 : 0); out.writeShort(-1); out.flush(); }
                if (opened && openWid > 0 && clicks.isEmpty() && !closed && System.currentTimeMillis() - openedAt > Long.parseLong(System.getenv().getOrDefault("KEEPOPEN", "3000"))) {
                    out.writeByte(0x65); out.writeByte(openWid); out.flush(); System.out.println((System.currentTimeMillis() - chatAt) + " CLOSE SENT " + openWid); closed = true;
                }
            }
            out.writeByte(0xFF); wstr("Quitting"); out.flush();
        } catch (EOFException e) {
            problems.add("connection closed by bridge");
        } catch (IOException e) {
            problems.add("error: " + e);
        }
        s.close();
        System.out.println("PACKETS (id:count): " + seen);
        System.out.println("CHAT: " + chat);
        System.out.println("MAP PACKETS " + mapPackets); System.out.println("PROBLEMS (" + problems.size() + "): " + (problems.size() > 20 ? problems.subList(0, 20) + " ..." : problems));
    }

    static void read(int id) throws Exception {
        switch (id) {
            case 0x00 -> { int k = in.readInt(); out.writeByte(0); out.writeInt(k); out.flush(); }
            case 0x01 -> { in.readInt(); System.out.println("LOGIN"); if ((proto == 29 || proto == 28)) { str(in); str(in); in.readInt(); dimension = in.readInt(); skip(3); } else if (proto == 23) { str(in); in.readLong(); str(in); in.readInt(); dimension = in.readByte(); skip(3); } else if (proto == 22) { str(in); in.readLong(); in.readInt(); dimension = in.readByte(); skip(3); } else { str(in); in.readByte(); dimension = in.readByte(); in.readByte(); in.readByte(); in.readByte(); } }
            case 0x03 -> { String m = str(in); if (!six() && m.length() > 119) problems.add("chat > 119"); if (six() && !m.startsWith("{")) problems.add("1.6 chat not JSON"); chat.add(m.replaceAll("§.", "")); }
            case 0x04 -> skip(old() ? 8 : 16);
            case 0x05 -> { if (proto <= 29) { skip(6); int it = in.readShort(); if (it >= 0) checkItem(it); skip(2); } else { skip(6); slot(); } }
            case 0x06 -> skip(12);
            case 0x08 -> { float hp = six() ? in.readFloat() : in.readShort(); skip(six() ? 6 : 6); if (hp <= 0) { System.out.println("DEAD, respawning");
                if (proto >= 39) { out.writeByte(0xCD); out.writeByte(1); }
                else if ((proto == 29 || proto == 28)) { out.writeByte(0x09); out.writeInt(0); out.writeByte(0); out.writeByte(0); out.writeShort(256); wstr("default"); }
                else { out.writeByte(0x09); out.writeByte(0); out.writeByte(1); out.writeByte(0); out.writeShort(128); out.writeLong(0); if (proto == 23) wstr("default"); }
                out.flush(); } }
            case 0x09 -> { cols.clear(); if (proto < 28) { dimension = in.readByte(); skip(12); if (proto == 23) str(in); } else { dimension = in.readInt(); skip(4); str(in); } System.out.println("RESPAWN " + dimension); }
            case 0x0D -> { px = in.readDouble(); double eye = in.readDouble(); py = in.readDouble(); pz = in.readDouble(); if (System.getenv("MOVES") != null) System.out.println("SERVER TP " + px + " " + py + " " + pz); if (py < 0) problems.add("teleported to y=" + Math.round(py) + " (old clients see only 0-255)"); float yaw = in.readFloat(), pitch = in.readFloat(); boolean tg = in.readBoolean(); if (System.getenv("ECHO") != null) { out.writeByte(0x0D); out.writeDouble(px); out.writeDouble(py); out.writeDouble(eye); out.writeDouble(pz); out.writeFloat(yaw); out.writeFloat(pitch); out.writeBoolean(tg); out.flush(); teleports++; }
                if (Math.abs(eye - py - 1.62) > 0.01) problems.add("0x0D stance/y mismatch");
                out.writeByte(0x0D); out.writeDouble(px); out.writeDouble(py); out.writeDouble(py + 1.62); out.writeDouble(pz); out.writeFloat(yaw); out.writeFloat(pitch); out.writeBoolean(true); out.flush();
                spawned = true; }
            case 0x10 -> { if (fourOld()) problems.add("0x10 sent to 1.4.2-1.4.5"); skip(2); }
            case 0x15 -> { if (!fourOld()) problems.add("0x15 sent to " + proto); in.readInt(); int sid = in.readShort(); if (sid >= 0) { checkItem(sid); skip(3); if (!old()) { int nn = in.readShort(); if (nn > 0) skip(nn); } } skip(15); if (System.getenv("LOG_BLOCKS") != null) System.out.println("ITEM SPAWN " + sid); }
            case 0x11 -> skip(14);
            case 0x12 -> skip(5);
            case 0x14 -> { in.readInt(); String n = str(in); if (n.length() > 16) problems.add("player name > 16"); skip(14); int item = in.readUnsignedShort(); checkItem(item); if (proto > 29 && meta() == 0) problems.add("0x14 player spawn with empty metadata"); }
            case 0x16 -> skip(8);
            case 0x17 -> { int oeid = in.readInt(); int t = in.readUnsignedByte(); if (String.valueOf(t).equals(System.getenv("FRAME")) && mobEid == 0) { mobEid = oeid; System.out.println("FRAME " + oeid); } if (fourOld() && (t == 2 || t == 76)) problems.add("object type " + t + " sent to " + proto); if (four() && t == 10) { } skip(fourOld() ? 12 : 14); int d = in.readInt(); if (d > 0) skip(6); if (System.getenv("LOG_BLOCKS") != null) System.out.println("OBJECT " + t + " data " + d); if (four() && t == 10 && d != 0) problems.add("minecart data " + d); }
            case 0x18 -> { int meid = in.readInt(); int t = in.readUnsignedByte(); if (mobEid == 0 && String.valueOf(t).equals(System.getenv().getOrDefault("ATTACKTYPE", String.valueOf(t)))) mobEid = meid; if (System.getenv("ATTACK") != null) System.out.println("MOB " + meid + " type " + t); if (t == 100 && !six()) problems.add("horse mob sent"); if (old() && t >= 64 && t <= 66) problems.add("mob " + t); if (proto < 28 && (t == 98 || t == 99)) problems.add("mob " + t); skip(proto < 28 ? 14 : (proto == 29 || proto == 28) ? 15 : 21); if (meta() == 0) problems.add("0x18 mob spawn with empty metadata (crashes real clients)"); }
            case 0x19 -> { in.readInt(); str(in); skip(16); }
            case 0x1A -> skip(18);
            case 0x1C -> skip(10);
            case 0x1D -> { if (proto <= 29) { in.readInt(); break; } int n = in.readByte(); if (n < 0) problems.add("destroy count negative"); skip(4 * n); }
            case 0x32 -> { if (!pre13()) problems.add("0x32 sent to " + proto); int cx = in.readInt(), cz = in.readInt(); if (in.readBoolean()) cols.add((long) cx << 32 | (cz & 0xFFFFFFFFL)); else cols.remove((long) cx << 32 | (cz & 0xFFFFFFFFL)); }
            case 0x1E -> skip(4);
            case 0x1F -> skip(7);
            case 0x20 -> skip(6);
            case 0x21 -> skip(9);
            case 0x22 -> skip(18);
            case 0x23 -> { if (proto < 28) problems.add("0x23 sent to " + proto); skip(5); }
            case 0x26 -> { int se = in.readInt(); int st = in.readByte(); if (System.getenv("ATTACK") != null && se == mobEid) System.out.println("STATUS " + se + " = " + st); }
            case 0x27 -> skip(six() ? 9 : 8);
            case 0x2C -> { if (!six()) throw new IOException("0x2C sent to 1.5.2"); in.readInt(); int n = in.readInt(); for (int i = 0; i < n; i++) { str(in); in.readDouble(); if (proto >= 74) { int m = in.readShort(); skip(m * 25); } } }
            case 0x85 -> { if (proto < 74) throw new IOException("0x85 sent to an old client"); in.readByte(); int sx = in.readInt(), sy = in.readInt(), sz = in.readInt();
                String[] ls = signs.getOrDefault(sx + "," + sy + "," + sz, new String[]{"", "", "", ""}); if (System.getenv("SIGNREPLY") != null) ls = System.getenv("SIGNREPLY").split("[|]", -1);
                System.out.println((System.currentTimeMillis() - chatAt) + " SIGN EDITOR " + sx + "," + sy + "," + sz + " reply " + String.join(" | ", ls));
                if (System.getenv("SIGNWAIT") != null) { editor = new Object[]{sx, sy, sz, ls}; break; }   // a real 1.6 client waits for Done or a close
                out.writeByte(0x82); out.writeInt(sx); out.writeShort(sy); out.writeInt(sz); for (int i = 0; i < 4; i++) wstr(i < ls.length ? ls[i] : ""); out.flush(); }
            case 0x28 -> { in.readInt(); if (meta() == 0) problems.add("0x28 with empty metadata"); }
            case 0x29 -> { in.readInt(); int e = in.readByte(); if (e < 1 || e > (six() ? 23 : 20)) problems.add("effect " + e); skip(3); }
            case 0x2A -> { in.readInt(); in.readByte(); }
            case 0x2B -> skip(8);
            case 0x33 -> { if (proto < 28) { int bx = in.readInt(); int by = in.readShort(); int bz = in.readInt(); int sx = in.readUnsignedByte() + 1, sy = in.readUnsignedByte() + 1, sz = in.readUnsignedByte() + 1; byte[] dd = inflate(bytes(in.readInt()));
                    if (!cols.contains((long) (bx >> 4) << 32 | ((bz >> 4) & 0xFFFFFFFFL))) problems.add("cuboid for an unloaded column"); if (dd.length != sx * sy * sz * 5 / 2) problems.add("cuboid size " + dd.length); if (by + sy > 128) problems.add("cuboid above 128");
                    for (int q = 0; q < sx * sy * sz && q < dd.length; q++) if ((dd[q] & 0xFF) > maxBlock()) { problems.add("chunk block " + (dd[q] & 0xFF)); break; } break; }
                int ccx = in.readInt(), ccz = in.readInt(); boolean g = in.readBoolean(); int p = in.readUnsignedShort(), ad = in.readUnsignedShort(); int zl = in.readInt(); if ((proto == 29 || proto == 28)) { in.readInt(); if (!cols.contains((long) ccx << 32 | (ccz & 0xFFFFFFFFL)) && !(g && p == 0)) problems.add("chunk for an unloaded column"); if (g && p == 0) problems.add("1.2.5 unload by 0x33"); } byte[] z = bytes(zl);
                if (four() && ad != 0) problems.add("add mask for 1.4"); checkChunk(inflate(z), new int[][]{{p, ad, ccx, ccz}}, fourOld() || dimension == 0, g); }
            case 0x34 -> { if (proto < 28) { in.readInt(); in.readInt(); int n = in.readUnsignedShort(); for (int q = 0; q < n; q++) if ((in.readUnsignedShort() & 255) >= 128) problems.add("0x34 above 128"); for (int q = 0; q < n; q++) checkBlock(in.readUnsignedByte()); skip(n); break; }
                int cx = in.readInt(), cz = in.readInt(); int n = in.readUnsignedShort(); int len = in.readInt(); if (len != n * 4) problems.add("0x34 len");
                for (int i = 0; i < n; i++) { int pos = in.readUnsignedShort(); int b = in.readUnsignedShort(); checkBlock(b >> 4);
                    if (System.getenv("LOG_BLOCKS") != null) System.out.println("MULTI " + (cx * 16 + (pos >> 12)) + "," + (pos & 255) + "," + (cz * 16 + (pos >> 8 & 15)) + " = " + (b >> 4) + ":" + (b & 15)); } }
            case 0x35 -> { int x = in.readInt(); int y = in.readUnsignedByte(); int z = in.readInt(); int b = proto <= 29 ? in.readUnsignedByte() : in.readUnsignedShort(); if (proto < 28 && y >= 128) problems.add("0x35 above 128"); int m = in.readByte(); checkBlock(b);
                if (System.getenv("LOG_BLOCKS") != null) System.out.println("BLOCK " + x + "," + y + "," + z + " = " + b + ":" + m); }
            case 0x36 -> { if (proto <= 29) skip(12); else { int x = in.readInt(), y = in.readShort(), z = in.readInt(), b1 = in.readByte(), b2 = in.readByte(), bid = in.readShort(); if (System.getenv("CHEST") != null) System.out.println("BLOCK ACTION " + x + "," + y + "," + z + " " + b1 + "/" + b2 + " block " + bid); } }
            case 0x37 -> { if (proto <= 29) problems.add("0x37 sent to " + proto); skip(17); }
            case 0x38 -> { if (proto <= 29) throw new IOException("0x38 sent to " + proto); int n = in.readShort(); int len = in.readInt(); boolean sky = fourOld() || in.readBoolean(); byte[] z = bytes(len);
                int[][] m = new int[n][4]; for (int i = 0; i < n; i++) { m[i][2] = in.readInt(); m[i][3] = in.readInt(); m[i][0] = in.readUnsignedShort(); m[i][1] = in.readUnsignedShort(); }
                checkChunk(inflate(z), m, sky, true); }
            case 0x3C -> { skip(28); int n = in.readInt(); skip(3 * n + (proto <= 29 ? 0 : 12)); }
            case 0x3D -> skip(old() ? 17 : 18);
            case 0x3E -> { if (proto <= 29) throw new IOException("0x3E sent to " + proto); String sn = str(in); skip(17); if (System.getenv("CHEST") != null || System.getenv("SOUNDS") != null || sn.startsWith("dig.") || sn.startsWith("random.glass") || sn.startsWith("random.anvil")) System.out.println("SOUND " + sn); }
            case 0x3F -> { if (four()) throw new IOException("0x3F sent to 1.4"); str(in); skip(32); }
            case 0x46 -> skip(2);
            case 0x47 -> skip(17);
            case 0x64 -> { openWid = in.readUnsignedByte(); int t = in.readUnsignedByte(); String ti = str(in); System.out.println("OPEN " + openWid + " type " + t + " " + ti.replaceAll("§.", "")); if (four() && t > 8) problems.add("window type " + t); skip(four() ? 1 : 2); if (six() && t == 11) in.readInt(); }
            case 0x65 -> { System.out.println("CLOSE " + in.readUnsignedByte()); if (editor != null) { String[] ls = (String[]) editor[3]; System.out.println("SIGN EDITOR CLOSED, sending lines");
                out.writeByte(0x82); out.writeInt((Integer) editor[0]); out.writeShort((Integer) editor[1]); out.writeInt((Integer) editor[2]); for (int i = 0; i < 4; i++) wstr(i < ls.length ? ls[i] : ""); out.flush(); editor = null; } }
            case 0x67 -> { int w = in.readByte(); int sl = in.readShort(); String it = slot(); if (System.getenv("CHEST") != null || System.getenv("CLEAR") != null || System.getenv("DROP") != null || System.getenv("USE") != null) System.out.println((System.getenv("USE") != null ? (System.currentTimeMillis() - chatAt) + " " : "") + "SET SLOT w" + w + " #" + sl + " = " + it); }
            case 0x68 -> { int w = in.readUnsignedByte(); int n = in.readShort(); StringBuilder sb = new StringBuilder(); for (int i = 0; i < n; i++) { String it = slot(); if (!it.equals("-")) sb.append(" #").append(i).append("=").append(it); }
                if (System.getenv("CHEST") != null || System.getenv("SLOTS") != null) System.out.println("ITEMS w" + w + " (" + n + " slots):" + sb);
}
            case 0x69 -> skip(5);
            case 0x6A -> { int w = in.readUnsignedByte(); int act = in.readShort(); boolean ok = in.readBoolean(); if (System.getenv("CHEST") != null) System.out.println("CONFIRM w" + w + " action " + act + " " + (ok ? "accepted" : "REJECTED")); }
            case 0x6B -> { skip(2); slot(); }
            case 0x82 -> { int sx = in.readInt(), sy = in.readShort(), sz = in.readInt(); String[] ls = new String[4]; for (int i = 0; i < 4; i++) { ls[i] = str(in); if (ls[i].length() > 15) problems.add("sign line > 15"); }
                signs.put(sx + "," + sy + "," + sz, ls); if (System.getenv("SIGNREPLY") != null || System.getenv("SIGNS") != null) System.out.println("SIGN " + sx + "," + sy + "," + sz + " = " + String.join(" | ", ls)); }
            case 0x83 -> { in.readShort(); maps.add((int) in.readShort()); byte[] md = bytes(proto < 49 ? in.readUnsignedByte() : in.readUnsignedShort()); mapPackets++;
                if (md.length > 3 && md[0] == 0) for (int i = 3; i < md.length; i++) if ((md[i] & 255) >> 2 > 13) { problems.add("map color " + ((md[i] & 255) >> 2) + " (old clients know 0-13, crashes them)"); break; } }
            case 0x84 -> { if (proto < 28) throw new IOException("0x84 sent to " + proto); if ((proto == 29 || proto == 28)) { skip(23); break; } skip(11); int n = in.readShort(); if (n > 0) skip(n); }
            case 0xC8 -> skip(six() ? 8 : 5);
            case 0xC9 -> { if (str(in).length() > 16) problems.add("list name > 16"); skip(3); }
            case 0xCA -> { if (proto <= 28) throw new IOException("0xCA sent to " + proto); if ((proto == 29 || proto == 28)) { skip(4); break; } in.readByte(); if (six()) { in.readFloat(); in.readFloat(); } else { int f = in.readByte(), w = in.readByte(); if (f < 0 || w < 0) problems.add("negative speed"); } }
            case 0xCB -> { if (proto <= 29) throw new IOException("0xCB sent to " + proto); str(in); }
            case 0xCE -> { if (four()) throw new IOException("scoreboard sent to 1.4"); str(in); str(in); in.readByte(); }
            case 0xCF -> { if (four()) throw new IOException("scoreboard sent to 1.4"); str(in); int m = in.readByte(); if (m != 1) { str(in); in.readInt(); } }
            case 0xD0 -> { if (four()) throw new IOException("scoreboard sent to 1.4"); in.readByte(); str(in); }
            case 0xD1 -> { if (four()) throw new IOException("scoreboard sent to 1.4"); str(in); int m = in.readByte(); if (m == 0 || m == 2) { str(in); str(in); str(in); in.readByte(); }
                if (m == 0 || m == 3 || m == 4) { int n = in.readShort(); for (int i = 0; i < n; i++) str(in); } }
            case 0xFA -> { if (proto == 22) throw new IOException("0xFA sent to 1.0"); String ch = str(in); if (ch.length() > 16) problems.add("channel > 16"); int n = in.readShort(); if (n > 0) skip(n); }
            case 0xFF -> { String r = str(in); problems.add("kicked: " + r); kicks++;
                if (System.getenv("KICKS") == null) throw new EOFException();
                System.out.println("KICK #" + kicks + ": " + r); }   // KICKS: keep reading, a second kick crashes real old clients
            default -> throw new IOException("UNKNOWN S->C id 0x" + Integer.toHexString(id) + " (stream lost)");
        }
    }

    static void checkBlock(int id) { if (id > maxBlock()) problems.add("block id " + id); }
    static void checkItem(int id) {
        if (old()) { int mx = proto == 39 ? 388 : (proto == 29 || proto == 28) ? 385 : proto == 23 ? 383 : 382; if ((id > maxBlock() && id < 256) || (id > mx && id < 2256) || id > 2266) problems.add("item id " + id); return; }
        if (four() && ((id > 145 && id < 256) || (id > (proto >= 51 ? 403 : 400) && id < 2256) || id > (proto >= 49 ? 2267 : 2266))) { problems.add("item id " + id); return; }
        if (id > (six() ? 421 : 408) && (id < 2256 || id > 2267)) problems.add("item id " + id); }

    static void checkChunk(byte[] d, int[][] masks, boolean sky, boolean groundUp) {
        int off = 0;
        for (int[] m : masks) {
            int n = Integer.bitCount(m[0]), ad = Integer.bitCount(m[1]);
            int size = n * (4096 + 2048 + 2048) + (sky ? n * 2048 : 0) + ad * 2048 + (groundUp ? 256 : 0);
            if (n == 0 && groundUp && d.length == off) return;   // unload: the client stops reading
            if (off + size > d.length) { problems.add("chunk data too short " + d.length + " need " + (off + size) + " n=" + n + " ad=" + ad + " sky=" + sky + " g=" + groundUp); return; }
            for (int i = 0; i < n * 4096; i++) if (ad == 0 && (d[off + i] & 0xFF) > maxBlock()) { problems.add("chunk block " + (d[off + i] & 0xFF)); break; }
            if (groundUp) for (int i = off + size - 256; i < off + size; i++) if ((d[i] & 0xFF) > 22) { problems.add("biome " + (d[i] & 0xFF)); break; }
            // PEEK=x,y,z;x,y,z: print those blocks when their column arrives
            if (System.getenv("PEEK") != null && m.length >= 4) for (String q : System.getenv("PEEK").split(";")) {
                String[] c = q.split(","); int x = Integer.parseInt(c[0]), y = Integer.parseInt(c[1]), z = Integer.parseInt(c[2]);
                if (x >> 4 != m[2] || z >> 4 != m[3] || (m[0] & (1 << (y >> 4))) == 0) continue;
                int k = Integer.bitCount(m[0] & ((1 << (y >> 4)) - 1)), idx = (y & 15) << 8 | (z & 15) << 4 | (x & 15);
                int bid = d[off + k * 4096 + idx] & 0xFF, mv = d[off + n * 4096 + k * 2048 + (idx >> 1)]; mv = (idx & 1) == 0 ? mv & 15 : mv >> 4 & 15;
                System.out.println("PEEK " + q + " = " + bid + ":" + mv);
            }
            String dy = System.getenv("DUMPY");
            if (dy != null && m.length > 2) for (String ys : dy.split(",")) { int y = Integer.parseInt(ys); if ((m[0] >> (y >> 4) & 1) == 0) continue; int sec = Integer.bitCount(m[0] & ((1 << (y >> 4)) - 1));
                for (int bz = 0; bz < 16; bz++) for (int bx = 0; bx < 16; bx++) { int idx = (y & 15) << 8 | bz << 4 | bx; int id = d[off + sec * 4096 + idx] & 0xFF; if (id == 0) continue; int mb = d[off + n * 4096 + sec * 2048 + idx / 2] & 0xFF; int meta = (idx & 1) == 0 ? mb & 15 : mb >> 4;
                    System.out.println("DUMP " + (m[2] * 16 + bx) + "," + y + "," + (m[3] * 16 + bz) + " = " + id + ":" + meta); } }
            off += size;
        }
        if (off != d.length) problems.add("chunk data size " + d.length + " != " + off);
    }

    static String slot() throws IOException { int id = in.readShort(); if (id < 0) return "-"; checkItem(id); int c = in.readByte(); int d = in.readShort(); if (id == 358 && !maps.contains(d)) problems.add("map " + d + " sent before its data (crashes real clients)"); String r = id + ":" + d + "x" + c; if (proto <= 29 && !oldNbt(id)) return r; int n = in.readShort(); if (n > 0) { byte[] z = bytes(n); r += "+nbt"; if (System.getenv("NBT") != null) try { r += "[" + new String(inflateGz(z), java.nio.charset.StandardCharsets.ISO_8859_1).replaceAll("[^ -~]", ".") + "]"; } catch (Exception e) { r += "[?]"; } } return r; }
    static byte[] inflateGz(byte[] z) throws IOException { return new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(z)).readAllBytes(); }

    /** Reads a metadata list; returns how many entries it had. */
    static int meta() throws IOException {
        for (int count = 0; ; count++) {
            int k = in.readUnsignedByte(); if (k == 0x7F) return count;
            switch (k >> 5) {
                case 0 -> skip(1); case 1 -> skip(2); case 2, 3 -> skip(4); case 4 -> str(in); case 5 -> { if (old()) { int id = in.readShort(); if (id >= 0) checkItem(id); skip(3); } else if (proto < 49) { int id = in.readShort(); if (id >= 0) { checkItem(id); skip(3); } } else { String it = slot(); if (System.getenv("FRAME") != null) System.out.println("META ITEM index " + (k & 31) + " = " + it); } } case 6 -> skip(12);
                default -> throw new IOException("bad meta type " + (k >> 5));
            }
        }
    }

    static byte[] inflate(byte[] z) throws Exception {
        Inflater f = new Inflater(); f.setInput(z); ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[65536];
        while (!f.finished()) { int r = f.inflate(b); if (r == 0 && f.needsInput()) break; o.write(b, 0, r); }
        return o.toByteArray();
    }

    static Cipher aes(int mode, byte[] k) throws Exception { Cipher c = Cipher.getInstance("AES/CFB8/NoPadding"); c.init(mode, new SecretKeySpec(k, "AES"), new IvParameterSpec(k)); return c; }
    static String str(DataInputStream i) throws IOException { int n = i.readShort(); char[] c = new char[n]; for (int j = 0; j < n; j++) c[j] = i.readChar(); return new String(c); }
    static void wstr(String v) throws IOException { out.writeShort(v.length()); out.writeChars(v); }
    static byte[] bytes(int n) throws IOException { byte[] b = new byte[n]; in.readFully(b); return b; }
    static void skip(int n) throws IOException { in.readFully(new byte[n]); }
}
