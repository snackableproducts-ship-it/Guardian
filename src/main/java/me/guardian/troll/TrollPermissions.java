package me.guardian.troll;

/** All troll-menu permission nodes in one place. */
public final class TrollPermissions {
    public static final String BASE = "gac.troll";
    public static final String VISUAL = "gac.troll.visual";
    public static final String CHAT = "gac.troll.chat";
    public static final String EFFECTS = "gac.troll.effects";
    public static final String SOUNDS = "gac.troll.sounds";
    public static final String PARTICLES = "gac.troll.particles";
    public static final String CHAOS = "gac.troll.chaos";
    public static final String PRESETS = "gac.troll.presets";
    public static final String ADMIN = "gac.troll.admin";
    public static final String EXEMPT = "gac.troll.exempt";

    private TrollPermissions() {
    }

    public static String category(String category) {
        return switch (category) {
            case "visual" -> VISUAL;
            case "chat" -> CHAT;
            case "effects" -> EFFECTS;
            case "sounds" -> SOUNDS;
            case "particles" -> PARTICLES;
            case "chaos" -> CHAOS;
            case "custom", "presets" -> PRESETS;
            case "settings" -> ADMIN;
            default -> BASE;
        };
    }
}
