package com.melocet.legacybridge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * One byte stream to or from the bridge: an old client (from the gate on the server port, or the
 * extra port), or the bridge's own 1.7.2 login to the server. Reads block; a read timeout makes a
 * read throw {@link java.net.SocketTimeoutException}, like a socket.
 */
public interface Conn {

    InputStream in();

    OutputStream out();

    /** The other side's IP: the player's own address for client connections. */
    String ip();

    /** The other side's port, 0 if unknown. */
    default int port() { return 0; }

    /** 0 = wait forever. */
    void readTimeout(int millis) throws IOException;

    void close();
}
