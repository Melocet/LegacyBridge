package com.melocet.legacybridge;

import java.util.Map;

/**
 * Sound names: 1.7.2 -> 1.6.4 (spec/172-to-164.md 4.3) -> 1.5.2 (spec/164-to-152.md 3.15).
 * Most names are the same in all three; 1.7-only and 1.6-only sounds are dropped.
 */
final class Sounds {

    private Sounds() {}

    private static final Map<String, String> RENAMED = Map.ofEntries(
            // 1.7 -> 1.6.4
            Map.entry("game.neutral.hurt.fall.big", "damage.fallbig"),
            Map.entry("game.neutral.hurt.fall.small", "damage.fallsmall"),
            Map.entry("game.neutral.hurt", "damage.hit"),
            Map.entry("game.neutral.swim.splash", "liquid.splash"),
            Map.entry("game.neutral.swim", "liquid.swim"),
            Map.entry("game.player.hurt.fall.big", "damage.fallbig"),
            Map.entry("game.player.hurt.fall.small", "damage.fallsmall"),
            Map.entry("game.player.hurt", "damage.hit"),
            Map.entry("game.player.swim.splash", "liquid.splash"),
            Map.entry("game.player.swim", "liquid.swim"),
            Map.entry("game.player.die", "damage.hit"),
            Map.entry("game.hostile.hurt.fall.big", "damage.fallbig"),
            Map.entry("game.hostile.hurt.fall.small", "damage.fallsmall"),
            Map.entry("game.hostile.hurt", "damage.hit"),
            Map.entry("game.hostile.swim.splash", "liquid.splash"),
            Map.entry("game.hostile.swim", "liquid.swim"),
            Map.entry("game.hostile.die", "damage.hit"),
            Map.entry("game.neutral.die", "damage.hit"),
            Map.entry("creeper.primed", "random.fuse"),
            Map.entry("game.tnt.primed", "random.fuse"),
            Map.entry("dig.glass", "random.glass"),
            Map.entry("game.potion.smash", "random.glass"),
            // 1.6.4 -> 1.5.2
            Map.entry("mob.ghast.affectionate_scream", "mob.ghast.affectionate scream"),
            Map.entry("random.wood_click", "random.wood click"),
            Map.entry("mob.villager.idle", "mob.villager.default"),
            Map.entry("mob.villager.hit", "mob.villager.defaulthurt"),
            Map.entry("mob.villager.death", "mob.villager.defaultdeath"));

    private static final java.util.Set<String> LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The 1.5.2 name, or null when 1.5.2 has no such sound. Each new name is logged once, to see what servers send. */
    static String toLegacy(String name) { return toLegacy(name, false); }

    /** six: the client is 1.6, which uses the 1.6.4 names (no 1.5 renames, horse sounds exist). */
    static String toLegacy(String name, boolean six) {
        String n0 = name.startsWith("minecraft:") ? name.substring(10) : name;
        String r = six ? map16(n0) : map(n0);
        if (r == null && LOGGED.size() < 500 && LOGGED.add(name)) LegacyBridge.LOG.info("sound dropped (no 1.5.2 equivalent): " + name);
        return r;
    }

    private static String map16(String name) {
        String n = RENAMED.getOrDefault(name, name);
        if (n.startsWith("mob.ghast.affectionate") || n.startsWith("random.wood") || n.startsWith("mob.villager.default")) n = name;   // keep 1.6 spelling
        if (RENAMED.containsKey(name) && RENAMED.get(name).contains(" ")) n = name;
        if (n.startsWith("game.") || n.startsWith("music.") || n.startsWith("records.") || n.contains(":")) return null;
        return n.length() > 64 ? null : n;
    }

    private static String map(String name) {
        String n = name;
        // twice: 1.7 -> 1.6 -> 1.5 (e.g. a 1.7 name that 1.6 renamed again)
        for (int i = 0; i < 2; i++) n = RENAMED.getOrDefault(n, n);
        if (n.startsWith("mob.horse.") || n.startsWith("mob.villager.haggle") || n.equals("mob.villager.yes")
                || n.equals("mob.villager.no") || n.startsWith("game.") || n.startsWith("music.") || n.startsWith("records.")
                || n.contains(":")) return null;
        return n.length() > 64 ? null : n;
    }
}
