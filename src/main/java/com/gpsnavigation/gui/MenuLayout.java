package com.gpsnavigation.gui;

import java.util.Deque;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

final class MenuLayout {
    static final int ROWS = 3;
    private final List<Row> rows = new ArrayList<>();

    MenuLayout(List<Boolean> wide) {
        int half = -1;
        Deque<Integer> waiting = new ArrayDeque<>();
        for (int i = 0; i < wide.size(); ++i) {
            if (wide.get(i)) {
                if (half < 0) {
                    this.rows.add(new Row(i, -1, true));
                    continue;
                }
                waiting.add(i);
                continue;
            }
            if (half < 0) {
                half = i;
                continue;
            }
            this.rows.add(new Row(half, i, false));
            half = -1;
            while (!waiting.isEmpty()) {
                this.rows.add(new Row(waiting.poll(), -1, true));
            }
        }
        if (half >= 0) {
            this.rows.add(new Row(half, -1, false));
        }
        while (!waiting.isEmpty()) {
            this.rows.add(new Row(waiting.poll(), -1, true));
        }
    }

    int pages() {
        return Math.max(1, (this.rows.size() + 3 - 1) / 3);
    }

    Row row(int page, int row) {
        int i = page * 3 + row;
        return i >= 0 && row < 3 && i < this.rows.size() ? this.rows.get(i) : null;
    }

    int pageOf(int index) {
        for (int i = 0; i < this.rows.size(); ++i) {
            Row r = this.rows.get(i);
            if (r.left() != index && r.right() != index) continue;
            return i / 3;
        }
        return 0;
    }

    int hit(int page, int row, int column) {
        Row r = this.row(page, row);
        if (r == null) {
            return -1;
        }
        if (r.wide()) {
            return r.left();
        }
        return column == 0 ? r.left() : (column == 1 ? r.right() : -1);
    }

    record Row(int left, int right, boolean wide) {
    }
}
