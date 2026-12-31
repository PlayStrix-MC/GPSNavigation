package com.gpsnavigation.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.ArrayList;
import java.util.List;

/**
 * Текст MiniMessage, разложенный на одноцветные отрезки. Экраны DisplayLib принимают не компоненты, а список
 * «текст + цвет», поэтому градиент передаётся побуквенно. Остальные стили (жирный, курсив) там недоступны.
 */
public final class RichText {

    /** Отрезок одного цвета; color — "#rrggbb". */
    public record Seg(String text, String color) {}

    private RichText() {}

    /** Видимый текст без тегов — для сортировки и проверок. */
    public static String plain(String miniMessage) {
        return PlainTextComponentSerializer.plainText().serialize(Msg.mm(miniMessage));
    }

    /** @param defaultColor цвет частей, у которых в тексте цвет не задан */
    public static List<Seg> segments(String miniMessage, String defaultColor) {
        List<Seg> out = new ArrayList<>();
        collect(Msg.mm(miniMessage), defaultColor, out);
        return out;
    }

    private static void collect(Component c, String inherited, List<Seg> out) {
        TextColor own = c.color();
        String color = own == null ? inherited : own.asHexString();
        String text = c instanceof TextComponent t ? t.content()
                : PlainTextComponentSerializer.plainText().serialize(c.children(List.of()));
        // Имя — одна строка: перенос сломал бы вёрстку карточки.
        text = text.replace('\n', ' ');
        if (!text.isEmpty()) {
            Seg last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last.color().equals(color)) out.set(out.size() - 1, new Seg(last.text() + text, color));
            else out.add(new Seg(text, color));
        }
        for (Component child : c.children()) collect(child, color, out);
    }
}
