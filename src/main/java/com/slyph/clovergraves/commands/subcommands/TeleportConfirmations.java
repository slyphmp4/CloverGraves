package com.slyph.clovergraves.commands.subcommands;

import org.bukkit.Location;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class TeleportConfirmations {
    private static final Map<UUID, Quote> quotes = new HashMap<>();

    private TeleportConfirmations() {
    }

    static void markConfirmable(UUID uuid, Location target, double cost, long windowSeconds) {
        quotes.put(uuid, new Quote(target.clone(), cost, System.nanoTime() + windowSeconds * 1_000_000_000L));
    }

    static boolean consumeIfConfirmed(UUID uuid, Location target, double cost) {
        Quote quote = quotes.remove(uuid);
        return quote != null && System.nanoTime() - quote.expiresAt() < 0
                && quote.target().equals(target) && quote.cost() == cost;
    }

    public static void clear(UUID uuid) {
        quotes.remove(uuid);
    }

    private record Quote(Location target, double cost, long expiresAt) {
    }
}
