package com.melocet.legacybridge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/** A plain socket: the optional extra port, and the bridge's login on Velocity. */
public final class SocketConn implements Conn {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;

    public SocketConn(Socket socket) throws IOException {
        this.socket = socket;
        socket.setTcpNoDelay(true);
        in = socket.getInputStream();
        out = socket.getOutputStream();
    }

    @Override public InputStream in() { return in; }
    @Override public OutputStream out() { return out; }
    @Override public String ip() { return ((InetSocketAddress) socket.getRemoteSocketAddress()).getAddress().getHostAddress(); }
    @Override public int port() { return socket.getPort(); }
    @Override public void readTimeout(int millis) throws IOException { socket.setSoTimeout(millis); }
    @Override public void close() { try { socket.close(); } catch (IOException ignored) {} }
}
