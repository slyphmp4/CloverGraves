package com.slyph.clovergraves.storage;

import com.slyph.clovergraves.utils.InventoryUtils;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class ItemSerialization {
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_COMPONENTS = 4096;
    private static final int STREAM_HEADER = 0xACED0005;
    private static final byte NATIVE_FORMAT = 1;
    private static final byte COMPONENT_FORMAT = 2;
    private static final Set<String> ITEM_KEYS = Set.of("schema_version", "DataVersion", "id", "count", "components");

    private ItemSerialization() {
    }

    public static byte[] serialize(ItemStack[] items) {
        checkLength(items.length);
        if (Bukkit.getServer() != null && "26.2".equals(Bukkit.getMinecraftVersion())
                && (Bukkit.getName() + " " + Bukkit.getVersion()).toLowerCase(Locale.ROOT).contains("cardboard")) {
            List<Map<String, Object>> maps = new ArrayList<>(items.length);
            for (ItemStack item : items) {
                if (item == null || item.isEmpty()) {
                    maps.add(null);
                    continue;
                }
                Map<String, Object> map = item.serialize();
                if (!item.equals(ItemStack.deserialize(map))) {
                    throw new IllegalArgumentException("Item component serialization did not preserve the item");
                }
                maps.add(map);
            }
            return encodeComponentMaps(maps);
        }
        byte[] bytes = ItemStack.serializeItemsAsBytes(items);
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Grave item data is too large");
        return bytes;
    }

    public static ItemStack[] deserialize(byte[] data) {
        if (data == null || data.length < 5 || data.length > MAX_BYTES) {
            throw new IllegalArgumentException("Invalid grave data size");
        }
        ByteBuffer buffer = ByteBuffer.wrap(data);
        if (buffer.getInt(0) == STREAM_HEADER) {
            try (LegacyItemInput input = new LegacyItemInput(data)) {
                if (input.readInt() != 0x43475231) throw new IOException("Unknown grave format");
                int count = input.readInt();
                checkLength(count);
                ItemStack[] items = new ItemStack[count];
                for (int i = 0; i < count; i++) items[i] = input.readItem();
                return items;
            } catch (IOException | ClassNotFoundException ex) {
                throw new IllegalArgumentException("Invalid legacy grave data", ex);
            }
        }

        if (data[0] == COMPONENT_FORMAT) {
            List<Map<String, Object>> maps = decodeComponentMaps(data);
            ItemStack[] items = new ItemStack[maps.size()];
            for (int i = 0; i < items.length; i++) {
                if (maps.get(i) != null) {
                    items[i] = ItemStack.deserialize(maps.get(i));
                    if (items[i].isEmpty()) throw new IllegalArgumentException("Stored item decoded as empty");
                }
            }
            return items;
        }

        if (buffer.get() != NATIVE_FORMAT) throw new IllegalArgumentException("Unknown item array version");
        int count = buffer.getInt();
        checkLength(count);
        for (int i = 0; i < count; i++) {
            if (buffer.remaining() < Integer.BYTES) throw new IllegalArgumentException("Missing item length");
            int size = buffer.getInt();
            if (size < 0 || size > buffer.remaining()) throw new IllegalArgumentException("Invalid item length");
            buffer.position(buffer.position() + size);
        }
        if (buffer.hasRemaining()) throw new IllegalArgumentException("Trailing item data");
        return ItemStack.deserializeItemsFromBytes(data);
    }

    static byte[] encodeComponentMaps(List<Map<String, Object>> maps) {
        checkLength(maps.size());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(COMPONENT_FORMAT);
            out.writeInt(maps.size());
            for (Map<String, Object> map : maps) {
                if (map == null) {
                    out.writeByte(0);
                    continue;
                }
                if (!ITEM_KEYS.containsAll(map.keySet()) || !Integer.valueOf(1).equals(map.get("schema_version"))
                        || !(map.get("DataVersion") instanceof Integer dataVersion) || dataVersion <= 0
                        || !(map.get("id") instanceof String id) || id.isBlank()
                        || !(map.getOrDefault("count", 1) instanceof Integer count) || count <= 0
                        || !(map.getOrDefault("components", Map.of()) instanceof Map<?, ?> components)
                        || components.size() > MAX_COMPONENTS) {
                    throw new IllegalArgumentException("Unsupported item component schema");
                }
                out.writeByte(1);
                out.writeInt(dataVersion);
                out.writeInt(count);
                writeString(out, id);
                out.writeInt(components.size());
                for (Map.Entry<?, ?> component : components.entrySet()) {
                    if (!(component.getKey() instanceof String key) || key.isBlank()
                            || !(component.getValue() instanceof String value) || value.isEmpty()) {
                        throw new IllegalArgumentException("Invalid item component");
                    }
                    writeString(out, key);
                    writeString(out, value);
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Could not encode item components", ex);
        }
        if (bytes.size() > MAX_BYTES) throw new IllegalArgumentException("Grave item data is too large");
        return bytes.toByteArray();
    }

    static List<Map<String, Object>> decodeComponentMaps(byte[] data) {
        if (data == null || data.length < 5 || data.length > MAX_BYTES || data[0] != COMPONENT_FORMAT) {
            throw new IllegalArgumentException("Invalid component array");
        }
        ByteBuffer in = ByteBuffer.wrap(data);
        in.get();
        int count = in.getInt();
        checkLength(count);
        List<Map<String, Object>> maps = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (!in.hasRemaining()) throw new IllegalArgumentException("Missing item marker");
            byte marker = in.get();
            if (marker == 0) {
                maps.add(null);
                continue;
            }
            if (marker != 1) throw new IllegalArgumentException("Invalid item marker");
            int dataVersion = readInt(in);
            int amount = readInt(in);
            String id = readString(in);
            int componentCount = readInt(in);
            if (dataVersion <= 0 || amount <= 0 || id.isBlank() || componentCount < 0 || componentCount > MAX_COMPONENTS) {
                throw new IllegalArgumentException("Invalid item component header");
            }
            Map<String, String> components = new LinkedHashMap<>();
            for (int j = 0; j < componentCount; j++) {
                String key = readString(in);
                String value = readString(in);
                if (key.isBlank() || value.isEmpty() || components.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("Invalid or duplicate item component");
                }
            }
            maps.add(Map.of("schema_version", 1, "DataVersion", dataVersion, "count", amount,
                    "id", id, "components", components));
        }
        if (in.hasRemaining()) throw new IllegalArgumentException("Trailing item data");
        return maps;
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES - out.size() - Integer.BYTES) {
            throw new IllegalArgumentException("Grave item data is too large");
        }
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(ByteBuffer in) {
        int length = readInt(in);
        if (length < 0 || length > in.remaining()) throw new IllegalArgumentException("Invalid string length");
        ByteBuffer bytes = in.slice();
        bytes.limit(length);
        in.position(in.position() + length);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(bytes).toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("Invalid UTF-8 item data", ex);
        }
    }

    private static int readInt(ByteBuffer in) {
        if (in.remaining() < Integer.BYTES) throw new IllegalArgumentException("Missing item field");
        return in.getInt();
    }

    private static void checkLength(int length) {
        if (length < 0 || length > InventoryUtils.MAX_SLOTS) {
            throw new IllegalArgumentException("Invalid grave slot count " + length);
        }
    }
}
