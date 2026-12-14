package com.slyph.clovergraves.commands.subcommands;

import com.slyph.clovergraves.grave.Grave;
import com.slyph.clovergraves.grave.SpawnedGraves;
import com.slyph.clovergraves.schedulers.CloverScheduler;
import com.slyph.clovergraves.storage.EndReason;
import com.slyph.clovergraves.storage.GraveRecord;
import com.slyph.clovergraves.storage.ItemSerialization;
import com.slyph.clovergraves.storage.LocationCodec;
import com.slyph.clovergraves.storage.SqlGraveStorage;
import com.slyph.clovergraves.utils.CloverLogger;
import com.slyph.clovergraves.utils.InventoryOrderSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.slyph.clovergraves.AxGraves.EXECUTOR;
import static com.slyph.clovergraves.AxGraves.MESSAGEUTILS;

public enum Restore {
    INSTANCE;

    private static final String PERMISSION = "axgraves.restore";

    public void execute(CommandSender sender, String playerName, long id) {
        if (!History.authorized(sender, PERMISSION)) return;
        if (!(SpawnedGraves.storage() instanceof SqlGraveStorage storage)) {
            MESSAGEUTILS.sendLang(sender, "restore.unsupported");
            return;
        }

        Optional<UUID> cached = History.cachedOwner(playerName);
        EXECUTOR.execute(() -> {
            Optional<GraveRecord> entry = cached.or(() -> storage.historyOwner(playerName))
                    .flatMap(owner -> storage.historyEntry(id).filter(row -> row.owner().equals(owner)));
            CloverScheduler.get().run(() -> validate(sender, playerName, id, storage, entry));
        });
    }

    private void validate(CommandSender sender, String name, long id, SqlGraveStorage storage, Optional<GraveRecord> result) {
        if (!History.authorized(sender, PERMISSION)) return;
        Location location = result.map(row -> LocationCodec.deserialize(row.location())).orElse(null);
        if (location == null || !location.isWorldLoaded()) {
            MESSAGEUTILS.sendLang(sender, "restore.not-found", Map.of("%id%", String.valueOf(id), "%player%", name));
            return;
        }
        GraveRecord entry = result.orElseThrow();
        Map<String, String> tokens = Map.of("%id%", String.valueOf(id));
        if (entry.restored()) {
            MESSAGEUTILS.sendLang(sender, "restore.already-restored", tokens);
            return;
        }
        if (entry.endReason() == EndReason.LOOTED) {
            MESSAGEUTILS.sendLang(sender, "restore.empty", tokens);
            return;
        }
        ItemStack[] items;
        try {
            items = ItemSerialization.deserialize(entry.items());
        } catch (RuntimeException ex) {
            CloverLogger.error("failed to read grave history entry {}", id, ex);
            MESSAGEUTILS.sendLang(sender, "restore.failed", tokens);
            return;
        }
        if (entry.storedXP() <= 0 && Arrays.stream(items).noneMatch(item -> item != null && !item.isEmpty())) {
            MESSAGEUTILS.sendLang(sender, "restore.empty", tokens);
            return;
        }

        long createdAt = System.currentTimeMillis();
        EXECUTOR.execute(() -> {
            long liveId;
            try {
                liveId = storage.restore(entry, createdAt);
            } catch (RuntimeException ex) {
                CloverLogger.error("failed to persist restored grave {}", id, ex);
                CloverScheduler.get().run(() -> MESSAGEUTILS.sendLang(sender, "restore.failed", tokens));
                return;
            }
            CloverScheduler.get().run(() -> {
                if (liveId <= 0) {
                    MESSAGEUTILS.sendLang(sender, "restore.already-restored", tokens);
                    return;
                }
                activate(sender, name, storage, entry, items, liveId, createdAt);
            });
        });
    }

    private void activate(CommandSender sender, String name, SqlGraveStorage storage, GraveRecord entry,
                          ItemStack[] items, long liveId, long createdAt) {
        if (!History.authorized(sender, PERMISSION)) {
            rollback(storage, entry, liveId, createdAt);
            return;
        }

        Grave grave = null;
        try {
            Location location = LocationCodec.deserialize(entry.location());
            if (location == null) throw new IllegalStateException("Grave world was unloaded");
            grave = new Grave(location, Bukkit.getOfflinePlayer(entry.owner()), Arrays.asList(items), entry.storedXP(),
                    createdAt, InventoryOrderSnapshot.EMPTY);
            grave.assignStorageId(liveId);
            grave.markPersisted(grave.snapshot().version());
            SpawnedGraves.addGrave(grave);
        } catch (RuntimeException ex) {
            rollback(storage, entry, liveId, createdAt);
            if (grave != null) {
                SpawnedGraves.removeGrave(grave, EndReason.REMOVED);
                grave.despawnVisuals();
            }
            CloverLogger.error("failed to activate restored grave {}", entry.id(), ex);
            MESSAGEUTILS.sendLang(sender, "restore.failed", Map.of("%id%", String.valueOf(entry.id())));
            return;
        }
        Location location = grave.getLocation();
        MESSAGEUTILS.sendLang(sender, "restore.success", Map.of(
                "%id%", String.valueOf(entry.id()), "%player%", name,
                "%world%", location.getWorld().getName(), "%x%", String.valueOf(location.getBlockX()),
                "%y%", String.valueOf(location.getBlockY()), "%z%", String.valueOf(location.getBlockZ())));
    }

    private void rollback(SqlGraveStorage storage, GraveRecord entry, long liveId, long createdAt) {
        EXECUTOR.execute(() -> {
            try {
                storage.rollbackRestore(entry, liveId, createdAt);
            } catch (RuntimeException ex) {
                CloverLogger.error("failed to roll back restored grave {}", liveId, ex);
            }
        });
    }
}
