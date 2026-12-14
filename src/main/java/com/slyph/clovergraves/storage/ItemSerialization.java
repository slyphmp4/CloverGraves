package com.slyph.clovergraves.storage;

import com.slyph.clovergraves.utils.InventoryUtils;
import org.bukkit.inventory.ItemStack;

import java.io.IOException;
import java.nio.ByteBuffer;

public final class ItemSerialization {
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int STREAM_HEADER = 0xACED0005;

    private ItemSerialization() {
    }

    public static byte[] serialize(ItemStack[] items) {
        checkLength(items.length);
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

        if (buffer.get() != 1) throw new IllegalArgumentException("Unknown item array version");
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

    private static void checkLength(int length) {
        if (length < 0 || length > InventoryUtils.MAX_SLOTS) {
            throw new IllegalArgumentException("Invalid grave slot count " + length);
        }
    }
}
