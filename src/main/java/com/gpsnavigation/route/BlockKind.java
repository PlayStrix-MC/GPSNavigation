package com.gpsnavigation.route;

import org.bukkit.Material;

public final class BlockKind {
    public static final int AIR = 0;
    public static final int CLIMB = 1;
    public static final int WATER = 2;
    public static final int DANGER = 3;
    public static final int TALL = 4;
    public static final int LOW = 5;
    public static final int OPEN = 6;
    public static final int HATCH = 7;
    public static final int FULL = 8;
    public static final int UNKNOWN = 9;

    private BlockKind() {
    }

    public static int of(String name, boolean solid) {
        switch (name) {
            case "LADDER": 
            case "VINE": 
            case "SCAFFOLDING": 
            case "CAVE_VINES": 
            case "CAVE_VINES_PLANT": 
            case "TWISTING_VINES": 
            case "TWISTING_VINES_PLANT": 
            case "WEEPING_VINES": 
            case "WEEPING_VINES_PLANT": {
                return 1;
            }
            case "WATER": 
            case "BUBBLE_COLUMN": 
            case "KELP": 
            case "KELP_PLANT": 
            case "SEAGRASS": 
            case "TALL_SEAGRASS": {
                return 2;
            }
            case "LAVA": 
            case "FIRE": 
            case "SOUL_FIRE": {
                return 3;
            }
        }
        if (name.endsWith("_TRAPDOOR")) {
            return 7;
        }
        if (name.endsWith("_DOOR") || name.endsWith("_FENCE_GATE") || name.endsWith("_PRESSURE_PLATE") || name.endsWith("_SIGN") || name.endsWith("_BANNER")) {
            return 6;
        }
        if (name.endsWith("_FENCE") || name.endsWith("_WALL")) {
            return 4;
        }
        if (name.endsWith("_STAIRS") || name.endsWith("_SLAB")) {
            return 5;
        }
        return solid ? 8 : 0;
    }

    public static boolean solid(int kind) {
        return kind == 8 || kind == 5 || kind == 4 || kind == 7;
    }

    public static int of(Material material) {
        return Table.KINDS[material.ordinal()];
    }

    private static final class Table {
        static final byte[] KINDS;

        private Table() {
        }

        static {
            Material[] all = Material.values();
            KINDS = new byte[all.length];
            for (Material m : all) {
                try {
                    if (!m.isBlock() || m.isLegacy()) continue;
                    Table.KINDS[m.ordinal()] = (byte)BlockKind.of(m.name(), m.isSolid());
                } catch (RuntimeException ignored) {
                }
            }
        }
    }
}
