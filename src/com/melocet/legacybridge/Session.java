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
    /** Old protocols the bridge speaks: 1.4.2, 1.4.5, 1.4.7, 1.5.2, 1.6.1, 1.6.2, 1.6.4. */
    static final java.util.Map<Integer, String> SUPPORTED = java.util.Map.of(47, "1.4.2", 49, "1.4.5", 51, "1.4.7",
            61, "1.5.2", 73, "1.6.1", 74, "1.6.2", 78, "1.6.4");
    static final String RANGE = "1.4.2-26.4";
    /**
     * 1.4 and 1.5 pings are byte-identical, and a 1.4 list only lets you join a server that answers with its own
     * protocol: remember each IP's protocol from its last login and answer its pings with it.
     */
    static final java.util.Map<String, Integer> LAST_PROTOCOL = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Integer> e) { return size() > 5000; }
    });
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

    private final LegacyBridge bridge;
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
            if (id != 0x02) { kick("Please use Minecraft 1.4.2 or newer."); return; }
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
        try {
            socket.setSoTimeout(300);
            if (in.read() == 1 && in.read() == 0xFA) {
                Buf.readStr16(in, 32);
                in.readShort();
                clientProto = in.readUnsignedByte();
            }
        } catch (IOException ignored) {
            // nothing more came: a 1.4/1.5 ping
        }
        // answer with the client's own protocol when we speak it, so its list shows the server as compatible
        if (clientProto == PROTOCOL_1_5_2) clientProto = LAST_PROTOCOL.getOrDefault(ip, PROTOCOL_1_5_2);
        int answer = SUPPORTED.containsKey(clientProto) ? clientProto : PROTOCOL_1_5_2;
        Status s = bridge.status;
        String motd = Chat.strip(s.motd()).replace("\0", "");
        if (motd.length() > 60) motd = motd.substring(0, 60);
        // keep the colors when they fit, else plain
        String colored = s.motd().replace("\0", "");
        String line = colored.length() <= 60 ? colored : motd;
        if (!bridge.legacyMotd.isBlank()) line = bridge.legacyMotd.replace("\0", "");
        String reply = "§1\0" + answer + "\0" + RANGE + "\0" + line + "\0" + s.online() + "\0" + s.max();
        writeKick(reply);
    }

    private void login() throws Exception {
        protocol = in.readUnsignedByte();
        name = Buf.readStr16(in, 16);
        Buf.readStr16(in, 255); // host the player typed
        in.readInt();           // port
        if (!SUPPORTED.containsKey(protocol)) {
            kick(protocol < 47 ? "Outdated client! Please use 1.4.2 or newer" : "Please use 1.4.2, 1.4.5, 1.4.7, 1.5.2, 1.6.x or 1.7 and newer");
            return;
        }
        if (protocol < 73) LAST_PROTOCOL.put(ip, protocol);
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

        // tell SplitNet who is coming, then join the proxy as a 1.7.2 client
        Files.createDirectories(bridge.pendingDir);
        var tmp = bridge.pendingDir.resolve(name.toLowerCase() + ".tmp");
        Files.write(tmp, List.of(uuid.toString(), ip, String.valueOf(System.currentTimeMillis() + 20_000), skinValue, skinSig), StandardCharsets.UTF_8);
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
        out.write(packet);
        out.flush();
    }

    void writeStr16(String s) throws IOException {
        out.writeShort(s.length());
        out.writeChars(s);
    }

    synchronized void kick(String reason) throws IOException {
        writeKick(reason.length() > 256 ? reason.substring(0, 256) : reason);
    }

    private void writeKick(String reason) throws IOException {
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
