package com.melocet.legacybridge;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;

/**
 * One old client. Before the login: server list ping or handshake + encryption + Mojang check.
 * After it: two pumps, proxy (1.7.2) to client (1.5.2) and back, through a {@link Translator}.
 */
final class Session implements Runnable {

    static final int PROTOCOL_1_5_2 = 61;
    /** Old protocols SplitCraft lets in: 1.4.2 up to 1.6.4 (1.0-1.3.2 work, but can't show item names, so they're off). */
    static final java.util.Map<Integer, String> SUPPORTED = java.util.Map.ofEntries(
            java.util.Map.entry(47, "1.4.2"), java.util.Map.entry(49, "1.4.5"), java.util.Map.entry(51, "1.4.7"), java.util.Map.entry(61, "1.5.2"),
            java.util.Map.entry(73, "1.6.1"), java.util.Map.entry(74, "1.6.2"), java.util.Map.entry(78, "1.6.4"));
    static final String RANGE = "1.4.2-26.4";
    /** 1.3 and older: the 1.4.2 stream rewritten for them; null for newer clients. */
    private Down down;
    /**
     * 1.4 and 1.5 pings are byte-identical, and a 1.4 list only lets you join a server that answers with its own
     * protocol: remember each IP's protocol from its last login and answer its pings with it.
     */
    static final java.util.Map<String, Integer> LAST_PROTOCOL = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Integer> e) { return size() > 5000; }
    });
    /**
     * The last 1.4/1.5 list ping from each IP: when it came and which protocol it was answered with.
     * A list that got the wrong one shows the version text ("Press Refresh"); pressing Refresh pings
     * again, and a ping 0.5 to 30 s after the last one gets the next 1.4/1.5 protocol, so a few presses
     * find the player's own. Pings closer together are one list pinging several entries.
     */
    private static final java.util.Map<String, long[]> LIST_PINGS = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, long[]> e) { return size() > 5000; }
    });
    /** 1.4/1.5 protocols, most played first: 1.5.2, 1.4.7, 1.4.2, 1.5.1, 1.4.5. */
    private static final int[] LIST_ORDER = {61, 51, 47, 60, 49};
    static final String LIST_HINT = "Press Refresh";

    /** The protocol to answer a 1.4/1.5 list ping from this IP with. */
    private static int listAnswer(String ip, java.util.function.IntPredicate ok) {
        java.util.List<Integer> order = new java.util.ArrayList<>();
        for (int p : LIST_ORDER) if (ok.test(p)) order.add(p);
        if (order.isEmpty()) return PROTOCOL_1_5_2;
        long now = System.currentTimeMillis();
        long[] last = LIST_PINGS.get(ip);
        int answer;
        if (last != null && now - last[0] < 500) {
            return (int) last[1];                     // the same list pinging another entry: same answer, same clock
        } else if (last != null && now - last[0] <= 30_000 && order.contains((int) last[1])) {
            answer = order.get((order.indexOf((int) last[1]) + 1) % order.size());
        } else {
            int known = LAST_PROTOCOL.getOrDefault(ip, PROTOCOL_1_5_2);
            answer = order.contains(known) ? known : order.get(0);
        }
        LIST_PINGS.put(ip, new long[]{now, answer});
        return answer;
    }

    /** The client's protocol, once known. */
    int protocol = PROTOCOL_1_5_2;
    private static final KeyPair KEYS;
    private static final SecureRandom RANDOM = new SecureRandom();

    static {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(1024);
            KEYS = g.generateKeyPair();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    final LegacyBridge bridge;
    private final Socket socket;
    private String ip;
    DataInputStream in;
    private InputStream rawBuffered;
    DataOutputStream out;
    private Upstream up;
    String name = "?";

    Session(LegacyBridge bridge, Socket socket) {
        this.bridge = bridge;
        this.socket = socket;
        this.ip = ((InetSocketAddress) socket.getRemoteSocketAddress()).getAddress().getHostAddress();
    }

    @Override
    public void run() {
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(30_000);
            rawBuffered = new BufferedInputStream(socket.getInputStream());
            in = new DataInputStream(rawBuffered);
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            int id = in.readUnsignedByte();
            // SplitNet's gate on the proxy port hands old clients over with a preamble: 0x00 + their IP
            if (id == 0x00 && socket.getInetAddress().isLoopbackAddress()) {
                ip = Buf.readStr16(in, 64);
                id = in.readUnsignedByte();
            }
            if (id == 0xFE) { ping(); return; }
            if (id != 0x02) { kick("Outdated client! Please use 1.4.2 or newer"); return; }
            login();
        } catch (IOException e) {
            LegacyBridge.LOG.fine(ip + " " + name + ": " + e);
        } catch (Exception e) {
            LegacyBridge.LOG.log(Level.WARNING, ip + " " + name + ": " + e, e);
            try { kick("Bridge error: " + e.getClass().getSimpleName()); } catch (IOException ignored) {}
        } finally {
            close();
        }
    }

    /** 0xFE: answer with the 1.4-1.5 server list kick string. */
    private void ping() throws IOException {
        // 1.4/1.5 send FE 01; 1.6 adds FA "MC|PingHost" with its protocol right behind it
        int clientProto = PROTOCOL_1_5_2;
        int first;
        try {
            socket.setSoTimeout(300);
            first = in.read();
        } catch (java.net.SocketTimeoutException e) {
            first = -2;
        }
        if (first == -2) { oldPing(); return; }                                // a bare FE: 1.0 to 1.3
        if (first != 1) return;
        boolean six = false;
        try {
            if (in.read() == 0xFA) {
                six = true;
                Buf.readStr16(in, 32);
                in.readShort();
                clientProto = in.readUnsignedByte();
            }
        } catch (IOException ignored) {
            // nothing more came: a 1.4/1.5 ping
        }
        // answer with the client's own protocol when we speak it, so its list shows the server as compatible
        if (!six) clientProto = listAnswer(ip, SUPPORTED::containsKey);
        int answer = SUPPORTED.containsKey(clientProto) ? clientProto : PROTOCOL_1_5_2;
        Status s = bridge.status;
        String motd = Chat.strip(s.motd()).replace("\0", "");
        if (motd.length() > 60) motd = motd.substring(0, 60);
        // keep the colors when they fit, else plain
        String colored = s.motd().replace("\0", "");
        String line = colored.length() <= 60 ? colored : motd;
        if (!bridge.legacyMotd.isBlank()) line = bridge.legacyMotd.replace("\0", "");
        String reply = "§1\0" + answer + "\0" + (six ? RANGE : LIST_HINT) + "\0" + line + "\0" + s.online() + "\0" + s.max();
        writeKick(reply);
    }

    /** 1.0-1.3 list entries: "motd§online§max", no colours, at most 64 chars (1.0's limit). */
    private void oldPing() throws IOException {
        Status s = bridge.status;
        String motd = Chat.strip(bridge.legacyMotd.isBlank() ? s.motd() : bridge.legacyMotd).replace("\0", "").replace("\u00a7", "").replace("\n", " ").trim();
        String tail = "\u00a7" + s.online() + "\u00a7" + s.max();
        if (motd.length() + tail.length() > 64) motd = motd.substring(0, Math.max(0, 64 - tail.length()));
        writeKick(motd + tail);
    }

    private void login() throws Exception {
        protocol = in.readUnsignedByte();
        if (protocol == 0) { oldLogin(); return; }                               // a string length: 1.2.5 and older
        name = Buf.readStr16(in, 16);
        Buf.readStr16(in, 255); // host the player typed
        in.readInt();           // port
        if (!SUPPORTED.containsKey(protocol)) {
            kick(protocol < 47 ? "Outdated client! Please use 1.4.2 or newer" : "Please use 1.4.2, 1.4.5, 1.4.7, 1.5.2, 1.6.x or 1.7 and newer");
            return;
        }
        if (protocol >= 47 && protocol < 73) { LAST_PROTOCOL.put(ip, protocol); LIST_PINGS.remove(ip); }
        if (!name.matches("[A-Za-z0-9_]{1,16}")) { kick("Invalid username"); return; }

        // 0xFD encryption request
        String serverId = bridge.onlineMode ? Long.toString(RANDOM.nextLong(), 16) : "-";
        byte[] token = new byte[4];
        RANDOM.nextBytes(token);
        byte[] pub = KEYS.getPublic().getEncoded();
        out.writeByte(0xFD);
        writeStr16(serverId);
        out.writeShort(pub.length); out.write(pub);
        out.writeShort(token.length); out.write(token);
        out.flush();

        // 0xFC encryption response
        int id = in.readUnsignedByte();
        if (id != 0xFC) { kick("Expected encryption response"); return; }
        byte[] encSecret = Buf.readFully(in, in.readShort());
        byte[] encToken = Buf.readFully(in, in.readShort());
        Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsa.init(Cipher.DECRYPT_MODE, KEYS.getPrivate());
        byte[] secret = rsa.doFinal(encSecret);
        rsa.init(Cipher.DECRYPT_MODE, KEYS.getPrivate());
        if (!Arrays.equals(rsa.doFinal(encToken), token)) { kick("Invalid verify token"); return; }

        // input decryption starts right after the client's 0xFC
        // decrypt from the same buffered stream: bytes it already read ahead are the first encrypted ones
        in = new DataInputStream(new BufferedInputStream(new CipherInputStream(rawBuffered, aes(Cipher.DECRYPT_MODE, secret))));
        // ack (plain), then encrypt everything we send
        out.writeByte(0xFC); out.writeShort(0); out.writeShort(0); out.flush();
        out = new DataOutputStream(new BufferedOutputStream(new CipherOutputStream(socket.getOutputStream(), aes(Cipher.ENCRYPT_MODE, secret))));

        // Mojang check
        UUID uuid;
        String skinValue = "", skinSig = "";
        if (bridge.onlineMode) {
            String hash = Auth.serverHash(serverId, secret, KEYS.getPublic());
            if (!Auth.checkServer(name, hash)) { kick("Failed to verify username!"); return; }
            Auth.Profile prof = Auth.profile(name);
            if (prof == null) { kick("Couldn't find your Mojang account."); return; }
            uuid = prof.uuid();
            name = prof.name();
            skinValue = prof.skinValue();
            skinSig = prof.skinSignature();
        } else {
            uuid = Auth.offlineUuid(name);
        }

        // the client says it's ready (0xCD 0) first
        id = in.readUnsignedByte();
        if (id == 0xCD) in.readByte();
        else if (id == 0xFF) return;
        join(uuid, skinValue, skinSig);
    }

    /**
     * 1.0, 1.1, 1.2.5: no encryption. 0x02 "name[;host:port]", our serverId back, the client asks Mojang
     * (joinserver with that raw id), then 0x01 with its protocol; we check the same raw id.
     */
    private void oldLogin() throws Exception {
        int len = in.readUnsignedByte();                                         // low byte of the string length
        if (len > 64) { kick("Bad login"); return; }
        char[] c = new char[len];
        for (int i = 0; i < len; i++) c[i] = in.readChar();
        name = new String(c).split(";")[0];
        protocol = 29;                                                           // until 0x01 says
        if (!name.matches("[A-Za-z0-9_]{1,16}")) { kick("Invalid username"); return; }
        String serverId = bridge.onlineMode ? Long.toHexString(RANDOM.nextLong() & Long.MAX_VALUE) : "-";
        out.writeByte(0x02); writeStr16(serverId); out.flush();

        int id = in.readUnsignedByte();
        if (id == 0xFF) return;
        if (id != 0x01) { kick("Expected login"); return; }
        protocol = in.readInt();
        if (!SUPPORTED.containsKey(protocol)) {
            kick("Outdated client! Please use 1.4.2 or newer");
            return;
        }
        String user = Buf.readStr16(in, 16);
        switch (protocol) {
            case 28, 29 -> { Buf.readStr16(in, 16); in.readInt(); in.readInt(); in.readByte(); in.readByte(); in.readByte(); }
            case 23 -> { in.readLong(); Buf.readStr16(in, 16); in.readInt(); in.readByte(); in.readByte(); in.readByte(); in.readByte(); }
            default -> { in.readLong(); in.readInt(); in.readByte(); in.readByte(); in.readByte(); in.readByte(); }
        }
        if (!user.equalsIgnoreCase(name)) { kick("Invalid username"); return; }

        UUID uuid;
        String skinValue = "", skinSig = "";
        if (bridge.onlineMode) {
            if (!Auth.checkServer(name, serverId)) { kick("Failed to verify username!"); return; }
            Auth.Profile prof = Auth.profile(name);
            if (prof == null) { kick("Couldn't find your Mojang account."); return; }
            uuid = prof.uuid();
            name = prof.name();
            skinValue = prof.skinValue();
            skinSig = prof.skinSignature();
        } else {
            uuid = Auth.offlineUuid(name);
        }
        join(uuid, skinValue, skinSig);
    }

    /** Logged in: hand over to SplitNet and join the proxy as a 1.7.2 client. */
    private void join(UUID uuid, String skinValue, String skinSig) throws Exception {
        if (protocol < 47) down = new Down(this, protocol, bridge.legacySeed);
        // tell SplitNet who is coming, then join the proxy as a 1.7.2 client
        Files.createDirectories(bridge.pendingDir);
        var tmp = bridge.pendingDir.resolve(name.toLowerCase() + ".tmp");
        // line 6/7: the client's real version and protocol, for SplitNet's join log
        String version = SUPPORTED.getOrDefault(protocol, "pre-1.7");
        Files.write(tmp, List.of(uuid.toString(), ip, String.valueOf(System.currentTimeMillis() + 20_000), skinValue, skinSig,
                version, String.valueOf(protocol)), StandardCharsets.UTF_8);
        Files.move(tmp, bridge.pendingDir.resolve(name.toLowerCase() + ".txt"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

        up = new Upstream(bridge.upstreamHost, bridge.upstreamPort);
        String refused = up.login(bridge.virtualHost, bridge.upstreamPort, name);
        if (refused != null) { kick(Chat.strip(Chat.toLegacy(refused))); return; }
        LegacyBridge.LOG.info(name + " (" + uuid + ", " + ip + ") joined through the bridge");

        socket.setSoTimeout(0);
        Translator t = new Translator(this, up);
        Thread pump = Thread.ofVirtual().name("up-" + name).start(() -> {
            try { t.pumpUpstream(); }
            catch (Exception e) { LegacyBridge.LOG.fine(name + " upstream: " + e); kickQuietly(t.lastKick()); }
            finally { close(); }
        });
        try {
            t.pumpClient();
        } finally {
            close();
            pump.interrupt();
            LegacyBridge.LOG.info(name + " left");
        }
    }

    private static Cipher aes(int mode, byte[] secret) throws Exception {
        Cipher c = Cipher.getInstance("AES/CFB8/NoPadding");
        c.init(mode, new SecretKeySpec(secret, "AES"), new IvParameterSpec(secret));
        return c;
    }

    // ---- writing to the client ----

    /** One whole 1.5.2 packet (id + body), written atomically. */
    synchronized void send(byte[] packet) throws IOException {
        if (kicked) return;
        if (down != null) { down.send(packet); return; }
        out.write(packet);
        out.flush();
    }

    /** Raw bytes in the client's own format (from {@link Down}). */
    void write(byte[] packet) throws IOException {
        if (kicked) return;
        out.write(packet);
        out.flush();
    }

    /** Tell the server a window the client can't show is closed. */
    void upstreamCloseWindow(int windowId) throws IOException {
        if (up != null) up.send(0x0D, new Buf.Out().byt(windowId).done());
    }

    void writeStr16(String s) throws IOException {
        out.writeShort(s.length());
        out.writeChars(s);
    }

    /**
     * Set once a kick went out. Old clients shut their connection down on the first 0xFF and crash
     * (NPE on the closed connection) if a second one follows, so nothing is sent after it.
     */
    private volatile boolean kicked;

    synchronized void kick(String reason) throws IOException {
        if (kicked) return;
        if (down != null) reason = down.text(reason);
        int max = protocol == 22 ? 100 : 256;
        writeKick(reason.length() > max ? reason.substring(0, max) : reason);
    }

    private void writeKick(String reason) throws IOException {
        if (kicked) return;
        kicked = true;
        out.writeByte(0xFF);
        writeStr16(reason);
        out.flush();
    }

    void kickQuietly(String reason) {
        try { kick(reason == null ? "Disconnected" : reason); } catch (IOException ignored) {}
    }

    void close() {
        try { socket.close(); } catch (IOException ignored) {}
        if (up != null) up.close();
    }

    InputStream rawIn() { return in; }
    OutputStream rawOut() { return out; }
}
