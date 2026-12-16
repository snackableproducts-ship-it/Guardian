package me.guardian.troll;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;

import java.util.List;

/** Every built-in troll. All effects are cosmetic / temporary and never touch inventories, health or bans. */
final class TrollActions {

    private TrollActions() {
    }

    private static void add(TrollManager m, String id, String cat, Material icon, String name, String desc,
                            boolean global, TrollAction.Handler h) {
        ConfigurationSection o = m.cfg().itemOverride(id);
        Material ic = icon;
        String nm = name;
        List<String> lore = List.of("&7" + desc);
        if (o != null) {
            ic = Text.mat(o.getString("icon"), icon);
            nm = o.getString("name", name);
            if (o.isList("lore")) lore = o.getStringList("lore");
        }
        m.add(new TrollAction(id, cat, ic, nm, lore, global, h));
    }

    static void register(TrollManager m) {
        // ------------------------------------------------------------ VISUAL
        add(m, "fake_join", "visual", Material.LIME_DYE, "&aFake Join Message",
                "Broadcasts a fake 'joined the game' line.", true,
                (a, t, x) -> Bukkit.broadcastMessage(Text.fill(x.cfg().msg("fake-join", "&e%player% joined the game"), t, a)));
        add(m, "fake_leave", "visual", Material.GRAY_DYE, "&7Fake Leave Message",
                "Broadcasts a fake 'left the game' line.", true,
                (a, t, x) -> Bukkit.broadcastMessage(Text.fill(x.cfg().msg("fake-leave", "&e%player% left the game"), t, a)));
        add(m, "fake_death", "visual", Material.SKELETON_SKULL, "&cFake Death Message",
                "Broadcasts a random silly death message.", true,
                (a, t, x) -> Bukkit.broadcastMessage(Text.fill(x.pick("fake-deaths", "%player% tripped over air"), t, a)));
        add(m, "fake_advancement", "visual", Material.KNOWLEDGE_BOOK, "&aFake Advancement",
                "Broadcasts a made-up advancement.", true,
                (a, t, x) -> Bukkit.broadcastMessage(Text.fill(x.cfg().msg("fake-advancement-format",
                        "%player% has made the advancement &a[%adv%]").replace("%adv%", x.pick("fake-advancements", "Professional Troll")), t, a)));
        add(m, "fake_achievement", "visual", Material.EXPERIENCE_BOTTLE, "&eFake Achievement Toast",
                "Shows the target a fake achievement title.", false,
                (a, t, x) -> {
                    t.sendTitle(Text.fill(x.cfg().msg("achievement-title", "&e&lACHIEVEMENT GET!"), t, a),
                            Text.fill(x.pick("fake-advancements", "Professional Troll"), t, a), 5, 50, 10);
                    x.sound(t, "ui.toast.challenge_complete");
                });
        add(m, "fake_restart", "visual", Material.CLOCK, "&6Fake Restart Warning",
                "Tells only the target the server restarts soon.", false,
                (a, t, x) -> {
                    for (String l : x.cfg().list("fake-restart")) t.sendMessage(Text.fill(l, t, a));
                    t.sendTitle(Text.fill(x.cfg().msg("fake-restart-title", "&c&lSERVER RESTART"), t, a),
                            Text.fill(x.cfg().msg("fake-restart-subtitle", "&7in 10 seconds"), t, a), 5, 60, 10);
                    x.sound(t, "block.note_block.pling");
                    x.later(t, 200, () -> t.sendMessage(Text.fill(x.cfg().msg("fake-restart-reveal", "&a...just kidding!"), t, a)));
                });
        add(m, "fake_warning", "visual", Material.ORANGE_BANNER, "&6Fake Warning",
                "Sends a silly (non-moderation) warning.", false,
                (a, t, x) -> {
                    t.sendMessage(Text.fill(x.pick("fake-warnings", "&6&lWARNING: &eYour vibes are too strong."), t, a));
                    x.sound(t, "block.note_block.bass");
                });
        add(m, "fake_disconnect", "visual", Material.BARRIER, "&cFake Disconnect",
                "Broadcasts that the target lost connection.", true,
                (a, t, x) -> Bukkit.broadcastMessage(Text.fill(x.cfg().msg("fake-disconnect", "&e%player% lost connection: Timed out"), t, a)));
        add(m, "fake_loading", "visual", Material.HOPPER, "&bFake Loading Bar",
                "An action-bar loading bar that leads nowhere.", false,
                (a, t, x) -> x.repeat(t, 4, 26, i -> {
                    if (i == 25) {
                        x.actionBar(t, Text.fill(x.cfg().msg("fake-loading-done", "&aLoading complete! &7Nothing happened."), t, a));
                        return;
                    }
                    int pct = Math.min(99, i * 4 + x.rnd.nextInt(4));
                    int bars = pct / 5;
                    x.actionBar(t, Text.c(x.cfg().msg("fake-loading", "&7Loading %bar% &f%pct%%")
                            .replace("%bar%", "&a" + "|".repeat(bars) + "&8" + "|".repeat(20 - bars))
                            .replace("%pct%", String.valueOf(pct))));
                }));
        add(m, "custom_title", "visual", Material.NAME_TAG, "&dCustom Title",
                "Shows the title from troll-messages.yml.", false,
                (a, t, x) -> t.sendTitle(Text.fill(x.cfg().msg("custom-title", "&d&lHELLO THERE"), t, a),
                        Text.fill(x.cfg().msg("custom-title-sub", "&7you've been trolled"), t, a), 10, 60, 15));
        add(m, "custom_subtitle", "visual", Material.PAPER, "&dCustom Subtitle",
                "Subtitle only, no title.", false,
                (a, t, x) -> t.sendTitle(" ", Text.fill(x.pick("subtitles", "&7Is it just me or is it quiet?"), t, a), 10, 60, 15));
        add(m, "fake_fps", "visual", Material.COMPARATOR, "&eFake FPS Counter",
                "Action-bar FPS counter that keeps dropping.", false,
                (a, t, x) -> {
                    int secs = x.cfg().duration();
                    x.repeat(t, 10, secs * 2, i -> {
                        int fps = Math.max(1, 144 - i * (140 / Math.max(1, secs * 2)) - x.rnd.nextInt(6));
                        String col = fps > 60 ? "&a" : fps > 25 ? "&e" : "&c";
                        x.actionBar(t, Text.c(x.cfg().msg("fake-fps", "&7FPS: %fps%").replace("%fps%", col + fps)));
                    });
                });
        add(m, "spotlight", "visual", Material.GLOWSTONE_DUST, "&eGlowing Spotlight",
                "Glowing outline plus a sparkle burst.", false,
                (a, t, x) -> {
                    x.effect(t, PotionEffectType.GLOWING, x.cfg().duration());
                    x.burst(t, "END_ROD", 1.5);
                    x.sound(t, "block.amethyst_block.chime");
                });
        add(m, "screen_dark", "visual", Material.INK_SAC, "&8Screen Darkness",
                "Pulsing darkness for a few seconds.", false,
                (a, t, x) -> x.effect(t, PotionEffectType.DARKNESS, x.cfg().duration()));
        add(m, "glitch", "visual", Material.STRUCTURE_VOID, "&5Cosmetic Glitch",
                "Scrambled titles, wobble and static noise.", false,
                (a, t, x) -> {
                    x.effect(t, PotionEffectType.NAUSEA, 4);
                    x.repeat(t, 3, 14, i -> {
                        t.sendTitle(Text.c("&" + "0123456789abcdef".charAt(x.rnd.nextInt(16)) + "&k" + "x".repeat(4 + x.rnd.nextInt(8))),
                                Text.c("&8&k" + "x".repeat(10)), 0, 4, 0);
                        if (i % 3 == 0) x.sound(t, "block.sculk_sensor.clicking", 0.6f, 0.5f + x.rnd.nextFloat());
                    });
                    x.later(t, 45, () -> t.resetTitle());
                });
        add(m, "demo_screen", "visual", Material.FILLED_MAP, "&bDemo Screen",
                "Pops up the vanilla 'demo mode' screen.", false,
                (a, t, x) -> t.showDemoScreen());

        // ------------------------------------------------------------ CHAT
        add(m, "fake_announcement", "chat", Material.OAK_SIGN, "&eFake Announcement",
                "Broadcasts a random fun announcement.", true,
                (a, t, x) -> {
                    for (String l : x.pick("announcements", "&b&lANNOUNCEMENT &7» &fFree cake at spawn!").split("\\\\n"))
                        Bukkit.broadcastMessage(Text.fill(l, t, a));
                });
        add(m, "random_chat", "chat", Material.WRITABLE_BOOK, "&fRandom Message",
                "Sends the target a random message.", false,
                (a, t, x) -> t.sendMessage(Text.fill(x.pick("random-messages", "&7Did you hear that?"), t, a)));
        add(m, "fake_whisper", "chat", Material.ENDER_EYE, "&dMysterious Whisper",
                "A whisper from a mysterious sender.", false,
                (a, t, x) -> {
                    t.sendMessage(Text.fill(x.cfg().msg("whisper-format", "&d%sender% whispers to you: &7%msg%")
                            .replace("%sender%", x.pick("whisper-senders", "Herobrine"))
                            .replace("%msg%", x.pick("whisper-messages", "I see you...")), t, a));
                    x.sound(t, "entity.experience_orb.pickup");
                });
        add(m, "countdown", "chat", Material.REPEATER, "&cFake Countdown",
                "5..4..3..2..1.. then a punchline.", false,
                (a, t, x) -> x.repeat(t, 20, 6, i -> {
                    if (i < 5) {
                        t.sendTitle(Text.c("&c&l" + (5 - i)), Text.fill(x.cfg().msg("countdown-sub", "&7something is coming..."), t, a), 0, 22, 0);
                        x.sound(t, "block.note_block.hat", 1f, 1f + i * 0.15f);
                    } else {
                        t.sendTitle(Text.fill(x.pick("countdown-endings", "&a...nothing!"), t, a), "", 0, 40, 10);
                        x.sound(t, "entity.villager.no");
                    }
                }));
        add(m, "broadcast", "chat", Material.BELL, "&6Custom Broadcast",
                "Broadcasts custom-broadcast from the messages file.", true,
                (a, t, x) -> {
                    for (String l : x.cfg().list("custom-broadcast")) Bukkit.broadcastMessage(Text.fill(l, t, a));
                });
        add(m, "random_generator", "chat", Material.MAP, "&aNonsense Generator",
                "Builds a random sentence from word lists.", false,
                (a, t, x) -> t.sendMessage(Text.fill("&7" + x.pick("generator.subjects", "A chicken") + " "
                        + x.pick("generator.verbs", "is watching") + " " + x.pick("generator.objects", "you."), t, a)));

        // ------------------------------------------------------------ PLAYER EFFECTS
        add(m, "glowing", "effects", Material.SPECTRAL_ARROW, "&eTemporary Glowing", "Glowing outline.", false,
                (a, t, x) -> x.effect(t, PotionEffectType.GLOWING, x.cfg().duration()));
        add(m, "blindness", "effects", Material.BLACK_DYE, "&8Temporary Blindness", "Short blindness.", false,
                (a, t, x) -> x.effect(t, PotionEffectType.BLINDNESS, Math.min(6, x.cfg().duration())));
        add(m, "confusion", "effects", Material.PUFFERFISH, "&2Temporary Confusion", "Wobbly nausea screen.", false,
                (a, t, x) -> x.effect(t, PotionEffectType.NAUSEA, x.cfg().duration()));
        add(m, "aura", "effects", Material.BLAZE_POWDER, "&6Cosmetic Aura", "A spinning particle ring.", false,
                (a, t, x) -> x.repeat(t, 2, x.cfg().duration() * 10, i -> {
                    double ang = i * 0.5;
                    org.bukkit.Location l = t.getLocation().add(Math.cos(ang), 0.2 + (i % 20) * 0.08, Math.sin(ang));
                    if (x.cfg().particlesPublic()) t.getWorld().spawnParticle(org.bukkit.Particle.FLAME, l, 1, 0, 0, 0, 0);
                    else t.spawnParticle(org.bukkit.Particle.FLAME, l, 1, 0, 0, 0, 0);
                }));
        add(m, "fake_damage", "effects", Material.REDSTONE, "&cFake Damage",
                "Hurt animation + sound, no real damage.", false,
                (a, t, x) -> {
                    t.playHurtAnimation(x.rnd.nextFloat() * 360f);
                    x.sound(t, "entity.player.hurt", 1f, 1f);
                    x.actionBar(t, Text.c(x.cfg().msg("fake-damage", "&c-%hp% ❤").replace("%hp%", String.valueOf(2 + x.rnd.nextInt(6)))));
                });
        add(m, "fake_teleport", "effects", Material.ENDER_PEARL, "&5Fake Teleport",
                "'Teleporting in 3...' then cancelled.", false,
                (a, t, x) -> x.repeat(t, 20, 4, i -> {
                    if (i < 3) {
                        x.actionBar(t, Text.c(x.cfg().msg("fake-teleport", "&dTeleporting in &f%s%&d...").replace("%s%", String.valueOf(3 - i))));
                        x.burst(t, "PORTAL", 1);
                    } else {
                        t.sendMessage(Text.fill(x.cfg().msg("fake-teleport-cancel", "&cTeleport cancelled: destination is too cool for you."), t, a));
                        x.sound(t, "entity.enderman.teleport");
                    }
                }));
        add(m, "slowness", "effects", Material.COBWEB, "&7Sticky Feet", "Brief slowness.", false,
                (a, t, x) -> x.effect(t, PotionEffectType.SLOWNESS, Math.min(5, x.cfg().duration())));

        // ------------------------------------------------------------ SOUNDS
        sound(m, "sound_creeper", Material.CREEPER_HEAD, "&aCreeper Hiss", "entity.creeper.primed");
        sound(m, "sound_ghast", Material.GHAST_TEAR, "&fGhast Scream", "entity.ghast.scream");
        sound(m, "sound_cave", Material.STONE, "&8Cave Ambience", "ambient.cave");
        sound(m, "sound_enderman", Material.ENDER_PEARL, "&5Enderman Stare", "entity.enderman.stare");
        sound(m, "sound_totem", Material.TOTEM_OF_UNDYING, "&eTotem Pop", "item.totem.use");
        sound(m, "sound_warden", Material.SCULK_SHRIEKER, "&3Warden Roar", "entity.warden.roar");
        sound(m, "sound_door", Material.OAK_DOOR, "&6Door Knock", "entity.zombie.attack_wooden_door");
        add(m, "random_sound", "sounds", Material.JUKEBOX, "&bRandom Sound", "Picks from the sound library.", false,
                (a, t, x) -> {
                    List<String> lib = x.cfg().menu().getStringList("sound-library");
                    if (!lib.isEmpty()) x.sound(t, lib.get(x.rnd.nextInt(lib.size())));
                });
        add(m, "fake_notification", "sounds", Material.EMERALD, "&aFake Notification",
                "Ding-ding + 'you have a new message'.", false,
                (a, t, x) -> {
                    x.repeat(t, 4, 3, i -> x.sound(t, "entity.experience_orb.pickup", 1f, 1.2f + i * 0.2f));
                    x.actionBar(t, Text.fill(x.cfg().msg("fake-notification", "&a✉ You have 1 new message"), t, a));
                });
        add(m, "broadcast_thunder", "sounds", Material.LIGHTNING_ROD, "&eBroadcast Thunder",
                "Thunder sound for every online player.", true,
                (a, t, x) -> {
                    for (Player p : Bukkit.getOnlinePlayers()) x.sound(p, "entity.lightning_bolt.thunder");
                });

        // ------------------------------------------------------------ PARTICLES
        particle(m, "particle_firework", Material.FIREWORK_ROCKET, "&cFirework Sparks", "FIREWORK");
        particle(m, "particle_explosion", Material.TNT, "&cExplosion Puffs", "EXPLOSION");
        particle(m, "particle_cloud", Material.WHITE_WOOL, "&fClouds", "CLOUD");
        particle(m, "particle_heart", Material.POPPY, "&dHearts", "HEART");
        particle(m, "particle_portal", Material.OBSIDIAN, "&5Portal Swirl", "PORTAL");
        particle(m, "particle_enchant", Material.ENCHANTING_TABLE, "&bEnchant Glyphs", "ENCHANT");
        particle(m, "particle_flame", Material.CAMPFIRE, "&6Flames", "FLAME");
        add(m, "particle_combo", "particles", Material.NETHER_STAR, "&dParticle Party",
                "Hearts + flames + portal + notes.", false,
                (a, t, x) -> {
                    int s = x.cfg().duration();
                    x.particles(t, "HEART", s);
                    x.particles(t, "FLAME", s);
                    x.particles(t, "PORTAL", s);
                    x.particles(t, "NOTE", s);
                });

        // ------------------------------------------------------------ CHAOS
        add(m, "chaos_start", "chaos", Material.TNT_MINECART, "&c&lStart Chaos Mode",
                "Random harmless trolls until the timer ends.", false,
                (a, t, x) -> x.startChaos(a, t));
        add(m, "chaos_stop", "chaos", Material.MILK_BUCKET, "&aStop Chaos (selected)",
                "Ends chaos & effects on selected players.", false,
                (a, t, x) -> x.stopTarget(t.getUniqueId()));
        add(m, "theme_random", "chaos", Material.AMETHYST_CLUSTER, "&dRandom Theme",
                "A random particle + sound + title combo.", false,
                (a, t, x) -> {
                    List<String> themes = x.cfg().menu().getStringList("chaos.themes");
                    if (themes.isEmpty()) return;
                    String[] p = themes.get(x.rnd.nextInt(themes.size())).split(";");
                    if (p.length > 0) x.particles(t, p[0], 3);
                    if (p.length > 1) x.sound(t, p[1]);
                    if (p.length > 2) t.sendTitle(Text.fill(p[2], t, a), "", 5, 40, 10);
                });
    }

    private static void sound(TrollManager m, String id, Material icon, String name, String key) {
        add(m, id, "sounds", icon, name, "Plays &f" + key + "&7.", false, (a, t, x) -> x.sound(t, key));
    }

    private static void particle(TrollManager m, String id, Material icon, String name, String key) {
        add(m, id, "particles", icon, name, "Particles around the target.", false,
                (a, t, x) -> x.particles(t, key, x.cfg().duration()));
    }
}
