package com.slyph.clovergraves.utils;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public final class EconomyHook {
    private EconomyHook() {
    }

    @Nullable
    private static Economy get() {
        if (!Bukkit.getPluginManager().isPluginEnabled("Vault")) return null;
        RegisteredServiceProvider<Economy> provider = Bukkit.getServicesManager().getRegistration(Economy.class);
        return provider != null && provider.getPlugin().isEnabled() ? provider.getProvider() : null;
    }

    public static boolean isAvailable() {
        return get() != null;
    }

    public static boolean has(@NotNull OfflinePlayer player, double amount) {
        Economy provider = get();
        if (provider == null) return false;
        return provider.has(player, amount);
    }

    public static boolean withdraw(@NotNull OfflinePlayer player, double amount) {
        Economy provider = get();
        if (provider == null) return false;
        EconomyResponse response = provider.withdrawPlayer(player, amount);
        return response.transactionSuccess();
    }

    public static double balance(@NotNull OfflinePlayer player) {
        Economy provider = get();
        return provider == null ? 0 : provider.getBalance(player);
    }

    public static void refund(@NotNull OfflinePlayer player, double amount) {
        Economy provider = get();
        if (provider == null) {
            CloverLogger.error("cannot refund {} to {}, economy provider disconnected", amount, player.getUniqueId());
            return;
        }
        EconomyResponse response = provider.depositPlayer(player, amount);
        if (!response.transactionSuccess()) {
            CloverLogger.error("failed to refund {} to {} after a cancelled teleport: {}",
                    amount, player.getUniqueId(), response.errorMessage);
        }
    }

    @NotNull
    public static String format(double amount, @NotNull String symbol) {
        if (amount == Math.floor(amount) && !Double.isInfinite(amount)) return symbol + (long) amount;
        return symbol + String.format(java.util.Locale.ROOT, "%.2f", amount);
    }
}
