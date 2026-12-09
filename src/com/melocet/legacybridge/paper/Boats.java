package com.melocet.legacybridge.paper;

import io.papermc.paper.entity.TeleportFlag;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Since 1.9 the rider's own game moves a boat and tells the server where it went. Old clients
 * can't: they only send their keys, which arrive as the player's input. So for old players the
 * server drives the boat, roughly like 1.5.2 did: the keys push it the way the player looks.
 */
final class Boats {

    private static final double PUSH = 0.03, MAX_WATER = 0.35, MAX_LAND = 0.06, DRAG = 0.9;

    /** Players who came in through the bridge. */
    final Set<UUID> old = ConcurrentHashMap.newKeySet();
    private final Map<UUID, double[]> speed = new ConcurrentHashMap<>();

    void tick(Iterable<? extends Player> players) {
        for (Player p : players) {
            if (!old.contains(p.getUniqueId())) continue;
            Entity v = p.getVehicle();
            if (!(v instanceof Boat boat) || boat.getPassengers().isEmpty() || boat.getPassengers().getFirst() != p) {
                speed.remove(p.getUniqueId());
                continue;
            }
            drive(p, boat);
        }
    }

    void forget(UUID id) {
        old.remove(id);
        speed.remove(id);
    }

    @SuppressWarnings("removal")   // RETAIN_PASSENGERS: still what keeps the rider in the boat on 26.4
    private void drive(Player p, Boat boat) {
        double[] v = speed.computeIfAbsent(p.getUniqueId(), k -> new double[2]);
        Input in = p.getCurrentInput();
        double f = (in.isForward() ? 1 : 0) - (in.isBackward() ? 1 : 0), s = (in.isLeft() ? 1 : 0) - (in.isRight() ? 1 : 0);
        double yaw = Math.toRadians(p.getLocation().getYaw());
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);         // forward
        if (f != 0 || s != 0) {
            v[0] += (fx * f + fz * s) * PUSH;
            v[1] += (fz * f - fx * s) * PUSH;
        } else {
            v[0] *= DRAG;
            v[1] *= DRAG;
        }
        Location at = boat.getLocation();
        boolean water = isWater(at.getBlock()) || isWater(at.clone().subtract(0, 0.5, 0).getBlock());
        double max = water ? MAX_WATER : MAX_LAND, len = Math.hypot(v[0], v[1]);
        if (len > max) { v[0] *= max / len; v[1] *= max / len; len = max; }
        if (len < 0.003) { v[0] = v[1] = 0; return; }

        Location to = at.clone().add(v[0], 0, v[1]);
        Block here = to.getBlock(), below = to.clone().subtract(0, 1, 0).getBlock();
        boolean blocked = solid(here) || solid(here.getRelative(0, 1, 0));
        boolean drop = !solid(below) && !isWater(below) && !isWater(here);      // don't float off ledges
        if (blocked || drop) { v[0] = v[1] = 0; return; }
        to.setYaw((float) Math.toDegrees(Math.atan2(-v[0], v[1])));
        to.setPitch(0);
        boat.teleport(to, TeleportFlag.EntityState.RETAIN_PASSENGERS);
    }

    private static boolean isWater(Block b) {
        return b.getType() == Material.WATER || b.getType() == Material.BUBBLE_COLUMN;
    }

    private static boolean solid(Block b) {
        return b.getType().isSolid();
    }
}
