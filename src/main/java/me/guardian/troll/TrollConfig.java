package me.guardian.troll;

import me.guardian.GuardPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/** Loads troll-menu.yml, troll-messages.yml and troll-presets.yml. */
public class TrollConfig {
    private final GuardPlugin plugin;
    private final Object ioLock = new Object();
    private YamlConfiguration menu, messages, presets;
    private File menuFile, presetsFile;

    public TrollConfig(GuardPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        menuFile = new File(plugin.getDataFolder(), "troll-menu.yml");
        presetsFile = new File(plugin.getDataFolder(), "troll-presets.yml");
        menu = load("troll-menu.yml");
        messages = load("troll-messages.yml");
        presets = load("troll-presets.yml");
    }

    private YamlConfiguration load(String name) {
        File f = new File(plugin.getDataFolder(), name);
        if (!f.exists()) plugin.saveResource(name, false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        InputStream in = plugin.getResource(name);
        if (in != null) {
            y.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
        }
        return y;
    }

    public YamlConfiguration menu() { return menu; }
    public YamlConfiguration messages() { return messages; }
    public YamlConfiguration presets() { return presets; }

    // ---------------------------------------------------------------- saving

    private void write(File f, String data) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            synchronized (ioLock) {
                try {
                    Files.writeString(f.toPath(), data, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    plugin.getLogger().warning("Could not save " + f.getName() + ": " + e.getMessage());
                }
            }
        });
    }

    public void saveMenu() { write(menuFile, menu.saveToString()); }
    public void savePresets() { write(presetsFile, presets.saveToString()); }

    // ---------------------------------------------------------------- settings

    public int setting(String key, int def) { return menu.getInt("settings." + key, def); }
    public String settingStr(String key, String def) { return menu.getString("settings." + key, def); }
    public boolean settingBool(String key, boolean def) { return menu.getBoolean("settings." + key, def); }
    public void set(String key, Object value) { menu.set("settings." + key, value); saveMenu(); }

    public float volume() { return Math.max(0.05f, setting("volume", 100) / 100f); }
    public float pitch() { return Math.max(0.5f, Math.min(2f, setting("pitch", 100) / 100f)); }
    public int density() { return Math.max(1, Math.min(80, setting("particle-density", 20))); }
    public boolean particlesPublic() { return settingStr("particle-visibility", "everyone").equalsIgnoreCase("everyone"); }
    public int duration() { return Math.max(1, Math.min(120, setting("effect-duration", 8))); }
    public int intensity() { return Math.max(0, Math.min(3, setting("effect-intensity", 0))); }
    public int cooldown() { return Math.max(0, setting("default-cooldown", 3)); }
    public int chaosDuration() { return Math.max(5, Math.min(300, setting("chaos-duration", 30))); }
    public int chaosIntensity() { return Math.max(1, Math.min(5, setting("chaos-intensity", 3))); }
    public int chaosMax() { return Math.max(1, setting("chaos-max-targets", 10)); }
    public int rows() { return Math.max(4, Math.min(6, setting("gui-rows", 6))); }
    public boolean glowIcons() { return settingStr("item-icons", "glow").equalsIgnoreCase("glow"); }
    public boolean compactLayout() { return settingStr("category-layout", "centered").equalsIgnoreCase("compact"); }

    public String theme() { return settingStr("theme", "dark"); }

    /** Accent colour code for the theme. */
    public String accent() {
        return menu.getString("themes." + theme() + ".accent", "&b");
    }

    public Material pane() {
        return Text.mat(menu.getString("themes." + theme() + ".pane"), Material.BLACK_STAINED_GLASS_PANE);
    }

    public String title(String key, String def) {
        return Text.c(menu.getString("titles." + key, def).replace("{a}", accent()));
    }

    public boolean featureEnabled(String id) {
        return menu.getBoolean("features." + id, true);
    }

    public ConfigurationSection itemOverride(String id) {
        return menu.getConfigurationSection("items." + id);
    }

    public String msg(String key, String def) {
        return messages.getString(key, def);
    }

    public List<String> list(String key) {
        return messages.getStringList(key);
    }
}
