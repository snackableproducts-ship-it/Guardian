package me.guardian;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.entity.AbstractWindCharge;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Explosive;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.potion.PotionEffect;

/** Fly, Speed, NoFall, Jesus, Step, Phase, Timer. */
public class MovementChecks implements Listener {
    private final GuardPlugin plugin;
    private final ViolationManager V;

    public MovementChecks(GuardPlugin plugin) {
        this.plugin = plugin;
        this.V = plugin.violations();
        // Detects hovering players (no move events are fired for a player standing still in the air)
        Bukkit.getScheduler().runTaskTimer(plugin, this::hoverTick, 40L, 10L);
    }

    // ------------------------------------------------------------ state tracking

    private void touch(Player p) {
        PlayerData d = plugin.data(p);
        d.lastTeleport = System.currentTimeMillis();
        resetState(d);
    }

    private void resetState(PlayerData d) {
        d.airTicks = 0;
        d.gravityTicks = 0;
        d.speedBuffer = 0;
        d.flyBuffer = 0;
        d.timerBalance = 0;
        d.fakeGroundTicks = 0;
        d.waterWalkTicks = 0;
        d.hoverSamples = 0;
        d.lastDeltaY = 0;
        d.lastMoveTime = 0;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTeleport(PlayerTeleportEvent e) {
        PlayerData d = plugin.data(e.getPlayer());
        long now = System.currentTimeMillis();
        resetState(d);
        if (now - d.lastSetback < 300) return; // our own setback, don't grant an exemption window
        d.launched = false; // a teleport ends any launch; the teleport grace covers the landing
        d.lastTeleport = now;
        d.lastSafe = e.getTo() == null ? null : e.getTo().clone();
    }

    @EventHandler public void onRespawn(PlayerRespawnEvent e) { touch(e.getPlayer()); }
    @EventHandler public void onWorld(PlayerChangedWorldEvent e) { touch(e.getPlayer()); }
    @EventHandler public void onGm(PlayerGameModeChangeEvent e) { touch(e.getPlayer()); }
    @EventHandler public void onFlightToggle(PlayerToggleFlightEvent e) { touch(e.getPlayer()); }
    @EventHandler public void onVehicleExit(VehicleExitEvent e) {
        if (e.getExited() instanceof Player p) touch(p);
    }

    // ------------------------------------------------------------ knockback / launch exemptions

    /** Marks a player as launched: movement checks pause until they land again (capped). */
    private void knock(Player p) {
        PlayerData d = plugin.data(p);
        long now = System.currentTimeMillis();
        d.lastVelocity = now;
        if (!d.launched) {
            d.lastLaunchStart = now;
            d.lastLaunchY = p.getLocation().getY();
            plugin.activity().launch(p, "launched (knockback / explosion / wind charge / mace)");
        }
        d.launched = true;
        d.speedBuffer = 0;
        d.flyBuffer = 0;
        d.hoverSamples = 0;
        d.fakeGroundTicks = 0;
    }

    /** Every player close enough to an explosion / wind burst gets knocked. */
    private void knockNear(Location at, double radius) {
        if (at == null || at.getWorld() == null) return;
        double r2 = radius * radius;
        for (Player p : at.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(at) <= r2) knock(p);
        }
    }

    private double windRadius() {
        return plugin.cfg("exemptions.wind-charge-radius", 7.0);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onVelocity(PlayerVelocityEvent e) {
        if (e.getVelocity().length() < 0.15) return; // zero/tiny velocity (teleports, plugins) is not a launch
        knock(e.getPlayer());
    }

    /** Wind charges (player and breeze) bursting - this is what launches you when you wind-charge yourself. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onProjectileHit(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof AbstractWindCharge)) return;
        knockNear(e.getEntity().getLocation(), windRadius());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityExplode(EntityExplodeEvent e) {
        Entity src = e.getEntity();
        double radius;
        if (src instanceof AbstractWindCharge) radius = windRadius();
        else if (src instanceof Explosive ex) radius = Math.max(4.0, ex.getYield() * 2.5);
        else radius = plugin.cfg("exemptions.explosion-radius", 12.0);
        knockNear(e.getLocation(), radius);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBlockExplode(BlockExplodeEvent e) { // beds, respawn anchors
        knockNear(e.getBlock().getLocation().add(0.5, 0.5, 0.5), plugin.cfg("exemptions.explosion-radius", 12.0));
    }

    /** Pistons (and slime-block flying machines) push players around. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonOut(BlockPistonExtendEvent e) {
        knockNear(e.getBlock().getLocation().add(0.5, 0.5, 0.5), 3.5 + e.getBlocks().size());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonIn(BlockPistonRetractEvent e) {
        knockNear(e.getBlock().getLocation().add(0.5, 0.5, 0.5), 3.5 + e.getBlocks().size());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRiptide(PlayerRiptideEvent e) {
        knock(e.getPlayer());
    }

    /** Mace smash / Wind Burst launches the attacker; any hit knocks the victim. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player attacker && isItem(attacker.getInventory().getItemInMainHand(), "MACE")) {
            knock(attacker);
        }
    }

    /** Spear lunge and other dash items. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent e) {
        ItemStack it = e.getItem();
        if (isItem(it, "SPEAR") || isItem(it, "WIND_CHARGE")) {
            PlayerData d = plugin.data(e.getPlayer());
            d.lastVelocity = Math.max(d.lastVelocity, System.currentTimeMillis() - 1000); // short grace
        }
    }

    private static boolean isItem(ItemStack it, String nameContains) {
        return it != null && it.getType().name().contains(nameContains);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        switch (e.getCause()) {
            case ENTITY_ATTACK, ENTITY_SWEEP_ATTACK, PROJECTILE, BLOCK_EXPLOSION, ENTITY_EXPLOSION, CONTACT,
                 LIGHTNING, FALLING_BLOCK, MAGIC, THORNS, SONIC_BOOM -> knock(p);
            default -> {
                String n = e.getCause().name();
                if (n.contains("WIND") || n.contains("CAMPFIRE")) knock(p);
            }
        }
    }

    private boolean exempt(Player p, PlayerData d, long now) {
        if (Util.canBypass(p)) return true;
        if (plugin.getConfig().getBoolean("exemptions.bedrock-movement", true) && Util.isBedrock(p, d)) return true;
        GameMode gm = p.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) return true;
        if (p.isGliding() || p.isRiptiding()) {
            d.lastGlide = now;
            return true;
        }
        if (p.getAllowFlight() || p.isFlying() || p.isInsideVehicle() || p.isDead() || p.isSleeping()) return true;
        if (now - d.lastGlide < plugin.cfg("exemptions.glide-grace-ms", 3000)) return true;

        // Launched (wind charge, explosion, mace, knockback): exempt until they actually land again
        // A launch can't keep you rising for long: still going UP 2.5s after the last knockback means flying.
        if (d.launched && now - d.lastVelocity > 2500 && p.getLocation().getY() > d.lastLaunchY + 0.5
                && now - d.lastLaunchStart > 2500) {
            d.launched = false;
        }
        if (d.launched) {
            boolean landed = now - d.lastVelocity > 400
                    && (p.isOnGround() || Util.specialAt(p.getLocation())) && Util.nearGround(p.getLocation());
            boolean timeout = now - d.lastLaunchStart > plugin.cfg("exemptions.max-launch-ms", 15000);
            if (landed || timeout) {
                d.launched = false;
                d.lastLanding = now;
            } else {
                return true;
            }
        }
        if (now - d.lastLanding < plugin.cfg("exemptions.landing-grace-ms", 2000)) return true;

        long pingGrace = Math.min((long) plugin.cfg("exemptions.max-ping-grace-ms", 3000), Math.max(0, p.getPing()) * 3L);
        if (now - d.lastTeleport < 3000 + pingGrace
                || now - d.lastVelocity < plugin.cfg("exemptions.knockback-ms", 3500) + pingGrace
                || now - d.joinTime < 6000) return true;
        return plugin.isLagging();
    }

    private void setback(PlayerMoveEvent e, PlayerData d, boolean toSafe) {
        d.lastSetback = System.currentTimeMillis();
        Location target = e.getFrom();
        Location safe = d.lastSafe;
        if (toSafe && safe != null && safe.getWorld() != null
                && safe.getWorld().equals(e.getFrom().getWorld())
                && safe.distanceSquared(e.getFrom()) < 64 * 64) {
            target = safe;
        }
        e.setTo(target.clone());
        d.airTicks = 0;
        d.lastDeltaY = 0;
        d.speedBuffer = 0;
        d.flyBuffer = 0;
    }

    // ------------------------------------------------------------ main move handler

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null || from.getWorld() == null || !from.getWorld().equals(to.getWorld())) return;

        PlayerData d = plugin.data(p);
        long now = System.currentTimeMillis();

        d.looks.addLast(new float[]{to.getYaw(), to.getPitch()});
        while (d.looks.size() > 5) d.looks.removeFirst();

        double dx = to.getX() - from.getX();
        double dy = to.getY() - from.getY();
        double dz = to.getZ() - from.getZ();
        double h = Math.sqrt(dx * dx + dz * dz);
        long gap = now - d.lastMoveTime;
        boolean consecutive = d.lastMoveTime != 0 && gap <= 75;

        if (exempt(p, d, now)) {
            if (Util.nearGround(to)) d.lastGroundY = to.getY();
            resetState(d);
            d.lastDeltaY = dy;
            d.lastMoveTime = now;
            return;
        }

        boolean onGround = Util.nearGround(to);
        boolean special = Util.specialAt(to);
        if (special) d.lastSpecialTime = now;
        boolean recentSpecial = now - d.lastSpecialTime < 600;
        boolean flagged = false;
        boolean toSafe = false;

        // ---------------- Timer (client sending moves faster than 20/s)
        if (V.enabled("timer") && d.lastMoveTime != 0) {
            double credit = plugin.cfg("checks.timer.max-credit-ms", 1000);
            double limit = plugin.cfg("checks.timer.threshold-ms", 600);
            d.timerBalance += 50 - gap;
            if (d.timerBalance < -credit) d.timerBalance = -credit;
            if (d.timerBalance > limit + Math.min(500, p.getPing())) {
                if (V.flag(p, "timer", d.timerBalance / Math.max(1.0, limit), "balance=" + (int) d.timerBalance + "ms")) flagged = true;
                d.timerBalance = 0;
            }
        }

        // ---------------- Phase (moving into solid blocks)
        if (V.enabled("phase") && h > 0.1) {
            Block feet = to.getBlock();
            Block head = to.clone().add(0, 1, 0).getBlock();
            if (feet.getType().isOccluding() && head.getType().isOccluding()
                    && !from.getBlock().getType().isOccluding()) {
                if (V.flag(p, "phase", 2.0, "moved into " + feet.getType().name().toLowerCase())) {
                    flagged = true;
                    toSafe = true;
                }
            }
        }

        // ---------------- Speed
        if (V.enabled("speed")) {
            // Ground limit only after several real ground ticks: the first ticks of a (sprint) jump and the
            // landing tick still carry air momentum and must use the air limit.
            boolean realGround = onGround && p.isOnGround() && d.groundTicks >= 3;
            double limit = realGround
                    ? plugin.cfg("checks.speed.max-ground", 0.42)
                    : plugin.cfg("checks.speed.max-air", 0.72);
            PotionEffect fx = Util.effect(p, "speed");
            if (fx != null) limit *= 1.0 + 0.2 * (fx.getAmplifier() + 1);
            limit *= Math.max(1.0, p.getWalkSpeed() / 0.2);
            // movement_speed attribute covers boots enchants, modded effects, plugins, etc.
            limit *= Math.max(1.0, Util.attr(p, "movement_speed", 0.1) / 0.1 / (fx != null ? 1.0 + 0.2 * (fx.getAmplifier() + 1) : 1.0));
            if (Util.effect(p, "dolphins_grace") != null) limit *= 2.5;
            if (p.isSwimming()) limit *= 1.5;
            if (Util.nearIce(to)) limit *= 1.9;
            if (special) limit *= 1.6;

            if (h > limit) d.speedBuffer += 1.0 + (h / limit - 1.0) * 2.0;
            else d.speedBuffer = Math.max(0, d.speedBuffer - 0.35);

            if (d.speedBuffer >= plugin.cfg("checks.speed.buffer", 8)) {
                if (V.flag(p, "speed", Math.min(3.0, h / limit), Util.f(h) + " b/t, limit " + Util.f(limit))) flagged = true;
                d.speedBuffer = 3;
            }
        }

        // ---------------- Step (instant climbing)
        if (V.enabled("step") && consecutive && onGround && !special && !recentSpecial
                && dy > 0.9 && Util.effect(p, "jump_boost") == null) {
            if (V.flag(p, "step", dy, "dy=" + Util.f(dy))) {
                flagged = true;
                toSafe = true;
            }
        }

        // ---------------- Fly (vertical prediction)
        if (onGround || special) {
            d.lastGroundY = to.getY();
            d.airTicks = 0;
            d.gravityTicks = 0;
            d.flyBuffer = Math.max(0, d.flyBuffer - 0.5);
        } else {
            d.airTicks++;
            boolean flyActive = V.enabled("fly") && !recentSpecial
                    && Util.effect(p, "levitation") == null
                    && Util.effect(p, "slow_falling") == null;
            if (flyActive && d.airTicks >= 3 && consecutive) {
                // Gravity rule: in the air you must slow down / speed up downward every tick (~0.08).
                // Not decelerating for several ticks in a row (and not at terminal velocity) = flying/hovering,
                // no matter how high above the ground.
                boolean ignoresGravity = dy > -3.4 && dy >= d.lastDeltaY - 0.015 && !Util.standingOnEntity(p);
                d.gravityTicks = ignoresGravity ? d.gravityTicks + 1 : 0;
                if (d.gravityTicks >= plugin.cfg("checks.fly.gravity-ticks", 6)) {
                    double above = Double.isNaN(d.lastGroundY) ? 0 : to.getY() - d.lastGroundY;
                    double sev = 1.0 + Math.max(0, above - 1.5) / 2.0 + (dy > 0.1 ? 0.5 : 0);
                    if (V.flag(p, "fly", sev, "ignoring gravity, dy=" + Util.f(dy) + " for " + d.gravityTicks + " ticks, "
                            + Util.f(above) + " above ground")) {
                        flagged = true;
                        toSafe = true;
                    }
                    d.gravityTicks = 3;
                }
                double expected = (d.lastDeltaY - 0.08) * 0.98;
                double diff = dy - expected;
                double tol = plugin.cfg("checks.fly.tolerance", 0.10);
                if (h < 0.03) tol *= 2;
                // A normal jump can't go higher than ~1.25 blocks (+0.55 per Jump Boost level). While the player
                // is still within that height of where they last stood, upward differences are just jump physics
                // (skipped move events, slabs, ceilings, Bedrock/ViaVersion clients) - never flag those.
                PotionEffect jb = Util.effect(p, "jump_boost");
                double maxJump = plugin.cfg("checks.fly.max-jump-height", 1.45) + (jb == null ? 0 : 0.6 * (jb.getAmplifier() + 1));
                boolean withinJump = Double.isNaN(d.lastGroundY) || to.getY() - d.lastGroundY < maxJump;
                if (diff > tol && !withinJump && !Util.standingOnEntity(p)) {
                    d.flyBuffer += 1;
                    if (d.flyBuffer >= plugin.cfg("checks.fly.buffer", 3)) {
                        if (V.flag(p, "fly", 1.0 + (diff - tol) * 4, "dy=" + Util.f(dy) + " expected=" + Util.f(expected))) {
                            flagged = true;
                            toSafe = true;
                        }
                        d.flyBuffer = 1;
                    }
                } else {
                    d.flyBuffer = Math.max(0, d.flyBuffer - 0.5);
                }
            }
        }

        // ---------------- NoFall (claims to be on ground while falling in mid-air)
        if (V.enabled("nofall")) {
            if (p.isOnGround() && dy < -0.2 && !special && !recentSpecial && Util.airBelow(to, 1.6)) {
                d.fakeGroundTicks++;
                if (d.fakeGroundTicks >= 3) {
                    if (V.flag(p, "nofall", 1.0 + (-dy) * 1.5, "spoofed onGround, dy=" + Util.f(dy))) {
                        flagged = true;
                        toSafe = true;
                    }
                    d.fakeGroundTicks = 0;
                }
            } else {
                d.fakeGroundTicks = 0;
            }
        }

        // ---------------- Jesus (walking on water)
        if (V.enabled("jesus")) {
            Block feet = to.getBlock();
            Block under = Util.at(to.getWorld(), to.getX(), to.getY() - 0.3, to.getZ());
            boolean water = feet.getType() == Material.WATER || under.getType() == Material.WATER;
            if (water && !onGround && Math.abs(dy) < 0.0005 && h > 0.1 && !p.isSwimming()) {
                d.waterWalkTicks++;
            } else {
                d.waterWalkTicks = 0;
            }
            if (d.waterWalkTicks >= 12) {
                d.waterWalkTicks = 0;
                if (!Util.standingOnEntity(p)) {
                    if (V.flag(p, "jesus", 1.0, "walking on water")) flagged = true;
                }
            }
        }

        // ---------------- finish
        if (flagged) {
            setback(e, d, toSafe);
        } else {
            if (onGround && !special) d.lastSafe = to.clone();
            d.lastDeltaY = dy;
        }
        d.wasOnGround = onGround;
        d.groundTicks = (onGround && p.isOnGround()) ? d.groundTicks + 1 : 0;
        d.lastMoveTime = now;
    }

    // ------------------------------------------------------------ hover detection

    private void hoverTick() {
        if (!V.enabled("fly")) return;
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            PlayerData d = plugin.data(p);
            if (exempt(p, d, now) || now - d.lastVelocity < 6000 || now - d.lastLanding < 3000) {
                d.hoverSamples = 0;
                continue;
            }
            Location loc = p.getLocation();
            if (Util.nearGround(loc) || Util.specialAt(loc) || now - d.lastSpecialTime < 600
                    || Util.effect(p, "levitation") != null || Util.effect(p, "slow_falling") != null
                    || Util.standingOnEntity(p)) {
                d.hoverSamples = 0;
                continue;
            }
            if (d.hoverSamples == 0) d.hoverStartY = loc.getY();
            d.hoverSamples++;
            // ~5 samples = ~2 seconds continuously airborne without dropping
            if (d.hoverSamples >= 7 && d.hoverStartY - loc.getY() < 1.5) {
                boolean act = V.flag(p, "fly", 2.0, "hovering in air");
                d.hoverSamples = 0;
                Location safe = d.lastSafe;
                if (act && safe != null && safe.getWorld() != null && safe.getWorld().equals(loc.getWorld())) {
                    d.lastSetback = now;
                    p.teleport(safe);
                }
            }
        }
    }
}
