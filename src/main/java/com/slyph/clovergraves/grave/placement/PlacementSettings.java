package com.slyph.clovergraves.grave.placement;

public record PlacementSettings(boolean enabled, boolean avoidLava, boolean avoidSolid, boolean avoidNetherRoof,
                                 int netherRoofY, boolean isNetherWorld, boolean requireGroundSupport,
                                 int maxHorizontalRadius, int maxVerticalDistance, int minY, int maxY,
                                 boolean notifyOwner) {

    /** {@code max-horizontal-radius} is clamped to this regardless of config, to bound worst-case probe cost. */
    public static final int HARD_RADIUS_CAP = 32;

    public PlacementSettings {
        maxHorizontalRadius = Math.min(Math.max(maxHorizontalRadius, 0), HARD_RADIUS_CAP);
        if (minY > maxY) throw new IllegalArgumentException("Invalid placement height range");
        maxVerticalDistance = Math.clamp(maxVerticalDistance, 0, (int) Math.min(4096L, (long) maxY - minY));
    }
}
