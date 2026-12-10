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

    /** 1.5.2's EntityBoat numbers: top speed, speed multiplier range, rider push, drag. */
    private static final double MAX = 0.35, MULT_MIN = 0.07, MULT_MAX = 0.35, PUSH = 0.02, DRAG = 0.99;

    /** Players who came in through the bridge. */
    final Set<UUID> old = ConcurrentHashMap.newKeySet();
    private final Map<UUID, double[]> speed = new ConcurrentHashMap<>();   // motion x, motion z, speed multiplier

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

    /** One tick of 1.5.2's boat, as the old client runs it for its own boat, so both stay together. */
    @SuppressWarnings("removal")   // RETAIN_PASSENGERS: still what keeps the rider in the boat on 26.4
    private void drive(Player p, Boat boat) {
        double[] v = speed.computeIfAbsent(p.getUniqueId(), k -> new double[]{0, 0, MULT_MIN});
        Input in = p.getCurrentInput();
        double f = ((in.isForward() ? 1 : 0) - (in.isBackward() ? 1 : 0)) * 0.98, s = ((in.isLeft() ? 1 : 0) - (in.isRight() ? 1 : 0)) * 0.98;
        double before = Math.hypot(v[0], v[1]);
        double len2 = f * f + s * s;
        if (len2 >= 1.0E-4) {   // the rider's own push (moveFlying), times the boat's speed multiplier
            double k = PUSH / Math.max(1, Math.sqrt(len2));
            double yaw = Math.toRadians(p.getLocation().getYaw()), sin = Math.sin(yaw), cos = Math.cos(yaw);
            double mx = (s * k) * cos - (f * k) * sin, mz = (f * k) * cos + (s * k) * sin;
            v[0] += mx * v[2];
            v[1] += mz * v[2];
        }
        double now = Math.hypot(v[0], v[1]);
        if (now > MAX) { v[0] *= MAX / now; v[1] *= MAX / now; now = MAX; }
        if (now > before && v[2] < MULT_MAX) v[2] = Math.min(MULT_MAX, v[2] + (MULT_MAX - v[2]) / 35);
        else v[2] = Math.max(MULT_MIN, v[2] - (v[2] - MULT_MIN) / 35);

        Location at = boat.getLocation();
        boolean water = isWater(at.getBlock()) || isWater(at.clone().subtract(0, 0.5, 0).getBlock());
        if (!water) { v[0] *= 0.5; v[1] *= 0.5; }   // on the ground
        if (Math.hypot(v[0], v[1]) >= 0.001) {
            Location to = at.clone().add(v[0], 0, v[1]);
            Block here = to.getBlock(), below = to.clone().subtract(0, 1, 0).getBlock();
            boolean blocked = solid(here) || solid(here.getRelative(0, 1, 0));
            boolean drop = !solid(below) && !isWater(below) && !isWater(here);      // don't float off ledges
            if (blocked || drop) { v[0] = v[1] = 0; }
            else {
                to.setYaw((float) Math.toDegrees(Math.atan2(-v[0], v[1])));
                to.setPitch(0);
                boat.teleport(to, TeleportFlag.EntityState.RETAIN_PASSENGERS);
            }
        }
        v[0] *= DRAG;
        v[1] *= DRAG;
    }

    private static boolean isWater(Block b) {
        return b.getType() == Material.WATER || b.getType() == Material.BUBBLE_COLUMN;
    }

    private static boolean solid(Block b) {
        return b.getType().isSolid();
    }
}
