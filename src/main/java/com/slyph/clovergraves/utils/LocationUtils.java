package com.slyph.clovergraves.utils;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.NotNull;

import static com.slyph.clovergraves.AxGraves.CONFIG;

public class LocationUtils {
    public record HeightLimits(double min, double max) {
    }

    @NotNull
    public static Location getCenterOf(@NotNull Location location, boolean keepYaw, boolean keepPitch) {
        Location loc = new Location(location.getWorld(), location.getBlockX() + 0.5,
                location.getBlockY() + 0.5, location.getBlockZ() + 0.5);
        if (keepYaw) loc.setYaw(location.getYaw());
        if (keepPitch) loc.setPitch(location.getPitch());
        return loc;
    }

    public static int getNearestDirection(float x) {
        return Math.round(x / 90f) * 90;
    }

    @NotNull
    public static HeightLimits getHeightLimits(@NotNull World world) {
        ConfigurationSection section = CONFIG.getSection("spawn-height-limits." + world.getName());
        int min = world.getMinHeight();
        int max = world.getMaxHeight() - 1;
        if (section != null) {
            int low = Math.max(min, section.getInt("min", min));
            int high = Math.min(max, section.getInt("max", max));
            if (low <= high) return new HeightLimits(low, high);
        }
        return new HeightLimits(min, max);
    }

    public static void clampLocation(@NotNull Location location) {
        World world = location.getWorld();
        if (world == null) return;
        HeightLimits limits = getHeightLimits(world);
        location.setY(Math.clamp(location.getY(), limits.min(), limits.max()));
    }

    @NotNull
    public static String getWorldName(World world) {
        if (world == null) return "---";
        return CONFIG.getString("world-name." + world.getName(), world.getName());
    }
}
