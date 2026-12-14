package com.slyph.clovergraves.listeners;

import com.slyph.clovergraves.grave.Grave;
import com.slyph.clovergraves.grave.GraveInventoryHolder;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class GraveInventoryListener implements Listener {
    @EventHandler(ignoreCancelled = true)
    public void onClick(@NotNull InventoryClickEvent event) {
        Grave grave = graveOf(event.getView());
        if (grave == null) return;
        if (!(event.getWhoClicked() instanceof Player player) || !grave.canLoot(player)
                || !grave.contents().isCurrentView(event.getView().getTopInventory())) {
            event.setCancelled(true);
            return;
        }

        int topSize = event.getView().getTopInventory().getSize();
        boolean clickedTop = event.getRawSlot() >= 0 && event.getRawSlot() < topSize;
        if (!allowed(clickedTop, event.getClick(), event.getAction())) {
            event.setCancelled(true);
            return;
        }

        if (clickedTop) grave.queueViewSync(player);
    }

    static boolean allowed(boolean top, ClickType click, InventoryAction action) {
        if (click == ClickType.DOUBLE_CLICK || click == ClickType.NUMBER_KEY || click == ClickType.SWAP_OFFHAND
                || click == ClickType.UNKNOWN || click == ClickType.MIDDLE || click == ClickType.CREATIVE) return false;
        return switch (action) {
            case PICKUP_ALL, PICKUP_SOME, PICKUP_HALF, PICKUP_ONE, DROP_ALL_SLOT, DROP_ONE_SLOT -> true;
            case MOVE_TO_OTHER_INVENTORY -> top;
            case NOTHING, PLACE_ALL, PLACE_SOME, PLACE_ONE, SWAP_WITH_CURSOR, DROP_ALL_CURSOR, DROP_ONE_CURSOR -> !top;
            default -> false;
        };
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(@NotNull InventoryDragEvent event) {
        Grave grave = graveOf(event.getView());
        if (grave == null) return;
        if (!(event.getWhoClicked() instanceof Player player) || !grave.canLoot(player)
                || !grave.contents().isCurrentView(event.getView().getTopInventory())) {
            event.setCancelled(true);
            return;
        }

        int topSize = event.getView().getTopInventory().getSize();
        if (event.getRawSlots().stream().anyMatch(slot -> slot >= 0 && slot < topSize)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(@NotNull InventoryCloseEvent event) {
        Grave grave = graveOf(event.getView());
        if (grave == null) return;

        if (!grave.contents().isCurrentView(event.getView().getTopInventory())) return;
        grave.syncFromView(null);
        grave.contents().closeViewIfEmpty();
    }

    @Nullable
    private Grave graveOf(@NotNull InventoryView view) {
        InventoryHolder holder = view.getTopInventory().getHolder();
        if (!(holder instanceof GraveInventoryHolder graveHolder)) return null;
        return graveHolder.grave();
    }
}
