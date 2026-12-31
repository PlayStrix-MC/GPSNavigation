package com.gpsnavigation.gui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Раскладка карточек экрана DisplayLib. */
class MenuLayoutTest {

    /** "..W." — точка обычный NPC, W — выделенный. */
    private static MenuLayout of(String s) {
        List<Boolean> wide = new ArrayList<>();
        for (char c : s.toCharArray()) wide.add(c == 'W');
        return new MenuLayout(wide);
    }

    private static String show(MenuLayout l) {
        StringBuilder b = new StringBuilder();
        for (int p = 0; p < l.pages(); p++) {
            for (int r = 0; r < MenuLayout.ROWS; r++) {
                MenuLayout.Row row = l.row(p, r);
                if (row != null) b.append(row.wide() ? "[" + row.left() + "]" : "(" + row.left() + "," + row.right() + ")");
            }
            b.append('|');
        }
        return b.toString();
    }

    @Test
    void withoutHighlightAsBefore() {
        assertEquals("(0,1)(2,3)(4,5)|(6,-1)|", show(of(".......")));
        assertEquals("|", show(of("")));
    }

    @Test
    void highlightedTakesWholeRow() {
        assertEquals("(0,1)[2](3,4)|", show(of("..W..")));
        assertEquals("[0](1,2)(3,4)|(5,-1)|", show(of("W.....")));
    }

    @Test
    void noHolesWhenHighlightedIsMidRow() {
        assertEquals("(0,2)[1](3,-1)|", show(of(".W..")));
        assertEquals("(0,-1)[1]|", show(of(".W")));
    }

    @Test
    void clicksGoToWhatIsShown() {
        MenuLayout l = of("..W..");
        assertEquals(1, l.hit(0, 0, 1));
        assertEquals(-1, l.hit(0, 0, -1), "скрытая широкая плашка в обычном ряду");
        for (int column = -1; column <= 1; column++) assertEquals(2, l.hit(0, 1, column), "широкий ряд, колонка " + column);
        assertEquals(-1, of(".").hit(0, 0, 1));
        assertEquals(1, of(".......").pageOf(6));
    }

    @Test
    void screenHasAllWidgets() throws IOException {
        String jmc;
        try (InputStream in = getClass().getResourceAsStream("/displaylib/screens/gps_navigator.jmc")) {
            jmc = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        com.gpsnavigation.data.Jmc.parse(jmc);
        for (int r = 0; r < MenuLayout.ROWS; r++) {
            for (String s : new String[]{"", "_accent", "_icon", "_icon2", "_name", "_desc", "_check"}) {
                assertTrue(jmc.contains("\"wide_" + r + s + "\""), "wide_" + r + s);
            }
        }
    }
}
