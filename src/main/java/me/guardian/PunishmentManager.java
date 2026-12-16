package me.guardian;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Professional kick / ban / tempban screens, a small ban store (bans.yml)
 * and the automatic punishment pipeline used by ViolationManager.
 */
public class PunishmentManager implements Listener {

    public record BanRecord(String name, String reason, String id, long issued, long expires, String staff) {
        boolean active() {
            return expires < 0 || System.currentTimeMillis() < expires;
        }
    }

    private static final String ID_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final SecureRandom rnd = new SecureRandom();
    private final GuardPlugin plugin;
    private final Map<UUID, BanRecord> bans = new ConcurrentHashMap<>();
    private final Object ioLock = new Object();
    private final File file;

    public PunishmentManager(GuardPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "bans.yml");
        load();
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    private static String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s);
    }

    // ------------------------------------------------------------------ storage

    private void load() {
        bans.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection s = y.getConfigurationSection("bans");
        if (s == null) return;
        for (String key : s.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                ConfigurationSection b = s.getConfigurationSection(key);
                if (b == null) continue;
                bans.put(id, new BanRecord(b.getString("name", "?"), b.getString("reason", "Unfair Advantage"),
                        b.getString("id", "?"), b.getLong("issued"), b.getLong("expires", -1), b.getString("staff", "Guardian")));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, BanRecord> en : bans.entrySet()) {
            String p = "bans." + en.getKey() + ".";
            BanRecord r = en.getValue();
            y.set(p + "name", r.name());
            y.set(p + "reason", r.reason());
            y.set(p + "id", r.id());
            y.set(p + "issued", r.issued());
            y.set(p + "expires", r.expires());
            y.set(p + "staff", r.staff());
        }
        String data = y.saveToString();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            synchronized (ioLock) {
                try {
                    plugin.getDataFolder().mkdirs();
                    Files.writeString(file.toPath(), data, StandardCharsets.UTF_8);
                } catch (IOException ex) {
                    plugin.getLogger().warning("Could not save bans.yml: " + ex.getMessage());
                }
            }
        });
    }

    public void reload() {
        load();
    }

    // ------------------------------------------------------------------ helpers

    public String newCaseId() {
        StringBuilder sb = new StringBuilder(cfg().getString("punishments.case-id-prefix", "GAC-"));
        for (int i = 0; i < 6; i++) sb.append(ID_CHARS.charAt(rnd.nextInt(ID_CHARS.length())));
        return sb.toString();
    }

    public String reasonFor(String check) {
        if (check == null) return cfg().getString("reasons.default", "Unfair Advantage");
        return cfg().getString("reasons." + check, cfg().getString("reasons.default", "Unfair Advantage"));
    }

    /** Parses 30s, 15m, 12h, 7d, 2w, 1mo, perm. Returns -1 for permanent, -2 when invalid. */
    public static long parseDuration(String s) {
        if (s == null) return -2;
        s = s.trim().toLowerCase(Locale.ROOT);
        if (s.equals("perm") || s.equals("permanent") || s.equals("forever")) return -1;
        long total = 0;
        StringBuilder num = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isDigit(ch)) { num.append(ch); continue; }
            if (num.length() == 0) return -2;
            long n = Long.parseLong(num.toString());
            num.setLength(0);
            long unit;
            if (ch == 'm' && i + 1 < s.length() && s.charAt(i + 1) == 'o') { unit = 2_592_000_000L; i++; }
            else switch (ch) {
                case 's' -> unit = 1000L;
                case 'm' -> unit = 60_000L;
                case 'h' -> unit = 3_600_000L;
                case 'd' -> unit = 86_400_000L;
                case 'w' -> unit = 604_800_000L;
                case 'y' -> unit = 31_536_000_000L;
                default -> { return -2; }
            }
            total += n * unit;
        }
        if (num.length() > 0 || total <= 0) return -2;
        return total;
    }

    public static String formatDuration(long ms) {
        if (ms < 0) return "Permanent";
        long s = Math.max(1, ms / 1000);
        long d = s / 86400, h = (s % 86400) / 3600, m = (s % 3600) / 60;
        List<String> parts = new ArrayList<>();
        if (d > 0) parts.add(d + (d == 1 ? " day" : " days"));
        if (h > 0) parts.add(h + (h == 1 ? " hour" : " hours"));
        if (m > 0 && d == 0) parts.add(m + (m == 1 ? " minute" : " minutes"));
        if (parts.isEmpty()) parts.add(s + " seconds");
        return String.join(", ", parts);
    }

    private String date(long millis) {
        String pattern = cfg().getString("screens.date-format", "dd MMM yyyy, HH:mm");
        try {
            return new SimpleDateFormat(pattern, Locale.ENGLISH).format(new Date(millis));
        } catch (IllegalArgumentException ex) {
            return new SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.ENGLISH).format(new Date(millis));
        }
    }

    /** Builds a multi-line screen from screens.<type> in config.yml. */
    public String screen(String type, String player, String reason, String check, String id, String staff,
                         long issued, long expires) {
        List<String> lines = cfg().getStringList("screens." + type);
        if (lines.isEmpty()) lines = List.of("&cYou have been removed from this server.", "", "&7Reason: &f%reason%");
        String remaining = expires < 0 ? "Permanent" : formatDuration(expires - System.currentTimeMillis());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i)
                    .replace("%player%", player)
                    .replace("%reason%", reason)
                    .replace("%check%", check == null ? "Manual" : check)
                    .replace("%id%", id)
                    .replace("%staff%", staff)
                    .replace("%date%", date(issued))
                    .replace("%expires%", expires < 0 ? "Never" : date(expires))
                    .replace("%duration%", remaining)
                    .replace("%appeal%", cfg().getString("screens.appeal", "Contact the server staff"))
                    .replace("%server%", cfg().getString("screens.server-name", "Our Server"));
            sb.append(color(l));
            if (i < lines.size() - 1) sb.append('\n');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ actions

    public void kick(Player p, String reason, String staff, String check) {
        String id = newCaseId();
        long now = System.currentTimeMillis();
        p.kickPlayer(screen("kick", p.getName(), reason, check, id, staff, now, -1));
        log("KICK " + id + " " + p.getName() + " reason=" + reason + " by=" + staff);
        announce("kick", p.getName(), reason, check, -1);
    }

    /** @param duration millis, or -1 for permanent */
    public String ban(UUID uuid, String name, String reason, long duration, String staff, String check) {
        String id = newCaseId();
        long now = System.currentTimeMillis();
        long expires = duration < 0 ? -1 : now + duration;
        bans.put(uuid, new BanRecord(name, reason, id, now, expires, staff));
        save();
        Player online = Bukkit.getPlayer(uuid);
        String type = expires < 0 ? "ban" : "tempban";
        if (online != null) online.kickPlayer(screen(type, name, reason, check, id, staff, now, expires));
        log((expires < 0 ? "BAN " : "TEMPBAN ") + id + " " + name + " reason=" + reason + " by=" + staff
                + (expires < 0 ? "" : " for " + formatDuration(duration)));
        announce(type, name, reason, check, duration);
        return id;
    }

    public boolean unban(String name) {
        for (Map.Entry<UUID, BanRecord> en : bans.entrySet()) {
            if (en.getValue().name().equalsIgnoreCase(name)) {
                bans.remove(en.getKey());
                save();
                log("UNBAN " + en.getValue().name());
                return true;
            }
        }
        return false;
    }

    public List<BanRecord> activeBans() {
        List<BanRecord> out = new ArrayList<>();
        for (BanRecord r : bans.values()) if (r.active()) out.add(r);
        return out;
    }

    private void announce(String type, String player, String reason, String check, long duration) {
        if (!cfg().getBoolean("punishments.broadcast.enabled", true)) return;
        String raw = cfg().getString("punishments.broadcast." + type);
        if (raw == null || raw.isEmpty()) return;
        String msg = color(raw.replace("%player%", player).replace("%reason%", reason)
                .replace("%check%", check == null ? "Manual" : check)
                .replace("%duration%", formatDuration(duration)));
        for (String line : msg.split("\n")) Bukkit.broadcastMessage(line);
    }

    private void log(String line) {
        plugin.getLogger().info(line);
        plugin.violations().logLine(line);
    }

    /** Called by ViolationManager (main thread) when a check reaches its max VL. */
    public void autoPunish(Player p, String check, double vl) {
        FileConfiguration c = cfg();
        // Backwards compatible per-check commands
        if (c.isList("checks." + check + ".commands")) {
            runCommands(c.getStringList("checks." + check + ".commands"), p, check, vl);
            return;
        }
        String action = c.getString("checks." + check + ".action", c.getString("punishments.action", "kick"))
                .toLowerCase(Locale.ROOT);
        String reason = reasonFor(check);
        switch (action) {
            case "command", "commands" -> runCommands(c.getStringList("punishments.commands"), p, check, vl);
            case "ban" -> ban(p.getUniqueId(), p.getName(), reason, -1, "Guardian", check);
            case "tempban" -> {
                long d = parseDuration(c.getString("punishments.tempban-duration", "7d"));
                ban(p.getUniqueId(), p.getName(), reason, d == -2 ? 604_800_000L : d, "Guardian", check);
            }
            case "none", "alert", "alerts" -> { }
            default -> kick(p, reason, "Guardian", check);
        }
    }

    private void runCommands(List<String> cmds, Player p, String check, double vl) {
        for (String raw : cmds) {
            String cmd = color(raw.replace("%player%", p.getName())
                    .replace("%check%", check)
                    .replace("%vl%", Util.f(vl)));
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
            } catch (Exception ex) {
                plugin.getLogger().warning("Punishment command failed: " + cmd);
            }
        }
    }

    public void preview(CommandSender s, String type) {
        long now = System.currentTimeMillis();
        long exp = type.equals("tempban") ? now + 604_800_000L : -1;
        String text = screen(type, s.getName(), reasonFor("speed"), "speed", newCaseId(), "Guardian", now, exp);
        s.sendMessage(color("&8&m                                                  "));
        for (String l : text.split("\n")) s.sendMessage(l);
        s.sendMessage(color("&8&m                                                  "));
    }

    // ------------------------------------------------------------------ login enforcement

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        BanRecord r = bans.get(e.getUniqueId());
        if (r == null) return;
        if (!r.active()) {
            bans.remove(e.getUniqueId());
            Bukkit.getScheduler().runTask(plugin, this::save);
            return;
        }
        e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED,
                screen(r.expires() < 0 ? "ban" : "tempban", r.name(), r.reason(), null, r.id(), r.staff(),
                        r.issued(), r.expires()));
    }

    @SuppressWarnings("deprecation")
    public OfflinePlayer offline(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        return Bukkit.getOfflinePlayer(name);
    }
}
