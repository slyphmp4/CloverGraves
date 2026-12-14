package com.slyph.clovergraves.storage;

import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.io.Serializable;
import java.util.HashMap;
import java.util.Map;

final class LegacyItem implements Serializable {
    private static final long serialVersionUID = 1L;
    private Map<String, Object> map;

    ItemStack toStack() throws IOException {
        if (map == null || !"org.bukkit.inventory.ItemStack".equals(map.get("=="))
                || !Integer.valueOf(1).equals(map.get("schema_version")) || !(map.get("id") instanceof String)) {
            throw new IOException("Unsupported legacy item schema");
        }
        Map<String, Object> values = new HashMap<>(map);
        values.remove("==");
        return ItemStack.deserialize(values);
    }
}
