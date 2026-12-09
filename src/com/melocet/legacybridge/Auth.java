package com.melocet.legacybridge;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.time.Duration;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mojang lookups for old clients. 1.3-1.6 clients join through session.minecraft.net/game/joinserver.jsp,
 * and the server asks checkserver.jsp whether that happened (answer "YES"). The UUID and skin then come
 * from the modern APIs by name, which is safe because the name was just proven.
 */
final class Auth {

    record Profile(UUID uuid, String name, String skinValue, String skinSignature) {}

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    private Auth() {}

    /** The 1.3-1.6 server hash: SHA-1 of serverId + shared secret + public key, as a signed hex number. */
    static String serverHash(String serverId, byte[] secret, PublicKey key) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        sha.update(serverId.getBytes(StandardCharsets.ISO_8859_1));
        sha.update(secret);
        sha.update(key.getEncoded());
        return new BigInteger(sha.digest()).toString(16);
    }

    /** Whether Mojang saw this player join with this hash. */
    static boolean checkServer(String user, String hash) throws IOException, InterruptedException {
        String url = "http://session.minecraft.net/game/checkserver.jsp?user=" + URLEncoder.encode(user, StandardCharsets.UTF_8)
                + "&serverId=" + URLEncoder.encode(hash, StandardCharsets.UTF_8);
        String body = get(url);
        return body != null && body.trim().equals("YES");
    }

    /** UUID and signed skin for a name; null if the name has no Mojang account. */
    static Profile profile(String name) throws IOException, InterruptedException {
        String body = get("https://api.mojang.com/users/profiles/minecraft/" + URLEncoder.encode(name, StandardCharsets.UTF_8));
        if (body == null || body.isBlank()) return null;
        String id = field(body, "id");
        String realName = field(body, "name");
        if (id == null) return null;
        UUID uuid = UUID.fromString(id.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5"));
        String value = "", sig = "";
        String prof = get("https://sessionserver.mojang.com/session/minecraft/profile/" + id + "?unsigned=false");
        if (prof != null) {
            String v = field(prof, "value"), s = field(prof, "signature");
            if (v != null) value = v;
            if (s != null) sig = s;
        }
        return new Profile(uuid, realName != null ? realName : name, value, sig);
    }

    /** Offline UUID, the same one Velocity and Paper make for an offline-mode name. */
    static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static String get(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("User-Agent", "LegacyBridge").GET().build();
        HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        return res.statusCode() == 200 ? res.body() : null;
    }

    private static String field(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }
}
