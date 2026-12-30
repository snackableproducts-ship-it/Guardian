package me.guardian;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mod checker: on join, shows staff the player's client (brand) and every mod the server can see
 * through registered network channels. Optionally kicks/alerts for blocked mods.
 * Mods that never talk to the server (e.g. pure visual mods) are invisible to any server plugin.
 */
public class ModChecker implements Listener {

    /** channel namespace / brand keyword -> readable name. "!" prefix marks known cheat tools. */
    private static final Map<String, String> KNOWN = new LinkedHashMap<>();

    static {
        String[][] m = {
                {"fabric", "Fabric API"}, {"fml", "Forge"}, {"forge", "Forge"}, {"neoforge", "NeoForge"}, {"quilt", "Quilt"},
                {"xaerominimap", "Xaero's Minimap"}, {"xaeroworldmap", "Xaero's World Map"}, {"journeymap", "JourneyMap"},
                {"voxelmap", "VoxelMap"}, {"voicechat", "Simple Voice Chat"}, {"plasmo", "Plasmo Voice"},
                {"appleskin", "AppleSkin"}, {"jei", "JEI"}, {"roughlyenoughitems", "REI"}, {"rei", "REI"}, {"emi", "EMI"},
                {"jade", "Jade"}, {"waila", "WAILA"}, {"wthit", "WTHIT"}, {"servux", "Servux (Litematica/MiniHUD)"},
                {"litematica", "Litematica"}, {"minihud", "MiniHUD"}, {"tweakeroo", "Tweakeroo"}, {"worldedit", "WorldEdit CUI"},
                {"axiom", "Axiom"}, {"replaymod", "Replay Mod"}, {"essential", "Essential"}, {"lunar", "Lunar Client"},
                {"apollo", "Lunar Client"}, {"badlion", "Badlion Client"}, {"blc", "Badlion Client"}, {"feather", "Feather Client"},
                {"labymod", "LabyMod"}, {"noxesium", "Noxesium"}, {"bettercombat", "Better Combat"}, {"figura", "Figura"},
                {"emotecraft", "Emotecraft"}, {"skinshuffle", "SkinShuffle"}, {"flashback", "Flashback"}, {"distanthorizons", "Distant Horizons"},
                {"bobby", "Bobby"}, {"carpet", "Carpet"}, {"syncmatica", "Syncmatica"}, {"geyser", "Bedrock (Geyser)"},
                {"floodgate", "Bedrock (Floodgate)"}, {"xmcore", "XMCore"}, {"melodify", "Melodify"},
                {"meteor", "!Meteor Client"}, {"wurst", "!Wurst"}, {"liquidbounce", "!LiquidBounce"}, {"aristois", "!Aristois"},
                {"impact", "!Impact"}, {"future", "!Future Client"}, {"rusherhack", "!RusherHack"}, {"thunderhack", "!ThunderHack"},
                {"baritone", "!Baritone"}, {"inertia", "!Inertia"}, {"bleachhack", "!BleachHack"}, {"sigma", "!Sigma"},
                {"vape", "!Vape"}, {"novoline", "!Novoline"}, {"salhack", "!SalHack"}, {"kami", "!KAMI"}, {"lambda", "!Lambda"},
        };
        for (String[] e : m) KNOWN.put(e[0], e[1]);
    }

    private static final Set<String> BRANDS = Set.of("fabric", "forge", "neoforge", "quilt", "lunar", "feather",
            "badlion", "labymod", "geyser", "floodgate", "essential");

    public record Report(String brand, Set<String> mods, Set<String> cheats, Set<String> channels) { }

    private final GuardPlugin plugin;
    private final Map<UUID, BukkitTask> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Report> reports = new ConcurrentHashMap<>();

    public ModChecker(GuardPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean on(String k, boolean def) {
        return plugin.getConfig().getBoolean("mod-checker." + k, def);
    }

    // ------------------------------------------------------------------ detection

    public Report scan(Player p) {
        String brand;
        try {
            brand = p.getClientBrandName();
        } catch (Throwable t) {
            brand = null;
        }
        if (brand == null || brand.isBlank()) brand = "unknown";
        Set<String> channels = new TreeSet<>(p.getListeningPluginChannels());
        Set<String> mods = new LinkedHashSet<>();
        Set<String> cheats = new LinkedHashSet<>();
        String b = brand.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> k : KNOWN.entrySet()) {
            // brands: only clear client names, so short keys like "rei" can't match by accident
            boolean brandKey = BRANDS.contains(k.getKey()) || k.getValue().startsWith("!");
            if (brandKey && b.contains(k.getKey())) add(k.getValue(), mods, cheats);
        }
        Set<String> unknownNs = new TreeSet<>();
        for (String ch : channels) {
            String ns = ch.contains(":") ? ch.substring(0, ch.indexOf(':')).toLowerCase(Locale.ROOT) : ch.toLowerCase(Locale.ROOT);
            if (ns.equals("minecraft") || ns.equals("bungeecord") || ns.equals("velocity") || ns.equals("paper")
                    || ns.equals("vv") || ns.equals("viaversion") || ns.equals("c")) continue; // server-side / common channels
            String found = null;
            for (Map.Entry<String, String> k : KNOWN.entrySet()) {
                boolean cheat = k.getValue().startsWith("!");
                if (ns.equals(k.getKey()) || ns.startsWith(k.getKey() + "-") || ns.startsWith(k.getKey() + "_")
                        || (!cheat && k.getKey().length() >= 5 && ns.contains(k.getKey()))) { found = k.getValue(); break; }
            }
            if (found != null) add(found, mods, cheats);
            else unknownNs.add(ns);
        }
        for (String ns : unknownNs) mods.add(ns + " (unknown mod)");
        // custom blocked keywords from config also count as cheats
        for (String kw : plugin.getConfig().getStringList("mod-checker.blocked")) {
            String k = kw.toLowerCase(Locale.ROOT);
            if (k.isBlank()) continue;
            if (b.contains(k)) cheats.add(kw + " (brand)");
            for (String ch : channels) if (ch.toLowerCase(Locale.ROOT).contains(k)) cheats.add(kw + " (" + ch + ")");
        }
        Report r = new Report(brand, mods, cheats, channels);
        reports.put(p.getUniqueId(), r);
        return r;
    }

    private static void add(String name, Set<String> mods, Set<String> cheats) {
        if (name.startsWith("!")) cheats.add(name.substring(1));
        else mods.add(name);
    }

    public Report last(UUID id) {
        return reports.get(id);
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        if (!on("enabled", true)) return;
        schedule(e.getPlayer(), 50L); // brand and channels arrive during/just after login
    }

    /** Mods can register channels a bit later; re-check once shortly after the last registration. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRegister(PlayerRegisterChannelEvent e) {
        if (!on("enabled", true)) return;
        if (reports.containsKey(e.getPlayer().getUniqueId())) schedule(e.getPlayer(), 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        BukkitTask t = pending.remove(e.getPlayer().getUniqueId());
        if (t != null) t.cancel();
    }

    private void schedule(Player p, long delay) {
        BukkitTask old = pending.remove(p.getUniqueId());
        if (old != null) old.cancel();
        pending.put(p.getUniqueId(), Bukkit.getScheduler().runTaskLater(plugin, () -> {
            pending.remove(p.getUniqueId());
            if (!p.isOnline()) return;
            Report before = reports.get(p.getUniqueId());
            Report r = scan(p);
            if (before != null && before.channels().equals(r.channels()) && before.brand().equals(r.brand())) return;
            announce(p, r);
        }, delay));
    }

    private void announce(Player p, Report r) {
        plugin.activity().add(p, ActivityLog.Kind.SESSION, "client " + r.brand() + " | mods: "
                + (r.mods().isEmpty() ? "none visible" : String.join(", ", r.mods()))
                + (r.cheats().isEmpty() ? "" : " | CHEAT TOOLS: " + String.join(", ", r.cheats())));
        plugin.getLogger().info("[Mods] " + p.getName() + " - " + r.brand() + " - " + r.mods() + (r.cheats().isEmpty() ? "" : " CHEATS " + r.cheats()));

        boolean vanilla = r.mods().isEmpty() && r.cheats().isEmpty() && r.brand().equalsIgnoreCase("vanilla");
        if (on("alert-staff", true) && (!vanilla || on("show-vanilla", false))) {
            Component line = line(p.getName(), r);
            for (Player s : Bukkit.getOnlinePlayers()) if (s.hasPermission("guardian.mods")) s.sendMessage(line);
        }

        if (!r.cheats().isEmpty() && !p.hasPermission("guardian.bypass")) {
            String action = plugin.getConfig().getString("mod-checker.blocked-action", "kick").toLowerCase(Locale.ROOT);
            if (action.equals("kick")) {
                String reason = plugin.getConfig().getString("mod-checker.kick-reason", "Disallowed client modification") + ": "
                        + String.join(", ", r.cheats());
                plugin.punishments().kick(p, reason, "Guardian", "modchecker");
            }
        }
    }

    private Component line(String name, Report r) {
        LegacyComponentSerializer lc = LegacyComponentSerializer.legacyAmpersand();
        String prefix = plugin.getConfig().getString("prefix", "&8[&bGuardian&8] ");
        String mods = r.mods().isEmpty() ? "&7no mods visible" : "&f" + String.join("&7, &f", r.mods());
        String text = prefix + "&b" + name + " &7joined with &e" + r.brand() + " &8| " + mods
                + (r.cheats().isEmpty() ? "" : " &8| &c&lCHEAT: &c" + String.join(", ", r.cheats()));
        List<String> hover = new ArrayList<>();
        hover.add("&bClient brand: &f" + r.brand());
        hover.add("&bRegistered channels (" + r.channels().size() + "):");
        int i = 0;
        for (String ch : r.channels()) { if (i++ >= 30) { hover.add("&8 ...and " + (r.channels().size() - 30) + " more"); break; } hover.add("&8 - &7" + ch); }
        if (r.channels().isEmpty()) hover.add("&8 none");
        return lc.deserialize(text).hoverEvent(HoverEvent.showText(lc.deserialize(String.join("\n", hover))));
    }

    /** /gac mods <player> */
    public void command(CommandSender s, String[] a) {
        if (a.length < 2) {
            s.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize("&cUsage: /gac mods <player>"));
            return;
        }
        Player t = Bukkit.getPlayerExact(a[1]);
        if (t == null) {
            s.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize("&cPlayer not online."));
            return;
        }
        Report r = scan(t);
        s.sendMessage(line(t.getName(), r));
        if (!(s instanceof Player)) {
            s.sendMessage("Channels: " + (r.channels().isEmpty() ? "none" : String.join(", ", r.channels())));
        }
    }
}
