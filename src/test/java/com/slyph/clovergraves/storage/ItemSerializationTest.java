package com.slyph.clovergraves.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.nio.ByteBuffer;
import java.util.Date;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ItemSerializationTest {
    @ParameterizedTest
    @ValueSource(ints = {-1, 55, Integer.MAX_VALUE})
    void invalidSlotCountsAreRejectedInBothFormats(int count) throws IOException {
        byte[] modern = ByteBuffer.allocate(5).put((byte) 1).putInt(count).array();
        byte[] legacy = legacy(count, null);
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(modern));
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(legacy));
    }

    @Test
    void legacyStreamRejectsUnexpectedTypesBeforeBukkit() throws IOException {
        byte[] data = legacy(1, new Date(0));
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(data));
        assertArrayEquals(new Object[]{null}, ItemSerialization.deserialize(legacy(1, null)));
    }

    @Test
    void truncatedOrOversizedFramesAreRejectedBeforeAllocation() {
        for (int length : new int[]{-1, 1, Integer.MAX_VALUE}) {
            byte[] data = ByteBuffer.allocate(9).put((byte) 1).putInt(1).putInt(length).array();
            assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(data));
        }
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(null));
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(new byte[4]));
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(new byte[]{1, 0, 0, 0, 0, 0}));
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(new byte[]{3, 0, 0, 0, 0}));
    }

    @Test
    void componentFormatPreservesSlotsAndTypedSnbtWithoutBukkit() {
        Map<String, Object> item = Map.of("schema_version", 1, "DataVersion", 5000,
                "id", "minecraft:diamond_sword", "count", 1, "components",
                Map.of("minecraft:custom_data", "{test:1b,bytes:[B;1b,2b]}",
                        "minecraft:custom_name", "\"Тест\"",
                        "!minecraft:enchantments", "{}"));
        List<Map<String, Object>> expected = Arrays.asList(null, item, null);
        byte[] encoded = ItemSerialization.encodeComponentMaps(expected);
        assertEquals(2, encoded[0]);
        assertEquals(expected, ItemSerialization.decodeComponentMaps(encoded));
        assertArrayEquals(new Object[]{null}, ItemSerialization.deserialize(new byte[]{2, 0, 0, 0, 1, 0}));
    }

    @Test
    void componentFormatRejectsMalformedFramesAndUnexpectedSchema() {
        Map<String, Object> item = Map.of("schema_version", 1, "DataVersion", 5000,
                "id", "minecraft:stone", "count", 2, "components", Map.of());
        byte[] valid = ItemSerialization.encodeComponentMaps(List.of(item));
        for (int length = 0; length < valid.length; length++) {
            byte[] truncated = Arrays.copyOf(valid, length);
            assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(truncated));
        }
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(trailing));
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(new byte[]{2, 0, 0, 0, 1, 7}));
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.encodeComponentMaps(
                List.of(Map.of("schema_version", 2, "DataVersion", 5000, "id", "minecraft:stone"))));
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.encodeComponentMaps(
                List.of(Map.of("schema_version", 1, "DataVersion", 5000, "id", "minecraft:stone",
                        "components", Map.of("minecraft:custom_data", new Date())))));
    }

    private static byte[] legacy(int count, Object value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream stream = new ObjectOutputStream(bytes)) {
            stream.writeInt(0x43475231);
            stream.writeInt(count);
            stream.writeObject(value);
        }
        return bytes.toByteArray();
    }
}
