package com.melocet.legacybridge;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * The bridge's own connection to Velocity, as a Minecraft 1.7.2 client (protocol 4). 1.7 has no
 * compression and the proxy lets bridged logins in offline mode, so after the login there is no
 * encryption either: plain VarInt-length frames with a VarInt packet id.
 */
final class Upstream implements AutoCloseable {

    static final int PROTOCOL_1_7_2 = 4;

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;

    Upstream(String host, int port) throws IOException {
        socket = new Socket();
        socket.setTcpNoDelay(true);
        socket.connect(new InetSocketAddress(host, port), 8000);
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        out = new BufferedOutputStream(socket.getOutputStream());
    }

    /** Handshake + Login Start; returns null when logged in, else the disconnect reason (JSON). */
    String login(String virtualHost, int virtualPort, String name) throws IOException {
        send(0x00, new Buf.Out().varInt(PROTOCOL_1_7_2).str(virtualHost).shrt(virtualPort).varInt(2).done());
        send(0x00, new Buf.Out().str(name).done());
        while (true) {
            Packet p = read();
            switch (p.id()) {
                case 0x00 -> { return new Buf(p.body()).readString(); }   // Disconnect (login)
                case 0x01 -> { return "{\"text\":\"The proxy asked for encryption; bridged logins must be offline mode.\"}"; }
                case 0x02 -> { return null; }                                // Login Success
                default -> { /* ignore */ }
            }
        }
    }

    /** One status request: the server list JSON the proxy answers modern clients with. */
    static String status(String host, int port) throws IOException {
        try (Upstream u = new Upstream(host, port)) {
            u.socket.setSoTimeout(6000);
            u.send(0x00, new Buf.Out().varInt(PROTOCOL_1_7_2).str(host).shrt(port).varInt(1).done());
            u.send(0x00, new byte[0]);
            Packet p = u.read();
            return p.id() == 0x00 ? new Buf(p.body()).readString() : null;
        }
    }

    record Packet(int id, byte[] body) {}

    Packet read() throws IOException {
        int len = readVarInt();
        if (len <= 0 || len > 4 * 1024 * 1024) throw new IOException("bad frame length " + len);
        byte[] frame = new byte[len];
        in.readFully(frame);
        Buf b = new Buf(frame);
        int id = b.readVarInt();
        return new Packet(id, b.readRest());
    }

    synchronized void send(int id, byte[] body) throws IOException {
        byte[] head = new Buf.Out().varInt(id).done();
        out.write(new Buf.Out().varInt(head.length + body.length).done());
        out.write(head);
        out.write(body);
        out.flush();
    }

    private int readVarInt() throws IOException {
        int v = 0, shift = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            v |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return v;
            shift += 7;
            if (shift > 35) throw new IOException("VarInt too long");
        }
    }

    @Override
    public void close() {
        try { socket.close(); } catch (IOException ignored) {}
    }
}
