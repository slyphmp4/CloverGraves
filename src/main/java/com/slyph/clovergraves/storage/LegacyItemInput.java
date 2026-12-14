package com.slyph.clovergraves.storage;

import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.util.Set;

final class LegacyItemInput extends ObjectInputStream {
    private static final Set<String> TYPES = Set.of(
            LegacyItem.class.getName(), "java.lang.String", "java.lang.Number", "java.lang.Integer",
            "[Ljava.lang.Object;", "[Ljava.util.Map$Entry;", "java.util.HashMap", "java.util.LinkedHashMap",
            "com.google.common.collect.ImmutableMap$SerializedForm", "com.google.common.collect.RegularImmutableMap",
            "com.google.common.collect.SingletonImmutableBiMap"
    );

    LegacyItemInput(byte[] data) throws IOException {
        super(new ByteArrayInputStream(data));
        setObjectInputFilter(info -> {
            if (info.depth() > 12 || info.references() > 65536 || info.arrayLength() > 4096) {
                return ObjectInputFilter.Status.REJECTED;
            }
            if (info.serialClass() == null) return ObjectInputFilter.Status.UNDECIDED;
            return TYPES.contains(info.serialClass().getName())
                    ? ObjectInputFilter.Status.ALLOWED : ObjectInputFilter.Status.REJECTED;
        });
    }

    @Override
    protected ObjectStreamClass readClassDescriptor() throws IOException, ClassNotFoundException {
        ObjectStreamClass descriptor = super.readClassDescriptor();
        // Read the 2.2 wrapper as data without invoking Bukkit's global deserializer registry.
        if (descriptor.getName().equals("org.bukkit.util.io.Wrapper")
                && descriptor.getSerialVersionUID() == -986209235411767547L
                && descriptor.getFields().length == 1 && descriptor.getField("map") != null
                && "Ljava/util/Map;".equals(descriptor.getField("map").getTypeString())) {
            return ObjectStreamClass.lookup(LegacyItem.class);
        }
        if (!TYPES.contains(descriptor.getName())) throw new InvalidClassException("Unsupported legacy item type");
        return descriptor;
    }

    @Override
    protected Class<?> resolveProxyClass(String[] interfaces) throws IOException {
        throw new InvalidClassException("Proxies are not valid grave data");
    }

    ItemStack readItem() throws IOException, ClassNotFoundException {
        Object value = readObject();
        if (value == null) return null;
        if (!(value instanceof LegacyItem item)) throw new IOException("Expected an item");
        return item.toStack();
    }
}
