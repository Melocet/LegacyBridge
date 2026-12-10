package com.melocet.legacybridge;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * LegacyBridge: lets Minecraft 1.4.2 to 1.6.4 clients (the old pre-Netty protocol) join a modern
 * server. It runs inside Velocity or Paper. Old clients connect to the normal server port; a gate at
 * the front of every new connection hands them to the bridge by their first byte. The bridge speaks
 * the old protocol to the player, checks their login with Mojang, then logs in to the server for them
 * over an in-memory channel as a 1.7.2 client. ViaVersion, ViaBackwards and ViaRewind take 1.7.2 up to
 * the server's version.
 */
public final class LegacyBridge {

    /** Set by the platform to its own plugin logger. */
    public static volatile Logger LOG = Logger.getLogger("LegacyBridge");
    public static volatile boolean DEBUG = Boolean.getBoolean("legacybridge.debug");

    /** Every old protocol the bridge can speak, oldest first. */
    static final Map<String, Integer> PROTOCOLS = new LinkedHashMap<>();
    /** The ones that are tested with real clients; the rest need "experimental" in the config. */
    static final Set<String> STABLE = Set.of("1.4.2", "1.4.5", "1.4.7", "1.5.2", "1.6.1", "1.6.2", "1.6.4");

    static {
        PROTOCOLS.put("1.0", 22);
        PROTOCOLS.put("1.1", 23);
        PROTOCOLS.put("1.2.3", 28);                                             // 1.2.1-1.2.3
        PROTOCOLS.put("1.2.5", 29);                                             // 1.2.4-1.2.5
        PROTOCOLS.put("1.3.2", 39);
        PROTOCOLS.put("1.4.2", 47);
        PROTOCOLS.put("1.4.5", 49);
        PROTOCOLS.put("1.4.7", 51);
        PROTOCOLS.put("1.5.2", 61);
        PROTOCOLS.put("1.6.1", 73);
        PROTOCOLS.put("1.6.2", 74);
        PROTOCOLS.put("1.6.4", 78);
    }

    final Platform platform;
    final Handoff handoff = new Handoff();
    final Status status;

    /** Allowed protocol -> version name. */
    final Map<Integer, String> allowed = new LinkedHashMap<>();
    /** "auto" follows the server. */
    private final String onlineSetting;
    /** Empty: forward the host the player typed. */
    final String virtualHost;
    /** Empty: the server's own MOTD. */
    final String legacyMotd;
    /** What old server lists show as the version, e.g. "1.4.2-1.6.4". */
    final String versionName;
    /** 1.0/1.1 clients colour grass and pick rain or snow from a world seed the modern stream lacks. */
    final long legacySeed;
    private final int extraPort;
    private final String extraHost;
    private volatile ServerSocket extraSocket;

    // kick messages, § codes
    final String msgUnsupported, msgOutdated, msgVerifyFailed, msgNoAccount, msgUnreachable, msgInvalidName, msgNoVehicles;

    public LegacyBridge(Config c, Platform platform) {
        this.platform = platform;
        DEBUG = DEBUG || c.bool("debug", false);
        boolean experimental = c.bool("experimental-versions", false);
        List<String> unknown = new ArrayList<>();
        for (String v : c.list("versions")) {
            Integer p = PROTOCOLS.get(v.trim());
            if (p == null) { unknown.add(v); continue; }
            if (!STABLE.contains(v.trim()) && !experimental) { unknown.add(v + " (needs experimental-versions: true)"); continue; }
            allowed.put(p, v.trim());
        }
        if (!unknown.isEmpty()) LOG.warning("Ignoring versions in config.yml: " + String.join(", ", unknown)
                + ". Supported: " + String.join(", ", STABLE));
        if (allowed.isEmpty()) LOG.warning("No old versions are allowed in config.yml: old clients will be turned away.");
        // keep them sorted by protocol
        List<Map.Entry<Integer, String>> sorted = new ArrayList<>(allowed.entrySet());
        sorted.sort(Map.Entry.comparingByKey());
        allowed.clear();
        for (var e : sorted) allowed.put(e.getKey(), e.getValue());

        onlineSetting = c.string("online-mode", "auto").trim().toLowerCase(Locale.ROOT);
        virtualHost = c.string("virtual-host", "").trim();
        legacyMotd = c.string("motd", "").isBlank() ? "" : Config.colors(c.string("motd", ""));
        String vn = c.string("version-name", "").trim();
        versionName = !vn.isEmpty() ? vn : allowed.isEmpty() ? "1.7+" : first() + (allowed.size() > 1 ? "-" + last() : "");
        legacySeed = 0;
        extraPort = c.integer("extra-port", 0);
        extraHost = c.string("extra-host", "0.0.0.0").trim();

        String list = String.join(", ", allowed.values());
        msgUnsupported = c.message("unsupported-version", "&cThis server takes Minecraft {versions}, or 1.7 and newer.").replace("{versions}", list);
        msgOutdated = c.message("outdated-client", "&cOutdated client! Please use {versions}, or 1.7 and newer.").replace("{versions}", list);
        msgVerifyFailed = c.message("login-failed", "Failed to verify username!");
        msgNoAccount = c.message("no-account", "Couldn't find your Mojang account.");
        msgUnreachable = c.message("server-unreachable", "&cCouldn't reach the server, please try again.");
        msgInvalidName = c.message("invalid-name", "Invalid username");
        msgNoVehicles = c.message("no-vehicles", "&7Boats, minecarts and horses don't work with your Minecraft version.");
        status = new Status(this);
    }

    private String first() { return allowed.values().iterator().next(); }
    private String last() { String l = null; for (String v : allowed.values()) l = v; return l; }

    /** The allowed versions, for log lines. */
    public String versions() { return String.join(", ", allowed.values()); }

    /** The token store the platform checks logins against. */
    public Handoff handoff() { return handoff; }

    /** Whether the bridge checks old clients with Mojang. */
    boolean onlineMode() {
        return switch (onlineSetting) {
            case "true", "yes", "on" -> true;
            case "false", "no", "off" -> false;
            default -> platform.onlineMode();
        };
    }

    boolean allowed(int protocol) { return allowed.containsKey(protocol); }

    /** Takes one old client: the gate (or the extra port) found it, the bridge serves it from here. */
    public void accept(Conn conn) {
        Thread.ofVirtual().name("legacybridge-" + conn.ip()).start(() -> new Session(this, conn).run());
    }

    /** Opens the extra port, if config.yml asks for one. */
    public void start() {
        if (!onlineMode()) LOG.warning("Old clients are NOT checked with Mojang (online-mode is off): anyone can join as anyone.");
        if (extraPort <= 0) return;
        try {
            ServerSocket s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(extraHost, extraPort));
            extraSocket = s;
            Thread.ofVirtual().name("legacybridge-extra-port").start(() -> {
                while (!s.isClosed()) {
                    try {
                        Socket client = s.accept();
                        accept(new SocketConn(client));
                    } catch (IOException e) {
                        if (!s.isClosed()) LOG.log(Level.WARNING, "Extra port: " + e, e);
                    }
                }
            });
            LOG.info("Old clients can also use " + extraHost + ":" + extraPort);
        } catch (IOException e) {
            LOG.warning("Couldn't open the extra port " + extraHost + ":" + extraPort + ": " + e);
        }
    }

    public void stop() {
        ServerSocket s = extraSocket;
        if (s != null) try { s.close(); } catch (IOException ignored) {}
    }

    /** Logged only with debug: true. */
    static void fine(String what) {
        if (DEBUG) LOG.info("[debug] " + what);
    }
}
