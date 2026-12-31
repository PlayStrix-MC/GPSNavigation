package com.gpsnavigation.gui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Раскладка карточек экрана DisplayLib: на странице {@link #ROWS} ряда, в ряду две обычные карточки
 * или одна широкая (выделенный NPC). Чистая логика без Bukkit.
 */
final class MenuLayout {

    static final int ROWS = 3;

    /** Ряд: индексы NPC в списке; right = -1 — справа пусто; у широкой плашки занят только left. */
    record Row(int left, int right, boolean wide) {}

    private final List<Row> rows = new ArrayList<>();

    /**
     * @param wide для каждого NPC по порядку меню — широкий ли он. Если широкий попал на середину ряда,
     *             он ждёт, пока ряд заполнит следующий обычный: дыр в сетке не остаётся.
     */
    MenuLayout(List<Boolean> wide) {
        int half = -1;
        Deque<Integer> waiting = new ArrayDeque<>();
        for (int i = 0; i < wide.size(); i++) {
            if (wide.get(i)) {
                if (half < 0) rows.add(new Row(i, -1, true));
                else waiting.add(i);
            } else if (half < 0) {
                half = i;
            } else {
                rows.add(new Row(half, i, false));
                half = -1;
                while (!waiting.isEmpty()) rows.add(new Row(waiting.poll(), -1, true));
            }
        }
        if (half >= 0) rows.add(new Row(half, -1, false));
        while (!waiting.isEmpty()) rows.add(new Row(waiting.poll(), -1, true));
    }

    int pages() {
        return Math.max(1, (rows.size() + ROWS - 1) / ROWS);
    }

    /** Ряд страницы (0..ROWS-1) или null, если он пустой. */
    Row row(int page, int row) {
        int i = page * ROWS + row;
        return i >= 0 && row < ROWS && i < rows.size() ? rows.get(i) : null;
    }

    int pageOf(int index) {
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (r.left() == index || r.right() == index) return i / ROWS;
        }
        return 0;
    }

    /**
     * NPC под кликом: column 0/1 — обычная карточка, -1 — широкая плашка; -1 в ответе — пусто.
     * DisplayLib ловит клики и по скрытым виджетам, поэтому решает содержимое ряда: если он широкий,
     * любое попадание — в широкую плашку, а скрытая широкая плашка в обычном ряду клик не ловит.
     */
    int hit(int page, int row, int column) {
        Row r = row(page, row);
        if (r == null) return -1;
        if (r.wide()) return r.left();
        return column == 0 ? r.left() : column == 1 ? r.right() : -1;
    }
}
