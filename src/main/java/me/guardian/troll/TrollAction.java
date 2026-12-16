package me.guardian.troll;

import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;

/** One clickable troll. Handlers run on the main thread with a validated, online target. */
public record TrollAction(String id, String category, Material icon, String name, List<String> lore,
                          boolean global, Handler handler) {

    @FunctionalInterface
    public interface Handler {
        void run(Player admin, Player target, TrollManager m);
    }
}
