package com.gpsnavigation.data;

import com.gpsnavigation.model.GpsNpc;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Место NPC в меню (/gpsnpc listorder). */
class NpcOrderTest {

    private final NpcManager npcs = new NpcManager(new File("unused"));

    private void add(String id, String map, String name) {
        npcs.create(id, map, "world", 0, 64, 0, name);
    }

    private String order(String map) {
        return String.join(" ", npcs.menuList(map).stream().map(GpsNpc::id).toList());
    }

    @BeforeEach
    void fill() {
        add("c", "town", "<red>Вор");
        add("a", "town", "<gradient:#E08827:#FFFFFF>Алхимик</gradient>");
        add("d", "town", "Гном");
        add("b", "town", "Банкир");
        add("x", "forest", "Леший");
    }

    @Test
    void withoutOrderSortedByVisibleName() {
        assertEquals("a b c d", order("town"));
    }

    @Test
    void placingMovesOneAndShiftsOthers() {
        assertEquals(1, npcs.place(npcs.get("d"), 1));
        assertEquals("d a b c", order("town"));
        assertEquals(3, npcs.place(npcs.get("d"), 3));
        assertEquals("a b d c", order("town"));
        assertEquals(0, npcs.get("x").order(), "другая карта не затронута");
    }

    @Test
    void tooLargeNumberIsLastAndNewNpcGoesAfter() {
        assertEquals(4, npcs.place(npcs.get("a"), 99));
        add("e", "town", "Аптекарь");
        assertEquals("b c d a e", order("town"));
        npcs.get("c").order(0);
        assertEquals("b d a e c", order("town"));
    }

    @Test
    void orderIsSaved() {
        npcs.place(npcs.get("d"), 1);
        YamlConfiguration yaml = new YamlConfiguration();
        npcs.write(yaml);
        YamlConfiguration loaded = Jmc.parse(Jmc.format(yaml, "тест"));
        assertEquals(List.of(1, 2, 0), List.of(loaded.getInt("npcs.d.order"), loaded.getInt("npcs.a.order"),
                loaded.getInt("npcs.x.order")));
    }
}
