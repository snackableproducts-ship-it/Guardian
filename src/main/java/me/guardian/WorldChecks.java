package me.guardian;

import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;

/** BlockReach, BlockWall (x-ray style breaking), Nuker, FastPlace, Scaffold. */
public class WorldChecks implements Listener {
    private final GuardPlugin plugin;
    private final ViolationManager V;

    public WorldChecks(GuardPlugin plugin) {
        this.plugin = plugin;
        this.V = plugin.violations();
    }

    private boolean skip(Player p) {
        GameMode gm = p.getGameMode();
        return Util.canBypass(p) || gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR;
    }

    private int countRecent(ArrayDeque<Long> q, long now) {
        q.addLast(now);
        while (!q.isEmpty() && now - q.peekFirst() > 1000) q.removeFirst();
        return q.size();
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (skip(p)) return;
        PlayerData d = plugin.data(p);
        long now = System.currentTimeMillis();
        Block b = e.getBlock();
        Location eye = p.getEyeLocation();
        Vector eyeV = eye.toVector();

        // "Instant" = this player breaks it in one tick with the tool in hand (leaves with a hoe, stone with
        // Efficiency V + Haste II, grass, flowers...). Holding click on those legitimately breaks up to ~20/s.
        boolean instant = b.getType().getHardness() <= 0.05f || instantFor(p, b);
        boolean bedrock = Util.isBedrock(p, d);

        // Nuker. Two signals, both ignore lag:
        //  1. too many NON-instant blocks per second (instant ones are normal when holding click)
        //  2. several blocks broken in the same tick (real nukers break many at once; players can't)
        if (V.enabled("nuker") && !plugin.isLagging()) {
            if (!instant) {
                int n = countRecent(d.breaks, now);
                int max = (int) plugin.cfg("checks.nuker.max-per-second", 15);
                if (n > max) {
                    if (V.flag(p, "nuker", 1.0, n + " hard blocks/s")) { e.setCancelled(true); return; }
                }
            }
            if (now - d.lastBreakTick < 45) d.sameTickBreaks++;
            else d.sameTickBreaks = 1;
            d.lastBreakTick = now;
            int perTick = (int) plugin.cfg("checks.nuker.max-per-tick", 4) + Math.min(3, p.getPing() / 150);
            if (d.sameTickBreaks > perTick) {
                if (V.flag(p, "nuker", d.sameTickBreaks / 3.0, d.sameTickBreaks + " blocks in one tick")) { e.setCancelled(true); return; }
            }
        }

        // Block reach (uses the player's real block_interaction_range attribute, 4.5 in survival)
        if (V.enabled("blockreach") && !bedrock) {
            BoundingBox box = BoundingBox.of(b);
            double dist = eyeV.distance(Util.closestPoint(eyeV, box));
            double max = Util.attr(p, "block_interaction_range", 4.5)
                    + plugin.cfg("checks.blockreach.leeway", 1.5) + Math.min(p.getPing(), 300) / 1000.0 * 3.0;
            if (dist > max) {
                if (V.flag(p, "blockreach", 1.0 + (dist - max), Util.f(dist) + " blocks (max " + Util.f(max) + ")")) { e.setCancelled(true); return; }
            }
        }

        // Breaking blocks that are completely hidden behind other blocks (x-ray style). Needs several
        // hidden breaks within 20s before it flags, so one odd angle never counts.
        if (V.enabled("blockwall") && !instant && !bedrock && !visible(p.getWorld(), eye, b)) {
            if (now - d.lastBlockwall > 20_000) d.blockwallBuffer = 0;
            d.lastBlockwall = now;
            d.blockwallBuffer += 1;
            if (d.blockwallBuffer >= plugin.cfg("checks.blockwall.buffer", 4)) {
                d.blockwallBuffer = 2;
                if (V.flag(p, "blockwall", 1.0, "broke hidden " + b.getType().name().toLowerCase())) e.setCancelled(true);
            }
        }
    }

    private static boolean instantFor(Player p, Block b) {
        try {
            return b.getBreakSpeed(p) >= 1.0f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Block counts as visible if the centre or any corner can be reached by a ray from the eye. */
    static boolean visible(World w, Location eye, Block b) {
        Vector eyeV = eye.toVector();
        double[] o = {0.05, 0.5, 0.95};
        for (double ox : o) {
            for (double oy : o) {
                for (double oz : o) {
                    if (ox == 0.5 && (oy != 0.5 || oz != 0.5)) continue; // centre + corners only
                    if (ox != 0.5 && (oy == 0.5 || oz == 0.5)) continue;
                    Vector pt = new Vector(b.getX() + ox, b.getY() + oy, b.getZ() + oz);
                    Vector dir = pt.clone().subtract(eyeV);
                    double len = dir.length();
                    if (len < 0.01) return true;
                    dir.normalize();
                    RayTraceResult r = w.rayTraceBlocks(eye, dir, len, FluidCollisionMode.NEVER, true);
                    if (r == null || r.getHitBlock() == null || r.getHitBlock().equals(b)) return true;
                    // a ray stopped by a block touching the target still counts (edges/corners)
                    Block hb = r.getHitBlock();
                    if (Math.abs(hb.getX() - b.getX()) + Math.abs(hb.getY() - b.getY()) + Math.abs(hb.getZ() - b.getZ()) <= 1
                            && r.getHitPosition().distance(pt) < 0.75) return true;
                }
            }
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (skip(p)) return;
        PlayerData d = plugin.data(p);
        long now = System.currentTimeMillis();

        // FastPlace (holding right-click places ~5/s; fast bridging and lag bursts can reach ~12)
        if (V.enabled("fastplace")) {
            int n = countRecent(d.places, now);
            int max = (int) plugin.cfg("checks.fastplace.max-per-second", 16);
            if (n > max) {
                if (V.flag(p, "fastplace", (double) n / max, n + " blocks/s")) { e.setCancelled(true); return; }
            }
        }

        // Scaffold: placing against a block face the player can't possibly be aiming at.
        // Lenient on purpose: the aim ray only has to pass near the block (lag, fast turning, bridging),
        // the last few rotations are tried too, and Bedrock (touch placing) is skipped.
        if (V.enabled("scaffold") && !plugin.isLagging() && !Util.isBedrock(p, d)) {
            Block against = e.getBlockAgainst();
            if (against.getType().isSolid() && !against.isLiquid() && e.getBlockReplacedState().getType().isAir()) {
                Location eye = p.getEyeLocation();
                boolean ok = aimsNear(eye, against);
                if (!ok) {
                    for (float[] look : d.looks) {
                        Location tmp = eye.clone();
                        tmp.setYaw(look[0]);
                        tmp.setPitch(look[1]);
                        if (aimsNear(tmp, against)) { ok = true; break; }
                    }
                }
                if (ok) {
                    d.scaffoldBuffer = Math.max(0, d.scaffoldBuffer - 1.0);
                } else {
                    d.scaffoldBuffer += 1;
                    if (d.scaffoldBuffer >= plugin.cfg("checks.scaffold.buffer", 6)) {
                        d.scaffoldBuffer = 3;
                        if (V.flag(p, "scaffold", 1.0, "placed against a block it wasn't aiming at")) e.setCancelled(true);
                    }
                }
            }
        }
    }

    /** True if the look ray passes through the block grown by a margin (no world ray: nothing can "block" it). */
    private boolean aimsNear(Location eye, Block against) {
        double m = plugin.cfg("checks.scaffold.margin", 0.6);
        BoundingBox box = BoundingBox.of(against).expand(m);
        if (box.contains(eye.toVector())) return true;
        return box.rayTrace(eye.toVector(), eye.getDirection(), 7.0) != null;
    }
}
