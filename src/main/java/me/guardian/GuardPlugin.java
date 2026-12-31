package me.guardian;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import me.guardian.troll.TrollCommand;
import me.guardian.troll.TrollManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class GuardPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    static final String[] CHECKS = {"speed", "fly", "nofall", "jesus", "step", "phase", "timer",
            "reach", "killaura", "hitwall", "autoclicker", "blockreach", "blockwall", "nuker", "fastplace", "scaffold",
            "autototem", "inventorymove", "airplace", "ghosthand", "autofish", "crystalaura", "criticals", "velocity",
            "noslow", "sprint", "fastclimb", "reversestep", "elytrafly", "boatfly", "clicktp", "spam", "groundspoof"};

    private final Map<UUID, PlayerData> data = new HashMap<>();
    private ViolationManager violations;
    private PunishmentManager punishments;
    private ActivityLog activity;
    private ModChecker modChecker;
    private TrollManager troll;
    private TrollCommand trollCommand;
    private volatile long lastLagSpike = 0;
    private long lastTickNanos = System.nanoTime();
    private volatile double tps = 20.0;
    private long lastTpsNanos = System.nanoTime();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        violations = new ViolationManager(this);
        activity = new ActivityLog(this);
        getServer().getPluginManager().registerEvents(activity, this);
        punishments = new PunishmentManager(this);
        getServer().getPluginManager().registerEvents(punishments, this);
        troll = new TrollManager(this);
        trollCommand = new TrollCommand(troll);

        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new MovementChecks(this), this);
        getServer().getPluginManager().registerEvents(new CombatChecks(this), this);
        getServer().getPluginManager().registerEvents(new WorldChecks(this), this);
        getServer().getPluginManager().registerEvents(new AdvancedChecks(this), this);
        modChecker = new ModChecker(this);
        getServer().getPluginManager().registerEvents(modChecker, this);

        PluginCommand cmd = getCommand("guardian");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }

        // Detect server lag spikes so checks don't punish players for server lag
        getServer().getScheduler().runTaskTimer(this, () -> {
            long n = System.nanoTime();
            long gapMs = (n - lastTickNanos) / 1_000_000L;
            lastTickNanos = n;
            if (gapMs > 110) lastLagSpike = System.currentTimeMillis();
        }, 1L, 1L);

        // Measure TPS ourselves: 100 ticks should take 5 seconds
        getServer().getScheduler().runTaskTimer(this, () -> {
            long n = System.nanoTime();
            double seconds = (n - lastTpsNanos) / 1_000_000_000.0;
            lastTpsNanos = n;
            if (seconds > 0) tps = Math.min(20.0, 100.0 / seconds);
        }, 100L, 100L);

        for (Player p : Bukkit.getOnlinePlayers()) data(p);
        getLogger().info("Guardian enabled with " + CHECKS.length + " checks.");
    }

    @Override
    public void onDisable() {
        if (troll != null) troll.shutdown();
        if (activity != null) activity.shutdown();
    }

    public ActivityLog activity() {
        return activity;
    }

    public double tps() {
        return tps;
    }

    public PunishmentManager punishments() {
        return punishments;
    }

    public TrollManager troll() {
        return troll;
    }

    public ViolationManager violations() {
        return violations;
    }

    public PlayerData data(Player p) {
        return data.computeIfAbsent(p.getUniqueId(), PlayerData::new);
    }

    public Collection<PlayerData> allData() {
        return data.values();
    }

    public boolean isLagging() {
        return System.currentTimeMillis() - lastLagSpike < 2500
                || tps < getConfig().getDouble("lag.min-tps", 17.0);
    }

    public double cfg(String path, double def) {
        return getConfig().getDouble(path, def);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        data(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        data.remove(e.getPlayer().getUniqueId());
        activity.forget(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ commands

    private void msg(CommandSender s, String text) {
        s.sendMessage(ChatColor.translateAlternateColorCodes('&',
                getConfig().getString("prefix", "&8[&bGuardian&8] ") + text));
    }

    private static final String[] SUBS = {"alerts", "status", "info", "reset", "reload", "kick", "ban", "unban",
            "bans", "preview", "troll", "logs", "inspect", "blocks", "debug", "mods"};

    private void help(CommandSender s) {
        msg(s, "&f&lGuardian Anti-Cheat &7v" + getDescription().getVersion());
        String[][] lines = {
                {"alerts", "toggle cheat alerts"}, {"status", "TPS & enabled checks"},
                {"info <player>", "show violation levels"}, {"reset <player>", "clear violation levels"},
                {"kick <player> [reason]", "kick with the professional screen"},
                {"ban <player> [duration|perm] [reason]", "ban (e.g. 7d, 12h, perm)"},
                {"unban <player>", "remove a Guardian ban"}, {"bans", "list active bans"},
                {"preview <kick|ban|tempban>", "preview a screen in chat"},
                {"mods <player>", "show a player's client and visible mods"},
                {"debug", "see every raw check failure live"},
                {"logs <player> [page] [all]", "activity timeline (add 'all' for movement)"},
                {"inspect <player> [minutes]", "hacking / lag / knockback verdict"},
                {"blocks [radius] [minutes]", "who placed/broke blocks near you"},
                {"troll", "open the troll menu"}, {"reload", "reload all config files"}};
        for (String[] l : lines) s.sendMessage(ChatColor.translateAlternateColorCodes('&', "&8 \u2022 &f/gac " + l[0] + " &7- " + l[1]));
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 0 || a[0].equalsIgnoreCase("help")) {
            help(s);
            return true;
        }
        String sub = a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "troll" -> {
                trollCommand.handle(s, Arrays.copyOfRange(a, 1, a.length));
                return true;
            }
            case "kick", "ban", "unban", "bans", "preview" -> {
                if (!s.hasPermission("guardian.punish")) { msg(s, "&cNo permission."); return true; }
                punishCommand(s, sub, a);
                return true;
            }
            case "mods" -> {
                if (!s.hasPermission("guardian.mods")) { msg(s, "&cNo permission."); return true; }
                modChecker.command(s, a);
                return true;
            }
            case "debug" -> {
                if (!(s instanceof Player p)) { msg(s, "&cPlayers only."); return true; }
                if (!p.hasPermission("guardian.admin")) { msg(s, "&cNo permission."); return true; }
                msg(s, violations.toggleDebug(p)
                        ? "&aDebug on: &7you'll see every raw check failure with its confidence."
                        : "&cDebug off.");
                return true;
            }
            case "logs", "inspect", "blocks" -> {
                if (!s.hasPermission("guardian.admin")) { msg(s, "&cNo permission."); return true; }
                logCommand(s, sub, a);
                return true;
            }
            case "alerts" -> {
                if (!(s instanceof Player p)) { msg(s, "&cPlayers only."); return true; }
                if (!p.hasPermission("guardian.alerts")) { msg(s, "&cNo permission."); return true; }
                boolean on = violations.toggleAlerts(p);
                msg(s, "Alerts " + (on ? "&aenabled" : "&cdisabled"));
                return true;
            }
            case "reload", "status", "info", "reset" -> {
                if (!s.hasPermission("guardian.admin")) { msg(s, "&cNo permission."); return true; }
            }
            default -> {
                msg(s, "&cUnknown subcommand. &7Use &f/gac help&7.");
                return true;
            }
        }

        if (sub.equals("reload")) {
            reloadConfig();
            punishments.reload();
            troll.reload();
            msg(s, "&aConfig, bans and troll files reloaded.");
        } else if (sub.equals("status")) {
            List<String> on = new ArrayList<>();
            for (String ck : CHECKS) if (violations.enabled(ck)) on.add(ck);
            msg(s, "&7TPS: &f" + Util.f(tps) + " &7| Lagging: &f" + isLagging());
            msg(s, "&7Enabled checks (" + on.size() + "/" + CHECKS.length + "): &f" + String.join(", ", on));
            Map<String, Long> muted = violations.muted();
            if (!muted.isEmpty()) {
                List<String> m = new ArrayList<>();
                muted.forEach((k, v) -> m.add(k + " (" + Math.max(1, (v - System.currentTimeMillis()) / 60000) + "m)"));
                msg(s, "&eAuto-muted checks: &f" + String.join(", ", m));
            }
            msg(s, "&7Sensitivity: &f" + getConfig().getString("sensitivity", "medium"));
            msg(s, "&7Auto-punishment: &f" + getConfig().getString("punishments.action", "kick")
                    + " &7| Active bans: &f" + punishments.activeBans().size());
        } else {
            if (a.length < 2) { msg(s, "&cUsage: /gac " + sub + " <player>"); return true; }
            Player t = Bukkit.getPlayerExact(a[1]);
            if (t == null) { msg(s, "&cPlayer not online."); return true; }
            PlayerData d = data(t);
            if (sub.equals("reset")) {
                d.vl.clear();
                msg(s, "&aCleared violations for " + t.getName());
            } else {
                msg(s, "&7" + t.getName() + " &8| &7ping &f" + t.getPing() + "ms");
                if (d.vl.isEmpty()) msg(s, "&aNo active violations.");
                d.vl.forEach((k, v) -> msg(s, "&7- &c" + k + " &7VL &f" + Util.f(v)));
            }
        }
        return true;
    }

    private void logCommand(CommandSender s, String sub, String[] a) {
        String c = "&8 \u2022 ";
        switch (sub) {
            case "blocks" -> {
                if (!(s instanceof Player p)) { msg(s, "&cPlayers only."); return; }
                int radius = a.length > 1 ? parse(a[1], 8) : 8;
                int minutes = a.length > 2 ? parse(a[2], 60) : 60;
                List<ActivityLog.BlockEntry> list = activity.blocksNear(p.getLocation(), Math.min(radius, 64), minutes * 60_000L);
                msg(s, "&7Block changes within &f" + radius + " &7blocks, last &f" + minutes + "m&7: &f" + list.size());
                for (int i = 0; i < Math.min(15, list.size()); i++) {
                    ActivityLog.BlockEntry b = list.get(i);
                    s.sendMessage(color(c + "&8" + ActivityLog.time(b.time()) + " &f" + b.player() + (b.placed() ? " &aplaced " : " &cbroke ")
                            + "&7" + b.type() + " &8@ " + b.x() + "," + b.y() + "," + b.z()));
                }
                if (list.size() > 15) msg(s, "&8...and " + (list.size() - 15) + " more (full history in plugins/Guardian/logs)");
            }
            case "logs" -> {
                if (a.length < 2) { msg(s, "&cUsage: /gac logs <player> [page] [all]"); return; }
                java.util.UUID id = activity.find(a[1]);
                if (id == null) { msg(s, "&cNo activity recorded for " + a[1] + "."); return; }
                boolean all = a.length > 2 && a[a.length - 1].equalsIgnoreCase("all");
                int page = a.length > 2 && !a[2].equalsIgnoreCase("all") ? Math.max(1, parse(a[2], 1)) : 1;
                List<ActivityLog.Entry> list = activity.timeline(id, all);
                int pages = Math.max(1, (list.size() + 11) / 12);
                page = Math.min(page, pages);
                msg(s, "&7Activity of &f" + activity.nameOf(id) + " &8(&f" + page + "&8/&f" + pages + "&8)"
                        + (all ? "" : " &8- add 'all' to include movement samples"));
                for (int i = (page - 1) * 12; i < Math.min(list.size(), page * 12); i++) {
                    ActivityLog.Entry e = list.get(i);
                    String kind = switch (e.kind()) {
                        case FLAG -> e.verdict() == null ? "&cFLAG" : e.verdict().label;
                        case BLOCK -> "&6BLOCK";
                        case COMBAT -> "&dCOMBAT";
                        case TELEPORT -> "&5TP";
                        case LAUNCH -> "&bLAUNCH";
                        case SESSION -> "&aSESSION";
                        case MOVE -> "&8MOVE";
                        case DEBUG -> "&8DEBUG";
                    };
                    s.sendMessage(color(c + "&8" + ActivityLog.time(e.time()) + " " + kind + " &7" + e.text()));
                }
            }
            case "inspect" -> {
                if (a.length < 2) { msg(s, "&cUsage: /gac inspect <player> [minutes]"); return; }
                java.util.UUID id = activity.find(a[1]);
                if (id == null) { msg(s, "&cNo activity recorded for " + a[1] + "."); return; }
                int minutes = a.length > 2 ? parse(a[2], 30) : 30;
                String[] v = activity.verdict(id, minutes);
                msg(s, "&7Inspection of &f" + activity.nameOf(id) + " &8(last " + minutes + " min)");
                s.sendMessage(color(c + "&7Verdict: " + v[0]));
                s.sendMessage(color(c + "&cCheat-like flags: &f" + v[1] + " &8" + v[4]));
                s.sendMessage(color(c + "&eLag/bug flags: &f" + v[2]));
                s.sendMessage(color(c + "&bKnockback flags: &f" + v[3]));
                Player online = Bukkit.getPlayer(id);
                if (online != null) {
                    PlayerData d = data(online);
                    s.sendMessage(color(c + "&7Now: ping &f" + online.getPing() + "ms &7| TPS &f" + Util.f(tps)
                            + " &7| launched &f" + d.launched + " &7| VL &f" + (d.vl.isEmpty() ? "none" : d.vl.toString())));
                }
                s.sendMessage(color(c + "&8Details: /gac logs " + activity.nameOf(id)));
            }
            default -> { }
        }
    }

    private static int parse(String v, int def) {
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return def; }
    }

    private static String color(String v) {
        return ChatColor.translateAlternateColorCodes('&', v);
    }

    private void punishCommand(CommandSender s, String sub, String[] a) {
        String staff = s instanceof Player ? s.getName() : "Console";
        switch (sub) {
            case "preview" -> {
                String type = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "kick";
                if (!type.equals("kick") && !type.equals("ban") && !type.equals("tempban")) type = "kick";
                punishments.preview(s, type);
            }
            case "bans" -> {
                List<PunishmentManager.BanRecord> list = punishments.activeBans();
                msg(s, "&7Active bans: &f" + list.size());
                for (PunishmentManager.BanRecord r : list) {
                    String left = r.expires() < 0 ? "permanent"
                            : PunishmentManager.formatDuration(r.expires() - System.currentTimeMillis()) + " left";
                    s.sendMessage(ChatColor.translateAlternateColorCodes('&',
                            "&8 \u2022 &f" + r.name() + " &8(" + r.id() + ") &7" + r.reason() + " &8- &7" + left));
                }
            }
            case "unban" -> {
                if (a.length < 2) { msg(s, "&cUsage: /gac unban <player>"); return; }
                msg(s, punishments.unban(a[1]) ? "&aUnbanned &f" + a[1] + "&a." : "&c" + a[1] + " has no Guardian ban.");
            }
            case "kick" -> {
                if (a.length < 2) { msg(s, "&cUsage: /gac kick <player> [reason]"); return; }
                Player t = Bukkit.getPlayerExact(a[1]);
                if (t == null) { msg(s, "&cPlayer not online."); return; }
                String reason = a.length > 2 ? String.join(" ", Arrays.copyOfRange(a, 2, a.length))
                        : punishments.reasonFor(null);
                punishments.kick(t, reason, staff, null);
                msg(s, "&aKicked &f" + t.getName() + "&a.");
            }
            case "ban" -> {
                if (a.length < 2) { msg(s, "&cUsage: /gac ban <player> [duration|perm] [reason]"); return; }
                org.bukkit.OfflinePlayer t = punishments.offline(a[1]);
                if (t == null || (!t.isOnline() && !t.hasPlayedBefore())) { msg(s, "&cThat player has never joined."); return; }
                long dur = -1;
                int reasonStart = 2;
                if (a.length > 2) {
                    long parsed = PunishmentManager.parseDuration(a[2]);
                    if (parsed != -2) { dur = parsed; reasonStart = 3; }
                }
                String reason = a.length > reasonStart ? String.join(" ", Arrays.copyOfRange(a, reasonStart, a.length))
                        : punishments.reasonFor(null);
                String name = t.getName() == null ? a[1] : t.getName();
                String id = punishments.ban(t.getUniqueId(), name, reason, dur, staff, null);
                msg(s, "&aBanned &f" + name + " &a(" + PunishmentManager.formatDuration(dur) + ") &8- &7case &f" + id);
            }
            default -> { }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            for (String x : SUBS)
                if (x.startsWith(a[0].toLowerCase(Locale.ROOT))) out.add(x);
            return out;
        }
        String sub = a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("troll")) return trollCommand.tab(s, Arrays.copyOfRange(a, 1, a.length));
        if (a.length == 2 && (sub.equals("logs") || sub.equals("inspect") || sub.equals("mods"))) {
            for (Player p : Bukkit.getOnlinePlayers())
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(p.getName());
            return out;
        }
        if (a.length == 2 && sub.equals("preview")) {
            for (String x : new String[]{"kick", "ban", "tempban"}) if (x.startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(x);
        } else if (a.length == 2 && sub.equals("unban")) {
            for (PunishmentManager.BanRecord r : punishments.activeBans())
                if (r.name().toLowerCase(Locale.ROOT).startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(r.name());
        } else if (a.length == 2 && (sub.equals("info") || sub.equals("reset") || sub.equals("kick") || sub.equals("ban"))) {
            for (Player p : Bukkit.getOnlinePlayers())
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(p.getName());
        } else if (a.length == 3 && sub.equals("ban")) {
            for (String x : new String[]{"perm", "1h", "12h", "1d", "7d", "30d"}) if (x.startsWith(a[2].toLowerCase(Locale.ROOT))) out.add(x);
        }
        return out;
    }
}
