package me.guardian.troll;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Colour, placeholder and item helpers for the troll menu. */
public final class Text {
    private static Method papi;
    private static boolean papiChecked;

    private Text() {
    }

    public static String c(String s) {
        return s == null ? "" : ChatColor.translateAlternateColorCodes('&', s);
    }

    /** Replaces %player%/%admin%, runs PlaceholderAPI when installed, then colours. */
    public static String fill(String s, Player target, Player admin) {
        if (s == null) return "";
        if (target != null) s = s.replace("%player%", target.getName()).replace("%target%", target.getName());
        s = s.replace("%admin%", admin == null ? "Console" : admin.getName())
                .replace("%online%", String.valueOf(Bukkit.getOnlinePlayers().size()));
        return c(papi(target, s));
    }

    public static String papi(Player p, String s) {
        if (p == null || s == null) return s;
        if (!papiChecked) {
            papiChecked = true;
            if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
                try {
                    papi = Class.forName("me.clip.placeholderapi.PlaceholderAPI")
                            .getMethod("setPlaceholders", OfflinePlayer.class, String.class);
                } catch (Exception ignored) {
                    papi = null;
                }
            }
        }
        if (papi == null) return s;
        try {
            return (String) papi.invoke(null, p, s);
        } catch (Exception e) {
            return s;
        }
    }

    public static Material mat(String name, Material def) {
        if (name == null) return def;
        Material m = Material.matchMaterial(name.toUpperCase(Locale.ROOT));
        return m == null || !m.isItem() || m.isAir() ? def : m;
    }

    public static ItemStack item(Material m, String name, List<String> lore, boolean glow) {
        ItemStack is = new ItemStack(m == null ? Material.PAPER : m);
        ItemMeta im = is.getItemMeta();
        if (im != null) {
            im.setDisplayName(c(name));
            List<String> l = new ArrayList<>();
            if (lore != null) for (String s : lore) l.add(c(s));
            im.setLore(l);
            // Only the safe "hide" flags: hiding everything (incl. the whole tooltip) breaks some clients.
            for (ItemFlag f : ItemFlag.values()) {
                String n = f.name();
                if (n.equals("HIDE_ATTRIBUTES") || n.equals("HIDE_ENCHANTS") || n.equals("HIDE_UNBREAKABLE")
                        || n.equals("HIDE_ADDITIONAL_TOOLTIP")) {
                    try { im.addItemFlags(f); } catch (Throwable ignored) { }
                }
            }
            if (glow) im.setEnchantmentGlintOverride(true);
            is.setItemMeta(im);
        }
        return is;
    }
}
