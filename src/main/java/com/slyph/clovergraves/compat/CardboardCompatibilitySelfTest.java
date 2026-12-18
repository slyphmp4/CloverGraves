package com.slyph.clovergraves.compat;

import com.slyph.clovergraves.AxGraves;
import com.slyph.clovergraves.config.HologramSettings;
import com.slyph.clovergraves.grave.Grave;
import com.slyph.clovergraves.grave.GraveInventoryHolder;
import com.slyph.clovergraves.grave.SpawnedGraves;
import com.slyph.clovergraves.grave.hologram.TextDisplayGraveHologram;
import com.slyph.clovergraves.storage.EndReason;
import com.slyph.clovergraves.storage.ItemSerialization;
import com.slyph.clovergraves.utils.CloverLogger;
import com.slyph.clovergraves.utils.InventoryOrderSnapshot;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class CardboardCompatibilitySelfTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private CardboardCompatibilitySelfTest() {
    }

    public static void run() {
        List<Entity> spawned = new ArrayList<>();
        TextDisplayGraveHologram hologram = null;
        Grave lifecycleGrave = null;
        try {
            if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("compatibility test is not on the server thread");
            World world = Bukkit.getWorlds().stream().findFirst().orElseThrow();
            Location location = world.getSpawnLocation().clone().add(0.5, 3, 0.5);

            location.getChunk().load();
            location.clone().add(2, 0, 0).getChunk().load();
            ItemStack[] source = {new ItemStack(Material.STONE, 3), new ItemStack(Material.DIAMOND_SWORD, 1), null};
            NamespacedKey key = new NamespacedKey(AxGraves.getInstance(), "selftest");
            source[1].editMeta(meta -> {
                meta.displayName(Component.text("Тест " + Bukkit.getMinecraftVersion()));
                meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, "preserved");
                meta.getPersistentDataContainer().set(new NamespacedKey(AxGraves.getInstance(), "selftest_bytes"),
                        PersistentDataType.BYTE_ARRAY, new byte[]{1, -2, 3});
                meta.lore(List.of(Component.text("Compatibility lore")));
                meta.addEnchant(Enchantment.SHARPNESS, 3, true);
            });
            ItemStack[] restored = ItemSerialization.deserialize(ItemSerialization.serialize(source));
            if (restored.length != 3 || restored[0] == null || restored[0].getType() != Material.STONE || restored[0].getAmount() != 3) {
                throw new IllegalStateException("Bukkit item serialization round-trip failed");
            }

            if (!source[1].equals(restored[1]) || !"preserved".equals(
                    restored[1].getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING))) {
                throw new IllegalStateException("Item metadata round-trip failed");
            }

            if (restored[2] != null && !restored[2].isEmpty()) {
                throw new IllegalStateException("Empty item slot was not preserved");
            }

            ArmorStand armorStand = (ArmorStand) world.spawnEntity(location, EntityType.ARMOR_STAND);
            spawned.add(armorStand);
            armorStand.setVisible(false);
            armorStand.setGravity(false);
            armorStand.setPersistent(false);
            armorStand.setInvulnerable(true);
            if (armorStand.getEquipment() != null) armorStand.getEquipment().setHelmet(new ItemStack(Material.PLAYER_HEAD));
            armorStand.addEquipmentLock(EquipmentSlot.HEAD, ArmorStand.LockType.ADDING_OR_CHANGING);
            armorStand.addEquipmentLock(EquipmentSlot.HEAD, ArmorStand.LockType.REMOVING_OR_CHANGING);
            if (!armorStand.hasEquipmentLock(EquipmentSlot.HEAD, ArmorStand.LockType.REMOVING_OR_CHANGING)) {
                throw new IllegalStateException("ArmorStand head removal lock failed");
            }

            TextDisplay entityTypeDisplay = (TextDisplay) world.spawnEntity(location.clone().add(0, 1, 0), EntityType.TEXT_DISPLAY);
            spawned.add(entityTypeDisplay);
            entityTypeDisplay.setPersistent(false);
            entityTypeDisplay.text(Component.text("EntityType route"));
            if (!"EntityType route".equals(PLAIN.serialize(entityTypeDisplay.text()))) {
                throw new IllegalStateException("EntityType.TEXT_DISPLAY route failed");
            }

            HologramSettings settings = HologramSettings.parse(null);
            hologram = new TextDisplayGraveHologram(
                    location.clone().add(0, 2, 0),
                    List.of(Component.text("CloverGraves"), Component.text("00:29:01")),
                    settings,
                    0.3f
            );
            if (!hologram.isValid()) throw new IllegalStateException("TextDisplay hologram failed to spawn");

            TextDisplay display = hologram.display();
            UUID displayId = display.getUniqueId();
            if (display.getAlignment() != settings.alignment()) throw new IllegalStateException("TextDisplay alignment failed");
            if (display.getBillboard() != settings.billboard()) throw new IllegalStateException("TextDisplay billboard failed");
            if (display.isSeeThrough() != settings.seeThrough()) throw new IllegalStateException("TextDisplay see-through failed");
            if (display.isShadowed() != settings.shadow()) throw new IllegalStateException("TextDisplay shadow failed");
            if (display.isDefaultBackground()) throw new IllegalStateException("TextDisplay custom background was not enabled");
            if (display.getLineWidth() != 1000) throw new IllegalStateException("TextDisplay line width failed");
            if (display.getInterpolationDelay() != 0) throw new IllegalStateException("TextDisplay interpolation delay is not zero");
            if (display.getInterpolationDuration() != 0) throw new IllegalStateException("TextDisplay interpolation duration is not zero");
            if (display.getTeleportDuration() != 0) throw new IllegalStateException("TextDisplay teleport duration is not zero");
            Color background = display.getBackgroundColor();
            if (background == null || background.asARGB() != settings.backgroundColor()) {
                throw new IllegalStateException("TextDisplay background failed");
            }

            String[] timerValues = {"00:29:00", "00:28:59", "00:28:58"};
            for (String timer : timerValues) {
                hologram.setLines(List.of(Component.text("CloverGraves"), Component.text(timer)));
                display = hologram.display();
                if (!displayId.equals(display.getUniqueId())) {
                    throw new IllegalStateException("TextDisplay entity was replaced during timer update");
                }
                if (!("CloverGraves\n" + timer).equals(PLAIN.serialize(display.text()))) {
                    throw new IllegalStateException("TextDisplay timer update failed at " + timer);
                }
                if (!hologram.isValid()) throw new IllegalStateException("TextDisplay hologram became invalid after timer update");
            }

            lifecycleGrave = new Grave(
                    location.clone().add(2, 0, 0),
                    Bukkit.getOfflinePlayer(UUID.randomUUID()),
                    List.of(new ItemStack(Material.STONE)),
                    0,
                    System.currentTimeMillis(),
                    InventoryOrderSnapshot.EMPTY
            );
            SpawnedGraves.addGrave(lifecycleGrave);

            ArmorStand firstMarker = lifecycleGrave.getEntity();
            if (firstMarker == null) throw new IllegalStateException("grave marker did not spawn in a loaded chunk");
            if (SpawnedGraves.getGrave(firstMarker.getUniqueId()) != lifecycleGrave) {
                throw new IllegalStateException("grave marker was not registered in the entity index");
            }

            UUID firstMarkerId = firstMarker.getUniqueId();
            lifecycleGrave.despawnVisuals();
            if (lifecycleGrave.getEntity() != null || lifecycleGrave.getHologram() != null) {
                throw new IllegalStateException("grave visuals were not cleared");
            }
            if (SpawnedGraves.getGrave(firstMarkerId) != null) {
                throw new IllegalStateException("despawned grave marker remained in the entity index");
            }

            lifecycleGrave.spawnVisuals();
            ArmorStand secondMarker = lifecycleGrave.getEntity();
            if (secondMarker == null || secondMarker.getUniqueId().equals(firstMarkerId)) {
                throw new IllegalStateException("grave visuals did not respawn with a fresh marker");
            }
            if (SpawnedGraves.getGrave(secondMarker.getUniqueId()) != lifecycleGrave) {
                throw new IllegalStateException("respawned grave marker was not rebound in the entity index");
            }

            GraveInventoryHolder inventoryHolder = new GraveInventoryHolder(lifecycleGrave);
            Inventory graveInventory = lifecycleGrave.contents().openFor(inventoryHolder, 1);
            if (inventoryHolder.getInventory() != graveInventory || graveInventory.getHolder() != inventoryHolder) {
                throw new IllegalStateException("grave inventory holder was not bound to the created inventory");
            }
            if (graveInventory.getSize() != 9) {
                throw new IllegalStateException("grave inventory has an unexpected size");
            }
            ItemStack firstItem = graveInventory.getItem(0);
            if (firstItem == null || firstItem.getType() != Material.STONE) {
                throw new IllegalStateException("grave inventory contents were not populated");
            }

            lifecycleGrave.contents().drainItems();
            lifecycleGrave.remove(EndReason.REMOVED);
            if (!lifecycleGrave.isRemoved()) throw new IllegalStateException("test grave was not removed");
            lifecycleGrave = null;

            CloverLogger.info("CLOVERGRAVES_COMPAT_SELFTEST_PASS");
        } catch (Throwable throwable) {
            CloverLogger.error("CLOVERGRAVES_COMPAT_SELFTEST_FAIL", throwable);
            Bukkit.getPluginManager().disablePlugin(AxGraves.getInstance());
        } finally {
            if (lifecycleGrave != null) {
                try {
                    lifecycleGrave.contents().drainItems();
                    lifecycleGrave.remove(EndReason.REMOVED);
                } catch (RuntimeException | LinkageError ex) {
                    CloverLogger.error("compatibility test cleanup failed", ex);
                }
            }
            if (hologram != null) {
                try {
                    hologram.remove();
                } catch (RuntimeException | LinkageError ex) {
                    CloverLogger.error("compatibility test cleanup failed", ex);
                }
            }
            for (Entity entity : spawned) {
                try {
                    entity.remove();
                } catch (RuntimeException | LinkageError ex) {
                    CloverLogger.error("compatibility test cleanup failed", ex);
                }
            }
        }
    }
}
