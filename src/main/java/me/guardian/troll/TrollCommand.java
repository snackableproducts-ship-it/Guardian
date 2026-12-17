package me.guardian.troll;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Handles /gac troll [help|reload|presets|history|stop|<player>]. */
public class TrollCommand {
    private final TrollManager m;

    public TrollCommand(TrollManager m) {
        this.m = m;
    }

    private void send(CommandSender s, String text) {
        s.sendMessage(Text.c(m.cfg().msg("prefix", "&8[&bGAC Troll&8] ") + text));
    }

    /** @param a arguments after "troll" */
    public void handle(CommandSender s, String[] a) {
        try {
            handleUnsafe(s, a);
        } catch (Throwable ex) {
            m.plugin().getLogger().log(java.util.logging.Level.SEVERE, "Troll command error", ex);
            send(s, "&cSomething went wrong: &f" + ex.getClass().getSimpleName()
                    + (ex.getMessage() == null ? "" : ": " + ex.getMessage()) + " &7(full error in console)");
        }
    }

    private void handleUnsafe(CommandSender s, String[] a) {
        if (!(s instanceof Player p)) {
            if (a.length > 0 && a[0].equalsIgnoreCase("reload")) {
                m.reload();
                send(s, "&aTroll configuration reloaded.");
            } else send(s, "&cThe troll menu can only be opened in-game.");
            return;
        }
        if (!p.hasPermission(TrollPermissions.BASE)) {
            send(p, "&cYou don't have permission to use the troll menu.");
            return;
        }
        if (a.length == 0) {
            m.menu().openMain(p);
            return;
        }
        String sub = a[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "help" -> help(p);
            case "reload" -> {
                if (!p.hasPermission(TrollPermissions.ADMIN)) { send(p, "&cYou need &fgac.troll.admin&c."); return; }
                m.reload();
                send(p, "&aTroll configuration reloaded.");
            }
            case "presets" -> m.menu().openPresets(p, false, 0);
            case "custom" -> m.menu().openPresets(p, true, 0);
            case "settings" -> m.menu().openSettings(p);
            case "history" -> {
                if (!p.hasPermission(TrollPermissions.ADMIN)) { send(p, "&cYou need &fgac.troll.admin&c."); return; }
                List<String> h = m.history();
                int page = a.length > 1 ? Math.max(1, TrollManager.parseInt(a[1], 1)) : 1;
                int pages = Math.max(1, (h.size() + 9) / 10);
                page = Math.min(page, pages);
                send(p, "&7Troll history &8(&f" + page + "&8/&f" + pages + "&8)");
                if (h.isEmpty()) send(p, "&8Nothing yet.");
                for (int i = (page - 1) * 10; i < Math.min(h.size(), page * 10); i++) p.sendMessage(Text.c("&8 • &7" + h.get(i)));
            }
            case "stop" -> {
                if (!p.hasPermission(TrollPermissions.CHAOS)) { send(p, "&cYou need &fgac.troll.chaos&c."); return; }
                send(p, "&cStopped trolls on &f" + m.stopAll() + " &cplayer(s).");
            }
            default -> {
                Player t = Bukkit.getPlayerExact(a[0]);
                if (t == null) {
                    List<Player> matches = new ArrayList<>();
                    for (Player o : Bukkit.getOnlinePlayers())
                        if (o.getName().toLowerCase(Locale.ROOT).startsWith(sub)) matches.add(o);
                    if (matches.size() == 1) t = matches.get(0);
                }
                if (t == null) {
                    send(p, "&cNo online player called &f" + a[0] + "&c. Try &f/gac troll help&c.");
                    return;
                }
                if (!m.canTarget(p, t)) {
                    send(p, "&c" + t.getName() + " is protected from trolls.");
                    return;
                }
                m.selection(p).clear();
                m.selection(p).add(t.getUniqueId());
                send(p, "&7Target set to &f" + t.getName() + "&7.");
                m.menu().openMain(p);
            }
        }
    }

    private void help(Player p) {
        send(p, "&f&lTroll Menu Commands");
        p.sendMessage(Text.c("&8 • &f/gac troll &7- open the menu"));
        p.sendMessage(Text.c("&8 • &f/gac troll <player> &7- open with a target"));
        p.sendMessage(Text.c("&8 • &f/gac troll presets &7- saved presets"));
        p.sendMessage(Text.c("&8 • &f/gac troll custom &7- your custom trolls"));
        p.sendMessage(Text.c("&8 • &f/gac troll history [page] &7- recent trolls"));
        p.sendMessage(Text.c("&8 • &f/gac troll stop &7- emergency stop"));
        p.sendMessage(Text.c("&8 • &f/gac troll settings &7- settings menu"));
        p.sendMessage(Text.c("&8 • &f/gac troll reload &7- reload troll files"));
    }

    public List<String> tab(CommandSender s, String[] a) {
        List<String> out = new ArrayList<>();
        if (!s.hasPermission(TrollPermissions.BASE) || a.length != 1) return out;
        String pre = a[0].toLowerCase(Locale.ROOT);
        for (String x : new String[]{"help", "presets", "custom", "history", "stop", "settings", "reload"})
            if (x.startsWith(pre)) out.add(x);
        for (Player p : Bukkit.getOnlinePlayers())
            if (p.getName().toLowerCase(Locale.ROOT).startsWith(pre)) out.add(p.getName());
        return out;
    }
}
