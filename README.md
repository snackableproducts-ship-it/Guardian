# Guardian (GAC) – Paper anticheat (Minecraft 26.1) · v1.1.0

Checks: Fly (prediction + hover), Speed, NoFall, Jesus, Step, Phase, Timer,
Reach, KillAura (multi-target + angle), Hit-through-walls, AutoClicker (CPS + robotic timing),
BlockReach, BlockWall (x-ray style breaking), Nuker, FastPlace, Scaffold.

Also: violation levels with decay, staff alerts, setbacks, TPS/lag protection (important on Aternos),
configurable punishments, `violations.log`.

## Getting the .jar (Aternos only accepts compiled jars)
**Option A – GitHub (no installs):**
1. Create a free GitHub repo and upload everything in this folder (keep the `.github` folder).
2. Open the repo's **Actions** tab -> "Build Guardian" -> wait ~1 minute.
3. Download the `Guardian-jar` artifact, unzip it -> `Guardian-1.1.0.jar`.

**Option B – locally:** install JDK 21 + Maven, then run `mvn package`. The jar is in `target/`.

## Installing on Aternos
1. Server software: **Paper 26.1.2**, Java 25. (Paper only: it uses Paper's own APIs and won't load on Spigot/Bukkit.)
2. Files tab -> `plugins` folder -> upload `Guardian-1.1.0.jar`. Restart.
3. Edit `plugins/Guardian/config.yml` in the Files tab if you want (e.g. use `ban` instead of `kick`).

## Commands
`/gac alerts` toggle alerts · `/gac status` · `/gac info <player>` · `/gac reset <player>` · `/gac reload`

**Mod checker:** when a player joins, staff with `guardian.mods` see their client (vanilla/Fabric/Forge/Lunar/...) and every mod that talks to the server (hover for raw channels). Known hacked clients are called out and can be auto-kicked (`mod-checker` in config.yml). `/gac mods <player>` checks anyone online.

**Tuning false flags:** `/gac debug` shows every raw check failure live with its confidence. Set `sensitivity: low|medium|high` in config.yml (or per check).

**Punishments:** `/gac kick <player> [reason]` · `/gac ban <player> [7d|12h|perm] [reason]` · `/gac unban <player>` ·
`/gac bans` · `/gac preview <kick|ban|tempban>` (see your screen design in chat)

**Troll menu:** `/gac troll` · `/gac troll <player>` · `/gac troll presets` · `/gac troll custom` ·
`/gac troll history [page]` · `/gac troll stop` · `/gac troll settings` · `/gac troll reload` · `/gac troll help`

## Kick & ban screens (v1.1)
- `punishments.action` in `config.yml`: `kick`, `tempban`, `ban`, `command` (old behaviour) or `none`. Override per check with `action:`.
- Every screen is a list of lines under `screens:` with `%reason% %id% %date% %expires% %duration% %appeal% %server%`.
- Players see friendly reasons (`reasons:`) instead of raw check names. Every punishment gets a case ID (e.g. `GAC-7KQ2MZ`).
- Guardian bans are stored in `plugins/Guardian/bans.yml` and shown with the ban screen when the player tries to rejoin.

## Troll menu (v1.1)
A full inventory GUI: Visual, Chat, Player Effects, Sounds, Particles, Chaos Mode, Custom Trolls (in-game creator),
Saved Presets, Player Selector (heads, search, multi-select) and Settings (theme, size, volume, durations, cooldowns...).
Everything is cosmetic and temporary; nothing touches inventories, health or real bans.
Files: `troll-menu.yml`, `troll-messages.yml`, `troll-presets.yml` (reload with `/gac troll reload`).

## Permissions
`guardian.admin` (op), `guardian.alerts` (op), `guardian.punish` (op), `guardian.bypass` (nobody by default).
Troll: `gac.troll`, `gac.troll.visual`, `.chat`, `.effects`, `.sounds`, `.particles`, `.chaos`, `.presets`, `.admin` (all op),
`gac.troll.exempt` (can't be trolled).
Test with a non-op survival account, because creative/spectator/flight are exempt.

## Notes
- Disable `nuker` if you use vein-miner / tree-chopper plugins.
- Start with `punishments.commands` set to kick, watch alerts for a few days, then switch to ban.
