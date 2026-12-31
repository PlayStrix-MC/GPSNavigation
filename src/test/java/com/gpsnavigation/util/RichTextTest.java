package com.gpsnavigation.util;

import com.gpsnavigation.data.Jmc;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Имена NPC в формате MiniMessage: меню, чат и сохранение в npcs.jmc. */
class RichTextTest {

    private static final String FARMER = "<gradient:#E08827:#FFFFFF>Фермер</gradient>";

    private static String text(List<RichText.Seg> segs) {
        return segs.stream().map(RichText.Seg::text).collect(Collectors.joining());
    }

    @Test
    void gradientBecomesColouredSegments() {
        List<RichText.Seg> segs = RichText.segments(FARMER, "#123456");
        assertEquals("Фермер", text(segs));
        assertEquals(6, segs.size());
        assertTrue(segs.get(0).color().equalsIgnoreCase("#E08827"), segs.toString());
        assertTrue(segs.get(5).color().equalsIgnoreCase("#FFFFFF"), segs.toString());
    }

    @Test
    void plainNameUsesDefaultColour() {
        assertEquals(List.of(new RichText.Seg("Кузнец", "#7dffb0")), RichText.segments("Кузнец", "#7dffb0"));
        assertEquals("Фермер", RichText.plain(FARMER));
    }

    @Test
    void prefixKeepsDefaultColour() {
        List<RichText.Seg> segs = RichText.segments("Цель: " + Msg.name(FARMER), "#8b93a7");
        assertEquals("Цель: Фермер", text(segs));
        assertEquals("#8b93a7", segs.get(0).color());
    }

    @Test
    void nameDoesNotBreakSurroundingMessage() {
        for (String name : List.of(FARMER, "<red>Фермер", "Фермер</white>", "<reset>Фермер", "<bold><red>Фермер")) {
            var c = Msg.mm("<green>Маршрут к <white>" + Msg.name(name) + "</white> построен");
            String plain = PlainTextComponentSerializer.plainText().serialize(c);
            assertTrue(plain.startsWith("Маршрут к Фермер") && plain.endsWith(" построен"), name + " → " + plain);
            List<RichText.Seg> segs = RichText.segments("<green>Маршрут к <white>" + Msg.name(name) + "</white> построен", "#000000");
            assertEquals("#55ff55", segs.get(segs.size() - 1).color().toLowerCase(), name + " → " + segs);
        }
    }

    @Test
    void nameSurvivesSaving() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.createSection("npcs").createSection("farmer").set("name", FARMER);
        assertEquals(FARMER, Jmc.parse(Jmc.format(yaml, "тест")).getString("npcs.farmer.name"));
    }
}
