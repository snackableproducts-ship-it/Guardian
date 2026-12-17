package me.guardian.troll;

import me.guardian.GuardPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** All inventory GUIs for the troll menu. Every click is cancelled; buttons are bound to raw slots of our own holder. */
public class TrollMenu implements Listener {

    /** Our own holder: nothing in these inventories can ever be taken, placed or dragged. */
    public static final class Menu implements InventoryHolder {
        final Map<Integer, Click> buttons = new HashMap<>();
        Inventory inv;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    @FunctionalInterface
    interface Click {
        void click(Player p, ClickType type);
    }

    /** Working copy for the custom troll creator. */
    static final class Draft {
        String key;
        String name = "&dMy Custom Troll";
        String description = "A troll made in-game";
        String target = "selected";
        String message = "&dYou've been trolled by %admin%!";
        String sound = "entity.creeper.primed";
        String particle = "HEART";
        String effect = "none";
        String icon = "NETHER_STAR";
        String permission = TrollPermissions.PRESETS;
        int duration = 5;
        int cooldown = 10;
    }

    private static final String[][] CATEGORIES = {
            {"visual", "ENDER_EYE", "&b&lVisual Trolls", "Fake messages, titles, glitches"},
            {"chat", "WRITABLE_BOOK", "&e&lChat Trolls", "Announcements, whispers, countdowns"},
            {"effects", "BREWING_STAND", "&d&lPlayer Effects", "Temporary, harmless effects"},
            {"sounds", "NOTE_BLOCK", "&a&lSound Trolls", "Spooky and silly sounds"},
            {"particles", "FIREWORK_STAR", "&6&lParticle Effects", "Particles around targets"},
            {"chaos", "TNT", "&c&lChaos Mode", "Random trolls on a timer"},
            {"custom", "NETHER_STAR", "&5&lCustom Trolls", "Build and save your own"},
            {"presets", "BOOKSHELF", "&3&lSaved Presets", "Ready-made troll combos"},
            {"players", "PLAYER_HEAD", "&f&lPlayer Selector", "Choose who gets trolled"},
            {"settings", "COMPARATOR", "&7&lSettings", "Theme, sizes, volumes, timers"},
    };

    private static final List<String> PARTICLE_CHOICES = List.of("HEART", "FLAME", "PORTAL", "CLOUD", "FIREWORK",
            "EXPLOSION", "ENCHANT", "NOTE", "END_ROD", "TOTEM_OF_UNDYING", "HAPPY_VILLAGER", "none");
    private static final List<String> EFFECT_CHOICES = List.of("none", "glowing", "blindness", "nausea", "darkness", "slowness");
    private static final List<String> ICON_CHOICES = List.of("NETHER_STAR", "CAKE", "TNT", "DIAMOND", "SLIME_BALL",
            "PUFFERFISH", "GOLDEN_APPLE", "CREEPER_HEAD", "JACK_O_LANTERN", "FIREWORK_ROCKET", "AMETHYST_SHARD");

    private final GuardPlugin plugin;
    private final TrollManager m;
    private final Map<UUID, Long> lastClick = new HashMap<>();
    private final Map<UUID, Draft> drafts = new HashMap<>();

    public TrollMenu(GuardPlugin plugin, TrollManager m) {
        this.plugin = plugin;
        this.m = m;
    }

    private TrollConfig cfg() {
        return m.cfg();
    }

    void forget(UUID id) {
        lastClick.remove(id);
        drafts.remove(id);
    }

    // ================================================================ building blocks

    private Menu create(String title, int rows) {
        Menu menu = new Menu();
        int size = rows * 9;
        menu.inv = Bukkit.createInventory(menu, size, title);
        ItemStack pane = Text.item(cfg().pane(), " ", List.of(), false);
        for (int i = 0; i < size; i++) {
            int r = i / 9, c = i % 9;
            if (r == 0 || r == rows - 1 || c == 0 || c == 8) menu.inv.setItem(i, pane);
        }
        return menu;
    }

    private static List<Integer> content(int rows) {
        List<Integer> out = new ArrayList<>();
        for (int r = 1; r < rows - 1; r++) for (int c = 1; c < 8; c++) out.add(r * 9 + c);
        return out;
    }

    private void button(Menu menu, int slot, ItemStack item, Click click) {
        menu.inv.setItem(slot, item);
        if (click != null) menu.buttons.put(slot, click);
    }

    private String a() {
        return cfg().accent();
    }

    private ItemStack icon(String key, Material def, String name, List<String> lore) {
        ConfigurationSection o = cfg().menu().getConfigurationSection("gui-items." + key);
        Material mat = def;
        if (o != null) {
            mat = Text.mat(o.getString("icon"), def);
            name = o.getString("name", name);
            if (o.isList("lore")) lore = o.getStringList("lore");
        }
        List<String> l = new ArrayList<>();
        for (String s : lore) l.add(s.replace("{a}", a()));
        return Text.item(mat, name.replace("{a}", a()), l, false);
    }

    private void open(Player p, Menu menu) {
        p.openInventory(menu.inv);
    }

    private void nav(Player p, Menu menu, int rows, Runnable back, int page, int pages, Runnable prev, Runnable next) {
        int base = (rows - 1) * 9;
        if (back != null)
            button(menu, base, icon("back", Material.ARROW, "{a}&l« Back", List.of("&7Return to the previous menu")), (pl, t) -> back.run());
        if (page > 0 && prev != null)
            button(menu, base + 3, icon("previous", Material.SPECTRAL_ARROW, "{a}‹ Previous Page",
                    List.of("&7Page &f" + page + "&7/&f" + pages)), (pl, t) -> prev.run());
        button(menu, base + 4, icon("close", Material.BARRIER, "&c&lClose", List.of("&7Close the menu")), (pl, t) -> pl.closeInventory());
        if (page + 1 < pages && next != null)
            button(menu, base + 5, icon("next", Material.SPECTRAL_ARROW, "{a}Next Page ›",
                    List.of("&7Page &f" + (page + 2) + "&7/&f" + pages)), (pl, t) -> next.run());
        if (p.hasPermission(TrollPermissions.CHAOS) && m.activeTaskCount() > 0)
            button(menu, base + 8, icon("emergency-stop", Material.RED_CONCRETE, "&4&l⚠ EMERGENCY STOP",
                    List.of("&7Cancels every running troll,", "&7chaos session and effect.")), (pl, t) -> emergency(pl));
    }

    private void header(Player p, Menu menu) {
        List<Player> targets = m.targets(p);
        List<String> lore = new ArrayList<>();
        if (targets.isEmpty()) lore.add("&7No targets selected.");
        else {
            lore.add("&7Targets (&f" + targets.size() + "&7):");
            for (int i = 0; i < Math.min(8, targets.size()); i++) lore.add("&8 • &f" + targets.get(i).getName());
            if (targets.size() > 8) lore.add("&8 ...and " + (targets.size() - 8) + " more");
        }
        lore.add("");
        lore.add("&8» " + a() + "Click to change targets");
        ItemStack head;
        if (targets.size() == 1) head = head(targets.get(0), a() + "&lTarget", lore);
        else head = Text.item(Material.PLAYER_HEAD, a() + "&lTargets", lore, false);
        button(menu, 4, head, (pl, t) -> openPlayers(pl, 0, null));
    }

    private ItemStack head(Player owner, String name, List<String> lore) {
        ItemStack it = Text.item(Material.PLAYER_HEAD, name, lore, false);
        if (it.getItemMeta() instanceof SkullMeta sm) {
            sm.setOwningPlayer(owner);
            it.setItemMeta(sm);
        }
        return it;
    }

    private void emergency(Player p) {
        if (!p.hasPermission(TrollPermissions.CHAOS)) {
            m.tell(p, "no-permission", "&cYou don't have permission for that.");
            return;
        }
        int n = m.stopAll();
        m.tell(p, "emergency-stop", "&c&lEMERGENCY STOP &7- cleared trolls on &f%count% &7player(s).", "%count%", String.valueOf(n));
        m.record(p, "EMERGENCY_STOP", List.of());
        openMain(p);
    }

    // ================================================================ main menu

    public void openMain(Player p) {
        if (!p.hasPermission(TrollPermissions.BASE)) {
            m.tell(p, "no-permission", "&cYou don't have permission for that.");
            return;
        }
        int rows = cfg().rows();
        Menu menu = create(cfg().title("main", "{a}&lGAC &8» &7Troll Menu"), rows);
        header(p, menu);
        List<Integer> slots = content(rows);
        int[] layout = cfg().compactLayout() || rows < 5
                ? new int[]{slots.get(0), slots.get(1), slots.get(2), slots.get(3), slots.get(4), slots.get(5), slots.get(6), slots.get(7), slots.get(8), slots.get(9)}
                : new int[]{10, 11, 12, 13, 14, 15, 16, 21, 22, 23};
        for (int i = 0; i < CATEGORIES.length; i++) {
            String[] c = CATEGORIES[i];
            String id = c[0];
            boolean allowed = id.equals("players") ? p.hasPermission(TrollPermissions.BASE)
                    : p.hasPermission(TrollPermissions.category(id));
            List<String> lore = new ArrayList<>();
            lore.add("&7" + c[3]);
            lore.add("");
            int count = m.actions(id).size();
            if (count > 0) lore.add("&8▪ &7" + count + " trolls");
            lore.add(allowed ? "&8» " + a() + "Click to open" : "&c✖ No permission");
            ConfigurationSection o = cfg().menu().getConfigurationSection("categories." + id);
            Material mat = Text.mat(o == null ? null : o.getString("icon"), Text.mat(c[1], Material.PAPER));
            String name = o == null ? c[2] : o.getString("name", c[2]);
            ItemStack item = Text.item(allowed ? mat : Material.GRAY_DYE, name, lore, allowed && cfg().glowIcons());
            button(menu, layout[i], item, (pl, t) -> {
                if (!(id.equals("players") || pl.hasPermission(TrollPermissions.category(id)))) {
                    m.tell(pl, "no-permission", "&cYou don't have permission for that.");
                    return;
                }
                switch (id) {
                    case "players" -> openPlayers(pl, 0, null);
                    case "presets" -> openPresets(pl, false, 0);
                    case "custom" -> openPresets(pl, true, 0);
                    case "settings" -> openSettings(pl);
                    default -> openCategory(pl, id, 0);
                }
            });
        }
        nav(p, menu, rows, null, 0, 1, null, null);
        open(p, menu);
    }

    // ================================================================ category

    public void openCategory(Player p, String cat, int page) {
        if (!p.hasPermission(TrollPermissions.category(cat))) {
            m.tell(p, "no-permission", "&cYou don't have permission for that.");
            return;
        }
        int rows = cfg().rows();
        List<TrollAction> list = m.actions(cat);
        List<Click> extraClicks = new ArrayList<>();
        List<ItemStack> extraItems = new ArrayList<>();
        if (cat.equals("sounds")) {
            extraItems.add(Text.item(Material.MUSIC_DISC_CAT, "&b&lSound Picker", List.of("&7Pick any sound from the library,",
                    "&7preview it, then play it.", "", "&8» " + a() + "Click to open"), true));
            extraClicks.add((pl, t) -> openSounds(pl, 0));
        }
        if (cat.equals("chaos")) {
            extraItems.add(Text.item(Material.RED_CONCRETE, "&4&l⚠ Emergency Stop", List.of("&7Stops ALL trolls on ALL players."), true));
            extraClicks.add((pl, t) -> emergency(pl));
        }
        List<Integer> slots = content(rows);
        int total = list.size() + extraItems.size();
        int per = slots.size();
        int pages = Math.max(1, (total + per - 1) / per);
        int pg = Math.max(0, Math.min(page, pages - 1));
        String catName = cat.substring(0, 1).toUpperCase(Locale.ROOT) + cat.substring(1);
        Menu menu = create(cfg().title("category", "{a}&lGAC &8» &7%category%").replace("%category%", catName), rows);
        header(p, menu);
        for (int i = 0; i < per; i++) {
            int idx = pg * per + i;
            if (idx >= total) break;
            int slot = slots.get(i);
            if (idx < list.size()) {
                TrollAction act = list.get(idx);
                List<String> lore = new ArrayList<>(act.lore());
                lore.add("");
                if (act.global()) lore.add("&6⚠ Visible to everyone online");
                if (cat.equals("chaos") && act.id().equals("chaos_start")) {
                    lore.add("&8▪ &7Duration: &f" + cfg().chaosDuration() + "s");
                    lore.add("&8▪ &7Intensity: &f" + cfg().chaosIntensity() + "/5");
                }
                lore.add("&8» " + a() + "Click &7to run on selected targets");
                button(menu, slot, Text.item(act.icon(), act.name(), lore, cfg().glowIcons() && act.global()), (pl, t) -> {
                    if (act.global() && cfg().settingBool("broadcast-confirm", true)) {
                        confirm(pl, "Run " + Text.c(act.name()) + "&7?", List.of("&7This is visible to every player online."),
                                () -> { m.execute(pl, act); openCategory(pl, cat, pg); }, () -> openCategory(pl, cat, pg));
                    } else {
                        m.execute(pl, act);
                    }
                });
            } else {
                int e = idx - list.size();
                button(menu, slot, extraItems.get(e), extraClicks.get(e));
            }
        }
        nav(p, menu, rows, () -> openMain(p), pg, pages, () -> openCategory(p, cat, pg - 1), () -> openCategory(p, cat, pg + 1));
        open(p, menu);
    }

    // ================================================================ sounds picker

    public void openSounds(Player p, int page) {
        if (!p.hasPermission(TrollPermissions.SOUNDS)) return;
        int rows = cfg().rows();
        List<String> lib = cfg().menu().getStringList("sound-library");
        List<Integer> slots = content(rows);
        int per = slots.size();
        int pages = Math.max(1, (lib.size() + per - 1) / per);
        int pg = Math.max(0, Math.min(page, pages - 1));
        Menu menu = create(cfg().title("sounds", "{a}&lGAC &8» &7Sound Picker"), rows);
        header(p, menu);
        for (int i = 0; i < per; i++) {
            int idx = pg * per + i;
            if (idx >= lib.size()) break;
            String key = lib.get(idx);
            button(menu, slots.get(i), Text.item(Material.NOTE_BLOCK, a() + key, List.of(
                    "&7Volume &f" + Math.round(cfg().volume() * 100) + "% &8| &7Pitch &f" + Math.round(cfg().pitch() * 100) + "%",
                    "", "&8» &aLeft-click &7play on targets", "&8» &eRight-click &7preview (only you)"), false), (pl, t) -> {
                if (t.isRightClick()) {
                    m.sound(pl, key);
                    return;
                }
                List<Player> targets = m.targets(pl);
                if (targets.isEmpty()) {
                    m.tell(pl, "no-target", "&eSelect at least one player first.");
                    return;
                }
                if (!m.checkCooldown(pl, "sound-picker", cfg().cooldown())) return;
                List<Player> done = new ArrayList<>();
                for (Player tg : targets) if (m.canTarget(pl, tg)) { m.sound(tg, key); done.add(tg); }
                m.record(pl, "sound:" + key, done);
            });
        }
        nav(p, menu, rows, () -> openCategory(p, "sounds", 0), pg, pages, () -> openSounds(p, pg - 1), () -> openSounds(p, pg + 1));
        open(p, menu);
    }

    // ================================================================ player selector

    public void openPlayers(Player p, int page, String filter) {
        if (!p.hasPermission(TrollPermissions.BASE)) return;
        int rows = cfg().rows();
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        if (filter != null && !filter.isEmpty()) {
            String f = filter.toLowerCase(Locale.ROOT);
            online.removeIf(o -> !o.getName().toLowerCase(Locale.ROOT).contains(f));
        }
        online.sort(Comparator.comparing(o -> o.getName().toLowerCase(Locale.ROOT)));
        Set<UUID> sel = m.selection(p);
        List<Integer> slots = content(rows);
        int per = slots.size();
        int pages = Math.max(1, (online.size() + per - 1) / per);
        int pg = Math.max(0, Math.min(page, pages - 1));
        String title = cfg().title("players", "{a}&lGAC &8» &7Select Players");
        if (filter != null && !filter.isEmpty()) title += Text.c(" &8(" + filter + ")");
        Menu menu = create(title, rows);
        header(p, menu);
        boolean showUuid = cfg().settingBool("show-uuids", true) && p.hasPermission(TrollPermissions.ADMIN);
        for (int i = 0; i < per; i++) {
            int idx = pg * per + i;
            if (idx >= online.size()) break;
            Player o = online.get(idx);
            boolean on = sel.contains(o.getUniqueId());
            boolean blocked = !m.canTarget(p, o);
            List<String> lore = new ArrayList<>();
            if (showUuid) lore.add("&8" + o.getUniqueId());
            lore.add("&7World: &f" + o.getWorld().getName() + " &8| &7Ping: &f" + o.getPing() + "ms");
            if (m.inChaos(o)) lore.add("&c☢ In chaos mode");
            lore.add("");
            if (blocked) lore.add("&c✖ Protected (gac.troll.exempt)");
            else lore.add(on ? "&a✔ Selected &8- click to remove" : "&8» " + a() + "Click to select");
            ItemStack it = head(o, (on ? "&a&l✔ " : "&f") + o.getName(), lore);
            if (on && it.getItemMeta() != null) {
                var meta = it.getItemMeta();
                meta.setEnchantmentGlintOverride(true);
                it.setItemMeta(meta);
            }
            UUID id = o.getUniqueId();
            button(menu, slots.get(i), it, (pl, t) -> {
                Player now = Bukkit.getPlayer(id);
                if (now == null) { m.tell(pl, "player-offline", "&cThat player went offline."); openPlayers(pl, pg, filter); return; }
                if (!m.canTarget(pl, now)) { m.tell(pl, "target-exempt", "&c%player% is protected from trolls.", "%player%", now.getName()); return; }
                Set<UUID> s = m.selection(pl);
                if (!s.remove(id)) s.add(id);
                openPlayers(pl, pg, filter);
            });
        }
        int base = (rows - 1) * 9;
        nav(p, menu, rows, () -> openMain(p), pg, pages, () -> openPlayers(p, pg - 1, filter), () -> openPlayers(p, pg + 1, filter));
        button(menu, base + 1, Text.item(Material.LIME_DYE, "&a&lSelect All", List.of("&7Select every visible player."), false), (pl, t) -> {
            for (Player o : online) if (o.isOnline() && m.canTarget(pl, o)) m.selection(pl).add(o.getUniqueId());
            openPlayers(pl, pg, filter);
        });
        button(menu, base + 2, Text.item(Material.RED_DYE, "&c&lClear Selection", List.of("&7Deselect everyone."), false), (pl, t) -> {
            m.selection(pl).clear();
            openPlayers(pl, pg, filter);
        });
        button(menu, base + 6, Text.item(Material.OAK_SIGN, a() + "&lSearch", List.of("&7Type part of a name in chat.",
                filter == null ? "" : "&7Current: &f" + filter, "&8Right-click to clear search"), false), (pl, t) -> {
            if (t.isRightClick()) { openPlayers(pl, 0, null); return; }
            m.ask(pl, a() + "Type a player name to search for:", q -> openPlayers(pl, 0, q.trim()));
        });
        button(menu, base + 7, Text.item(Material.PLAYER_HEAD, a() + "&lTarget Yourself", List.of("&7Test trolls on yourself."), false), (pl, t) -> {
            m.selection(pl).clear();
            m.selection(pl).add(pl.getUniqueId());
            openMain(pl);
        });
        open(p, menu);
    }

    // ================================================================ presets / custom trolls

    public void openPresets(Player p, boolean custom, int page) {
        if (!p.hasPermission(TrollPermissions.PRESETS)) {
            m.tell(p, "no-permission", "&cYou don't have permission for that.");
            return;
        }
        int rows = cfg().rows();
        List<String> keys = m.presetKeys(custom);
        List<Integer> slots = content(rows);
        int per = slots.size() - (custom ? 1 : 0);
        int pages = Math.max(1, (keys.size() + per - 1) / per);
        int pg = Math.max(0, Math.min(page, pages - 1));
        Menu menu = create(cfg().title(custom ? "custom" : "presets",
                custom ? "{a}&lGAC &8» &7Custom Trolls" : "{a}&lGAC &8» &7Presets"), rows);
        header(p, menu);
        int i = 0;
        for (; i < per; i++) {
            int idx = pg * per + i;
            if (idx >= keys.size()) break;
            String key = keys.get(idx);
            ConfigurationSection s = m.preset(key);
            if (s == null) continue;
            List<String> lore = new ArrayList<>();
            lore.add("&7" + s.getString("description", ""));
            lore.add("");
            lore.add("&8▪ &7Target: &f" + s.getString("target", "selected"));
            lore.add("&8▪ &7Cooldown: &f" + s.getInt("cooldown", cfg().cooldown()) + "s");
            lore.add("&8▪ &7Steps: &f" + m.steps(s).size());
            String perm = s.getString("permission", "");
            if (!perm.isEmpty()) lore.add("&8▪ &7Permission: &f" + perm);
            lore.add("");
            lore.add("&8» &aLeft-click &7run");
            if (custom) lore.add("&8» &eRight-click &7edit");
            lore.add("&8» &bShift-left &7duplicate");
            if (custom) lore.add("&8» &cShift-right &7delete");
            Material ic = Text.mat(s.getString("icon"), Material.BOOK);
            button(menu, slots.get(i), Text.item(ic, s.getString("name", key), lore, cfg().glowIcons()), (pl, t) -> {
                if (t == ClickType.SHIFT_LEFT) duplicate(pl, key, custom, pg);
                else if (t == ClickType.SHIFT_RIGHT && custom) {
                    confirm(pl, "&cDelete " + Text.c(s.getString("name", key)) + "&c?", List.of("&7This cannot be undone."), () -> {
                        cfg().presets().set("presets." + key, null);
                        cfg().savePresets();
                        m.tell(pl, "preset-deleted", "&7Preset deleted.");
                        openPresets(pl, true, pg);
                    }, () -> openPresets(pl, true, pg));
                } else if (t.isRightClick() && custom) openCreator(pl, load(key));
                else m.runPreset(pl, key);
            });
        }
        if (custom) {
            button(menu, slots.get(Math.min(i, slots.size() - 1)), Text.item(Material.LIME_CONCRETE, "&a&l+ Create Custom Troll",
                    List.of("&7Open the troll creator.", "", "&8» " + a() + "Click"), true), (pl, t) -> openCreator(pl, new Draft()));
        }
        nav(p, menu, rows, () -> openMain(p), pg, pages, () -> openPresets(p, custom, pg - 1), () -> openPresets(p, custom, pg + 1));
        open(p, menu);
    }

    private void duplicate(Player p, String key, boolean custom, int pg) {
        ConfigurationSection s = m.preset(key);
        if (s == null) return;
        String nk = key + "_copy";
        int n = 2;
        while (m.preset(nk) != null) nk = key + "_copy" + n++;
        for (String k : s.getKeys(true)) {
            if (!s.isConfigurationSection(k)) cfg().presets().set("presets." + nk + "." + k, s.get(k));
        }
        cfg().presets().set("presets." + nk + ".builtin", false);
        cfg().presets().set("presets." + nk + ".name", s.getString("name", key) + " &7(copy)");
        cfg().savePresets();
        m.tell(p, "preset-duplicated", "&aDuplicated into Custom Trolls.");
        openPresets(p, custom, pg);
    }

    private Draft load(String key) {
        ConfigurationSection s = m.preset(key);
        Draft d = new Draft();
        d.key = key;
        if (s == null) return d;
        d.name = s.getString("name", d.name);
        d.description = s.getString("description", d.description);
        d.target = s.getString("target", d.target);
        d.message = s.getString("message", "");
        d.sound = s.getString("sound", "");
        d.particle = s.getString("particle", "none");
        d.effect = s.getString("effect", "none");
        d.icon = s.getString("icon", d.icon);
        d.permission = s.getString("permission", d.permission);
        d.duration = s.getInt("duration", d.duration);
        d.cooldown = s.getInt("cooldown", d.cooldown);
        return d;
    }

    // ================================================================ creator

    public void openCreator(Player p, Draft d) {
        if (!p.hasPermission(TrollPermissions.PRESETS)) return;
        drafts.put(p.getUniqueId(), d);
        Menu menu = create(cfg().title("creator", "{a}&lGAC &8» &7Troll Creator"), 6);
        String hint = "&8» " + a() + "Click to change";
        button(menu, 4, Text.item(Text.mat(d.icon, Material.NETHER_STAR), d.name, List.of("&7" + d.description, "",
                "&8Preview of your troll", "&8» " + a() + "Click &7to cycle icon"), true), (pl, t) -> {
            int i = ICON_CHOICES.indexOf(d.icon.toUpperCase(Locale.ROOT));
            d.icon = ICON_CHOICES.get((i + 1) % ICON_CHOICES.size());
            openCreator(pl, d);
        });
        button(menu, 19, Text.item(Material.NAME_TAG, a() + "&lDisplay Name", List.of("&f" + d.name, "", hint), false),
                (pl, t) -> m.ask(pl, a() + "Type the display name (& colours allowed):", s -> { d.name = s; openCreator(pl, d); }));
        button(menu, 20, Text.item(Material.BOOK, a() + "&lDescription", List.of("&f" + d.description, "", hint), false),
                (pl, t) -> m.ask(pl, a() + "Type a short description:", s -> { d.description = s; openCreator(pl, d); }));
        button(menu, 21, Text.item(Material.PLAYER_HEAD, a() + "&lTarget", List.of("&f" + d.target,
                "&7selected / self / all (all needs gac.troll.admin)", "", hint), false), (pl, t) -> {
            d.target = d.target.equals("selected") ? "self" : d.target.equals("self") ? "all" : "selected";
            openCreator(pl, d);
        });
        button(menu, 22, Text.item(Material.WRITABLE_BOOK, a() + "&lMessage", List.of("&f" + (d.message.isEmpty() ? "&8none" : d.message),
                "&7Shown as a title + chat line.", "&7Placeholders: %player% %admin%", "", hint, "&8Right-click to clear"), false), (pl, t) -> {
            if (t.isRightClick()) { d.message = ""; openCreator(pl, d); return; }
            m.ask(pl, a() + "Type the message:", s -> { d.message = s; openCreator(pl, d); });
        });
        List<String> lib = cfg().menu().getStringList("sound-library");
        button(menu, 23, Text.item(Material.NOTE_BLOCK, a() + "&lSound", List.of("&f" + (d.sound.isEmpty() ? "&8none" : d.sound), "",
                "&8» &aLeft &7next from library", "&8» &eRight &7type any sound key", "&8» &bShift &7preview"), false), (pl, t) -> {
            if (t.isShiftClick()) { m.sound(pl, d.sound); return; }
            if (t.isRightClick()) { m.ask(pl, a() + "Type a sound key, e.g. entity.cat.ambient:", s -> { d.sound = s.trim(); openCreator(pl, d); }); return; }
            if (lib.isEmpty()) return;
            int i = lib.indexOf(d.sound);
            d.sound = i + 1 >= lib.size() ? "" : lib.get(i + 1);
            openCreator(pl, d);
        });
        button(menu, 24, Text.item(Material.BLAZE_POWDER, a() + "&lParticle", List.of("&f" + d.particle, "", hint), false), (pl, t) -> {
            int i = PARTICLE_CHOICES.indexOf(d.particle);
            d.particle = PARTICLE_CHOICES.get((i + 1) % PARTICLE_CHOICES.size());
            openCreator(pl, d);
        });
        button(menu, 25, Text.item(Material.BREWING_STAND, a() + "&lEffect", List.of("&f" + d.effect, "", hint), false), (pl, t) -> {
            int i = EFFECT_CHOICES.indexOf(d.effect);
            d.effect = EFFECT_CHOICES.get((i + 1) % EFFECT_CHOICES.size());
            openCreator(pl, d);
        });
        button(menu, 30, Text.item(Material.CLOCK, a() + "&lDuration", List.of("&f" + d.duration + "s", "", "&7Left +1 / Right -1 / Shift ±5"), false), (pl, t) -> {
            d.duration = step(d.duration, t, 1, 120);
            openCreator(pl, d);
        });
        button(menu, 31, Text.item(Material.HOPPER, a() + "&lCooldown", List.of("&f" + d.cooldown + "s", "", "&7Left +1 / Right -1 / Shift ±5"), false), (pl, t) -> {
            d.cooldown = step(d.cooldown, t, 0, 3600);
            openCreator(pl, d);
        });
        button(menu, 32, Text.item(Material.TRIPWIRE_HOOK, a() + "&lRequired Permission", List.of("&f" + (d.permission.isEmpty() ? "&8none" : d.permission), "", hint), false),
                (pl, t) -> {
                    if (!pl.hasPermission(TrollPermissions.ADMIN)) { m.tell(pl, "no-permission", "&cOnly troll admins can change this."); return; }
                    m.ask(pl, a() + "Type a permission node (or 'none'):", s -> { d.permission = s.equalsIgnoreCase("none") ? "" : s.trim(); openCreator(pl, d); });
                });
        button(menu, 45, Text.item(Material.ARROW, a() + "&l« Back", List.of("&7Discard changes"), false), (pl, t) -> {
            drafts.remove(pl.getUniqueId());
            openPresets(pl, true, 0);
        });
        button(menu, 48, Text.item(Material.ENDER_EYE, "&b&lTest on Myself", List.of("&7Saves, then runs it on you."), false), (pl, t) -> {
            String key = save(pl, d);
            ConfigurationSection s = m.preset(key);
            if (s != null) for (String step : m.steps(s)) runPreview(pl, step);
            openCreator(pl, d);
        });
        button(menu, 50, Text.item(Material.LIME_CONCRETE, "&a&lSave Troll", List.of("&7Save to troll-presets.yml"), true), (pl, t) -> {
            save(pl, d);
            drafts.remove(pl.getUniqueId());
            m.tell(pl, "preset-saved", "&aSaved &f%preset%&a.", "%preset%", Text.c(d.name));
            openPresets(pl, true, 0);
        });
        open(p, menu);
    }

    private void runPreview(Player p, String step) {
        if (step.startsWith("sound:")) m.sound(p, step.substring(6));
        else if (step.startsWith("particles:")) m.burst(p, step.substring(10).split(":")[0], 1);
        else if (step.startsWith("message:")) p.sendMessage(Text.fill(step.substring(8), p, p));
        else if (step.startsWith("title:")) {
            String[] parts = step.substring(6).split("\\|", 2);
            p.sendTitle(Text.fill(parts[0], p, p), parts.length > 1 ? Text.fill(parts[1], p, p) : "", 5, 40, 10);
        }
    }

    private static int step(int v, ClickType t, int min, int max) {
        int amount = t.isShiftClick() ? 5 : 1;
        v += t.isRightClick() ? -amount : amount;
        return Math.max(min, Math.min(max, v));
    }

    private String save(Player p, Draft d) {
        if (d.key == null) {
            String base = Text.c(d.name).replaceAll("§.", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
            base = base.replaceAll("^_+|_+$", "");
            if (base.isEmpty()) base = "custom";
            String k = base;
            int n = 2;
            while (m.preset(k) != null) k = base + "_" + n++;
            d.key = k;
        }
        String path = "presets." + d.key + ".";
        var y = cfg().presets();
        y.set("presets." + d.key, null);
        y.set(path + "builtin", false);
        y.set(path + "name", d.name);
        y.set(path + "description", d.description);
        y.set(path + "icon", d.icon);
        y.set(path + "target", d.target);
        y.set(path + "message", d.message);
        y.set(path + "sound", d.sound);
        y.set(path + "particle", d.particle.equals("none") ? "" : d.particle);
        y.set(path + "effect", d.effect.equals("none") ? "" : d.effect);
        y.set(path + "duration", d.duration);
        y.set(path + "cooldown", d.cooldown);
        y.set(path + "permission", d.permission);
        y.set(path + "created-by", p.getName());
        cfg().savePresets();
        return d.key;
    }

    // ================================================================ settings

    private record Setting(String key, String label, Material icon, int min, int max, int step, int def, List<String> options) {
        boolean choice() { return options != null; }
    }

    private static final List<Setting> SETTINGS = List.of(
            new Setting("theme", "GUI Theme", Material.PAINTING, 0, 0, 0, 0, List.of("dark", "aqua", "gold", "crimson", "violet")),
            new Setting("gui-rows", "GUI Size (rows)", Material.CHEST, 4, 6, 1, 6, null),
            new Setting("item-icons", "Item Icons", Material.GLOW_ITEM_FRAME, 0, 0, 0, 0, List.of("glow", "plain")),
            new Setting("category-layout", "Category Layout", Material.ITEM_FRAME, 0, 0, 0, 0, List.of("centered", "compact")),
            new Setting("volume", "Sound Volume %", Material.NOTE_BLOCK, 10, 200, 10, 100, null),
            new Setting("pitch", "Sound Pitch %", Material.JUKEBOX, 50, 200, 10, 100, null),
            new Setting("particle-density", "Particle Density", Material.BLAZE_POWDER, 5, 80, 5, 20, null),
            new Setting("particle-visibility", "Particle Visibility", Material.SPYGLASS, 0, 0, 0, 0, List.of("everyone", "target")),
            new Setting("prefix-messages", "Message Prefix", Material.OAK_SIGN, 0, 0, 0, 0, List.of("true", "false")),
            new Setting("broadcast-confirm", "Confirm Broadcasts", Material.BELL, 0, 0, 0, 0, List.of("true", "false")),
            new Setting("effect-duration", "Effect Duration (s)", Material.CLOCK, 1, 60, 1, 8, null),
            new Setting("effect-intensity", "Effect Intensity", Material.BREWING_STAND, 0, 3, 1, 0, null),
            new Setting("default-cooldown", "Default Cooldown (s)", Material.HOPPER, 0, 120, 1, 3, null),
            new Setting("exempt-protection", "Respect gac.troll.exempt", Material.SHIELD, 0, 0, 0, 0, List.of("true", "false")),
            new Setting("show-uuids", "Show UUIDs", Material.PLAYER_HEAD, 0, 0, 0, 0, List.of("true", "false")),
            new Setting("chaos-duration", "Chaos Duration (s)", Material.TNT, 5, 300, 5, 30, null),
            new Setting("chaos-intensity", "Chaos Intensity", Material.FIRE_CHARGE, 1, 5, 1, 3, null),
            new Setting("chaos-max-targets", "Chaos Max Players", Material.IRON_BARS, 1, 50, 1, 10, null)
    );

    public void openSettings(Player p) {
        if (!p.hasPermission(TrollPermissions.ADMIN)) {
            m.tell(p, "no-permission", "&cYou don't have permission for that.");
            return;
        }
        Menu menu = create(cfg().title("settings", "{a}&lGAC &8» &7Settings"), 6);
        List<Integer> slots = content(6);
        for (int i = 0; i < SETTINGS.size() && i < slots.size(); i++) {
            Setting s = SETTINGS.get(i);
            String value = s.choice() ? cfg().settingStr(s.key(), s.options().get(0)) : String.valueOf(cfg().setting(s.key(), s.def()));
            List<String> lore = new ArrayList<>();
            lore.add("&7Current: " + a() + value);
            if (s.choice()) lore.add("&8Options: " + String.join(", ", s.options()));
            else lore.add("&8Range: " + s.min() + " - " + s.max());
            lore.add("");
            lore.add("&8» &aLeft &7next / increase");
            lore.add("&8» &eRight &7previous / decrease");
            if (!s.choice()) lore.add("&8» &bShift &7x5");
            button(menu, slots.get(i), Text.item(s.icon(), a() + s.label(), lore, false), (pl, t) -> {
                if (s.choice()) {
                    int idx = s.options().indexOf(cfg().settingStr(s.key(), s.options().get(0)));
                    int n = s.options().size();
                    idx = ((t.isRightClick() ? idx - 1 : idx + 1) % n + n) % n;
                    String v = s.options().get(idx);
                    cfg().set(s.key(), v.equals("true") || v.equals("false") ? Boolean.parseBoolean(v) : v);
                } else {
                    int amount = s.step() * (t.isShiftClick() ? 5 : 1);
                    int v = cfg().setting(s.key(), s.def()) + (t.isRightClick() ? -amount : amount);
                    cfg().set(s.key(), Math.max(s.min(), Math.min(s.max(), v)));
                }
                openSettings(pl);
            });
        }
        button(menu, 45, icon("back", Material.ARROW, "{a}&l« Back", List.of("&7Return to the main menu")), (pl, t) -> openMain(pl));
        button(menu, 49, icon("close", Material.BARRIER, "&c&lClose", List.of("&7Close the menu")), (pl, t) -> pl.closeInventory());
        button(menu, 53, Text.item(Material.WATER_BUCKET, "&e&lReload Troll Files", List.of("&7Reloads troll-menu.yml,",
                "&7troll-messages.yml and troll-presets.yml"), false), (pl, t) -> {
            m.reload();
            m.tell(pl, "reloaded", "&aTroll configuration reloaded.");
            openSettings(pl);
        });
        open(p, menu);
    }

    // ================================================================ confirm

    void confirm(Player p, String question, List<String> details, Runnable yes, Runnable no) {
        Menu menu = create(cfg().title("confirm", "{a}&lGAC &8» &7Are you sure?"), 3);
        List<String> lore = new ArrayList<>(details);
        button(menu, 11, Text.item(Material.LIME_CONCRETE, "&a&l✔ Confirm", List.of("&7Yes, do it."), false), (pl, t) -> yes.run());
        button(menu, 13, Text.item(Material.PAPER, question, lore, false), null);
        button(menu, 15, Text.item(Material.RED_CONCRETE, "&c&l✖ Cancel", List.of("&7Go back."), false), (pl, t) -> no.run());
        open(p, menu);
    }

    // ================================================================ security

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Menu menu)) return;
        e.setCancelled(true); // never let items move in or out (covers shift-click, hotbar swap, double-click collect)
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() == null || e.getClickedInventory() != top) return;
        if (e.getClick() == ClickType.DOUBLE_CLICK || e.getClick() == ClickType.NUMBER_KEY
                || e.getClick() == ClickType.DROP || e.getClick() == ClickType.CONTROL_DROP) return;
        long now = System.currentTimeMillis();
        Long last = lastClick.get(p.getUniqueId());
        if (last != null && now - last < 180) return; // stop double triggers
        lastClick.put(p.getUniqueId(), now);
        Click c = menu.buttons.get(e.getRawSlot());
        if (c == null) return;
        ClickType type = e.getClick();
        // run next tick: opening a new inventory inside a click event is unsafe
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline()) return;
            if (!p.hasPermission(TrollPermissions.BASE)) { p.closeInventory(); return; }
            if (p.getOpenInventory().getTopInventory() != top) return; // menu changed meanwhile
            try {
                c.click(p, type);
            } catch (Throwable ex) {
                // Never let a menu bug take down the player or the server: report it instead.
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "Troll menu error for " + p.getName(), ex);
                p.closeInventory();
                m.tell(p, "menu-error", "&cThat menu hit an error and was closed. &7Details are in the server console: &f%err%",
                        "%err%", ex.getClass().getSimpleName() + (ex.getMessage() == null ? "" : ": " + ex.getMessage()));
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }
}
