package com.slyph.clovergraves.listeners;

import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumSet;

import static com.slyph.clovergraves.listeners.GraveInventoryListener.allowed;
import static org.junit.jupiter.api.Assertions.*;

class GraveInventoryListenerTest {
    @ParameterizedTest
    @EnumSource(InventoryAction.class)
    void onlyWithdrawalActionsAreAllowedInGraves(InventoryAction action) {
        var withdrawals = EnumSet.of(InventoryAction.PICKUP_ALL, InventoryAction.PICKUP_HALF,
                InventoryAction.PICKUP_ONE, InventoryAction.PICKUP_SOME, InventoryAction.DROP_ONE_SLOT,
                InventoryAction.DROP_ALL_SLOT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertEquals(withdrawals.contains(action), allowed(true, ClickType.LEFT, action));
    }

    @ParameterizedTest
    @EnumSource(value = ClickType.class, names = {"DOUBLE_CLICK", "NUMBER_KEY", "SWAP_OFFHAND", "CREATIVE", "MIDDLE", "UNKNOWN"})
    void unsafeClicksAreBlockedAcrossBothInventories(ClickType click) {
        assertFalse(allowed(true, click, InventoryAction.PICKUP_ALL));
        assertFalse(allowed(false, click, InventoryAction.PICKUP_ALL));
    }

    @Test
    void shiftClickOnlyMovesItemsOutOfTheGrave() {
        assertTrue(allowed(true, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY));
        assertFalse(allowed(false, ClickType.SHIFT_RIGHT, InventoryAction.MOVE_TO_OTHER_INVENTORY));
        assertTrue(allowed(false, ClickType.RIGHT, InventoryAction.PLACE_ONE));
    }
}
