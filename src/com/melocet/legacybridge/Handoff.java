package com.melocet.legacybridge;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who the bridge is about to log in. The bridge checks an old client with Mojang itself, then logs
 * in to the server for it; the server must let that one login skip its own Mojang check and give it
 * the real UUID and skin. The bridge puts a one-time random token in the handshake host
 * ("host\0LegacyBridge\0token"); the server side looks the token up here. Tokens live only in memory,
 * are used once and expire after 20 seconds, so nobody outside this process can claim one.
 */
public final class Handoff {

    /** A checked player on their way in. */
    public record Ticket(String name, UUID uuid, String ip, String skinValue, String skinSignature, long expires) {

        /** The skin as the properties JSON Paper's handshake event takes. */
        public String propertiesJson() {
            if (skinValue.isEmpty()) return "[]";
            return "[{\"name\":\"textures\",\"value\":\"" + skinValue + "\""
                    + (skinSignature.isEmpty() ? "" : ",\"signature\":\"" + skinSignature + "\"") + "}]";
        }
    }

    static final String MARK = "\0LegacyBridge\0";
    private static final long LIFETIME = 20_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();

    /** Registers a checked player; returns the token for the handshake host. */
    String issue(String name, UUID uuid, String ip, String skinValue, String skinSignature) {
        long now = System.currentTimeMillis();
        for (Iterator<Ticket> it = tickets.values().iterator(); it.hasNext(); ) if (it.next().expires() < now) it.remove();
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        String token = HexFormat.of().formatHex(b);
        tickets.put(token, new Ticket(name, uuid, ip, skinValue == null ? "" : skinValue, skinSignature == null ? "" : skinSignature, now + LIFETIME));
        return token;
    }

    /** The host to send in the handshake: what the player typed, plus the token. */
    static String host(String host, String token) {
        return host + MARK + token;
    }

    /** The ticket named in a raw handshake host, still valid, or null. Leaves it in place. */
    public Ticket peek(String rawHost) {
        String token = token(rawHost);
        if (token == null) return null;
        Ticket t = tickets.get(token);
        return t != null && t.expires() >= System.currentTimeMillis() ? t : null;
    }

    /** Like {@link #peek} but uses the ticket up. */
    public Ticket claim(String rawHost) {
        String token = token(rawHost);
        if (token == null) return null;
        Ticket t = tickets.remove(token);
        return t != null && t.expires() >= System.currentTimeMillis() ? t : null;
    }

    /** Whether a raw handshake host carries a bridge token at all (valid or not). */
    public static boolean marked(String rawHost) {
        return rawHost != null && rawHost.contains(MARK);
    }

    /** The host without the token. */
    public static String cleanHost(String rawHost) {
        int i = rawHost.indexOf(MARK);
        return i < 0 ? rawHost : rawHost.substring(0, i);
    }

    private static String token(String rawHost) {
        if (rawHost == null) return null;
        int i = rawHost.indexOf(MARK);
        if (i < 0) return null;
        String t = rawHost.substring(i + MARK.length());
        int end = t.indexOf('\0');
        return end < 0 ? t : t.substring(0, end);
    }
}
