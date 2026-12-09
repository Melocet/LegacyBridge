package com.melocet.legacybridge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * config.yml. Read with a small reader of its own (the core has no dependencies): "key: value",
 * one level of sections ("messages:" then indented keys, read as "messages.key"), "# comments",
 * quoted or bare values and lists as [a, b] or "- a" lines.
 */
public final class Config {

    private final Map<String, Object> values = new LinkedHashMap<>();

    private Config() {}

    /** Reads the file, writing the default one first if it is missing. */
    public static Config load(Path file) throws IOException {
        if (!Files.exists(file)) {
            Files.createDirectories(file.getParent());
            try (InputStream in = Config.class.getResourceAsStream("/config.yml")) {
                if (in == null) throw new IOException("config.yml missing from the jar");
                Files.copy(in, file);
            }
        }
        Config c = new Config();
        try (InputStream def = Config.class.getResourceAsStream("/config.yml")) {
            if (def != null) c.parse(new String(def.readAllBytes(), StandardCharsets.UTF_8));
        }
        c.parse(Files.readString(file, StandardCharsets.UTF_8));
        return c;
    }

    static Config of(String yaml) {
        Config c = new Config();
        c.parse(yaml);
        return c;
    }

    private void parse(String text) {
        String section = null, listKey = null;
        for (String raw : text.split("\r?\n")) {
            String line = stripComment(raw);
            if (line.isBlank()) continue;
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') indent++;
            String t = line.trim();
            if (t.startsWith("- ") && listKey != null) {
                @SuppressWarnings("unchecked") List<String> l = (List<String>) values.computeIfAbsent(listKey, k -> new ArrayList<String>());
                l.add(unquote(t.substring(2).trim()));
                continue;
            }
            int colon = t.indexOf(':');
            if (colon < 0) continue;
            String key = t.substring(0, colon).trim();
            String value = t.substring(colon + 1).trim();
            if (indent == 0) section = null;
            String full = indent > 0 && section != null ? section + "." + key : key;
            if (value.isEmpty()) {
                if (indent == 0) section = key;
                listKey = full;
                values.remove(full);
                continue;
            }
            listKey = null;
            if (value.startsWith("[") && value.endsWith("]")) {
                List<String> l = new ArrayList<>();
                for (String part : value.substring(1, value.length() - 1).split(",")) if (!part.isBlank()) l.add(unquote(part.trim()));
                values.put(full, l);
            } else {
                values.put(full, unquote(value));
            }
        }
    }

    /** Drops a # comment that is not inside quotes. */
    private static String stripComment(String s) {
        boolean dq = false, sq = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && !sq && (i == 0 || s.charAt(i - 1) != '\\')) dq = !dq;
            else if (c == '\'' && !dq) sq = !sq;
            else if (c == '#' && !dq && !sq && (i == 0 || s.charAt(i - 1) == ' ')) return s.substring(0, i);
        }
        return s;
    }

    private static String unquote(String v) {
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            String in = v.substring(1, v.length() - 1);
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < in.length(); i++) {
                char c = in.charAt(i);
                if (c == '\\' && i + 1 < in.length()) {
                    char n = in.charAt(++i);
                    switch (n) {
                        case 'n' -> b.append('\n');
                        case 't' -> b.append('\t');
                        case 'u' -> {
                            if (i + 4 < in.length()) { b.append((char) Integer.parseInt(in.substring(i + 1, i + 5), 16)); i += 4; }
                        }
                        default -> b.append(n);
                    }
                } else b.append(c);
            }
            return b.toString();
        }
        if (v.length() >= 2 && v.startsWith("'") && v.endsWith("'")) return v.substring(1, v.length() - 1).replace("''", "'");
        return v;
    }

    public String string(String key, String def) {
        Object v = values.get(key);
        return v instanceof String s ? s : def;
    }

    public int integer(String key, int def) {
        try { return Integer.parseInt(string(key, String.valueOf(def)).trim()); }
        catch (NumberFormatException e) { return def; }
    }

    public boolean bool(String key, boolean def) {
        String s = string(key, String.valueOf(def)).trim().toLowerCase();
        return s.equals("true") || s.equals("yes") || s.equals("on") || (!s.equals("false") && !s.equals("no") && !s.equals("off") && def);
    }

    public List<String> list(String key) {
        Object v = values.get(key);
        if (v instanceof List<?> l) return l.stream().map(String::valueOf).toList();
        if (v instanceof String s && !s.isBlank()) return List.of(s.split("\s*,\s*"));
        return List.of();
    }

    /** A message with &-colour codes turned into §. */
    public String message(String key, String def) {
        return colors(string("messages." + key, def));
    }

    static String colors(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&' && i + 1 < s.length() && "0123456789abcdefklmnorABCDEFKLMNOR".indexOf(s.charAt(i + 1)) >= 0) b.append('§');
            else b.append(c);
        }
        return b.toString();
    }
}
