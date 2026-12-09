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
    static boolean spawned;
    static int proto = Integer.parseInt(System.getenv().getOrDefault("PROTO", "61"));
    static boolean six() { return proto >= 73; }
    static boolean four() { return proto < 61; }
    static boolean fourOld() { return proto < 51; }
    static int maxBlock() { return six() ? 173 : four() ? 145 : 158; }

    public static void main(String[] a) throws Exception {
        String host = a[0]; int port = Integer.parseInt(a[1]); String name = a[2]; int secs = Integer.parseInt(a[3]);
        // ping first
        try (Socket s = new Socket(host, port)) {
            DataOutputStream o = new DataOutputStream(s.getOutputStream()); DataInputStream i = new DataInputStream(s.getInputStream());
            o.write(new byte[]{(byte) 0xFE, 1});
            if (six()) { o.writeByte(0xFA); o.writeShort(11); o.writeChars("MC|PingHost"); o.writeShort(7 + 2 * host.length() + 4); o.writeByte(proto); o.writeShort(host.length()); o.writeChars(host); o.writeInt(port); }
            o.flush();
            if (i.readUnsignedByte() != 0xFF) problems.add("ping: no 0xFF");
            System.out.println("PING: " + str(i).replace('\0', '|'));
        }
        Socket s = new Socket(host, port);
        s.setSoTimeout(15000);
        in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
        out.writeByte(0x02); out.writeByte(proto); wstr(name); wstr(host); out.writeInt(port); out.flush();
        int id = in.readUnsignedByte();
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

        long end = System.currentTimeMillis() + secs * 1000L;
        boolean chatted = false;
        try {
            while (System.currentTimeMillis() < end) {
                id = in.readUnsignedByte();
                seen.merge(id, 1, Integer::sum);
                read(id);
                if (spawned && !chatted) {
                    out.writeByte(0x03); wstr("hello from a 1.5.2 test client"); out.flush();
                    // walk a little
                    for (int i = 0; i < 10; i++) { px += 0.2; out.writeByte(0x0B); out.writeDouble(px); out.writeDouble(py); out.writeDouble(py + 1.62); out.writeDouble(pz); out.writeBoolean(true); }
                    out.flush();
                    chatted = true;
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
        System.out.println("PROBLEMS (" + problems.size() + "): " + (problems.size() > 20 ? problems.subList(0, 20) + " ..." : problems));
    }

    static void read(int id) throws Exception {
        switch (id) {
            case 0x00 -> { int k = in.readInt(); out.writeByte(0); out.writeInt(k); out.flush(); }
            case 0x01 -> { in.readInt(); str(in); in.readByte(); dimension = in.readByte(); in.readByte(); in.readByte(); in.readByte(); }
            case 0x03 -> { String m = str(in); if (!six() && m.length() > 119) problems.add("chat > 119"); if (six() && !m.startsWith("{")) problems.add("1.6 chat not JSON"); chat.add(m.replaceAll("§.", "")); }
            case 0x04 -> skip(16);
            case 0x05 -> { skip(6); slot(); }
            case 0x06 -> skip(12);
            case 0x08 -> skip(six() ? 10 : 8);
            case 0x09 -> { dimension = in.readInt(); skip(4); str(in); }
            case 0x0D -> { px = in.readDouble(); double eye = in.readDouble(); py = in.readDouble(); pz = in.readDouble(); float yaw = in.readFloat(), pitch = in.readFloat(); in.readBoolean();
                if (Math.abs(eye - py - 1.62) > 0.01) problems.add("0x0D stance/y mismatch");
                out.writeByte(0x0D); out.writeDouble(px); out.writeDouble(py); out.writeDouble(py + 1.62); out.writeDouble(pz); out.writeFloat(yaw); out.writeFloat(pitch); out.writeBoolean(true); out.flush();
                spawned = true; }
            case 0x10 -> { if (fourOld()) problems.add("0x10 sent to 1.4.2-1.4.5"); skip(2); }
            case 0x15 -> { if (!fourOld()) problems.add("0x15 sent to " + proto); in.readInt(); int sid = in.readShort(); if (sid >= 0) { checkItem(sid); skip(3); int nn = in.readShort(); if (nn > 0) skip(nn); } skip(15); if (System.getenv("LOG_BLOCKS") != null) System.out.println("ITEM SPAWN " + sid); }
            case 0x11 -> skip(14);
            case 0x12 -> skip(5);
            case 0x14 -> { in.readInt(); String n = str(in); if (n.length() > 16) problems.add("player name > 16"); skip(16); int item = in.readUnsignedShort(); checkItem(item); meta(); }
            case 0x16 -> skip(8);
            case 0x17 -> { in.readInt(); int t = in.readUnsignedByte(); if (fourOld() && (t == 2 || t == 76)) problems.add("object type " + t + " sent to " + proto); if (four() && t == 10) { } skip(fourOld() ? 12 : 14); int d = in.readInt(); if (d > 0) skip(6); if (System.getenv("LOG_BLOCKS") != null) System.out.println("OBJECT " + t + " data " + d); if (four() && t == 10 && d != 0) problems.add("minecart data " + d); }
            case 0x18 -> { in.readInt(); int t = in.readUnsignedByte(); if (t == 100 && !six()) problems.add("horse mob sent"); skip(22); meta(); }
            case 0x19 -> { in.readInt(); str(in); skip(16); }
            case 0x1A -> skip(18);
            case 0x1C -> skip(10);
            case 0x1D -> { int n = in.readByte(); if (n < 0) problems.add("destroy count negative"); skip(4 * n); }
            case 0x1E -> skip(4);
            case 0x1F -> skip(7);
            case 0x20 -> skip(6);
            case 0x21 -> skip(9);
            case 0x22 -> skip(18);
            case 0x23 -> skip(5);
            case 0x26 -> skip(5);
            case 0x27 -> skip(six() ? 9 : 8);
            case 0x2C -> { if (!six()) throw new IOException("0x2C sent to 1.5.2"); in.readInt(); int n = in.readInt(); for (int i = 0; i < n; i++) { str(in); in.readDouble(); if (proto >= 74) { int m = in.readShort(); skip(m * 25); } } }
            case 0x85 -> { if (proto < 74) throw new IOException("0x85 sent to an old client"); skip(13); }
            case 0x28 -> { in.readInt(); meta(); }
            case 0x29 -> { in.readInt(); int e = in.readByte(); if (e < 1 || e > (six() ? 23 : 20)) problems.add("effect " + e); skip(3); }
            case 0x2A -> { in.readInt(); in.readByte(); }
            case 0x2B -> skip(8);
            case 0x33 -> { in.readInt(); in.readInt(); boolean g = in.readBoolean(); int p = in.readUnsignedShort(), ad = in.readUnsignedShort(); byte[] z = bytes(in.readInt());
                if (four() && ad != 0) problems.add("add mask for 1.4"); checkChunk(inflate(z), new int[][]{{p, ad}}, fourOld() || dimension == 0, g); }
            case 0x34 -> { int cx = in.readInt(), cz = in.readInt(); int n = in.readUnsignedShort(); int len = in.readInt(); if (len != n * 4) problems.add("0x34 len");
                for (int i = 0; i < n; i++) { int pos = in.readUnsignedShort(); int b = in.readUnsignedShort(); checkBlock(b >> 4);
                    if (System.getenv("LOG_BLOCKS") != null) System.out.println("MULTI " + (cx * 16 + (pos >> 12)) + "," + (pos & 255) + "," + (cz * 16 + (pos >> 8 & 15)) + " = " + (b >> 4) + ":" + (b & 15)); } }
            case 0x35 -> { int x = in.readInt(); int y = in.readUnsignedByte(); int z = in.readInt(); int b = in.readUnsignedShort(); int m = in.readByte(); checkBlock(b);
                if (System.getenv("LOG_BLOCKS") != null) System.out.println("BLOCK " + x + "," + y + "," + z + " = " + b + ":" + m); }
            case 0x36 -> skip(14);
            case 0x37 -> skip(17);
            case 0x38 -> { int n = in.readShort(); int len = in.readInt(); boolean sky = fourOld() || in.readBoolean(); byte[] z = bytes(len);
                int[][] m = new int[n][2]; for (int i = 0; i < n; i++) { in.readInt(); in.readInt(); m[i][0] = in.readUnsignedShort(); m[i][1] = in.readUnsignedShort(); }
                checkChunk(inflate(z), m, sky, true); }
            case 0x3C -> { skip(28); int n = in.readInt(); skip(3 * n + 12); }
            case 0x3D -> skip(18);
            case 0x3E -> { str(in); skip(17); }
            case 0x3F -> { if (four()) throw new IOException("0x3F sent to 1.4"); str(in); skip(32); }
            case 0x46 -> skip(2);
            case 0x47 -> skip(17);
            case 0x64 -> { in.readByte(); int t = in.readUnsignedByte(); str(in); if (four() && t > 8) problems.add("window type " + t); skip(four() ? 1 : 2); if (six() && t == 11) in.readInt(); }
            case 0x65 -> skip(1);
            case 0x67 -> { skip(3); slot(); }
            case 0x68 -> { in.readByte(); int n = in.readShort(); for (int i = 0; i < n; i++) slot(); }
            case 0x69 -> skip(5);
            case 0x6A -> skip(4);
            case 0x6B -> { skip(2); slot(); }
            case 0x82 -> { skip(10); for (int i = 0; i < 4; i++) if (str(in).length() > 15) problems.add("sign line > 15"); }
            case 0x83 -> { skip(4); skip(proto < 49 ? in.readUnsignedByte() : in.readUnsignedShort()); }
            case 0x84 -> { skip(11); int n = in.readShort(); if (n > 0) skip(n); }
            case 0xC8 -> skip(six() ? 8 : 5);
            case 0xC9 -> { if (str(in).length() > 16) problems.add("list name > 16"); skip(3); }
            case 0xCA -> { in.readByte(); if (six()) { in.readFloat(); in.readFloat(); } else { int f = in.readByte(), w = in.readByte(); if (f < 0 || w < 0) problems.add("negative speed"); } }
            case 0xCB -> str(in);
            case 0xCE -> { if (four()) throw new IOException("scoreboard sent to 1.4"); str(in); str(in); in.readByte(); }
            case 0xCF -> { if (four()) throw new IOException("scoreboard sent to 1.4"); str(in); int m = in.readByte(); if (m != 1) { str(in); in.readInt(); } }
            case 0xD0 -> { if (four()) throw new IOException("scoreboard sent to 1.4"); in.readByte(); str(in); }
            case 0xD1 -> { if (four()) throw new IOException("scoreboard sent to 1.4"); str(in); int m = in.readByte(); if (m == 0 || m == 2) { str(in); str(in); str(in); in.readByte(); }
                if (m == 0 || m == 3 || m == 4) { int n = in.readShort(); for (int i = 0; i < n; i++) str(in); } }
            case 0xFA -> { String ch = str(in); if (ch.length() > 16) problems.add("channel > 16"); int n = in.readShort(); if (n > 0) skip(n); }
            case 0xFF -> { String r = str(in); problems.add("kicked: " + r); throw new EOFException(); }
            default -> throw new IOException("UNKNOWN S->C id 0x" + Integer.toHexString(id) + " (stream lost)");
        }
    }

    static void checkBlock(int id) { if (id > maxBlock()) problems.add("block id " + id); }
    static void checkItem(int id) {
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
            off += size;
        }
        if (off != d.length) problems.add("chunk data size " + d.length + " != " + off);
    }

    static void slot() throws IOException { int id = in.readShort(); if (id < 0) return; checkItem(id); in.readByte(); in.readShort(); int n = in.readShort(); if (n > 0) skip(n); }

    static void meta() throws IOException {
        while (true) {
            int k = in.readUnsignedByte(); if (k == 0x7F) return;
            switch (k >> 5) {
                case 0 -> skip(1); case 1 -> skip(2); case 2, 3 -> skip(4); case 4 -> str(in); case 5 -> { if (proto < 49) { int id = in.readShort(); if (id >= 0) { checkItem(id); skip(3); } } else slot(); } case 6 -> skip(12);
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
