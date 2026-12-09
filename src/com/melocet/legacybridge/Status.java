package com.melocet.legacybridge;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The server list line for old clients: the server's own MOTD, flattened to one line of § codes,
 * and its player counts. Asked from the server (a status ping over the in-memory channel, so ping
 * events of other plugins apply) at most every 10 seconds.
 */
final class Status {

    private final LegacyBridge bridge;
    private volatile long fetched;
    private volatile String motd = "A Minecraft Server";
    private volatile int online, max;

    Status(LegacyBridge bridge) {
        this.bridge = bridge;
        this.max = 20;
    }

    synchronized void refresh() {
        if (System.currentTimeMillis() - fetched < 10_000) return;
        fetched = System.currentTimeMillis();
        try {
            String json = Upstream.status(bridge.platform.connect(new java.net.InetSocketAddress("127.0.0.1", 0)), "localhost", 25565);
            if (json == null) return;
            Matcher on = Pattern.compile("\"online\"\\s*:\\s*(\\d+)").matcher(json);
            Matcher mx = Pattern.compile("\"max\"\\s*:\\s*(\\d+)").matcher(json);
            if (on.find()) online = Integer.parseInt(on.group(1));
            if (mx.find()) max = Integer.parseInt(mx.group(1));
            int d = json.indexOf("\"description\"");
            if (d >= 0) {
                String flat = Chat.toLegacy(Chat.extractValue(json, d + "\"description\"".length()));
                if (!flat.isBlank()) motd = flat.replace('\n', ' ');
            }
        } catch (Exception e) {
            LegacyBridge.fine("status refresh failed: " + e);
        }
    }

    String motd() { refresh(); return motd; }
    int online() { refresh(); return online; }
    int max() { refresh(); return max; }
}
