package com.slyph.clovergraves.grave;

import com.slyph.clovergraves.storage.EndReason;
import com.slyph.clovergraves.storage.GraveRecord;
import com.slyph.clovergraves.storage.GraveStorage;
import com.slyph.clovergraves.utils.LimitUtils;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;

import static com.slyph.clovergraves.AxGraves.CONFIG;

public class SpawnedGraves {
    private static final Set<Grave> graves = ConcurrentHashMap.newKeySet();
    private static final Map<BlockKey, Grave> byBlock = new ConcurrentHashMap<>();
    private static final Map<UUID, Grave> byEntity = new ConcurrentHashMap<>();
    private static final Map<UUID, ConcurrentLinkedDeque<Grave>> byOwner = new ConcurrentHashMap<>();
    private static final Map<ChunkKey, Set<Grave>> byChunk = new ConcurrentHashMap<>();
    private static final Queue<PendingRemoval> pendingRemovals = new ConcurrentLinkedQueue<>();

    private static volatile GraveStorage storage;

    public record PendingRemoval(long storageId, @NotNull EndReason reason, @Nullable GraveRecord remaining) {
        public PendingRemoval(long storageId, @NotNull EndReason reason) {
            this(storageId, reason, null);
        }
    }

    public static void setStorage(@Nullable GraveStorage newStorage) {
        storage = newStorage;
    }

    @Nullable
    public static GraveStorage storage() {
        return storage;
    }

    public static void addGrave(@NotNull Grave grave) {
        if (graves.contains(grave) || grave.isRemoved()) return;
        enforceLimit(grave);
        registerLoaded(grave);
    }

    public static void registerLoaded(@NotNull Grave grave) {
        if (grave.isRemoved() || !graves.add(grave)) return;
        byBlock.put(grave.getBlockKey(), grave);
        byOwner.computeIfAbsent(grave.ownerId(), ignored -> new ConcurrentLinkedDeque<>()).addLast(grave);
        byChunk.computeIfAbsent(grave.getChunkKey(), ignored -> ConcurrentHashMap.newKeySet()).add(grave);
        bindEntity(grave);
        GraveLifecycleService.get().register(grave);
    }

    private static void enforceLimit(@NotNull Grave grave) {
        Player player = grave.getPlayer().getPlayer();
        int graveLimit = player == null ? CONFIG.getInt("grave-limit", -1) : LimitUtils.getGraveLimit(player);
        if (graveLimit < 0) return;

        ConcurrentLinkedDeque<Grave> ownerGraves = byOwner.get(grave.ownerId());
        if (ownerGraves == null || ownerGraves.size() < graveLimit) return;

        List<Grave> active = ownerGraves.stream().filter(Grave::isActive).toList();
        for (int i = 0; i < active.size() && active.size() - i >= graveLimit; i++) {
            active.get(i).remove(EndReason.LIMIT);
        }
    }

    public static void removeGrave(@NotNull Grave grave, @NotNull EndReason reason) {
        GraveLifecycleService.get().unregister(grave);
        unbindEntity(grave);
        graves.remove(grave);
        byBlock.remove(grave.getBlockKey(), grave);

        UUID owner = grave.ownerId();
        ConcurrentLinkedDeque<Grave> ownerGraves = byOwner.get(owner);
        if (ownerGraves != null) {
            ownerGraves.remove(grave);
            if (ownerGraves.isEmpty()) byOwner.remove(owner, ownerGraves);
        }

        Set<Grave> chunkGraves = byChunk.get(grave.getChunkKey());
        if (chunkGraves != null) {
            chunkGraves.remove(grave);
            if (chunkGraves.isEmpty()) byChunk.remove(grave.getChunkKey(), chunkGraves);
        }

        if (!byBlock.containsKey(grave.getBlockKey()) && chunkGraves != null) {
            chunkGraves.stream().filter(other -> other.getBlockKey().equals(grave.getBlockKey()))
                    .max(java.util.Comparator.comparingLong(Grave::getSpawned))
                    .ifPresent(other -> byBlock.put(other.getBlockKey(), other));
        }
    }

    public static void retryRemoval(@NotNull PendingRemoval removal) {
        pendingRemovals.add(removal);
    }

    static void bindEntity(@NotNull Grave grave) {
        if (!graves.contains(grave) || grave.getEntity() == null) return;
        byEntity.put(grave.getEntity().getUniqueId(), grave);
    }

    static void unbindEntity(@NotNull Grave grave) {
        if (grave.getEntity() == null) return;
        byEntity.remove(grave.getEntity().getUniqueId(), grave);
    }

    @Nullable
    public static PendingRemoval pollRemoval() {
        return pendingRemovals.poll();
    }

    @Nullable
    public static Grave getGrave(@NotNull BlockKey key) {
        return byBlock.get(key);
    }

    @Nullable
    public static Grave getGrave(@NotNull UUID entityId) {
        return byEntity.get(entityId);
    }

    @NotNull
    public static Collection<Grave> getGraves() {
        return graves;
    }

    @NotNull
    public static List<Grave> getGraves(@NotNull UUID owner) {
        ConcurrentLinkedDeque<Grave> ownerGraves = byOwner.get(owner);
        return ownerGraves == null ? List.of() : ownerGraves.stream().filter(Grave::isActive).toList();
    }

    @NotNull
    public static List<Grave> getGraves(@NotNull ChunkKey chunkKey) {
        Set<Grave> chunkGraves = byChunk.get(chunkKey);
        return chunkGraves == null ? List.of() : List.copyOf(chunkGraves);
    }

    @NotNull
    public static Collection<Grave> getNearbyGraves(@NotNull Location center, double radius) {
        int minX = (int) Math.floor((center.getX() - radius) / 16);
        int maxX = (int) Math.floor((center.getX() + radius) / 16);
        int minZ = (int) Math.floor((center.getZ() - radius) / 16);
        int maxZ = (int) Math.floor((center.getZ() + radius) / 16);
        // Preserve support for unusually large configured radii without an enormous chunk loop.
        if (!Double.isFinite(radius) || (long) maxX - minX > 32 || (long) maxZ - minZ > 32) return getGraves();
        List<Grave> result = new ArrayList<>();
        UUID world = center.getWorld().getUID();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                Set<Grave> entries = byChunk.get(new ChunkKey(world, x, z));
                if (entries != null) result.addAll(entries);
            }
        }
        return result;
    }

    @Nullable
    public static Grave getLatestGrave(@NotNull UUID owner) {
        ConcurrentLinkedDeque<Grave> ownerGraves = byOwner.get(owner);
        if (ownerGraves == null) return null;
        var iterator = ownerGraves.descendingIterator();
        while (iterator.hasNext()) {
            Grave candidate = iterator.next();
            if (candidate.isActive()) return candidate;
        }
        return null;
    }

    public static int count() {
        return graves.size();
    }
}
