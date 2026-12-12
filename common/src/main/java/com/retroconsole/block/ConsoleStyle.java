package com.retroconsole.block;

import net.minecraft.util.StringRepresentable;

/**
 * Cosmetic console chassis, cycled on a placed console. Each style has a
 * model for every power state and finish.
 */
public enum ConsoleStyle implements StringRepresentable {
    CLASSIC("classic"),
    COMPACT("compact"),
    HIFI("hifi"),
    LEGACY("legacy"),
    FULLBLOCK("fullblock"),
    DISC_TOP("disc_top", true),
    DISC_WINDOW("disc_window", true),
    DISC_DRAWER("disc_drawer", true),
    CART_RECESS("cart_recess", true),
    CART_FRONT("cart_front", true),
    CART_RAILS("cart_rails", true);

    private final String name;
    private final boolean loadingPose;

    ConsoleStyle(String name) {
        this(name, false);
    }

    ConsoleStyle(String name, boolean loadingPose) {
        this.name = name;
        this.loadingPose = loadingPose;
    }

    public boolean hasLoadingPose() {
        return loadingPose;
    }

    @Override
    public String getSerializedName() {
        return name;
    }

    public ConsoleStyle next() {
        ConsoleStyle[] values = values();
        return values[(ordinal() + 1) % values.length];
    }
}
