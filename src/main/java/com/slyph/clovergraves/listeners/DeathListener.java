package com.slyph.clovergraves.listeners;

import com.slyph.clovergraves.AxGraves;
import com.slyph.clovergraves.api.events.GravePreSpawnEvent;
import com.slyph.clovergraves.api.events.GraveSpawnEvent;
import com.slyph.clovergraves.grave.Grave;
import com.slyph.clovergraves.grave.SpawnedGraves;
import com.slyph.clovergraves.grave.placement.BlockProbe;
import com.slyph.clovergraves.grave.placement.BukkitBlockProbe;
import com.slyph.clovergraves.grave.placement.PlacementSettings;
import com.slyph.clovergraves.grave.placement.SafeLocationFinder;
import com.slyph.clovergraves.schedulers.SaveGraves;
import com.slyph.clovergraves.utils.BlacklistUtils;
import com.slyph.clovergraves.utils.CloverLogger;
import com.slyph.clovergraves.utils.ExperienceUtils;
import com.slyph.clovergraves.utils.InventoryOrderSnapshot;
import com.slyph.clovergraves.utils.InventoryUtils;
import com.slyph.clovergraves.utils.LimitUtils;
import com.slyph.clovergraves.utils.LocationUtils;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.EventExecutor;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.slyph.clovergraves.AxGraves.CONFIG;
import static com.slyph.clovergraves.AxGraves.LANG;
import static com.slyph.clovergraves.AxGraves.MESSAGEUTILS;

public class DeathListener implements Listener {
    private final Map<PlayerDeathEvent, PendingDeath> pending = new IdentityHashMap<>();
    private record PendingDeath(Grave grave, ItemStack[] retained) {}

    private static List<String> disabledWorlds;
    private static List<String> blacklistedDeathCauses;
    private static boolean overrideKeepInventory;
    private static boolean storeItems;
    private static boolean storeXP;
    private static double xpKeepPercentage;

    public static void reload() {
        disabledWorlds = CONFIG.getStringList("disabled-worlds");
        blacklistedDeathCauses = CONFIG.getStringList("blacklisted-death-causes");
        overrideKeepInventory = CONFIG.getBoolean("override-keep-inventory", false);
        storeItems = CONFIG.getBoolean("store-items", true);
        storeXP = CONFIG.getBoolean("store-xp", true);
        xpKeepPercentage = Math.clamp(CONFIG.getDouble("xp-keep-percentage", 1.0), 0.0, 1.0);
    }

    public DeathListener() {
        reload();

        EventPriority priority;
        try {
            priority = EventPriority.valueOf(CONFIG.getString("death-listener-priority", "HIGHEST").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            CloverLogger.warn("invalid death-listener-priority; using HIGHEST");
            priority = EventPriority.HIGHEST;
        }

        if (priority == EventPriority.MONITOR) {
            CloverLogger.warn("MONITOR cannot modify death drops, using HIGHEST");
            priority = EventPriority.HIGHEST;
        }
        EventExecutor executor = (listener, event) -> {
            if (event instanceof PlayerDeathEvent deathEvent) onDeath(deathEvent);
        };
        AxGraves plugin = AxGraves.getInstance();
        plugin.getServer().getPluginManager().registerEvent(
                PlayerDeathEvent.class, this, priority, executor, plugin, true
        );
        plugin.getServer().getPluginManager().registerEvent(
                PlayerDeathEvent.class, this, EventPriority.MONITOR, (listener, event) -> {
                    if (event instanceof PlayerDeathEvent death) finishDeath(death);
                }, plugin, false
        );
    }

    public void onDeath(PlayerDeathEvent event) {
        boolean debug = AxGraves.isDebugMode();
        Player player = event.getEntity();

        if (debug) CloverLogger.info("[{}] creating grave", player.getName());
        if (disabledWorlds.contains(player.getWorld().getName())) return;
        if (event.isCancelled() || player.getGameMode() == GameMode.SPECTATOR) return;
        if (!player.hasPermission("axgraves.allowgraves") || LimitUtils.getGraveLimit(player) == 0) return;
        if (event.getKeepInventory() && !overrideKeepInventory) return;
        if (SpawnedGraves.storage() == null) {
            if (debug) CloverLogger.warn("[{}] grave storage is not ready; preserving vanilla death drops", player.getName());
            return;
        }
        if (player.getLastDamageCause() != null
                && blacklistedDeathCauses.contains(player.getLastDamageCause().getCause().name())) return;

        Location location = player.getLocation().clone().add(0, -0.5, 0);
        GravePreSpawnEvent preSpawn = new GravePreSpawnEvent(player, location);
        Bukkit.getPluginManager().callEvent(preSpawn);
        if (preSpawn.isCancelled() || !player.hasPermission("axgraves.allowgraves")) return;

        boolean overrideInventory = event.getKeepInventory() && overrideKeepInventory;
        boolean captureXP = storeXP && (!event.getKeepLevel() || overrideInventory);
        if (storeXP && event.getKeepLevel() && !overrideInventory) suppressExperienceDrop(event);
        int xp = captureXP ? (int) Math.round(ExperienceUtils.getExp(player) * xpKeepPercentage) : 0;
        List<ItemStack> captured = new ArrayList<>();
        List<ItemStack> remainingDrops = new ArrayList<>();
        ItemStack[] retained = null;
        if (storeItems && overrideInventory) {
            retained = player.getInventory().getContents().clone();
            for (int i = 0; i < retained.length; i++) {
                if (!canCapture(retained[i], captured.size())) continue;
                captured.add(retained[i]);
                retained[i] = null;
            }
        } else if (storeItems) {
            for (ItemStack drop : event.getDrops()) {
                if (canCapture(drop, captured.size())) captured.add(drop);
                else remainingDrops.add(drop);
            }
        }
        if (captured.isEmpty() && xp == 0) return;

        relocateIfUnsafe(location, player, debug);
        Grave grave;
        try {
            grave = new Grave(location, player, captured, xp, System.currentTimeMillis(),
                    InventoryOrderSnapshot.capture(player.getInventory()));
        } catch (RuntimeException ex) {
            CloverLogger.error("failed to create a grave for {}, preserving death drops and XP", player.getName(), ex);
            return;
        }

        pending.put(event, new PendingDeath(grave, retained));
        if (!captured.isEmpty() && retained == null) {
            event.getDrops().clear();
            event.getDrops().addAll(remainingDrops);
        }
        if (captureXP) {
            suppressExperienceDrop(event);
            event.setKeepLevel(false);
            event.setNewExp(0);
            event.setNewLevel(0);
            event.setNewTotalExp(0);
        }
    }

    private static void suppressExperienceDrop(PlayerDeathEvent event) {
        event.setDroppedExp(0);
        event.setShouldDropExperience(false);
    }

    private void finishDeath(PlayerDeathEvent event) {
        PendingDeath death = pending.remove(event);
        if (death == null) return;
        Grave grave = death.grave();
        if (event.isCancelled()) {
            grave.despawnVisuals();
            return;
        }
        Player player = event.getEntity();
        if (event.getKeepInventory()) {
            if (death.retained() != null) player.getInventory().setContents(death.retained());
            else grave.contents().drainItems();
        }
        if (event.getKeepLevel()) grave.contents().takeXP();
        if (grave.contents().isEmpty()) {
            grave.despawnVisuals();
            return;
        }
        SpawnedGraves.addGrave(grave);
        SaveGraves.saveNow(grave);
        if (LANG.getBoolean("death-message.enabled", false)) {
            Location location = grave.getLocation();
            MESSAGEUTILS.sendLang(player, "death-message.message", Map.of(
                    "%world%", LocationUtils.getWorldName(location.getWorld()),
                    "%x%", String.valueOf(location.getBlockX()),
                    "%y%", String.valueOf(location.getBlockY()),
                    "%z%", String.valueOf(location.getBlockZ())
            ));
        }
        Bukkit.getPluginManager().callEvent(new GraveSpawnEvent(player, grave));
        if (AxGraves.isDebugMode()) CloverLogger.info("[{}] grave created", player.getName());
    }

    private static boolean canCapture(ItemStack item, int count) {
        return count < InventoryUtils.MAX_SLOTS && item != null && !item.isEmpty() && !BlacklistUtils.isBlacklisted(item);
    }

    private static void relocateIfUnsafe(Location location, Player player, boolean debug) {
        if (!CONFIG.getBoolean("safe-placement.enabled", true)) return;
        World world = location.getWorld();
        if (world == null) return;

        PlacementSettings settings = buildPlacementSettings(world);
        BlockProbe probe = new BukkitBlockProbe(world);
        int standingY = location.getBlockY() + 1;
        SafeLocationFinder.Result result = SafeLocationFinder.find(
                probe, location.getBlockX(), standingY, location.getBlockZ(), settings
        );

        boolean spawnFallback = false;
        if (!result.found()) {
            Location spawn = world.getSpawnLocation();
            SafeLocationFinder.Result fallback = SafeLocationFinder.find(
                    probe, spawn.getBlockX(), spawn.getBlockY() + 1, spawn.getBlockZ(), settings
            );
            if (!fallback.found()) return;
            result = fallback;
            spawnFallback = true;
        }

        if (!result.relocated() && !spawnFallback) return;
        location.setX(result.x() + 0.5);
        location.setY(result.y() - 1);
        location.setZ(result.z() + 0.5);

        if (debug) {
            CloverLogger.info("[{}] grave relocated to {},{},{} after {} probes",
                    player.getName(), result.x(), result.y(), result.z(), result.probes());
        }

        if (settings.notifyOwner()) {
            MESSAGEUTILS.sendLang(player, spawnFallback ? "grave-relocated-far" : "grave-relocated", Map.of(
                    "%world%", LocationUtils.getWorldName(world),
                    "%x%", String.valueOf(result.x()),
                    "%y%", String.valueOf(result.y()),
                    "%z%", String.valueOf(result.z())
            ));
        }
    }

    @NotNull
    private static PlacementSettings buildPlacementSettings(@NotNull World world) {
        LocationUtils.HeightLimits limits = LocationUtils.getHeightLimits(world);
        return new PlacementSettings(
                true,
                CONFIG.getBoolean("safe-placement.avoid-lava", true),
                CONFIG.getBoolean("safe-placement.avoid-solid", true),
                CONFIG.getBoolean("safe-placement.avoid-nether-roof", true),
                CONFIG.getInt("safe-placement.nether-roof-y", 125),
                world.getEnvironment() == World.Environment.NETHER,
                CONFIG.getBoolean("safe-placement.require-ground-support", true),
                CONFIG.getInt("safe-placement.max-horizontal-radius", 16),
                CONFIG.getInt("safe-placement.max-vertical-distance", 128),
                (int) limits.min(),
                (int) limits.max(),
                CONFIG.getBoolean("safe-placement.notify-owner", true)
        );
    }
}
