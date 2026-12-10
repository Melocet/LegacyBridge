package com.melocet.legacybridge;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * LegacyBridge: lets Minecraft 1.5.2 clients onto the SplitCraft network. It speaks the old
 * pre-Netty protocol to the player, checks their Mojang login, and joins Velocity for them as a
 * 1.7.2 client; ViaVersion on the proxy takes it from 1.7.2 to whatever the server runs.
 *
 *   java -jar LegacyBridge.jar [bridge.properties]
 */
public final class LegacyBridge {

    static final Logger LOG = Logger.getLogger("LegacyBridge");

    final int listenPort;
    final String listenHost;
    final String upstreamHost;
    final int upstreamPort;
    final String virtualHost;
    final Path pendingDir;
    final boolean onlineMode;
    final int maxPlayers;
    final String legacyMotd;
    /** 1.0/1.1 clients colour grass and pick rain or snow from a world seed the modern stream lacks. */
    final long legacySeed;
    /** Told to old players who right-click a boat, minecart or horse (they can't ride them); empty says nothing. */
    final String msgNoVehicles;
    /** Extra logging ("[debug name] ..."): -Dlegacybridge.debug=true or debug=true in the properties. */
    public static volatile boolean DEBUG = Boolean.getBoolean("legacybridge.debug");
    final Status status;

    LegacyBridge(Properties p) {
        listenHost = p.getProperty("listen-host", "0.0.0.0");
        listenPort = Integer.parseInt(p.getProperty("listen-port", "25566"));
        upstreamHost = p.getProperty("upstream-host", "127.0.0.1");
        upstreamPort = Integer.parseInt(p.getProperty("upstream-port", "25565"));
        virtualHost = p.getProperty("virtual-host", "mc.splitcraft.net");
        pendingDir = Path.of(p.getProperty("pending-dir", "legacy-pending"));
        onlineMode = Boolean.parseBoolean(p.getProperty("online-mode", "true"));
        maxPlayers = Integer.parseInt(p.getProperty("max-players", "2027"));
        // pre-1.7 server lists show one short line, without the newer symbols (★ ❄ ⚔ draw as "?"):
        // empty = take the proxy's MOTD
        legacyMotd = p.getProperty("legacy-motd", "§6§lSplitCraft §r§7- §aBase Build §7& §bCreative");
        legacySeed = Long.parseLong(p.getProperty("legacy-seed", "0").trim());
        msgNoVehicles = p.getProperty("no-vehicles-message", "§7Boats, minecarts and horses don't work with your Minecraft version.");
        if (Boolean.parseBoolean(p.getProperty("debug", "false"))) DEBUG = true;
        status = new Status(this);
    }

    public static void main(String[] args) throws IOException {
        System.setProperty("java.util.logging.SimpleFormatter.format", "[%1$tT] [%4$s] %5$s%6$s%n");
        Properties p = new Properties();
        Path cfg = Path.of(args.length > 0 ? args[0] : "bridge.properties");
        if (Files.exists(cfg)) try (InputStream in = Files.newInputStream(cfg)) { p.load(in); }
        LegacyBridge bridge = new LegacyBridge(p);
        Files.createDirectories(bridge.pendingDir);
        bridge.run();
    }

    void run() throws IOException {
        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(listenHost, listenPort));
            LOG.info("LegacyBridge listening on " + listenHost + ":" + listenPort + ", upstream " + upstreamHost + ":" + upstreamPort
                    + (onlineMode ? "" : " (OFFLINE MODE, test only)"));
            while (true) {
                Socket s = server.accept();
                Thread.ofVirtual().name("client-" + s.getRemoteSocketAddress()).start(() -> new Session(this, s).run());
            }
        }
    }
}
