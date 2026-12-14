package com.slyph.clovergraves.utils;

import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TextFormatterTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @ParameterizedTest
    @ValueSource(strings = {"&aBcDeF", "&#AbCdEf", "<#abcdef>", "&x&A&b&C&d&E&f"})
    void acceptsHexColors(String prefix) {
        var text = TextFormatter.format(prefix + "Могила");
        assertEquals("Могила", PLAIN.serialize(text));
        assertEquals(TextColor.color(0xabcdef), text.color());
    }

    @Test
    void malformedHexIsSafe() {
        assertDoesNotThrow(() -> TextFormatter.format("&#123Z45 &7 <#zzz>"));
        assertEquals("OK", PLAIN.serialize(TextFormatter.format("&aO&rK")));
    }

    @Test
    void commandArgumentsCannotSupplyMarkupOrOtherPlaceholders() {
        String untrusted = "&a<red>test</red>%world%";
        var text = TextFormatter.format("&7%value% %world%", Map.of("%value%", untrusted, "%world%", "spawn"));
        assertEquals(untrusted + " spawn", PLAIN.serialize(text));
    }
}
