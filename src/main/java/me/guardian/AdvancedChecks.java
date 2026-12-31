package me.guardian;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.entity.Boat;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Detections for common hacked-client modules that the server can actually see:
 * AutoTotem, AirPlace, GhostHand (containers through walls), AutoFish, CrystalAura, InventoryMove (GUI move /
 * auto armor), Spam, Criticals, Velocity (anti-knockback), NoSlow, Sprint (omni / hunger), ElytraFly, BoatFly,
 * FastClimb, ReverseStep and ClickTP / Blink.
 * Every check is lenient by design and goes through the confidence engine, so single odd events never count.
 */
public class AdvancedChecks implements Listener {

    /** Extra per-player state for these checks. */
    private static final class S {
        long lastPop, lastBite, lastRocket, lastClimbFlag, lastHurt;
        int spoofTicks;
        int fastReels, fastCrystals, totalCrystals, sprintBack, noSlow, climb, boatRise;
        double airPeak, airDrop, groundY = Double.NaN;
        boolean prevGround;
        // velocity (anti-knockback)
        long kbTime; double kbH, kbMoved; boolean kbPending; Location kbStart;
        // elytra
        long glideStart; double glideStartE, glideStartV, glideStartY; double glideSpeedSum; int glideSamples;
        final ArrayDeque<double[]> recentMoves = new ArrayDeque<>(); // {time, h, onGround}
        final ArrayDeque<Long> chats = new ArrayDeque<>();
        String lastChat = ""; int sameChat;
        double ghostBuffer; long lastGhost;
    }

    private final GuardPlugin plugin;
    private final ViolationManager V;
    private final Map<UUID, S> state = new ConcurrentHashMap<>();

    public AdvancedChecks(GuardPlugin plugin) {
        this.plugin = plugin;
        this.V = plugin.violations();
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 5L);
    }

    private S s(Player p) {
        return state.computeIfAbsent(p.getUniqueId(), k -> new S());
    }

    private double cfg(String path, double def) {
        return plugin.cfg(path, def);
    }

    private boolean skip(Player p) {
        GameMode gm = p.getGameMode();
        return Util.canBypass(p) || gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR;
    }

    /** Movement exemption shared by the movement-style checks here. */
    private boolean moveExempt(Player p, PlayerData d, long now) {
        if (skip(p) || p.getAllowFlight() || p.isFlying() || p.isInsideVehicle() || p.isDead() || p.isSleeping()) return true;
        if (Util.isBedrock(p, d) || d.launched || plugin.isLagging()) return true;
        long pingGrace = Math.min(2000, Math.max(0, p.getPing()) * 3L);
        return now - d.lastVelocity < 3500 + pingGrace || now - d.lastTeleport < 3000 + pingGrace
                || now - d.joinTime < 6000 || now - d.lastLanding < 1500;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        state.remove(e.getPlayer().getUniqueId());
    }

    // ================================================================== AutoTotem

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPop(EntityResurrectEvent e) {
        if (e.getEntity() instanceof Player p) s(p).lastPop = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        totemMoved(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInvClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        totemMoved(p);
        inventoryMove(p);
    }

    private void totemMoved(Player p) {
        if (!V.enabled("autototem") || skip(p)) return;
        S st = s(p);
        long now = System.currentTimeMillis();
        if (st.lastPop == 0 || now - st.lastPop > 3000) return;
        long clickTime = now;
        long pop = st.lastPop;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline() || p.getInventory().getItemInOffHand().getType() != Material.TOTEM_OF_UNDYING) return;
            st.lastPop = 0;
            // the server sees the pop, the client learns ~ping later and its click arrives ~ping after that
            long reaction = clickTime - pop - Math.min(p.getPing(), 500);
            long min = (long) cfg("checks.autototem.min-reaction-ms", 90);
            if (reaction < min) V.flag(p, "autototem", 1.0, "re-totemed " + Math.max(0, reaction) + "ms after pop");
        });
    }

    // ================================================================== InventoryMove (GUI move / auto armor while running)

    private void inventoryMove(Player p) {
        if (!V.enabled("inventorymove")) return;
        PlayerData d = plugin.data(p);
        long now = System.currentTimeMillis();
        if (moveExempt(p, d, now) || p.isGliding() || p.isSwimming() || Util.nearIce(p.getLocation())) return;
        S st = s(p);
        // all moves in the last ~200ms were fast ground movement: you can't run with a GUI open
        int fast = 0, total = 0;
        for (double[] m : st.recentMoves) {
            if (now - m[0] > 200) continue;
            total++;
            if (m[1] > 0.2 && m[2] > 0) fast++;
        }
        if (total >= 3 && fast == total) V.flag(p, "inventorymove", 1.0, "clicked inventory while running");
    }

    // ================================================================== AirPlace + GhostHand

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (skip(p) || !V.enabled("airplace") || Util.isBedrock(p, plugin.data(p))) return;
        Block against = e.getBlockAgainst();
        Block placed = e.getBlockPlaced();
        if (!against.getType().isAir()) return;
        // no solid/liquid neighbour at all = placed in thin air
        for (BlockFace f : new BlockFace[]{BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST}) {
            Material m = placed.getRelative(f).getType();
            if (!m.isAir()) return;
        }
        if (V.flag(p, "airplace", 1.0, "placed " + placed.getType().name().toLowerCase() + " against air")) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        S st = s(p);
        long now = System.currentTimeMillis();
        if (e.getItem() != null && e.getItem().getType() == Material.FIREWORK_ROCKET) st.lastRocket = now;
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        if (!V.enabled("ghosthand") || skip(p) || Util.isBedrock(p, plugin.data(p))) return;
        Block b = e.getClickedBlock();
        if (!(b.getState() instanceof Container)) return;
        if (WorldChecks.visible(p.getWorld(), p.getEyeLocation(), b)) {
            st.ghostBuffer = Math.max(0, st.ghostBuffer - 1);
            return;
        }
        st.lastGhost = now;
        if (V.flag(p, "ghosthand", 1.0, "opened " + b.getType().name().toLowerCase() + " through a wall")) e.setCancelled(true);
    }

    // ================================================================== AutoFish

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent e) {
        Player p = e.getPlayer();
        if (!V.enabled("autofish") || skip(p)) return;
        S st = s(p);
        long now = System.currentTimeMillis();
        if (e.getState() == PlayerFishEvent.State.BITE) {
            st.lastBite = now;
        } else if (e.getState() == PlayerFishEvent.State.CAUGHT_FISH && st.lastBite > 0) {
            long reaction = now - st.lastBite - Math.min(p.getPing(), 500);
            st.lastBite = 0;
            if (reaction < cfg("checks.autofish.min-reaction-ms", 120)) st.fastReels++;
            else st.fastReels = 0;
            if (st.fastReels >= 5) {
                V.flag(p, "autofish", 1.0, st.fastReels + " inhumanly fast catches in a row");
                st.fastReels = 3;
            }
        }
    }

    // ================================================================== CrystalAura + Criticals

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || skip(p)) return;
        S st = s(p);
        Entity victim = e.getEntity();

        if (victim instanceof EnderCrystal crystal && V.enabled("crystalaura")) {
            // time the crystal existed on the server, minus the round trip a real player needs to see it
            long lived = crystal.getTicksLived() * 50L - Math.min(p.getPing(), 500);
            st.totalCrystals++;
            if (lived < cfg("checks.crystalaura.min-ms", 40)) st.fastCrystals++;
            if (st.totalCrystals >= 10) {
                if (st.fastCrystals >= 8) V.flag(p, "crystalaura", 1.0, st.fastCrystals + "/10 crystals broken the instant they spawned");
                st.totalCrystals = 0;
                st.fastCrystals = 0;
            }
            return;
        }

        if (V.enabled("criticals") && e.isCritical() && !p.isInsideVehicle()) {
            PlayerData d = plugin.data(p);
            Location l = p.getLocation();
            boolean inLiquid = l.getBlock().isLiquid();
            boolean climbing = Tag.CLIMBABLE.isTagged(l.getBlock().getType());
            // a real crit needs a real fall: jumped up or dropped down. Packet-crits only "hop" a few pixels.
            if (!inLiquid && !climbing && !Util.isBedrock(p, d) && st.airPeak < 0.2 && st.airDrop < 0.2
                    && Util.nearGround(l) && System.currentTimeMillis() - d.lastVelocity > 1500) {
                V.flag(p, "criticals", 1.0, "crit with no real jump (peak " + Util.f(st.airPeak) + ")");
            }
        }
    }

    // ================================================================== Velocity (anti-knockback)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHurt(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        S st = s(p);
        st.lastHurt = System.currentTimeMillis();
        // Paper doesn't always fire PlayerVelocityEvent for melee knockback, so start the check from the hit.
        if (!V.enabled("velocity") || skip(p) || p.isBlocking() || st.kbPending) return;
        if (e.getCause() != org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK
                && e.getCause() != org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE) return;
        double resist = Math.min(1.0, Util.attr(p, "knockback_resistance", 0.0));
        double h = 0.4 * (1.0 - resist);
        if (h < 0.3) return;
        Bukkit.getScheduler().runTask(plugin, () -> {   // after vanilla applied the knockback this tick
            if (!p.isOnline()) return;
            st.kbTime = System.currentTimeMillis();
            st.kbH = h;
            st.kbMoved = 0;
            st.kbPending = true;
            st.kbStart = p.getLocation().clone();
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVelocity(PlayerVelocityEvent e) {
        Player p = e.getPlayer();
        if (!V.enabled("velocity") || skip(p)) return;
        // only knockback from actually being hit (not pushes, plugin velocity, explosions far away...)
        if (System.currentTimeMillis() - s(p).lastHurt > 250) return;
        Vector v = e.getVelocity();
        double h = Math.hypot(v.getX(), v.getZ());
        if (h < 0.3) return;
        S st = s(p);
        st.kbTime = System.currentTimeMillis();
        st.kbH = h;
        st.kbMoved = 0;
        st.kbPending = true;
        st.kbStart = p.getLocation().clone();
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            S st = state.get(p.getUniqueId());
            if (st == null || !st.kbPending) continue;
            long end = st.kbTime + Math.min(p.getPing(), 600) + 600;
            if (now < end) continue;
            st.kbPending = false;
            if (skip(p) || p.isInsideVehicle() || p.isFlying() || p.isGliding() || plugin.isLagging()) continue;
            Location l = p.getLocation();
            if (st.kbStart == null || l.getWorld() != st.kbStart.getWorld()) continue;
            if (plugin.data(p).lastTeleport > st.kbTime) continue;
            if (l.getBlock().isLiquid() || l.getBlock().getType() == Material.COBWEB || Util.isBedrock(p, plugin.data(p))) continue;
            double moved = Math.hypot(l.getX() - st.kbStart.getX(), l.getZ() - st.kbStart.getZ());
            // blocked by a wall right next to them? then not moving is legit
            if (blockedAround(l)) continue;
            if (moved < st.kbH * cfg("checks.velocity.min-ratio", 0.35)) {
                V.flag(p, "velocity", moved < 0.02 ? 1.5 : 1.0, "took knockback " + Util.f(st.kbH) + " but moved " + Util.f(moved));
            }
        }
    }

    private static boolean blockedAround(Location l) {
        for (int[] o : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            Block b = l.getWorld().getBlockAt(l.getBlockX() + o[0], l.getBlockY(), l.getBlockZ() + o[1]);
            Block up = b.getRelative(BlockFace.UP);
            if (b.getType().isSolid() || up.getType().isSolid()) return true;
        }
        return false;
    }

    // ================================================================== movement-based: NoSlow, Sprint, FastClimb, ReverseStep, ElytraFly, ClickTP

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Location from = e.getFrom(), to = e.getTo();
        if (to == null || from.getWorld() != to.getWorld()) return;
        PlayerData d = plugin.data(p);
        S st = s(p);
        long now = System.currentTimeMillis();
        double dx = to.getX() - from.getX(), dy = to.getY() - from.getY(), dz = to.getZ() - from.getZ();
        double h = Math.hypot(dx, dz);
        boolean ground = Util.nearGround(to) && p.isOnGround();

        st.recentMoves.addLast(new double[]{now, h, ground ? 1 : 0});
        while (st.recentMoves.size() > 12) st.recentMoves.removeFirst();

        // air peak / drop since last ground (for Criticals)
        if (ground || Double.isNaN(st.groundY)) {
            st.groundY = to.getY();
            st.airPeak = 0;
            st.airDrop = 0;
        } else {
            st.airPeak = Math.max(st.airPeak, to.getY() - st.groundY);
            st.airDrop = Math.max(st.airDrop, st.groundY - to.getY());
        }

        if (st.kbPending) st.kbMoved += h;

        boolean exempt = moveExempt(p, d, now);
        if (dy < -0.5 && plugin.getConfig().getBoolean("logging.raw-flags", false)) {
            plugin.activity().add(p, ActivityLog.Kind.DEBUG, "trace drop dy=" + Util.f(dy) + " prevGround=" + st.prevGround
                    + " ground=" + ground + " exempt=" + exempt + " groundTicks=" + d.groundTicks);
        }

        // ---------- ClickTP / Blink: one move covering a huge distance
        if (V.enabled("clicktp") && !exempt && !p.isGliding() && !p.isRiptiding()) {
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double max = cfg("checks.clicktp.max-blocks", 10);
            if (dist > max && dy > -max) { // long falls are fine
                if (V.flag(p, "clicktp", 2.0, Util.f(dist) + " blocks in one move")) {
                    d.lastSetback = now;
                    e.setTo(from);
                    return;
                }
            }
        }

        // ---------- ElytraFly
        if (V.enabled("elytrafly")) elytra(p, d, st, to, dx, dy, dz, now);

        if (exempt || p.isGliding() || p.isSwimming() || p.isRiptiding()) {
            st.noSlow = 0;
            st.sprintBack = 0;
            st.climb = 0;
            st.prevGround = ground;
            return;
        }

        PotionEffect speed = Util.effect(p, "speed");
        double speedMul = speed == null ? 1.0 : 1.0 + 0.2 * (speed.getAmplifier() + 1);

        // ---------- GroundSpoof (Meteor AntiHunger & friends): standing/walking flat on a solid block
        // while the client keeps saying it is NOT on the ground. Vanilla always reports ground there.
        if (V.enabled("groundspoof") && !p.isOnGround() && Math.abs(dy) < 1e-6 && Util.solidJustBelow(to)
                && !Util.specialAt(to) && !to.getBlock().isLiquid()) {
            st.spoofTicks++;
            if (st.spoofTicks >= 15) {
                st.spoofTicks = 8;
                V.flag(p, "groundspoof", 1.5, "client claims to be in the air while standing on a block");
            }
        } else if (p.isOnGround() || Math.abs(dy) > 1e-6) {
            st.spoofTicks = Math.max(0, st.spoofTicks - 2);
        }

        // ---------- NoSlow: full speed while eating / drinking / blocking / drawing a bow
        if (V.enabled("noslow") && ground && d.groundTicks >= 3 && p.isHandRaised() && !Util.nearIce(to)) {
            if (h > cfg("checks.noslow.max-speed", 0.14) * speedMul) st.noSlow++;
            else st.noSlow = Math.max(0, st.noSlow - 1);
            if (st.noSlow >= 8) {
                st.noSlow = 4;
                V.flag(p, "noslow", h / (cfg("checks.noslow.max-speed", 0.14) * speedMul), "moving " + Util.f(h) + " b/t while using an item");
            }
        } else st.noSlow = Math.max(0, st.noSlow - 1);

        // ---------- Sprint: sprinting backwards/sideways (omni-sprint) or while starving
        if (V.enabled("sprint") && ground && d.groundTicks >= 3 && p.isSprinting() && h > 0.2 && !Util.nearIce(to)) {
            boolean hungry = p.getFoodLevel() <= 6;
            Vector look = to.getDirection().setY(0);
            Vector move = new Vector(dx, 0, dz);
            double angle = look.lengthSquared() < 1e-6 ? 0 : Math.toDegrees(look.angle(move));
            if (hungry || angle > 100) st.sprintBack++;
            else st.sprintBack = Math.max(0, st.sprintBack - 2);
            if (st.sprintBack >= 10) {
                st.sprintBack = 5;
                V.flag(p, "sprint", 1.0, hungry ? "sprinting with " + p.getFoodLevel() + " food" : "sprinting " + (int) angle + "° from where they look");
            }
        } else st.sprintBack = Math.max(0, st.sprintBack - 1);

        // ---------- FastClimb: climbing ladders/vines faster than 0.2 blocks/tick
        Material at = to.getBlock().getType();
        if (V.enabled("fastclimb") && Tag.CLIMBABLE.isTagged(at) && at != Material.SCAFFOLDING
                && !st.prevGround && d.airTicks > 3 && Util.effect(p, "levitation") == null) {
            if (dy > cfg("checks.fastclimb.max-dy", 0.26)) st.climb++;
            else st.climb = Math.max(0, st.climb - 1);
            if (st.climb >= 4) {
                st.climb = 2;
                if (V.flag(p, "fastclimb", 1.0, "climbing " + Util.f(dy) + " b/t")) { d.lastSetback = now; e.setTo(from); }
            }
        } else st.climb = 0;

        // ---------- ReverseStep: snapping down the instant you walk off an edge
        if (V.enabled("reversestep") && st.prevGround && dy < -cfg("checks.reversestep.max-drop", 0.9)
                && !to.getBlock().isLiquid() && Util.effect(p, "levitation") == null) {
            V.flag(p, "reversestep", 1.0, "dropped " + Util.f(-dy) + " blocks in one tick");
        }

        st.prevGround = ground;
    }

    private void elytra(Player p, PlayerData d, S st, Location to, double dx, double dy, double dz, long now) {
        if (!p.isGliding() || skip(p) || Util.isBedrock(p, d) || plugin.isLagging()) {
            st.glideStart = 0;
            return;
        }
        double v = Math.sqrt(dx * dx + dy * dy + dz * dz);
        boolean boosted = now - st.lastRocket < 2500 || now - d.lastVelocity < 3000 || p.isRiptiding()
                || now - d.lastTeleport < 3000;
        if (boosted || st.glideStart == 0) {
            st.glideStart = now;
            st.glideStartE = 0.5 * v * v + 0.08 * to.getY();
            st.glideStartV = v;
            st.glideStartY = to.getY();
            st.glideSpeedSum = 0;
            st.glideSamples = 0;
            return;
        }
        st.glideSpeedSum += v;
        st.glideSamples++;
        if (now - st.glideStart < 3000) return;
        double e = 0.5 * v * v + 0.08 * to.getY();
        double avg = st.glideSpeedSum / Math.max(1, st.glideSamples);
        double gain = e - st.glideStartE;
        double climb = to.getY() - st.glideStartY;
        String why = null;
        if (gain > cfg("checks.elytrafly.max-energy-gain", 0.5)) why = "gained energy without rockets (+" + Util.f(gain) + ")";
        else if (avg < 0.08 && Math.abs(climb) < 1.0) why = "hovering with elytra";
        else if (Math.abs(climb) < 0.8 && avg > 0.6 && v >= st.glideStartV * 0.98) why = "level flight without losing speed";
        if (why != null) V.flag(p, "elytrafly", 1.0, why);
        // start next window
        st.glideStart = now;
        st.glideStartE = e;
        st.glideStartV = v;
        st.glideStartY = to.getY();
        st.glideSpeedSum = 0;
        st.glideSamples = 0;
    }

    // ================================================================== BoatFly

    private final Map<UUID, Integer> boatRise = new HashMap<>();

    @EventHandler(priority = EventPriority.MONITOR)
    public void onVehicleMove(VehicleMoveEvent e) {
        if (!(e.getVehicle() instanceof Boat boat) || !V.enabled("boatfly")) return;
        Player p = null;
        for (Entity pass : boat.getPassengers()) if (pass instanceof Player pl) { p = pl; break; }
        if (p == null || skip(p)) return;
        Location to = e.getTo();
        double dy = to.getY() - e.getFrom().getY();
        Block in = to.getBlock();
        boolean water = in.isLiquid() || in.getRelative(BlockFace.DOWN).isLiquid()
                || in.getType() == Material.BUBBLE_COLUMN || in.getRelative(BlockFace.DOWN).getType() == Material.BUBBLE_COLUMN;
        boolean supported = Util.nearGround(to);
        int n = boatRise.getOrDefault(boat.getUniqueId(), 0);
        if (!water && !supported && dy >= -0.01) n++;
        else n = Math.max(0, n - 2);
        boatRise.put(boat.getUniqueId(), n);
        if (n >= 10) {
            boatRise.put(boat.getUniqueId(), 5);
            if (V.flag(p, "boatfly", 1.0, "boat flying " + Util.f(dy) + " b/t")) {
                Location back = e.getFrom();
                Bukkit.getScheduler().runTask(plugin, () -> { boat.eject(); boat.teleport(back); });
            }
        }
        if (boatRise.size() > 500) boatRise.clear();
    }

    // ================================================================== Spam

    @EventHandler(priority = EventPriority.LOW)
    public void onChat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        if (!V.enabled("spam") || p.hasPermission("guardian.bypass")) return;
        S st = s(p);
        long now = System.currentTimeMillis();
        String msg = PlainTextComponentSerializer.plainText().serialize(e.message()).trim().toLowerCase();
        String why = null;
        synchronized (st) {
            st.chats.addLast(now);
            while (!st.chats.isEmpty() && now - st.chats.peekFirst() > 4000) st.chats.removeFirst();
            if (msg.equals(st.lastChat)) st.sameChat++;
            else { st.sameChat = 0; st.lastChat = msg; }
            if (st.chats.size() > cfg("checks.spam.max-per-4s", 6)) why = st.chats.size() + " messages in 4s";
            else if (st.sameChat >= 3) why = "same message " + (st.sameChat + 1) + " times";
        }
        if (why != null) {
            e.setCancelled(true);
            final String reason = why;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!p.isOnline()) return;
                p.sendMessage(net.kyori.adventure.text.Component.text("Slow down! You're sending messages too fast.",
                        net.kyori.adventure.text.format.NamedTextColor.RED));
                V.flag(p, "spam", 1.0, reason);
            });
        }
    }
}
