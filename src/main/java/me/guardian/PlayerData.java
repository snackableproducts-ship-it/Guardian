package me.guardian;

import org.bukkit.Location;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Per-player state used by the checks. */
public class PlayerData {
    public final UUID uuid;
    public final long joinTime = System.currentTimeMillis();

    public final Map<String, Double> vl = new HashMap<>();
    public final Map<String, Long> lastAlert = new HashMap<>();
    // confidence engine: how consistently each check has failed recently (decays over time)
    public final Map<String, Double> confidence = new HashMap<>();
    public final Map<String, Long> confidenceTime = new HashMap<>();

    // timing / exemptions
    public long lastTeleport, lastVelocity, lastSetback, lastSpecialTime, lastMoveTime;
    public Location lastSafe;
    // knockback / launch tracking (wind charges, explosions, mace, spear lunge, elytra, riptide)
    public boolean launched;
    public long lastLanding, lastGlide, lastLaunchStart;
    public double lastGroundY = Double.NaN, lastLaunchY;
    public Boolean bedrock; // cached floodgate lookup

    // movement
    public int airTicks, groundTicks, gravityTicks;
    public boolean wasOnGround;
    public double lastDeltaY;
    public double speedBuffer, flyBuffer, timerBalance;
    public int fakeGroundTicks, waterWalkTicks, hoverSamples;
    public double hoverStartY;
    public final ArrayDeque<float[]> looks = new ArrayDeque<>();

    // combat
    public final ArrayDeque<Long> clicks = new ArrayDeque<>();
    public final ArrayDeque<Long> intervals = new ArrayDeque<>();
    public long lastClick;
    public final Map<Integer, Long> recentTargets = new HashMap<>();

    // world
    public final ArrayDeque<Long> breaks = new ArrayDeque<>();
    public final ArrayDeque<Long> places = new ArrayDeque<>();
    public double scaffoldBuffer, blockwallBuffer, reachBuffer;
    public long lastBlockwall, lastBreakTick;
    public int sameTickBreaks;

    public PlayerData(UUID uuid) {
        this.uuid = uuid;
    }
}
