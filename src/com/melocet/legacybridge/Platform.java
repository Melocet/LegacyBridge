package com.melocet.legacybridge;

import java.io.IOException;
import java.net.InetSocketAddress;

/** What the bridge needs from the server it runs in (Velocity or Paper). */
public interface Platform {

    /**
     * A new in-process connection to this server's own login, which the server sees as coming from
     * {@code player}. The bridge logs in on it as a 1.7.2 client.
     */
    Conn connect(InetSocketAddress player) throws IOException;

    /** Whether the server itself checks players with Mojang. */
    boolean onlineMode();

    /**
     * The server's collision boxes at a block near an old player, relative to the block ({minX, minY, minZ,
     * maxX, maxY, maxZ} each; empty when nothing is solid there), or null when this platform can't tell.
     * Called from the bridge's threads.
     */
    default double[][] serverBoxes(String player, int x, int y, int z) { return null; }
}
