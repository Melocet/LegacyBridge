import java.io.*;
import java.net.Socket;

/**
 * Checks that a normal TCP login is untouched by LegacyBridge: logs in as a 1.7.2 client and prints
 * what the server answers (0x01 encryption request = online mode still on, 0x02 = logged in, 0x00 = kick).
 *   java LoginProbe.java host port name [hostField]
 * hostField may hold "\0LegacyBridge\0<token>" to try a forged bridge token.
 */
public class LoginProbe {
    public static void main(String[] a) throws Exception {
        String host = a[0]; int port = Integer.parseInt(a[1]); String name = a[2];
        String vhost = a.length > 3 ? a[3].replace("\\0", "\0") : host;
        try (Socket s = new Socket(host, port)) {
            s.setSoTimeout(10000);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            ByteArrayOutputStream hs = new ByteArrayOutputStream(); DataOutputStream h = new DataOutputStream(hs);
            varInt(h, 0); varInt(h, Integer.parseInt(System.getenv().getOrDefault("PROTO", "4"))); str(h, vhost); h.writeShort(port); varInt(h, 2);
            frame(out, hs.toByteArray());
            ByteArrayOutputStream ls = new ByteArrayOutputStream(); DataOutputStream l = new DataOutputStream(ls);
            varInt(l, 0); str(l, name); if (!System.getenv().getOrDefault("PROTO", "4").equals("4")) { l.writeLong(0); l.writeLong(0); }
            frame(out, ls.toByteArray());
            out.flush();
            int len = readVarInt(in); byte[] f = new byte[len]; in.readFully(f);
            DataInputStream p = new DataInputStream(new ByteArrayInputStream(f));
            int id = readVarInt(p);
            switch (id) {
                case 0x00 -> System.out.println("KICK " + readStr(p));
                case 0x01 -> System.out.println("ENCRYPTION REQUEST (online mode on)");
                case 0x02 -> System.out.println("LOGIN SUCCESS (no Mojang check!)");
                default -> System.out.println("packet 0x" + Integer.toHexString(id));
            }
        }
    }
    static void frame(DataOutputStream o, byte[] b) throws IOException { varInt(o, b.length); o.write(b); }
    static void str(DataOutputStream o, String s) throws IOException { byte[] b = s.getBytes("UTF-8"); varInt(o, b.length); o.write(b); }
    static String readStr(DataInputStream i) throws IOException { byte[] b = new byte[readVarInt(i)]; i.readFully(b); return new String(b, "UTF-8"); }
    static void varInt(DataOutputStream o, int v) throws IOException { while ((v & ~0x7F) != 0) { o.writeByte((v & 0x7F) | 0x80); v >>>= 7; } o.writeByte(v); }
    static int readVarInt(DataInputStream i) throws IOException { int v = 0, s = 0, b; do { b = i.readUnsignedByte(); v |= (b & 0x7F) << s; s += 7; } while ((b & 0x80) != 0); return v; }
}
