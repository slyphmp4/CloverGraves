package com.slyph.clovergraves.grave;

import com.slyph.clovergraves.api.events.GraveInteractEvent;
import com.slyph.clovergraves.api.events.GraveOpenEvent;
import com.slyph.clovergraves.config.GraveSettings;
import com.slyph.clovergraves.config.HologramSettings;
import com.slyph.clovergraves.grave.hologram.GraveHologram;
import com.slyph.clovergraves.grave.hologram.TextDisplayGraveHologram;
import com.slyph.clovergraves.schedulers.CloverScheduler;
import com.slyph.clovergraves.schedulers.SaveGraves;
import com.slyph.clovergraves.storage.EndReason;
import com.slyph.clovergraves.storage.ItemSerialization;
import com.slyph.clovergraves.storage.LocationCodec;
import com.slyph.clovergraves.utils.ExperienceUtils;
import com.slyph.clovergraves.utils.InventoryOrderSnapshot;
import com.slyph.clovergraves.utils.InventoryUtils;
import com.slyph.clovergraves.utils.LocationUtils;
import com.slyph.clovergraves.utils.TextFormatter;
import com.slyph.clovergraves.utils.Utils;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.slyph.clovergraves.AxGraves.CONFIG;
import static com.slyph.clovergraves.AxGraves.LANG;
import static com.slyph.clovergraves.AxGraves.MESSAGEUTILS;

public class Grave {
    private static final Vector ZERO_VECTOR = new Vector(0, 0, 0);
    private static final float HOLOGRAM_LINE_SPACING = 0.3f;
    private static final long INTERACTION_DEBOUNCE_NANOS = 100_000_000L;

    private final long spawned;
    private final Location location;
    private final String storageLocation;
    private final BlockKey blockKey;
    private final ChunkKey chunkKey;
    private final OfflinePlayer player;
    private final String playerName;
    private final int rows;
    private final GraveContents contents;
    private final UUID ownerId;
    private Player pendingLooter;
    private final AtomicBoolean removed = new AtomicBoolean(false);
    private final Map<UUID, Long> lastProtectionNotice = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastInteractionAt = new ConcurrentHashMap<>();

    private ArmorStand entity;
    private GraveHologram hologram;
    private EndReason pendingRemovalReason;
    private volatile EndReason removalReason;
    private long lastHologramUpdateAt;
    private volatile long storageId = -1;
    private volatile long lastPersistedVersion = -1;

    public Grave(@NotNull Location loc, @NotNull OfflinePlayer offlinePlayer, @NotNull List<ItemStack> items,
                 int storedXP, long date, @NotNull InventoryOrderSnapshot orderSnapshot) {
        List<ItemStack> filtered = new ArrayList<>(items);
        filtered.removeIf(it -> it == null || it.isEmpty());
        filtered.replaceAll(ItemStack::clone);
        filtered = InventoryUtils.reorderInventory(orderSnapshot, filtered);

        if (filtered.size() > InventoryUtils.MAX_SLOTS) throw new IllegalArgumentException("Too many grave items");

        location = LocationUtils.getCenterOf(loc, true, false);
        LocationUtils.clampLocation(location);
        storageLocation = LocationCodec.serialize(location);
        blockKey = BlockKey.of(location);
        chunkKey = ChunkKey.of(location);
        player = offlinePlayer;
        ownerId = offlinePlayer.getUniqueId();
        playerName = offlinePlayer.getName() == null ? LANG.getString("unknown-player", "???") : offlinePlayer.getName();
        spawned = date;
        rows = InventoryUtils.getRequiredRows(filtered.size());
        Component title = TextFormatter.format(LANG.getString("gui-name", "&0%player%'s Grave"), Map.of("%player%", playerName));
        contents = new GraveContents(location, title, filtered, storedXP);
        contents.refreshSnapshot();
        try {
            spawnVisuals();
        } catch (RuntimeException ex) {
            despawnVisuals();
            throw ex;
        }
    }

    public boolean isChunkLoaded() {
        World world = location.getWorld();
        return world != null && world.isChunkLoaded(chunkKey.x(), chunkKey.z());
    }

    public void onChunkLoaded() {
        if (removed.get()) return;

        EndReason pending = pendingRemovalReason;
        if (pending != null) {
            pendingRemovalReason = null;
            remove(pending);
            if (removed.get()) return;
        }

        spawnVisuals();
    }

    public void spawnVisuals() {
        if (removed.get() || !isChunkLoaded()) return;

        if (entity == null || entity.isDead()) {
            SpawnedGraves.unbindEntity(this);
            spawnMarker();
        }
        if (hologram == null || !hologram.isValid()) updateHologram();
    }

    private void spawnMarker() {
        World world = Objects.requireNonNull(location.getWorld(), "grave world");
        Location headLocation = location.clone().add(0, 1 + CONFIG.getFloat("head-height", -1.2f), 0);
        ArmorStand created = (ArmorStand) world.spawnEntity(headLocation, EntityType.ARMOR_STAND);
        entity = created; // Keep a cleanup handle if marker configuration fails.
        created.setVisible(false);
        created.setSmall(true);
        created.setBasePlate(false);
        created.setGravity(false);
        created.setInvulnerable(true);
        created.setSilent(true);
        created.setPersistent(false);
        created.setCollidable(false);
        created.setCanPickupItems(false);
        if (created.getEquipment() != null) created.getEquipment().setHelmet(Utils.getPlayerHead(player));
        created.addEquipmentLock(EquipmentSlot.HEAD, ArmorStand.LockType.ADDING_OR_CHANGING);
        created.addEquipmentLock(EquipmentSlot.HEAD, ArmorStand.LockType.REMOVING_OR_CHANGING);

        float yaw = CONFIG.getBoolean("rotate-head-360", true)
                ? location.getYaw()
                : LocationUtils.getNearestDirection(location.getYaw());
        created.setRotation(yaw, 0f);

        SpawnedGraves.bindEntity(this);
    }

    public void despawnVisuals() {
        closeAllViewers();
        SpawnedGraves.unbindEntity(this);

        if (entity != null && !entity.isDead()) entity.remove();
        entity = null;

        if (hologram != null) hologram.remove();
        hologram = null;
    }

    void rotateMarker(@NotNull GraveSettings settings) {
        ArmorStand marker = entity;
        if (removed.get() || marker == null || marker.isDead()) return;
        Location current = marker.getLocation();
        marker.setRotation(current.getYaw() + settings.autoRotationSpeed(), current.getPitch());
    }

    void maintainOpenView(@NotNull GraveSettings settings) {
        if (removed.get()) return;
        closeDistantViewers(settings);
        contents.closeViewIfEmpty();
    }

    boolean hasOpenViewers() {
        Inventory view = contents.viewIfOpen();
        return view != null && !view.getViewers().isEmpty();
    }

    private void closeDistantViewers(@NotNull GraveSettings settings) {
        Inventory view = contents.viewIfOpen();
        if (view == null) return;

        for (HumanEntity viewer : new ArrayList<>(view.getViewers())) {
            boolean tooFar = !Objects.equals(viewer.getWorld(), location.getWorld())
                    || viewer.getLocation().distanceSquared(location) > settings.interactRadiusSquared();
            if (tooFar || !(viewer instanceof Player player) || !canLoot(player)) closeFor(viewer);
        }
    }

    public void interact(@NotNull Player opener, EquipmentSlot slot) {
        if (slot != EquipmentSlot.HAND) return;
        performInteraction(opener, opener.isSneaking());
    }

    private void performInteraction(@NotNull Player opener, boolean instantPickupRequested) {
        if (!isActive() || opener.getGameMode() == GameMode.SPECTATOR) return;
        if (!acceptInteraction(opener)) return;

        GraveSettings settings = GraveSettings.current();
        if (!opener.getWorld().equals(location.getWorld())) return;
        if (opener.getLocation().distanceSquared(location) > settings.interactRadiusSquared()) return;

        boolean isOwner = opener.getUniqueId().equals(ownerId);
        boolean adminBypass = opener.hasPermission("axgraves.admin");

        if (settings.interactOnlyOwn() && !isOwner && !adminBypass) {
            MESSAGEUTILS.sendLang(opener, "interact.not-your-grave");
            return;
        }

        if (!isOwner && !adminBypass && !opener.hasPermission("axgraves.protection.bypass") && isProtected(settings)) {
            notifyProtected(opener, settings);
            return;
        }

        GraveInteractEvent interactEvent = new GraveInteractEvent(opener, this);
        Bukkit.getPluginManager().callEvent(interactEvent);
        if (interactEvent.isCancelled() || !canLoot(opener)) return;
        settings = GraveSettings.current();

        if (instantPickupRequested) {
            if (!settings.enableInstantPickup()) return;
            if (settings.instantPickupOnlyOwn() && !isOwner) return;
            instantPickup(opener, settings);
            return;
        }

        GraveOpenEvent openEvent = new GraveOpenEvent(opener, this);
        Bukkit.getPluginManager().callEvent(openEvent);
        if (openEvent.isCancelled() || !canLoot(opener)) return;

        syncFromView(null);
        if (removed.get()) return;
        if (contents.countItems() == 0) {
            transferXP(opener);
            remove(EndReason.LOOTED);
            return;
        }
        opener.openInventory(getGui());
    }

    public boolean canLoot(@NotNull Player viewer) {
        if (!isActive() || !viewer.isOnline() || viewer.isDead() || viewer.getGameMode() == GameMode.SPECTATOR) return false;
        GraveSettings settings = GraveSettings.current();
        if (!viewer.getWorld().equals(location.getWorld())) return false;
        if (viewer.getLocation().distanceSquared(location) > settings.interactRadiusSquared()) return false;

        boolean owner = viewer.getUniqueId().equals(ownerId);
        boolean administrator = viewer.hasPermission("axgraves.admin");
        if (settings.interactOnlyOwn() && !owner && !administrator) return false;

        return owner || administrator || viewer.hasPermission("axgraves.protection.bypass") || !isProtected(settings);
    }

    private boolean acceptInteraction(@NotNull Player opener) {
        long now = System.nanoTime();
        Long previous = lastInteractionAt.put(opener.getUniqueId(), now);
        return previous == null || now - previous >= INTERACTION_DEBOUNCE_NANOS;
    }

    private boolean isProtected(@NotNull GraveSettings settings) {
        if (settings.protectionSeconds() <= 0) return false;
        return System.currentTimeMillis() - spawned < settings.protectionSeconds() * 1_000L;
    }

    private void notifyProtected(@NotNull Player opener, @NotNull GraveSettings settings) {
        long now = System.currentTimeMillis();
        long cooldownMillis = settings.protectionMessageCooldownSeconds() * 1_000L;
        Long last = lastProtectionNotice.get(opener.getUniqueId());
        if (last != null && now - last < cooldownMillis) return;
        lastProtectionNotice.put(opener.getUniqueId(), now);

        long remaining = Math.max(0, settings.protectionSeconds() * 1_000L - (now - spawned));
        MESSAGEUTILS.sendLang(opener, "interact.protected", Map.of("%time%", TextFormatter.formatTime(remaining)));
    }

    private void transferXP(@NotNull Player opener) {
        int xp = contents.takeXP();
        if (xp == 0) return;
        ExperienceUtils.changeExp(opener, xp);
    }

    private void instantPickup(@NotNull Player opener, @NotNull GraveSettings settings) {
        syncFromView(null);
        if (!canLoot(opener)) return;
        long before = snapshot().version();
        transferXP(opener);

        PlayerInventory inventory = opener.getInventory();
        ItemStack[] snapshot = contents.items().clone();
        boolean changed = false;

        try {
            for (int i = 0; i < snapshot.length; i++) {
                ItemStack stored = snapshot[i];
                if (stored == null || stored.getType().isAir()) continue;
                ItemStack item = stored.clone(); // addItem may mutate the argument's amount.

                if (settings.autoEquipArmor()) {
                    Material material = item.getType();
                    if (isSlotEmpty(inventory.getHelmet()) && Utils.isHelmet(material)) {
                        inventory.setHelmet(item);
                        snapshot[i] = null;
                        changed = true;
                        continue;
                    }
                    if (isSlotEmpty(inventory.getChestplate()) && Utils.isChestplate(material)) {
                        inventory.setChestplate(item);
                        snapshot[i] = null;
                        changed = true;
                        continue;
                    }
                    if (isSlotEmpty(inventory.getLeggings()) && Utils.isLeggings(material)) {
                        inventory.setLeggings(item);
                        snapshot[i] = null;
                        changed = true;
                        continue;
                    }
                    if (isSlotEmpty(inventory.getBoots()) && Utils.isBoots(material)) {
                        inventory.setBoots(item);
                        snapshot[i] = null;
                        changed = true;
                        continue;
                    }
                }

                Map<Integer, ItemStack> leftover = inventory.addItem(item);
                changed = true;
                snapshot[i] = leftover.isEmpty() ? null : leftover.values().iterator().next();
            }
        } finally {
            if (changed) contents.setItems(snapshot);
            if (contents.snapshot().empty()) remove(EndReason.LOOTED);
            else if (snapshot().version() != before) SaveGraves.saveNow(this);
        }
        if (isActive()) updateHologramText(System.currentTimeMillis(), true);
    }

    public void queueViewSync(@NotNull Player looter) {
        Inventory view = contents.viewIfOpen();
        if (!isActive() || view == null || view.isEmpty()) return;
        boolean queued = pendingLooter != null;
        pendingLooter = looter;
        if (queued) return;
        CloverScheduler.get().runLaterAt(location, task -> syncFromView(null), 1L);
    }

    public void syncFromView(@Nullable Player looter) {
        if (removed.get()) return;

        if (pendingLooter != null) {
            looter = pendingLooter;
            pendingLooter = null;
        }
        int before = contents.countItems();
        boolean changed = contents.syncFromView();
        if (!changed) return;

        int after = contents.countItems();
        if (looter != null && before > 0 && after == 0 && canLoot(looter)) transferXP(looter);

        if (contents.snapshot().empty()) {
            remove(EndReason.LOOTED);
            return;
        }
        SaveGraves.saveNow(this);
        updateHologramText(System.currentTimeMillis(), true);
    }

    private boolean isSlotEmpty(ItemStack item) {
        return item == null || item.getType().isAir();
    }

    public void updateHologram() {
        if (removed.get() || !isChunkLoaded()) return;
        if (hologram != null) hologram.remove();

        long now = System.currentTimeMillis();
        List<Component> formatted = formatHologramLines(now);
        double height = CONFIG.getFloat("hologram-height", 0.75f) + 1;
        Location topLocation = location.clone().add(0, height, 0);
        HologramSettings settings = HologramSettings.parse(CONFIG.getSection("holograms"));

        hologram = new TextDisplayGraveHologram(topLocation, formatted, settings, HOLOGRAM_LINE_SPACING);
        lastHologramUpdateAt = now;
    }

    void updateHologramText(long now, boolean force) {
        if (removed.get() || !isChunkLoaded()) return;
        if (hologram == null || !hologram.isValid()) {
            updateHologram();
            return;
        }

        if (!force && now - lastHologramUpdateAt < 1_000L) return;
        lastHologramUpdateAt = now;
        hologram.setLines(formatHologramLines(now));
    }

    @NotNull
    private List<Component> formatHologramLines(long now) {
        GraveSnapshot snapshot = contents.snapshot();
        int despawnTime = GraveSettings.current().despawnTimeSeconds();
        long remaining;
        if (despawnTime == -1) {
            remaining = Math.max(0L, now - spawned);
        } else {
            long expiresAt = spawned + despawnTime * 1_000L;
            remaining = Math.max(0L, expiresAt - now);
            if (remaining > 0L) remaining = ((remaining + 999L) / 1_000L) * 1_000L;
        }

        Map<String, String> values = Map.of(
                "%player%", playerName, "%item%", String.valueOf(snapshot.itemCount()),
                "%xp%", String.valueOf(snapshot.storedXP()), "%despawn-time%", TextFormatter.formatTime(remaining));
        List<Component> formatted = new ArrayList<>();
        for (String line : LANG.getStringList("hologram")) formatted.add(TextFormatter.format(line, values));
        return formatted;
    }

    public int countItems() {
        return contents.countItems();
    }

    public void remove() {
        remove(EndReason.REMOVED);
    }

    public void remove(@NotNull EndReason reason) {
        if (removed.get()) return;

        Runnable action = () -> {
            if (removed.get()) return;
            contents.syncFromView();
            if (!isChunkLoaded() && requiresLoadedRemoval()) {
                if (pendingRemovalReason == null) pendingRemovalReason = reason;
                return;
            }
            if (!removed.compareAndSet(false, true)) return;
            removalReason = reason;
            pendingRemovalReason = null;
            pendingLooter = null;
            SpawnedGraves.removeGrave(this, reason);
            GraveSnapshot last = snapshot();
            boolean retain = !GraveSettings.current().dropItems() && reason != EndReason.LOOTED && last.itemCount() > 0;
            byte[] items = retain ? last.serializedItems() : ItemSerialization.serialize(new ItemStack[0]);
            SaveGraves.removeNow(this, reason, new GraveSnapshot(last.version(), retain ? last.itemCount() : 0, 0, items, !retain));
            try {
                removeInventory();
            } finally {
                despawnVisuals();
            }
        };

        if (CloverScheduler.get().isOwnedByCurrentRegion(location)) action.run();
        else CloverScheduler.get().runAt(location, action);
    }

    private boolean requiresLoadedRemoval() {
        GraveSettings settings = GraveSettings.current();
        return contents.storedXP() > 0 || settings.dropItems() && contents.countItems() > 0;
    }

    @Nullable
    public EndReason removalReason() {
        return removalReason;
    }

    public boolean isActive() {
        return !removed.get() && pendingRemovalReason == null;
    }

    public void removeInventory() {
        closeAllViewers();
        ItemStack[] drained = contents.drainItems();
        int xp = contents.takeXP();

        GraveSettings settings = GraveSettings.current();
        if (settings.dropItems()) {
            for (ItemStack item : drained) {
                if (item == null || item.getType().isAir()) continue;
                Item dropped = location.getWorld().dropItem(location.clone(), item);
                if (!settings.droppedItemVelocity()) dropped.setVelocity(ZERO_VECTOR);
            }
        }

        if (xp != 0) {
            ExperienceOrb orb = (ExperienceOrb) location.getWorld().spawnEntity(location, EntityType.EXPERIENCE_ORB);
            orb.setExperience(xp);
        }
    }

    private void closeAllViewers() {
        Inventory view = contents.viewIfOpen();
        if (view == null) return;
        for (HumanEntity viewer : new ArrayList<>(view.getViewers())) closeFor(viewer);
    }

    private void closeFor(@NotNull HumanEntity viewer) {
        if (contents.isCurrentView(viewer.getOpenInventory().getTopInventory())) viewer.closeInventory();
    }

    @NotNull
    public GraveContents contents() {
        return contents;
    }

    @NotNull
    public GraveSnapshot snapshot() {
        return contents.snapshot();
    }

    @NotNull
    public BlockKey getBlockKey() {
        return blockKey;
    }

    @NotNull
    public ChunkKey getChunkKey() {
        return chunkKey;
    }

    @NotNull
    public String getStorageLocation() {
        return storageLocation;
    }

    public boolean isRemoved() {
        return removed.get();
    }

    public long storageId() {
        return storageId;
    }

    public void assignStorageId(long id) {
        storageId = id;
    }

    public long lastPersistedVersion() {
        return lastPersistedVersion;
    }

    public void markPersisted(long version) {
        lastPersistedVersion = version;
    }

    public Location getLocation() {
        return location;
    }

    public UUID ownerId() {
        return ownerId;
    }

    public OfflinePlayer getPlayer() {
        return player;
    }

    public long getSpawned() {
        return spawned;
    }

    @NotNull
    public Inventory getGui() {
        GraveLifecycleService.get().markViewOpen(this);
        return contents.openFor(new GraveInventoryHolder(this), rows);
    }

    public int getStoredXP() {
        return contents.storedXP();
    }

    @Nullable
    public ArmorStand getEntity() {
        return entity;
    }

    @Nullable
    public GraveHologram getHologram() {
        return hologram;
    }

    public String getPlayerName() {
        return playerName;
    }
}
