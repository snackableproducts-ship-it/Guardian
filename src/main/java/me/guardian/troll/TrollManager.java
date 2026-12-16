package me.guardian.troll;

import me.guardian.GuardPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** State, scheduling, cooldowns, presets, chaos mode and cleanup for the troll menu. */
public class TrollManager implements Listener {

    public static final int HISTORY_MAX = 200;

    private final GuardPlugin plugin;
    private final TrollConfig cfg;
    private final Map<String, TrollAction> actions = new LinkedHashMap<>();
    private final Map<UUID, Set<UUID>> selections = new HashMap<>();
    private final Map<UUID, Map<String, Long>> cooldowns = new HashMap<>();
    private final Map<UUID, List<BukkitTask>> tasks = new HashMap<>();
    private final Map<UUID, Set<PotionEffectType>> applied = new HashMap<>();
    private final Set<UUID> chaos = new HashSet<>();
    private final Deque<String> history = new ArrayDeque<>();
    private final Map<UUID, Consumer<String>> chatInput = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> chatTimeouts = new HashMap<>();
    final Random rnd = new Random();
    private TrollMenu menu;

    public TrollManager(GuardPlugin plugin) {
        this.plugin = plugin;
        this.cfg = new TrollConfig(plugin);
        TrollActions.register(this);
        this.menu = new TrollMenu(plugin, this);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getPluginManager().registerEvents(menu, plugin);
    }

    public GuardPlugin plugin() { return plugin; }
    public TrollConfig cfg() { return cfg; }
    public TrollMenu menu() { return menu; }

    public void reload() {
        cfg.reload();
    }

    void add(TrollAction a) {
        actions.put(a.id(), a);
    }

    public TrollAction action(String id) {
        return actions.get(id);
    }

    public List<TrollAction> actions(String category) {
        List<TrollAction> out = new ArrayList<>();
        for (TrollAction a : actions.values())
            if (a.category().equals(category) && cfg.featureEnabled(a.id())) out.add(a);
        return out;
    }

    public Collection<TrollAction> allActions() {
        return actions.values();
    }

    // ---------------------------------------------------------------- messaging

    public void tell(Player p, String key, String def, String... repl) {
        String s = cfg.msg(key, def);
        for (int i = 0; i + 1 < repl.length; i += 2) s = s.replace(repl[i], repl[i + 1]);
        String prefix = cfg.settingBool("prefix-messages", true) ? cfg.msg("prefix", "&8[&bGAC Troll&8] ") : "";
        p.sendMessage(Text.c(prefix + s));
    }

    public String pick(String listKey, String def) {
        List<String> l = cfg.list(listKey);
        return l.isEmpty() ? def : l.get(rnd.nextInt(l.size()));
    }

    // ---------------------------------------------------------------- selection

    public Set<UUID> selection(Player admin) {
        return selections.computeIfAbsent(admin.getUniqueId(), k -> new LinkedHashSet<>());
    }

    public List<Player> targets(Player admin) {
        List<Player> out = new ArrayList<>();
        Iterator<UUID> it = selection(admin).iterator();
        while (it.hasNext()) {
            Player p = Bukkit.getPlayer(it.next());
            if (p == null || !p.isOnline()) it.remove();
            else out.add(p);
        }
        return out;
    }

    public boolean canTarget(Player admin, Player target) {
        if (target == null || !target.isOnline()) return false;
        if (!cfg.settingBool("exempt-protection", true)) return true;
        return !target.hasPermission(TrollPermissions.EXEMPT) || admin.hasPermission(TrollPermissions.ADMIN)
                || admin.equals(target);
    }

    // ---------------------------------------------------------------- execution

    /** Validates permission, cooldown and targets, then runs an action. */
    public void execute(Player admin, TrollAction a) {
        if (!admin.hasPermission(TrollPermissions.category(a.category()))) {
            tell(admin, "no-permission", "&cYou don't have permission for that.");
            return;
        }
        if (!cfg.featureEnabled(a.id())) {
            tell(admin, "feature-disabled", "&cThat feature is disabled.");
            return;
        }
        List<Player> targets = targets(admin);
        if (targets.isEmpty()) {
            tell(admin, "no-target", "&eSelect at least one player first.");
            menu.openPlayers(admin, 0, null);
            return;
        }
        if (!checkCooldown(admin, a.id(), cfg.cooldown())) return;
        int done = 0;
        for (Player t : targets) {
            if (!canTarget(admin, t)) {
                tell(admin, "target-exempt", "&c%player% is protected from trolls.", "%player%", t.getName());
                continue;
            }
            try {
                a.handler().run(admin, t, this);
                done++;
            } catch (Exception ex) {
                plugin.getLogger().warning("Troll '" + a.id() + "' failed: " + ex);
            }
        }
        if (done > 0) {
            record(admin, a.id(), targets);
            tell(admin, "executed", "&aRan &f%troll% &aon &f%count% &aplayer(s).",
                    "%troll%", Text.c(a.name()), "%count%", String.valueOf(done));
        }
    }

    public boolean checkCooldown(Player admin, String key, int seconds) {
        if (seconds <= 0 || admin.hasPermission(TrollPermissions.ADMIN)) return true;
        Map<String, Long> m = cooldowns.computeIfAbsent(admin.getUniqueId(), k -> new HashMap<>());
        long now = System.currentTimeMillis();
        Long until = m.get(key);
        if (until != null && until > now) {
            tell(admin, "cooldown", "&cWait &f%s%s &cbefore using that again.",
                    "%s%", String.valueOf((until - now + 999) / 1000));
            return false;
        }
        m.put(key, now + seconds * 1000L);
        return true;
    }

    public void record(Player admin, String what, Collection<Player> targets) {
        List<String> names = new ArrayList<>();
        for (Player t : targets) names.add(t.getName());
        String line = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " " + admin.getName()
                + " -> " + what + " -> " + String.join(", ", names);
        history.addFirst(line);
        while (history.size() > HISTORY_MAX) history.removeLast();
        plugin.violations().logLine("TROLL " + line);
    }

    public List<String> history() {
        return new ArrayList<>(history);
    }

    // ---------------------------------------------------------------- scheduling (all tracked per target)

    public void later(Player t, long delay, Runnable r) {
        BukkitTask task = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (t.isOnline()) r.run();
        }, Math.max(0, delay));
        track(t, task);
    }

    public void repeat(Player t, long period, int times, IntConsumer body) {
        BukkitRunnable br = new BukkitRunnable() {
            int i = 0;

            @Override
            public void run() {
                if (!t.isOnline() || i >= times) {
                    cancel();
                    return;
                }
                body.accept(i++);
            }
        };
        track(t, br.runTaskTimer(plugin, 0L, Math.max(1, period)));
    }

    private void track(Player t, BukkitTask task) {
        List<BukkitTask> l = tasks.computeIfAbsent(t.getUniqueId(), k -> new ArrayList<>());
        l.removeIf(x -> x.isCancelled() || !Bukkit.getScheduler().isQueued(x.getTaskId()));
        l.add(task);
    }

    public int activeTaskCount() {
        int n = 0;
        for (List<BukkitTask> l : tasks.values())
            for (BukkitTask t : l) if (!t.isCancelled() && Bukkit.getScheduler().isQueued(t.getTaskId())) n++;
        return n;
    }

    // ---------------------------------------------------------------- primitives used by actions

    public void effect(Player t, PotionEffectType type, int seconds) {
        if (type == null) return;
        t.addPotionEffect(new PotionEffect(type, Math.max(1, seconds) * 20, cfg.intensity(), false, false, true));
        applied.computeIfAbsent(t.getUniqueId(), k -> new HashSet<>()).add(type);
    }

    public static PotionEffectType effectType(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "glowing", "glow" -> PotionEffectType.GLOWING;
            case "blindness" -> PotionEffectType.BLINDNESS;
            case "nausea", "confusion" -> PotionEffectType.NAUSEA;
            case "darkness" -> PotionEffectType.DARKNESS;
            case "slowness" -> PotionEffectType.SLOWNESS;
            default -> null;
        };
    }

    public void sound(Player t, String key) {
        sound(t, key, cfg.volume(), cfg.pitch());
    }

    public void sound(Player t, String key, float volume, float pitch) {
        if (key == null || key.isEmpty()) return;
        t.playSound(t.getLocation(), key.toLowerCase(Locale.ROOT), volume, pitch);
    }

    public static Particle particle(String key) {
        if (key == null) return null;
        try {
            Particle p = Particle.valueOf(key.toUpperCase(Locale.ROOT));
            return p.getDataType() == Void.class ? p : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public void burst(Player t, String key, double mul) {
        Particle p = particle(key);
        if (p == null) return;
        int n = (int) Math.max(1, Math.min(150, cfg.density() * mul));
        Location l = t.getLocation().add(0, 1, 0);
        if (cfg.particlesPublic()) t.getWorld().spawnParticle(p, l, n, 0.5, 0.8, 0.5, 0.02);
        else t.spawnParticle(p, l, n, 0.5, 0.8, 0.5, 0.02);
    }

    /** Particles every 5 ticks for the given seconds. */
    public void particles(Player t, String key, int seconds) {
        repeat(t, 5, Math.max(1, seconds * 4), i -> {
            if (!plugin.isLagging()) burst(t, key, 0.35);
        });
    }

    private boolean actionBarSupported = true;

    /** Action bar on Spigot/Paper; plain CraftBukkit has no action-bar API, so fall back to a short title. */
    public void actionBar(Player t, String text) {
        if (actionBarSupported) {
            try {
                t.spigot().sendMessage(net.md_5.bungee.api.ChatMessageType.ACTION_BAR,
                        net.md_5.bungee.api.chat.TextComponent.fromLegacyText(text));
                return;
            } catch (Throwable unsupported) {
                actionBarSupported = false;
            }
        }
        t.sendTitle(" ", text, 0, 25, 5);
    }

    // ---------------------------------------------------------------- chaos mode

    public boolean inChaos(Player t) {
        return chaos.contains(t.getUniqueId());
    }

    public void startChaos(Player admin, Player t) {
        if (chaos.contains(t.getUniqueId())) return;
        if (chaos.size() >= cfg.chaosMax()) {
            tell(admin, "chaos-limit", "&cChaos limit reached (&f%max%&c players).", "%max%", String.valueOf(cfg.chaosMax()));
            return;
        }
        chaos.add(t.getUniqueId());
        List<String> pool = cfg.menu().getStringList("chaos.pool");
        if (pool.isEmpty()) pool = List.of("fake_achievement", "random_sound", "particle_heart", "random_chat");
        final List<String> finalPool = pool;
        long period = Math.max(10, 70 - cfg.chaosIntensity() * 12L);
        int times = (int) Math.max(1, cfg.chaosDuration() * 20L / period);
        repeat(t, period, times, i -> {
            if (!chaos.contains(t.getUniqueId())) return;
            if (i == times - 1) {
                chaos.remove(t.getUniqueId());
                tell(t, "chaos-end", "&7The chaos fades away...");
            }
            if (plugin.isLagging()) return; // performance guard
            TrollAction a = actions.get(finalPool.get(rnd.nextInt(finalPool.size())));
            if (a == null || a.category().equals("chaos") || a.global()) return;
            try {
                a.handler().run(admin, t, this);
            } catch (Exception ignored) {
            }
        });
    }

    public void stopTarget(UUID id) {
        chaos.remove(id);
        List<BukkitTask> l = tasks.remove(id);
        if (l != null) for (BukkitTask t : l) t.cancel();
        Set<PotionEffectType> fx = applied.remove(id);
        Player p = Bukkit.getPlayer(id);
        if (fx != null && p != null) for (PotionEffectType type : fx) p.removePotionEffect(type);
    }

    public int stopAll() {
        Set<UUID> ids = new HashSet<>(tasks.keySet());
        ids.addAll(applied.keySet());
        ids.addAll(chaos);
        for (UUID id : ids) stopTarget(id);
        return ids.size();
    }

    // ---------------------------------------------------------------- presets

    public ConfigurationSection preset(String key) {
        return cfg.presets().getConfigurationSection("presets." + key);
    }

    public List<String> presetKeys(boolean custom) {
        List<String> out = new ArrayList<>();
        ConfigurationSection s = cfg.presets().getConfigurationSection("presets");
        if (s == null) return out;
        for (String k : s.getKeys(false)) {
            boolean builtin = s.getBoolean(k + ".builtin", false);
            if (builtin != custom) out.add(k);
        }
        return out;
    }

    public List<String> steps(ConfigurationSection s) {
        List<String> steps = new ArrayList<>(s.getStringList("steps"));
        if (!steps.isEmpty()) return steps;
        int dur = s.getInt("duration", cfg.duration());
        String msg = s.getString("message", "");
        String sound = s.getString("sound", "");
        String particle = s.getString("particle", "");
        String effect = s.getString("effect", "");
        if (!msg.isEmpty()) steps.add("title:" + msg + "|");
        if (!msg.isEmpty()) steps.add("message:" + msg);
        if (!sound.isEmpty()) steps.add("sound:" + sound);
        if (!particle.isEmpty()) steps.add("particles:" + particle + ":" + dur);
        if (!effect.isEmpty()) steps.add("effect:" + effect + ":" + dur);
        return steps;
    }

    public void runPreset(Player admin, String key) {
        ConfigurationSection s = preset(key);
        if (s == null) {
            tell(admin, "preset-missing", "&cThat preset doesn't exist.");
            return;
        }
        String perm = s.getString("permission", TrollPermissions.PRESETS);
        if (!admin.hasPermission(TrollPermissions.PRESETS) || (!perm.isEmpty() && !admin.hasPermission(perm))) {
            tell(admin, "no-permission", "&cYou don't have permission for that.");
            return;
        }
        List<Player> targets;
        String mode = s.getString("target", "selected").toLowerCase(Locale.ROOT);
        if (mode.equals("self")) targets = List.of(admin);
        else if (mode.equals("all")) {
            if (!admin.hasPermission(TrollPermissions.ADMIN)) {
                tell(admin, "no-permission", "&cYou don't have permission for that.");
                return;
            }
            targets = new ArrayList<>(Bukkit.getOnlinePlayers());
        } else targets = targets(admin);
        if (targets.isEmpty()) {
            tell(admin, "no-target", "&eSelect at least one player first.");
            menu.openPlayers(admin, 0, null);
            return;
        }
        if (!checkCooldown(admin, "preset:" + key, s.getInt("cooldown", cfg.cooldown()))) return;
        List<String> steps = steps(s);
        List<Player> done = new ArrayList<>();
        for (Player t : targets) {
            if (!canTarget(admin, t)) continue;
            done.add(t);
            long delay = 0;
            for (String step : steps) {
                if (step.startsWith("wait:")) {
                    try {
                        delay += Long.parseLong(step.substring(5).trim());
                    } catch (NumberFormatException ignored) {
                    }
                    continue;
                }
                final long at = delay;
                later(t, at, () -> runStep(admin, t, step));
            }
        }
        if (!done.isEmpty()) {
            record(admin, "preset:" + key, done);
            tell(admin, "preset-run", "&aRunning preset &f%preset% &aon &f%count% &aplayer(s).",
                    "%preset%", Text.c(s.getString("name", key)), "%count%", String.valueOf(done.size()));
        }
    }

    private void runStep(Player admin, Player t, String step) {
        int c = step.indexOf(':');
        String type = c < 0 ? step : step.substring(0, c);
        String arg = c < 0 ? "" : step.substring(c + 1);
        switch (type.toLowerCase(Locale.ROOT)) {
            case "message" -> t.sendMessage(Text.fill(arg, t, admin));
            case "broadcast" -> Bukkit.broadcastMessage(Text.fill(arg, t, admin));
            case "title" -> {
                String[] parts = arg.split("\\|", 2);
                t.sendTitle(Text.fill(parts[0], t, admin), parts.length > 1 ? Text.fill(parts[1], t, admin) : "", 5, 40, 10);
            }
            case "actionbar" -> actionBar(t, Text.fill(arg, t, admin));
            case "sound" -> sound(t, arg);
            case "particles" -> {
                String[] parts = arg.split(":");
                int secs = parts.length > 1 ? parseInt(parts[1], 3) : 3;
                particles(t, parts[0], secs);
            }
            case "particle" -> burst(t, arg, 1);
            case "effect" -> {
                String[] parts = arg.split(":");
                effect(t, effectType(parts[0]), parts.length > 1 ? parseInt(parts[1], cfg.duration()) : cfg.duration());
            }
            case "action" -> runRaw(admin, t, arg);
            default -> runRaw(admin, t, step);
        }
    }

    private void runRaw(Player admin, Player t, String id) {
        TrollAction a = actions.get(id.trim());
        if (a != null && cfg.featureEnabled(a.id()) && admin.hasPermission(TrollPermissions.category(a.category()))) {
            a.handler().run(admin, t, this);
        }
    }

    static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    // ---------------------------------------------------------------- chat input

    public void ask(Player p, String prompt, Consumer<String> answer) {
        p.closeInventory();
        chatInput.put(p.getUniqueId(), answer);
        tell(p, "input-prompt", "%prompt% &8(type &7cancel&8 to abort)", "%prompt%", prompt);
        BukkitTask old = chatTimeouts.remove(p.getUniqueId());
        if (old != null) old.cancel();
        chatTimeouts.put(p.getUniqueId(), Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (chatInput.remove(p.getUniqueId()) != null && p.isOnline())
                tell(p, "input-timeout", "&7Input timed out.");
        }, 20L * 45));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent e) {
        Consumer<String> c = chatInput.remove(e.getPlayer().getUniqueId());
        if (c == null) return;
        e.setCancelled(true);
        String msg = e.getMessage();
        Bukkit.getScheduler().runTask(plugin, () -> {
            BukkitTask t = chatTimeouts.remove(e.getPlayer().getUniqueId());
            if (t != null) t.cancel();
            if (!e.getPlayer().isOnline()) return;
            if (msg.equalsIgnoreCase("cancel")) {
                tell(e.getPlayer(), "input-cancelled", "&7Cancelled.");
                return;
            }
            c.accept(msg);
        });
    }

    // ---------------------------------------------------------------- cleanup

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        stopTarget(id);
        selections.remove(id);
        cooldowns.remove(id);
        chatInput.remove(id);
        BukkitTask t = chatTimeouts.remove(id);
        if (t != null) t.cancel();
        for (Set<UUID> s : selections.values()) s.remove(id);
        menu.forget(id);
    }

    public void shutdown() {
        stopAll();
        for (BukkitTask t : chatTimeouts.values()) t.cancel();
        chatTimeouts.clear();
        chatInput.clear();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof TrollMenu.Menu) p.closeInventory();
        }
    }
}
