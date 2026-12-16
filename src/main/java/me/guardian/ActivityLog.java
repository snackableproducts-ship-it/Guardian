package me.guardian;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Records what every player does (movement samples, blocks, hits, teleports, launches, flags),
 * keeps a recent timeline in memory, writes daily log files and classifies every flag as
 * CHEAT-LIKE, LAG/BUG or KNOCKBACK so staff can tell hacking from normal movement or server issues.
 */
public class ActivityLog implements Listener {

    public enum Kind { MOVE, BLOCK, COMBAT, TELEPORT, LAUNCH, FLAG, SESSION }

    /** Why a flag happened, judged from the situation at that moment. */
    public enum Verdict {
        CHEAT("&cCHEAT-LIKE"), LAG("&eLAG/BUG"), KNOCKBACK("&bKNOCKBACK");
        public final String label;
        Verdict(String label) { this.label = label; }
    }

    public record Entry(long time, Kind kind, String text, Verdict verdict, String check) { }

    public record BlockEntry(long time, String player, boolean placed, String world, int x, int y, int z, String type) { }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final GuardPlugin plugin;
    private final Map<UUID, Deque<Entry>> timelines = new HashMap<>();
    private final Map<UUID, String> names = new HashMap<>();
    private final Deque<BlockEntry> blocks = new ArrayDeque<>();
    private final ConcurrentLinkedQueue<String> pending = new ConcurrentLinkedQueue<>();
    private final Object ioLock = new Object();

    public ActivityLog(GuardPlugin plugin) {
        this.plugin = plugin;
        long sample = Math.max(5, plugin.getConfig().getLong("logging.movement-sample-ticks", 20));
        Bukkit.getScheduler().runTaskTimer(plugin, this::sampleMovement, sample, sample);
        Bukkit.getScheduler().runTaskTimer(plugin, this::flushAsync, 100L, 100L);
    }

    private boolean on(String key) {
        return plugin.getConfig().getBoolean("logging." + key, true);
    }

    private int max() {
        return Math.max(100, plugin.getConfig().getInt("logging.timeline-size", 3000));
    }

    // ------------------------------------------------------------------ recording

    public void add(Player p, Kind kind, String text) {
        add(p, kind, text, null, null);
    }

    private void add(Player p, Kind kind, String text, Verdict v, String check) {
        if (!on("enabled")) return;
        long now = System.currentTimeMillis();
        names.put(p.getUniqueId(), p.getName());
        Deque<Entry> t = timelines.computeIfAbsent(p.getUniqueId(), k -> new ArrayDeque<>());
        t.addFirst(new Entry(now, kind, text, v, check));
        while (t.size() > max()) t.removeLast();
        if (kind != Kind.MOVE || on("movement-to-file")) {
            pending.add("[" + LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME).substring(0, 19) + "] "
                    + p.getName() + " " + kind + (v == null ? "" : " " + v.name()) + " " + text);
        }
    }

    /** Called by ViolationManager for every flag. Returns the verdict so VL can be softened. */
    public Verdict flag(Player p, String check, String info) {
        PlayerData d = plugin.data(p);
        long now = System.currentTimeMillis();
        int ping = p.getPing();
        List<String> why = new ArrayList<>();
        Verdict v = Verdict.CHEAT;

        long sinceVel = now - d.lastVelocity;
        long sinceLand = now - d.lastLanding;
        long sinceTp = now - d.lastTeleport;
        boolean movement = !(check.equals("reach") || check.equals("killaura") || check.equals("hitwall")
                || check.equals("autoclicker") || check.startsWith("block") || check.equals("nuker")
                || check.equals("fastplace") || check.equals("scaffold"));

        if (movement && (d.launched || sinceVel < 5000 || sinceLand < 2500)) {
            v = Verdict.KNOCKBACK;
            why.add(d.launched ? "still airborne after a launch" : "knocked " + sinceVel / 1000.0 + "s ago");
        }
        if (plugin.isLagging()) { v = Verdict.LAG; why.add("server TPS " + Util.f(plugin.tps())); }
        if (ping > plugin.getConfig().getInt("logging.high-ping", 250)) { v = Verdict.LAG; why.add("ping " + ping + "ms"); }
        if (sinceTp < 4000) { v = Verdict.LAG; why.add("teleported " + sinceTp / 1000.0 + "s ago"); }
        if (now - d.joinTime < 8000) { v = Verdict.LAG; why.add("just joined"); }
        if (v == Verdict.CHEAT) why.add("no lag, knockback or teleport to explain it");

        Location l = p.getLocation();
        String text = check + " (" + info + ") at " + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ()
                + " ping " + ping + "ms -> " + String.join(", ", why);
        add(p, Kind.FLAG, text, v, check);
        return v;
    }

    private void sampleMovement() {
        if (!on("enabled") || !on("movement")) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            PlayerData d = plugin.data(p);
            Location l = p.getLocation();
            double speed = p.getVelocity().setY(0).length() * 20;
            String state = p.isGliding() ? "gliding" : p.isFlying() ? "flying" : p.isInsideVehicle() ? "riding"
                    : p.isSwimming() ? "swimming" : Util.nearGround(l) ? "ground" : d.launched ? "launched" : "air";
            add(p, Kind.MOVE, String.format(java.util.Locale.ROOT, "%s %d,%d,%d %s %.1f b/s ping %dms",
                    l.getWorld() == null ? "?" : l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ(),
                    state, speed, p.getPing()));
        }
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        logBlock(e.getPlayer(), e.getBlockPlaced(), true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        logBlock(e.getPlayer(), e.getBlock(), false);
    }

    private void logBlock(Player p, Block b, boolean placed) {
        if (!on("blocks")) return;
        String type = b.getType().name().toLowerCase();
        blocks.addFirst(new BlockEntry(System.currentTimeMillis(), p.getName(), placed, b.getWorld().getName(),
                b.getX(), b.getY(), b.getZ(), type));
        while (blocks.size() > plugin.getConfig().getInt("logging.block-memory", 100000)) blocks.removeLast();
        add(p, Kind.BLOCK, (placed ? "placed " : "broke ") + type + " at " + b.getX() + "," + b.getY() + "," + b.getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!on("combat")) return;
        Entity victim = e.getEntity();
        if (e.getDamager() instanceof Player p) {
            double dist = p.getEyeLocation().distance(victim.getLocation());
            add(p, Kind.COMBAT, "hit " + (victim instanceof Player v ? v.getName() : victim.getType().name().toLowerCase())
                    + " for " + Util.f(e.getFinalDamage()) + " (" + Util.f(dist) + " blocks)");
        }
        if (victim instanceof Player v) {
            add(v, Kind.COMBAT, "took " + Util.f(e.getFinalDamage()) + " from "
                    + (e.getDamager() instanceof Player p ? p.getName() : e.getDamager().getType().name().toLowerCase()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        Location to = e.getTo();
        if (to == null) return;
        add(e.getPlayer(), Kind.TELEPORT, e.getCause().name().toLowerCase() + " to " + to.getBlockX() + ","
                + to.getBlockY() + "," + to.getBlockZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        add(p, Kind.SESSION, "joined (ping " + p.getPing() + "ms, client brand " + brand(p) + ")");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        add(e.getPlayer(), Kind.SESSION, "left");
    }

    private static String brand(Player p) {
        try {
            String b = p.getClientBrandName();
            return b == null ? "unknown" : b;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    public void launch(Player p, String reason) {
        if (on("launches")) add(p, Kind.LAUNCH, reason);
    }

    // ------------------------------------------------------------------ queries

    public String nameOf(UUID id) {
        return names.get(id);
    }

    public UUID find(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online.getUniqueId();
        for (Map.Entry<UUID, String> en : names.entrySet()) if (en.getValue().equalsIgnoreCase(name)) return en.getKey();
        return null;
    }

    public List<Entry> timeline(UUID id, boolean includeMoves) {
        List<Entry> out = new ArrayList<>();
        Deque<Entry> t = timelines.get(id);
        if (t == null) return out;
        for (Entry e : t) if (includeMoves || e.kind() != Kind.MOVE) out.add(e);
        return out;
    }

    public List<BlockEntry> blocksNear(Location at, int radius, long sinceMs) {
        List<BlockEntry> out = new ArrayList<>();
        long cutoff = System.currentTimeMillis() - sinceMs;
        String w = at.getWorld() == null ? "" : at.getWorld().getName();
        int r2 = radius * radius;
        for (BlockEntry b : blocks) {
            if (b.time() < cutoff) break;
            if (!b.world().equals(w)) continue;
            int dx = b.x() - at.getBlockX(), dy = b.y() - at.getBlockY(), dz = b.z() - at.getBlockZ();
            if (dx * dx + dy * dy + dz * dz <= r2) out.add(b);
        }
        return out;
    }

    public static String time(long millis) {
        return LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.systemDefault()).format(TIME);
    }

    /** Overall judgement from the last N minutes of flags. */
    public String[] verdict(UUID id, int minutes) {
        long cutoff = System.currentTimeMillis() - minutes * 60_000L;
        int cheat = 0, lag = 0, kb = 0;
        Map<String, Integer> cheatChecks = new HashMap<>();
        for (Entry e : timeline(id, false)) {
            if (e.time() < cutoff) break;
            if (e.kind() != Kind.FLAG || e.verdict() == null) continue;
            switch (e.verdict()) {
                case CHEAT -> { cheat++; cheatChecks.merge(e.check(), 1, Integer::sum); }
                case LAG -> lag++;
                case KNOCKBACK -> kb++;
            }
        }
        int needed = plugin.getConfig().getInt("logging.verdict-cheat-flags", 8);
        String result;
        if (cheat == 0 && lag == 0 && kb == 0) result = "&a&lCLEAN &7- no flags";
        else if (cheat >= needed && cheatChecks.size() >= 2) result = "&4&lLIKELY HACKING &7- cheat-like flags on " + cheatChecks.size() + " different checks";
        else if (cheat >= needed) result = "&c&lSUSPICIOUS &7- repeated cheat-like flags on one check (could still be a false flag)";
        else if (cheat > 0 && cheat >= lag + kb) result = "&6&lWATCH &7- a few unexplained flags, not enough to be sure";
        else result = "&a&lLIKELY NORMAL &7- flags are explained by lag, knockback or teleports";
        return new String[]{result, String.valueOf(cheat), String.valueOf(lag), String.valueOf(kb), cheatChecks.toString()};
    }

    // ------------------------------------------------------------------ files

    private void flushAsync() {
        if (pending.isEmpty() || !on("to-file")) { pending.clear(); return; }
        List<String> lines = new ArrayList<>();
        String s;
        while ((s = pending.poll()) != null) lines.add(s);
        File dir = new File(plugin.getDataFolder(), "logs");
        File f = new File(dir, LocalDate.now() + ".log");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            synchronized (ioLock) {
                dir.mkdirs();
                try (FileWriter w = new FileWriter(f, true)) {
                    for (String line : lines) w.write(line + System.lineSeparator());
                } catch (IOException ignored) {
                }
            }
        });
    }

    public void shutdown() {
        if (pending.isEmpty() || !on("to-file")) return;
        File dir = new File(plugin.getDataFolder(), "logs");
        dir.mkdirs();
        try (FileWriter w = new FileWriter(new File(dir, LocalDate.now() + ".log"), true)) {
            String s;
            while ((s = pending.poll()) != null) w.write(s + System.lineSeparator());
        } catch (IOException ignored) {
        }
    }

    public void forget(UUID id) {
        // keep timelines after quit so staff can still look them up; just bound memory
        if (timelines.size() > plugin.getConfig().getInt("logging.remember-players", 200)) {
            UUID oldest = null;
            long t = Long.MAX_VALUE;
            for (Map.Entry<UUID, Deque<Entry>> en : timelines.entrySet()) {
                if (Bukkit.getPlayer(en.getKey()) != null || en.getValue().isEmpty()) continue;
                long last = en.getValue().peekFirst().time();
                if (last < t) { t = last; oldest = en.getKey(); }
            }
            if (oldest != null) { timelines.remove(oldest); names.remove(oldest); }
        }
    }
}
