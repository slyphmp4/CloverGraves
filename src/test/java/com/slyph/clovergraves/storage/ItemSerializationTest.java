package com.slyph.clovergraves.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.nio.ByteBuffer;
import java.util.Date;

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
        assertThrows(IllegalArgumentException.class, () -> ItemSerialization.deserialize(new byte[]{2, 0, 0, 0, 0}));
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
