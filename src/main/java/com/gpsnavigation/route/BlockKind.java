package com.gpsnavigation.route;

import org.bukkit.Material;

/**
 * Чем блок является для идущего игрока. Одного «твёрдый / нетвёрдый» мало: по лестнице-стремянке можно подняться,
 * дверь можно открыть, а на забор нельзя запрыгнуть. Вид помещается в полбайта.
 */
public final class BlockKind {

    /** Воздух, трава, ковёр — проходится насквозь. */
    public static final int AIR = 0;
    /** Стремянка, лианы, строительные леса: вверх и вниз. */
    public static final int CLIMB = 1;
    public static final int WATER = 2;
    /** Лава и огонь: ни пройти, ни встать. */
    public static final int DANGER = 3;
    /** Забор, стена: выше блока, снизу не запрыгнуть. */
    public static final int TALL = 4;
    /** Ступени, полублок: подъём без прыжка, запас высоты над головой не нужен. */
    public static final int LOW = 5;
    /** Дверь, калитка, табличка, нажимная плита: в Bukkit «твёрдые», но игроку не мешают. */
    public static final int OPEN = 6;
    /** Люк: и пол, и проход вниз. */
    public static final int HATCH = 7;
    /** Обычный твёрдый блок. */
    public static final int FULL = 8;
    /** Чанка нет в снимке. */
    public static final int UNKNOWN = 9;

    private BlockKind() {}

    /** Вид блока по имени материала: список материалов меняется от версии к версии, а окончания имён — нет. */
    public static int of(String name, boolean solid) {
        switch (name) {
            case "LADDER": case "VINE": case "SCAFFOLDING": case "CAVE_VINES": case "CAVE_VINES_PLANT":
            case "TWISTING_VINES": case "TWISTING_VINES_PLANT": case "WEEPING_VINES": case "WEEPING_VINES_PLANT":
                return CLIMB;
            case "WATER": case "BUBBLE_COLUMN": case "KELP": case "KELP_PLANT": case "SEAGRASS": case "TALL_SEAGRASS":
                return WATER;
            case "LAVA": case "FIRE": case "SOUL_FIRE":
                return DANGER;
            default:
                break;
        }
        if (name.endsWith("_TRAPDOOR")) return HATCH;
        if (name.endsWith("_DOOR") || name.endsWith("_FENCE_GATE") || name.endsWith("_PRESSURE_PLATE")
                || name.endsWith("_SIGN") || name.endsWith("_BANNER")) return OPEN;
        if (name.endsWith("_FENCE") || name.endsWith("_WALL")) return TALL;
        if (name.endsWith("_STAIRS") || name.endsWith("_SLAB")) return LOW;
        return solid ? FULL : AIR;
    }

    /** Мешает ли блок стоять и ставить указатель. Двери и таблички — нет, хотя Bukkit считает их твёрдыми. */
    public static boolean solid(int kind) {
        return kind == FULL || kind == LOW || kind == TALL || kind == HATCH;
    }

    public static int of(Material material) {
        return Table.KINDS[material.ordinal()];
    }

    /** Таблица по ordinal материала; отдельный класс — чтобы тесты без сервера не трогали реестры Bukkit. */
    private static final class Table {
        static final byte[] KINDS;

        static {
            Material[] all = Material.values();
            KINDS = new byte[all.length];
            for (Material m : all) {
                try {
                    if (m.isBlock() && !m.isLegacy()) KINDS[m.ordinal()] = (byte) of(m.name(), m.isSolid());
                } catch (RuntimeException ignored) {
                    // Устаревшие/служебные материалы на некоторых ядрах бросают исключения — они не встречаются в мире.
                }
            }
        }
    }
}
