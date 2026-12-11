package com.melocet.legacybridge.paper;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The server's own collision boxes around each old player, read on the main thread every tick so the
 * bridge's threads can look them up. Old clients see many newer blocks as something else (an amethyst
 * cluster as a fern, a chain as iron bars), walk where the server has something solid, and get pulled
 * back; with the real boxes the bridge can tell the server where the player really stands.
 */
final class Shapes implements Runnable {

    private static final int RADIUS = 2;
    private static final double[][] NONE = new double[0][];

    private final Set<UUID> players;
    /** Player name (lower case) to block key to boxes relative to the block. */
    private final Map<String, Map<Long, double[][]>> byPlayer = new ConcurrentHashMap<>();

    Shapes(Set<UUID> players) {
        this.players = players;
    }

    static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (y & 0xFFF);
    }

    @Override
    public void run() {
        byPlayer.keySet().removeIf(n -> { Player p = Bukkit.getPlayerExact(n); return p == null || !players.contains(p.getUniqueId()); });
        for (UUID id : players) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            Location l = p.getLocation();
            World w = l.getWorld();
            int px = l.getBlockX(), py = l.getBlockY(), pz = l.getBlockZ();
            Map<Long, double[][]> m = new HashMap<>(160);
            for (int x = px - RADIUS; x <= px + RADIUS; x++)
                for (int z = pz - RADIUS; z <= pz + RADIUS; z++)
                    for (int y = py - 1; y <= py + 2; y++) {
                        if (y < w.getMinHeight() || y >= w.getMaxHeight()) continue;
                        Collection<BoundingBox> boxes = w.getBlockAt(x, y, z).getCollisionShape().getBoundingBoxes();
                        if (boxes.isEmpty()) { m.put(key(x, y, z), NONE); continue; }
                        double[][] out = new double[boxes.size()][];
                        int i = 0;
                        for (BoundingBox b : boxes) out[i++] = new double[]{b.getMinX(), b.getMinY(), b.getMinZ(), b.getMaxX(), b.getMaxY(), b.getMaxZ()};
                        m.put(key(x, y, z), out);
                    }
            byPlayer.put(p.getName().toLowerCase(java.util.Locale.ROOT), m);
        }
    }

    /** Boxes at a block relative to it (empty: nothing solid), or null when not known. */
    double[][] at(String player, int x, int y, int z) {
        Map<Long, double[][]> m = byPlayer.get(player.toLowerCase(java.util.Locale.ROOT));
        return m == null ? null : m.get(key(x, y, z));
    }
}
