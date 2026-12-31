package me.guardian;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class ViolationManager {
    private final GuardPlugin plugin;
    private final Set<UUID> alertsOff = new HashSet<>();
    private final Object logLock = new Object();

    public ViolationManager(GuardPlugin plugin) {
        this.plugin = plugin;
        startDecay();
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    public boolean enabled(String check) {
        return cfg().getBoolean("checks." + check + ".enabled", true);
    }

    public boolean toggleAlerts(Player p) {
        if (alertsOff.remove(p.getUniqueId())) return true;
        alertsOff.add(p.getUniqueId());
        return false;
    }

    private final Set<UUID> debuggers = new HashSet<>();
    private final Map<String, java.util.ArrayDeque<Object[]>> recentByCheck = new java.util.HashMap<>();
    private final Map<String, Long> mutedUntil = new java.util.HashMap<>();

    public boolean toggleDebug(Player p) {
        if (debuggers.remove(p.getUniqueId())) return false;
        debuggers.add(p.getUniqueId());
        return true;
    }

    /** Staff in /gac debug see every raw check failure, including ones the confidence engine ignores. */
    private void debug(Player p, String check, String info, double conf, double threshold) {
        if (debuggers.isEmpty()) return;
        String line = color("&8[&bGAC debug&8] &7" + p.getName() + " &f" + check + " &8(" + info + ") &7conf "
                + (conf >= threshold ? "&c" : "&a") + Util.f(conf) + "&7/" + Util.f(threshold));
        for (UUID id : debuggers) {
            Player s = Bukkit.getPlayer(id);
            if (s != null) s.sendMessage(line);
        }
    }

    public Map<String, Long> muted() {
        mutedUntil.values().removeIf(t -> t < System.currentTimeMillis());
        return mutedUntil;
    }

    private boolean isMuted(String check, Player p, long now) {
        if (!cfg().getBoolean("auto-mute.enabled", true)) return false;
        Long until = mutedUntil.get(check);
        if (until != null && until > now) return true;
        long window = cfg().getLong("auto-mute.window-seconds", 300) * 1000L;
        int players = cfg().getInt("auto-mute.players", 3);
        java.util.ArrayDeque<Object[]> q = recentByCheck.computeIfAbsent(check, k -> new java.util.ArrayDeque<>());
        q.addLast(new Object[]{now, p.getUniqueId()});
        while (!q.isEmpty() && now - (Long) q.peekFirst()[0] > window) q.removeFirst();
        Set<Object> distinct = new HashSet<>();
        for (Object[] o : q) distinct.add(o[1]);
        if (distinct.size() >= players && Bukkit.getOnlinePlayers().size() > players) {
            long mins = cfg().getLong("auto-mute.minutes", 30);
            mutedUntil.put(check, now + mins * 60_000L);
            q.clear();
            String msg = color(cfg().getString("prefix", "&8[&bGuardian&8] ") + "&e" + check + " &7flagged &f"
                    + distinct.size() + " &7different players in a few minutes - looks like a false flag. "
                    + "&7Muted for &f" + mins + "m &7(alerts/logs only). &8/gac status");
            for (Player s : Bukkit.getOnlinePlayers()) if (s.hasPermission("guardian.alerts")) s.sendMessage(msg);
            plugin.getLogger().warning(ChatColor.stripColor(msg));
            logFile("[" + LocalDateTime.now() + "] AUTO-MUTED " + check + " after " + distinct.size() + " players");
            return true;
        }
        return false;
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }

    /**
     * Records a flag. Returns true only when the check should act (setback / cancel): the flag is cheat-like
     * (not explained by lag, knockback or a teleport) AND the player already has enough VL on this check.
     * So the first few flags never rubber-band or block a legit player.
     */
    public boolean flag(Player p, String check, double add, String info) {
        PlayerData d = plugin.data(p);
        long nowMs = System.currentTimeMillis();

        // ---- 1. Confidence engine: one odd tick is never cheating. A check has to fail CONSISTENTLY
        //         (confidence decays with a half-life) before anything is alerted, logged as a flag or acted on.
        String sens = cfg().getString("checks." + check + ".sensitivity", cfg().getString("sensitivity", "medium"));
        double threshold = switch (sens.toLowerCase()) { case "low" -> 5.0; case "high" -> 2.0; default -> 3.5; };
        double halfLife = switch (sens.toLowerCase()) { case "low" -> 5000; case "high" -> 12000; default -> 8000; };
        Long lastT = d.confidenceTime.get(check);
        double conf = d.confidence.getOrDefault(check, 0.0);
        if (lastT != null) conf *= Math.pow(0.5, (nowMs - lastT) / halfLife);
        // strong, rare signals (e.g. zero knockback, instant step) count more per event
        // ...and the more blatant the failure, the faster it counts: 'add' is the check's severity
        // (1 = just over the limit, 3 = way over). Borderline cases still need repeats; blatant hacks don't.
        double severity = Math.max(1.0, Math.min(3.0, add));
        conf += cfg().getDouble("checks." + check + ".confidence-weight", 1.0) * severity;
        d.confidence.put(check, conf);
        d.confidenceTime.put(check, nowMs);
        debug(p, check, info, conf, threshold);
        if (cfg().getBoolean("logging.raw-flags", false)) {
            plugin.activity().add(p, ActivityLog.Kind.DEBUG, "raw " + check + " (" + info + ") conf " + Util.f(conf) + "/" + Util.f(threshold));
        }
        if (conf < threshold) return false;

        // ---- 2. Server-wide false-flag detection: if the same check fires on several different players
        //         in a short time, it's almost certainly the check (or the server), not everyone cheating.
        if (isMuted(check, p, nowMs)) {
            plugin.activity().add(p, ActivityLog.Kind.FLAG, check + " (" + info + ") ignored: check auto-muted for false flags");
            return false;
        }

        ActivityLog.Verdict verdict = plugin.activity().flag(p, check, info);
        if (verdict != ActivityLog.Verdict.CHEAT && cfg().getBoolean("logging.soften-explained-flags", true)) {
            add *= cfg().getDouble("logging.explained-flag-weight", 0.25); // lag / knockback flags count much less
        }
        double vl = d.vl.merge(check, add, Double::sum);
        double max = cfg().getDouble("checks." + check + ".max-vl", 10);
        long now = System.currentTimeMillis();

        long cd = cfg().getLong("alerts.cooldown-ms", 750);
        Long last = d.lastAlert.get(check);
        boolean show = last == null || now - last >= cd || vl >= max;
        if (show) {
            d.lastAlert.put(check, now);
            String raw = cfg().getString("messages.alert",
                    "&f%player% &7failed &c%check% &8(&7%info%&8) &7VL &c%vl%&7/&c%max% &8| &7%ping%ms");
            String msg = raw.replace("%player%", p.getName())
                    .replace("%check%", check)
                    .replace("%info%", info)
                    .replace("%vl%", Util.f(vl))
                    .replace("%max%", String.valueOf((int) max))
                    .replace("%ping%", String.valueOf(p.getPing()))
                    .replace("%verdict%", verdict.label);
            String full = color(cfg().getString("prefix", "&8[&bGuardian&8] ")) + color(msg);
            for (Player staff : Bukkit.getOnlinePlayers()) {
                if (staff.hasPermission("guardian.alerts") && !alertsOff.contains(staff.getUniqueId())) {
                    staff.sendMessage(full);
                }
            }
            plugin.getLogger().info(ChatColor.stripColor(full));
            logFile("[" + LocalDateTime.now() + "] " + p.getName() + " " + check + " " + info
                    + " VL=" + Util.f(vl) + " ping=" + p.getPing());
        }

        boolean cheat = verdict == ActivityLog.Verdict.CHEAT;
        if (vl >= max) {
            if (cheat) {
                d.vl.put(check, 0.0);
                punish(p, check, vl);
            } else {
                d.vl.put(check, max * 0.9); // never punish on a flag that lag/knockback explains
            }
        }
        if (!cfg().getBoolean("setbacks.enabled", true)) return false;
        return cheat && vl >= cfg().getDouble("setbacks.min-vl", 3.0);
    }

    private void punish(Player p, String check, double vl) {
        if (!cfg().getBoolean("punishments.enabled", true)) return;
        logFile("[" + LocalDateTime.now() + "] PUNISHED " + p.getName() + " for " + check);
        // Run on the next tick so we never kick from inside a movement/combat event handler
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline()) plugin.punishments().autoPunish(p, check, vl);
        });
    }

    public void logLine(String line) {
        logFile("[" + LocalDateTime.now() + "] " + line);
    }

    private void logFile(String line) {
        if (!cfg().getBoolean("alerts.log-to-file", true)) return;
        File f = new File(plugin.getDataFolder(), "violations.log");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            synchronized (logLock) {
                try (FileWriter w = new FileWriter(f, true)) {
                    w.write(line + System.lineSeparator());
                } catch (IOException ignored) {
                }
            }
        });
    }

    private void startDecay() {
        long interval = Math.max(5, cfg().getLong("decay.interval-seconds", 30)) * 20L;
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            double amount = cfg().getDouble("decay.amount", 1.0);
            for (PlayerData d : plugin.allData()) {
                Iterator<Map.Entry<String, Double>> it = d.vl.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, Double> en = it.next();
                    double nv = en.getValue() - amount;
                    if (nv <= 0) it.remove();
                    else en.setValue(nv);
                }
            }
        }, interval, interval);
    }
}
