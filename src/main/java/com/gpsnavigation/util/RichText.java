package com.gpsnavigation.util;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

public final class RichText {
    private RichText() {
    }

    public static String plain(String miniMessage) {
        return PlainTextComponentSerializer.plainText().serialize(Msg.mm(miniMessage));
    }

    public static List<Seg> segments(String miniMessage, String defaultColor) {
        List<Seg> out = new ArrayList<>();
        RichText.collect(Msg.mm(miniMessage), defaultColor, out);
        return out;
    }

    private static void collect(Component c, String inherited, List<Seg> out) {

        TextColor own = c.color();
        String color = own == null ? inherited : own.asHexString();
        String text = c instanceof TextComponent t ? t.content()
                : PlainTextComponentSerializer.plainText().serialize(c.children(List.of()));
        text = text.replace('\n', ' ');
        if (!text.isEmpty()) {
            Seg last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last.color().equals(color)) {
                out.set(out.size() - 1, new Seg(last.text() + text, color));
            } else {
                out.add(new Seg(text, color));
            }
        }
        for (Component child : c.children()) {
            RichText.collect(child, color, out);
        }
    }

    public record Seg(String text, String color) {
    }
}
