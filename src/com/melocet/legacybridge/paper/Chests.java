package com.melocet.legacybridge.paper;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Chest;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * On 1.4-1.6 two chests side by side are always one double chest, and the old client draws them
 * that way. A modern server keeps them single when the second one is placed while sneaking or
 * facing another way, so the old player sees a double chest that opens as a single one. When an
 * old player places a chest next to a single chest of the same kind, join the two like 1.5.2 did.
 */
final class Chests implements Listener {

    private static final List<BlockFace> SIDES = List.of(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST);

    /** Players who came in through the bridge. */
    final Set<UUID> old = ConcurrentHashMap.newKeySet();

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (!old.contains(e.getPlayer().getUniqueId())) return;
        Block a = e.getBlockPlaced();
        if (!(a.getBlockData() instanceof Chest ca) || ca.getType() != Chest.Type.SINGLE) return;
        for (BlockFace d : SIDES) {
            Block b = a.getRelative(d);
            if (b.getType() != a.getType() || !(b.getBlockData() instanceof Chest cb) || cb.getType() != Chest.Type.SINGLE) continue;
            join(a, ca, b, cb, d);
            return;
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        old.remove(e.getPlayer().getUniqueId());
    }

    /** Joins chest a with chest b, which is on side d of it. Both face the same way, across d. */
    private static void join(Block a, Chest ca, Block b, Chest cb, BlockFace d) {
        BlockFace f = perpendicular(cb.getFacing(), d) ? cb.getFacing() : perpendicular(ca.getFacing(), d) ? ca.getFacing() : clockwise(d);
        // a chest's LEFT half has its partner on its clockwise side
        boolean partnerClockwise = clockwise(f) == d;
        ca.setFacing(f);
        cb.setFacing(f);
        ca.setType(partnerClockwise ? Chest.Type.LEFT : Chest.Type.RIGHT);
        cb.setType(partnerClockwise ? Chest.Type.RIGHT : Chest.Type.LEFT);
        b.setBlockData(cb, false);
        a.setBlockData(ca, false);
    }

    private static boolean perpendicular(BlockFace f, BlockFace d) {
        return f != d && f != d.getOppositeFace() && SIDES.contains(f);
    }

    private static BlockFace clockwise(BlockFace f) {
        return switch (f) {
            case NORTH -> BlockFace.EAST;
            case EAST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.WEST;
            default -> BlockFace.NORTH;
        };
    }
}
