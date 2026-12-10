package com.melocet.legacybridge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 1.7 JSON chat to the § strings 1.5 clients show, plus a tiny JSON parser (no libraries).
 */
final class Chat {

    private Chat() {}

    private static final Map<String, Character> COLORS = Map.ofEntries(
            Map.entry("black", '0'), Map.entry("dark_blue", '1'), Map.entry("dark_green", '2'), Map.entry("dark_aqua", '3'),
            Map.entry("dark_red", '4'), Map.entry("dark_purple", '5'), Map.entry("gold", '6'), Map.entry("gray", '7'),
            Map.entry("dark_gray", '8'), Map.entry("blue", '9'), Map.entry("green", 'a'), Map.entry("aqua", 'b'),
            Map.entry("red", 'c'), Map.entry("light_purple", 'd'), Map.entry("yellow", 'e'), Map.entry("white", 'f'));

    /** The few vanilla keys that still reach a 1.7 client as translate components. */
    private static final Map<String, String> LANG = Map.ofEntries(
            Map.entry("chat.type.text", "<%s> %s"),
            Map.entry("chat.type.announcement", "[%s] %s"),
            Map.entry("chat.type.emote", "* %s %s"),
            Map.entry("chat.type.admin", "[%s: %s]"),
            Map.entry("multiplayer.player.joined", "%s joined the game"),
            Map.entry("multiplayer.player.left", "%s left the game"),
            Map.entry("commands.generic.notFound", "Unknown command. Try /help for a list of commands"),
            Map.entry("commands.generic.permission", "You do not have permission to use this command"),
            Map.entry("death.attack.generic", "%s died"),
            Map.entry("tile.bed.notValid", "Your home bed was missing or obstructed"),
            Map.entry("tile.bed.noSleep", "You can only sleep at night"),
            Map.entry("tile.bed.notSafe", "You may not rest now, there are monsters nearby"),
            Map.entry("tile.bed.occupied", "This bed is occupied"));

    /** Death messages and the like: the vanilla English texts shipped in lang.txt, then the keys above on top. */
    private static final Map<String, String> TEXTS = loadTexts();

    private static Map<String, String> loadTexts() {
        Map<String, String> m = new java.util.HashMap<>();
        try (var in = Chat.class.getResourceAsStream("/lang.txt")) {
            if (in != null) for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0 && !line.startsWith("#")) m.put(line.substring(0, eq), line.substring(eq + 1));
            }
        } catch (java.io.IOException ignored) {}
        m.putAll(LANG);
        return m;
    }

    private static final Map<String, String> ENTITY = Map.ofEntries(
            Map.entry("PigZombie", "Zombie Pigman"), Map.entry("LavaSlime", "Magma Cube"), Map.entry("WitherBoss", "Wither"),
            Map.entry("VillagerGolem", "Iron Golem"), Map.entry("SnowMan", "Snow Golem"), Map.entry("Ozelot", "Ocelot"),
            Map.entry("EntityHorse", "Horse"), Map.entry("MushroomCow", "Mooshroom"), Map.entry("EnderDragon", "Ender Dragon"),
            Map.entry("CaveSpider", "Cave Spider"), Map.entry("PrimedTnt", "TNT"), Map.entry("XPOrb", "Experience Orb"),
            Map.entry("ThrownPotion", "Potion"), Map.entry("SmallFireball", "Small Fireball"), Map.entry("WitherSkull", "Wither Skull"),
            Map.entry("FallingSand", "Falling Block"), Map.entry("MinecartRideable", "Minecart"), Map.entry("generic", "unknown"));

    /** 1.8 entity name keys (entity.PigZombie.name) that Via sends for mobs in death messages. */
    private static String entityName(String key) {
        if (!key.startsWith("entity.") || !key.endsWith(".name") || key.length() < 13) return key;
        String id = key.substring(7, key.length() - 5);
        String n = ENTITY.get(id);
        return n != null ? n : id.replaceAll("([a-z])([A-Z])", "$1 $2");
    }

    /** A bare entity name key (a villager's trade window: entity.minecraft.villager.librarian, maybe cut short) in English. */
    static String entityKey(String s) {
        if (s == null || !s.startsWith("entity.") || !s.matches("[a-z0-9_.]+")) return s;
        String t = TEXTS.get(s);
        if (t != null) return t;
        // Via cuts 1.7 window titles to 32 characters: entity.minecraft.villager.librar(ian)
        String only = null;
        for (var e : TEXTS.entrySet()) {
            if (!e.getKey().startsWith(s)) continue;
            if (only != null) return s;
            only = e.getValue();
        }
        return only != null ? only : s;
    }

    /** A 1.7 chat JSON string to one § line. Plain text that isn't JSON passes through. */
    static String toLegacy(String json) {
        if (json == null) return "";
        String t = json.trim();
        if (t.isEmpty()) return "";
        if (t.charAt(0) != '{' && t.charAt(0) != '[' && t.charAt(0) != '"') return t;
        try {
            StringBuilder sb = new StringBuilder();
            flatten(parse(t), sb, new Style());
            return sb.toString();
        } catch (RuntimeException e) {
            return t;
        }
    }

    private static final class Style {
        Character color;
        boolean bold, italic, underlined, strike, obf;

        Style copy() { Style s = new Style(); s.color = color; s.bold = bold; s.italic = italic; s.underlined = underlined; s.strike = strike; s.obf = obf; return s; }

        String codes() {
            StringBuilder b = new StringBuilder();
            b.append('§').append(color == null ? 'r' : color);
            if (bold) b.append("§l");
            if (italic) b.append("§o");
            if (underlined) b.append("§n");
            if (strike) b.append("§m");
            if (obf) b.append("§k");
            return b.toString();
        }
    }

    @SuppressWarnings("unchecked")
    private static void flatten(Object node, StringBuilder sb, Style parent) {
        if (node == null) return;
        if (node instanceof String s) { text(sb, parent, s); return; }
        if (node instanceof List<?> l) { for (Object o : l) flatten(o, sb, parent); return; }
        if (!(node instanceof Map<?, ?> raw)) { text(sb, parent, String.valueOf(node)); return; }
        Map<String, Object> m = (Map<String, Object>) raw;
        Style st = parent.copy();
        if (m.get("color") instanceof String c) {
            Character code = COLORS.get(c);
            if (code == null && c.startsWith("#")) code = nearest(c);
            if (code != null) st.color = code;
        }
        if (m.containsKey("bold")) st.bold = Boolean.TRUE.equals(m.get("bold"));
        if (m.containsKey("italic")) st.italic = Boolean.TRUE.equals(m.get("italic"));
        if (m.containsKey("underlined")) st.underlined = Boolean.TRUE.equals(m.get("underlined"));
        if (m.containsKey("strikethrough")) st.strike = Boolean.TRUE.equals(m.get("strikethrough"));
        if (m.containsKey("obfuscated")) st.obf = Boolean.TRUE.equals(m.get("obfuscated"));
        if (m.get("text") instanceof String s) text(sb, st, s);
        if (m.get("translate") instanceof String key) {
            String fmt = TEXTS.getOrDefault(key, entityName(key));
            List<Object> with = m.get("with") instanceof List<?> w ? (List<Object>) w : List.of();
            int arg = 0, i = 0;
            StringBuilder lit = new StringBuilder();
            while (i < fmt.length()) {
                char c = fmt.charAt(i);
                if (c == '%' && i + 1 < fmt.length()) {
                    char n = fmt.charAt(i + 1);
                    int idx = -1, skip = 2;
                    if (n == 's') idx = arg++;
                    else if (Character.isDigit(n) && fmt.indexOf("$s", i) == i + 2) { idx = n - '1'; skip = 4; }
                    if (idx >= 0) {
                        text(sb, st, lit.toString()); lit.setLength(0);
                        if (idx < with.size()) flatten(with.get(idx), sb, st);
                        i += skip;
                        continue;
                    }
                }
                lit.append(c);
                i++;
            }
            text(sb, st, lit.toString());
        }
        if (m.get("extra") instanceof List<?> extra) for (Object o : extra) flatten(o, sb, st);
    }

    private static void text(StringBuilder sb, Style st, String s) {
        if (s.isEmpty()) return;
        sb.append(st.codes()).append(s);
    }

    /** Nearest of the 16 classic colors for a #rrggbb color. */
    static Character nearest(String hex) {
        try {
            int rgb = Integer.parseInt(hex.substring(1), 16);
            int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
            int[][] pal = {{0,0,0},{0,0,170},{0,170,0},{0,170,170},{170,0,0},{170,0,170},{255,170,0},{170,170,170},
                           {85,85,85},{85,85,255},{85,255,85},{85,255,255},{255,85,85},{255,85,255},{255,255,85},{255,255,255}};
            int best = 15, bd = Integer.MAX_VALUE;
            for (int i = 0; i < 16; i++) {
                int dr = r - pal[i][0], dg = g - pal[i][1], db = b - pal[i][2];
                int d = dr * dr + dg * dg + db * db;
                if (d < bd) { bd = d; best = i; }
            }
            return "0123456789abcdef".charAt(best);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Legacy text a 1.5 player typed, sent up as plain chat: nothing to do but cut it at 100 characters. */
    static String clientChat(String s) {
        return s.length() > 100 ? s.substring(0, 100) : s;
    }

    /** Plain text from a § string (for things like sign lines). */
    static String strip(String s) {
        return s.replaceAll("§.", "");
    }

    // ---- minimal JSON ----

    /** The raw JSON value that starts after a key (at the colon), as text. */
    static String extractValue(String json, int afterKey) {
        int i = json.indexOf(':', afterKey) + 1;
        int[] end = {i};
        new Parser(json, i).value(end);
        return json.substring(i, end[0]).trim();
    }

    static Object parse(String json) {
        return new Parser(json, 0).value(new int[1]);
    }

    private static final class Parser {
        final String s;
        int i;

        Parser(String s, int i) { this.s = s; this.i = i; }

        Object value(int[] end) {
            ws();
            Object v;
            char c = s.charAt(i);
            if (c == '{') v = obj();
            else if (c == '[') v = arr();
            else if (c == '"') v = str();
            else if (s.startsWith("true", i)) { i += 4; v = Boolean.TRUE; }
            else if (s.startsWith("false", i)) { i += 5; v = Boolean.FALSE; }
            else if (s.startsWith("null", i)) { i += 4; v = null; }
            else v = num();
            end[0] = i;
            return v;
        }

        Map<String, Object> obj() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;
            ws();
            if (s.charAt(i) == '}') { i++; return m; }
            while (true) {
                ws();
                String k = str();
                ws();
                i++; // :
                m.put(k, value(new int[1]));
                ws();
                if (s.charAt(i++) == '}') return m;
            }
        }

        List<Object> arr() {
            List<Object> l = new ArrayList<>();
            i++;
            ws();
            if (s.charAt(i) == ']') { i++; return l; }
            while (true) {
                l.add(value(new int[1]));
                ws();
                if (s.charAt(i++) == ']') return l;
            }
        }

        String str() {
            StringBuilder b = new StringBuilder();
            i++;
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> b.append('\n');
                        case 't' -> b.append('\t');
                        case 'r' -> b.append('\r');
                        case 'b' -> b.append('\b');
                        case 'f' -> b.append('\f');
                        case 'u' -> { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                        default -> b.append(e);
                    }
                } else b.append(c);
            }
        }

        Object num() {
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            String n = s.substring(st, i);
            try { return n.contains(".") || n.contains("e") || n.contains("E") ? Double.parseDouble(n) : Long.parseLong(n); }
            catch (NumberFormatException e) { return 0L; }
        }

        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
    }

    /** JSON for a plain legacy string, for 1.7 places that want chat JSON. */
    static String jsonText(String s) {
        StringBuilder b = new StringBuilder("{\"text\":\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c); }
            }
        }
        return b.append("\"}").toString();
    }
}
