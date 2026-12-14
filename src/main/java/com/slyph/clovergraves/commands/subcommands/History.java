package com.slyph.clovergraves.commands.subcommands;

import com.slyph.clovergraves.grave.SpawnedGraves;
import com.slyph.clovergraves.schedulers.CloverScheduler;
import com.slyph.clovergraves.storage.GraveRecord;
import com.slyph.clovergraves.storage.ItemSerialization;
import com.slyph.clovergraves.storage.LocationCodec;
import com.slyph.clovergraves.storage.SqlGraveStorage;
import com.slyph.clovergraves.utils.CloverLogger;
import com.slyph.clovergraves.utils.TextFormatter;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.slyph.clovergraves.AxGraves.EXECUTOR;
import static com.slyph.clovergraves.AxGraves.MESSAGEUTILS;

public enum History {
    INSTANCE;

    private static final int DISPLAY_LIMIT = 20;

    static Optional<UUID> cachedOwner(String name) {
        if (name.isBlank() || name.length() > 64) return Optional.empty();
        if (name.length() == 36) {
            try {
                UUID uuid = UUID.fromString(name);
                return uuid.toString().equalsIgnoreCase(name) ? Optional.of(uuid) : Optional.empty();
            } catch (IllegalArgumentException ex) {
                return Optional.empty();
            }
        }
        return Optional.ofNullable(Bukkit.getOfflinePlayerIfCached(name)).map(OfflinePlayer::getUniqueId);
    }

    static boolean authorized(CommandSender sender, String permission) {
        if (sender instanceof Player player && !player.isOnline()) return false;
        if (sender.hasPermission(permission)) return true;
        MESSAGEUTILS.sendLang(sender, "commands.no-permission");
        return false;
    }

    public void execute(CommandSender sender, String playerName) {
        if (!authorized(sender, "axgraves.history")) return;
        if (!(SpawnedGraves.storage() instanceof SqlGraveStorage storage)) {
            MESSAGEUTILS.sendLang(sender, "restore.unsupported");
            return;
        }
        Optional<UUID> cached = cachedOwner(playerName);
        EXECUTOR.execute(() -> {
            List<GraveRecord> entries = cached.or(() -> storage.historyOwner(playerName))
                    .map(owner -> storage.history(owner, DISPLAY_LIMIT)).orElseGet(List::of);
            CloverScheduler.get().run(() -> {
                if (authorized(sender, "axgraves.history")) render(sender, playerName, entries);
            });
        });
    }

    private void render(CommandSender sender, String displayName, List<GraveRecord> entries) {
        if (entries.isEmpty()) {
            MESSAGEUTILS.sendLang(sender, "history.empty", Map.of("%player%", displayName));
            return;
        }

        MESSAGEUTILS.sendLang(sender, "history.header", Map.of("%player%", displayName));
        for (GraveRecord entry : entries) {
            MESSAGEUTILS.sendLang(sender, entry.restored() ? "history.entry-restored" : "history.entry", describeEntry(entry));
        }
    }

    private Map<String, String> describeEntry(GraveRecord entry) {
        Location location = LocationCodec.deserialize(entry.location());
        String world = location != null && location.getWorld() != null ? location.getWorld().getName() : "?";
        int x = location != null ? location.getBlockX() : 0;
        int y = location != null ? location.getBlockY() : 0;
        int z = location != null ? location.getBlockZ() : 0;

        int items = 0;
        try {
            for (ItemStack item : ItemSerialization.deserialize(entry.items())) {
                if (item != null && !item.getType().isAir()) items++;
            }
        } catch (RuntimeException ex) {
            CloverLogger.error("could not read items for history entry {}", entry.id(), ex);
            items = -1;
        }

        long endedAt = entry.endedAt() != null ? entry.endedAt() : entry.createdAt();
        String reason = entry.endReason() != null ? entry.endReason().name().toLowerCase(Locale.ROOT) : "unknown";

        return Map.of(
                "%id%", String.valueOf(entry.id()),
                "%world%", world,
                "%x%", String.valueOf(x),
                "%y%", String.valueOf(y),
                "%z%", String.valueOf(z),
                "%items%", items < 0 ? "?" : String.valueOf(items),
                "%xp%", String.valueOf(entry.storedXP()),
                "%reason%", reason,
                "%time%", TextFormatter.formatTime(System.currentTimeMillis() - endedAt)
        );
    }
}
