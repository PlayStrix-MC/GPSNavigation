package com.gpsnavigation.gui;

import com.gpsnavigation.GPSNavigation;
import com.gpsnavigation.data.NpcManager;
import com.gpsnavigation.model.GpsNpc;
import com.gpsnavigation.model.TerrainMap;
import com.gpsnavigation.route.ActiveRoute;
import com.gpsnavigation.util.Msg;
import com.gpsnavigation.util.RichText;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import padej.displayLib.api.events.DisplayClickEvent;
import padej.displayLib.script.api.WidgetAPI;
import padej.displayLib.ui.ScreenInstance;
import padej.displayLib.ui.UIManager;
import padej.displayLib.ui.widgets.Widget;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

/**
 * Меню путеводителя на экране DisplayLib (screens/gps_navigator.jmc).
 * <p>
 * Карточки NPC (по 6 на страницу; выделенный NPC — широкая плашка на весь ряд, см. {@link MenuLayout}): клик — выбор (зелёная полоса слева, галочка, имя подсвечивается),
 * повторный клик — снять выбор. Нижняя кнопка — «Проложить маршрут» / «Отменить маршрут».
 * Экран приватный и рисуется пакетами — его видит только этот игрок.
 * Класс загружается, только если установлен DisplayLib.
 */
public final class DisplayLibMenu implements Listener {

    public static final String SCREEN = "gps_navigator";
    private static final double PX = 1.0 / 40.0;

    /** Общий масштаб меню — должен совпадать с масштабом вёрстки gps_navigator.jmc. */
    private static final double K = 0.4;
    /** Доп. множитель текста — должен совпадать с вёрсткой gps_navigator.jmc. */
    private static final double T = 1.3;
    // Масштабы из gps_navigator.jmc (нужны для выравнивания и анимаций)
    private static final double NAME_SCALE = 0.5 * K * T;
    private static final double DESC_SCALE = 0.36 * K * T;
    private static final double SUB_SCALE = 0.36 * K * T;
    private static final double CHECK_SCALE = 0.85 * K * T;
    private static final double ACCENT_SX = 0.05 * K * 40 / 49;
    private static final double ACCENT_SY = 4 * (0.62 - 0.14) * K;
    /** Ширина текстовой области карточки, блоки (от левого края текста до галочки). */
    private static final double TEXT_AREA = (2.12 - 0.56 - 0.42) * K;

    /** То же для широкой плашки: текст по центру, по бокам две иконки, и правая не должна заехать на галочку. */
    private static final double WIDE_TEXT_AREA = 2.72 * K;
    /** Полоса выбора широкой плашки ниже обычной, потому что и сама плашка ниже. */
    private static final double WIDE_ACCENT_SY = 0.6;
    private static final double ICON_SCALE = 1.6 * K;
    /** Иконка — глиф 8x8 px; зазор — между краем текста и иконкой. */
    private static final double ICON_WIDTH = 8 * PX * ICON_SCALE;
    private static final double ICON_GAP = 0.1 * K;

    private static final class State {
        final List<String> npcIds = new ArrayList<>();
        /** Раскладка на момент открытия: пока экран открыт, карточки не прыгают. */
        MenuLayout layout;
        int page;
        String selected;
    }

    private final GPSNavigation plugin;
    private final Map<UUID, State> states = new HashMap<>();
    /** Что уже отправлено на экран: виджет и свойство -> значение. Закрытый экран уходит из памяти сам. */
    private final Map<ScreenInstance, Map<String, Object>> drawn = new WeakHashMap<>();

    public DisplayLibMenu(GPSNavigation plugin) {
        this.plugin = plugin;
    }

    // ---------- Открытие ----------

    public boolean open(Player player) {
        State st = new State();
        List<Boolean> wide = new ArrayList<>();
        for (GpsNpc npc : visibleNpcs(player)) {
            st.npcIds.add(npc.id());
            wide.add(npc.highlight());
        }
        st.layout = new MenuLayout(wide);
        ActiveRoute r = plugin.routes().get(player.getUniqueId());
        if (r != null && st.npcIds.contains(r.npcId())) {
            st.selected = r.npcId();
            st.page = st.layout.pageOf(st.npcIds.indexOf(r.npcId()));
        }
        // Поверх открытого экрана DisplayLib запускает плавный переход, а виджеты, которые мы тут же скрываем,
        // остаются в нём навсегда и больше не принимают текст: на другой странице карточки были пустыми.
        if (UIManager.getInstance().getActiveScreen(player) != null) UIManager.getInstance().closeScreen(player);
        if (!UIManager.getInstance().openScreen(player, SCREEN, spawnLocation(player),
                player.getLocation().getYaw() + 180f, 0f)) return false;
        states.put(player.getUniqueId(), st);
        render(player, st, true);
        return true;
    }

    /**
     * Точка центра экрана: перед игроком по горизонтали (gui.screen-distance), на высоте глаз + gui.screen-height.
     * Экран всегда вертикальный и смотрит на игрока — не уходит в землю и не заваливается, если игрок смотрит вниз.
     */
    private org.bukkit.Location spawnLocation(Player player) {
        org.bukkit.Location eye = player.getEyeLocation();
        double yaw = Math.toRadians(eye.getYaw());
        double dx = -Math.sin(yaw), dz = Math.cos(yaw);
        double dist = plugin.settings().screenDistance;
        org.bukkit.Location loc = new org.bukkit.Location(eye.getWorld(),
                eye.getX() + dx * dist, eye.getY() + plugin.settings().screenHeight, eye.getZ() + dz * dist);
        loc.setYaw(eye.getYaw() + 180f);
        loc.setPitch(0f);
        return loc;
    }

    /** NPC всех карт мира игрока (если в мире карт нет — все NPC), в порядке меню (/gpsnpc listorder). */
    private List<GpsNpc> visibleNpcs(Player player) {
        List<GpsNpc> list = new ArrayList<>();
        for (TerrainMap map : plugin.maps().inWorld(player.getWorld().getName())) list.addAll(plugin.npcs().ofMap(map.id()));
        if (list.isEmpty()) list.addAll(plugin.npcs().all());
        list.sort(NpcManager.MENU_ORDER);
        return list;
    }

    // ---------- Отрисовка ----------

    private ScreenInstance screen(Player player) {
        ScreenInstance si = UIManager.getInstance().getActiveScreen(player);
        return si != null && SCREEN.equals(si.getScreenId()) ? si : null;
    }

    private static WidgetAPI w(ScreenInstance si, String id) {
        Widget widget = si.getWidget(id);
        return widget == null ? null : new WidgetAPI(id, widget);
    }

    private void render(Player player, State st, boolean animate) {
        ScreenInstance si = screen(player);
        if (si == null) return;
        int pages = st.layout.pages();
        st.page = Math.max(0, Math.min(st.page, pages - 1));
        ActiveRoute route = plugin.routes().get(player.getUniqueId());
        String active = route == null ? null : route.npcId();

        for (int r = 0; r < MenuLayout.ROWS; r++) {
            MenuLayout.Row row = st.layout.row(st.page, r);
            boolean wide = row != null && row.wide();
            card(si, "wide_" + r, true, st, wide ? row.left() : -1, active, animate);
            card(si, "card_" + (r * 2), false, st, row == null || wide ? -1 : row.left(), active, animate);
            card(si, "card_" + (r * 2 + 1), false, st, row == null || wide ? -1 : row.right(), active, animate);
        }

        set(si, "empty_lbl", w -> w.visible(st.npcIds.isEmpty()));
        boolean paged = pages > 1;
        for (String id : new String[]{"btn_prev", "btn_prev_lbl", "btn_next", "btn_next_lbl", "page_lbl"}) {
            boolean show = paged && !(id.startsWith("btn_prev") && st.page == 0)
                    && !(id.startsWith("btn_next") && st.page >= pages - 1);
            set(si, id, w -> w.visible(show));
        }
        update(si, "page_lbl", "text", seg("Страница " + (st.page + 1) + " из " + pages, "#8b93a7"), WidgetAPI::text);

        String sub = st.selected != null && plugin.npcs().get(st.selected) != null
                ? "Цель: " + Msg.name(plugin.npcs().get(st.selected).displayName())
                : active != null && plugin.npcs().get(active) != null
                ? "Сейчас: " + Msg.name(plugin.npcs().get(active).displayName())
                : "Выберите, куда идти";
        setText(si, "hdr_sub", fit(RichText.segments(sub, "#8b93a7"), 3.6 * K, SUB_SCALE), SUB_SCALE, false);

        // Главная кнопка
        GpsNpc sel = st.selected == null ? null : plugin.npcs().get(st.selected);
        String text;
        String color;
        int[] bar;
        if (sel == null) {
            text = "Выберите NPC";
            color = "#8b93a7";
            bar = new int[]{90, 98, 120};
        } else if (sel.id().equals(active)) {
            text = "Отменить маршрут  ✕";
            color = "#ff7b7b";
            bar = new int[]{220, 70, 70};
        } else {
            text = "Проложить маршрут  ➜";
            color = "#7dffb0";
            bar = new int[]{61, 255, 138};
        }
        update(si, "btn_go_lbl", "text", seg(text, color), WidgetAPI::text);
        update(si, "btn_go_bar", "color", List.of(bar[0], bar[1], bar[2]), (w, c) -> w.bgColor(c.get(0), c.get(1), c.get(2)));
    }

    /** @param index номер NPC в списке игрока или -1 — карточка скрыта */
    private void card(ScreenInstance si, String p, boolean wide, State st, int index, String active, boolean animate) {
        GpsNpc npc = index < 0 ? null : plugin.npcs().get(st.npcIds.get(index));
        renderCard(si, p, wide, npc, npc != null && npc.id().equals(st.selected), npc != null && npc.id().equals(active), animate);
    }

    private void renderCard(ScreenInstance si, String p, boolean wide, GpsNpc npc, boolean selected, boolean active, boolean animate) {
        boolean show = npc != null;
        if (!show) {
            showCard(si, p, wide, false);
            set(si, p + "_accent", w -> w.visible(false));
            set(si, p + "_check", w -> w.visible(false));
            return;
        }
        List<String> sprite = List.of(sprite(npc.icon()));
        update(si, p + "_icon", "sprite", sprite, (w, s) -> w.sprite(s.get(0), s.get(1)));
        // Свои цвета имени (градиент) сохраняются и у выбранной карточки: выбор видно по полосе и галочке.
        double area = wide ? WIDE_TEXT_AREA : TEXT_AREA;
        List<RichText.Seg> name = fit(RichText.segments(npc.displayName(), selected ? "#7dffb0" : "#ffffff"),
                area, NAME_SCALE);
        setText(si, p + "_name", name, NAME_SCALE, wide);

        String desc;
        String descColor;
        if (active) {
            desc = "● Маршрут активен";
            descColor = "#55e6ff";
        } else if (plugin.network().get(npc.linkedMarker()) == null) {
            desc = "Нет дороги к NPC";
            descColor = "#ff7b7b";
        } else if (!npc.description().isEmpty()) {
            desc = npc.description().get(0);
            descColor = "#8b93a7";
        } else {
            TerrainMap map = plugin.maps().get(npc.mapId());
            desc = map == null ? npc.mapId() : map.displayName();
            descColor = "#8b93a7";
        }
        List<RichText.Seg> descText = fit(List.of(new RichText.Seg(desc, descColor)), area, DESC_SCALE);
        setText(si, p + "_desc", descText, DESC_SCALE, wide);
        if (wide) {
            // Иконки встают вплотную к самой длинной из двух строк, поэтому место считается под каждого NPC.
            double half = Math.max(textWidth(name) * NAME_SCALE, textWidth(descText) * DESC_SCALE) * PX / 2;
            double dx = half + ICON_GAP + ICON_WIDTH / 2;
            // Клиент рисует строку на 1 px правее якоря — без поправки иконки стояли бы несимметрично.
            double shift = -PX * ICON_SCALE;
            update(si, p + "_icon2", "sprite", sprite, (w, s) -> w.sprite(s.get(0), s.get(1)));
            update(si, p + "_icon", "x", shift - dx, (w, x) -> w.translation(x, 0, 0));
            update(si, p + "_icon2", "x", shift + dx, (w, x) -> w.translation(x, 0, 0));
        }

        // Показываем уже заполненную карточку: виджет при показе создаётся заново и сразу берёт готовый текст.
        showCard(si, p, wide, true);

        WidgetAPI accent = w(si, p + "_accent");
        WidgetAPI check = w(si, p + "_check");
        if (accent == null || check == null) return;
        double accentSy = wide ? WIDE_ACCENT_SY : ACCENT_SY;
        boolean wasShown = check.visible();
        accent.visible(selected);
        check.visible(selected);
        if (selected && animate && !wasShown) {
            // Галочка «выпрыгивает», полоса вырастает — клиент интерполирует за 4 тика.
            check.scale(0.01, 0.01, 1);
            accent.scale(ACCENT_SX, 0.01, 1);
            Bukkit.getScheduler().runTask(plugin, () -> {
                check.scale(CHECK_SCALE, CHECK_SCALE, 1, 4);
                accent.scale(ACCENT_SX, accentSy, 1, 4);
            });
        } else if (selected && !wasShown) {
            check.scale(CHECK_SCALE, CHECK_SCALE, 1);
            accent.scale(ACCENT_SX, accentSy, 1);
        }
    }

    private static void showCard(ScreenInstance si, String p, boolean wide, boolean show) {
        for (String suffix : new String[]{"", "_icon", "_name", "_desc"}) set(si, p + suffix, w -> w.visible(show));
        if (wide) set(si, p + "_icon2", w -> w.visible(show));
    }

    /**
     * Текст с выравниванием: по левому краю (позиция виджета в .jmc — левая граница, сдвиг считается по ширине текста)
     * или по центру (позиция — середина).
     */
    private void setText(ScreenInstance si, String id, List<RichText.Seg> segs, double scale, boolean centered) {
        int k = textWidth(segs);
        List<Map<String, Object>> parts = new ArrayList<>();
        for (RichText.Seg s : segs) parts.addAll(seg(s.text(), s.color()));
        update(si, id, "text", parts, WidgetAPI::text);
        // Клиент рисует строку от (1 - k/2) до (1 + k/2) px относительно якоря.
        update(si, id, "x", (centered ? -1 : k / 2.0 - 1) * PX * scale, (w, x) -> w.translation(x, 0, 0));
    }

    private interface Op {
        void apply(WidgetAPI w);
    }

    private static void set(ScreenInstance si, String id, Op op) {
        WidgetAPI w = w(si, id);
        if (w != null) op.apply(w);
    }

    /**
     * Меняет свойство виджета, только если значение новое. DisplayLib на каждую установку положения заново запускает
     * интерполяцию, даже если положение прежнее, — и при клике по одной карточке дёргался текст на остальных.
     */
    private <V> void update(ScreenInstance si, String id, String property, V value, BiConsumer<WidgetAPI, V> op) {
        WidgetAPI w = w(si, id);
        if (w == null) return;
        Object old = drawn.computeIfAbsent(si, s -> new HashMap<>()).put(id + "/" + property, value);
        if (!value.equals(old)) op.accept(w, value);
    }

    private static List<Map<String, Object>> seg(String text, String color) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("color", color);
        return List.of(m);
    }

    /** Спрайт для иконки NPC: предметы — item/..., блоки — block/..., голова игрока — бирка. */
    private static String[] sprite(Material m) {
        if (m == null || m == Material.PLAYER_HEAD || m.isAir()) return new String[]{"minecraft:items", "item/name_tag"};
        String key = m.name().toLowerCase(Locale.ROOT);
        return m.isBlock() ? new String[]{"minecraft:blocks", "block/" + key} : new String[]{"minecraft:items", "item/" + key};
    }

    // ---------- Ширина текста (как у шрифта клиента и DisplayLib) ----------

    static int charWidth(int cp) {
        switch (cp) {
            case 'i': case '!': case '.': case ',': case ':': case ';': case '|': case '\'': case '`': return 2;
            case 'l': return 3;
            case 't': case 'I': case '(': case ')': case '[': case ']': case '{': case '}': case '"': case '*': case ' ': return 4;
            case 'f': case 'k': case '<': case '>': return 5;
            default: return cp > 0x2E80 ? 9 : 6;
        }
    }

    static int textWidth(List<RichText.Seg> segs) {
        int w = 0;
        for (RichText.Seg s : segs) w += textWidth(s.text());
        return w;
    }

    static int textWidth(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            w += charWidth(cp);
            i += Character.charCount(cp);
        }
        return w;
    }

    /** Обрезает текст многоточием, чтобы он поместился в maxBlocks при данном масштабе. Цвета отрезков сохраняются. */
    static List<RichText.Seg> fit(List<RichText.Seg> segs, double maxBlocks, double scale) {
        int maxPx = (int) Math.floor(maxBlocks / (PX * scale));
        if (textWidth(segs) <= maxPx) return segs;
        int ell = charWidth('…');
        List<RichText.Seg> out = new ArrayList<>();
        int w = 0;
        for (RichText.Seg seg : segs) {
            String s = seg.text();
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                int cw = charWidth(cp);
                if (w + cw + ell > maxPx) {
                    out.add(new RichText.Seg(b.toString().stripTrailing() + "…", seg.color()));
                    return out;
                }
                b.appendCodePoint(cp);
                w += cw;
                i += Character.charCount(cp);
            }
            out.add(seg);
        }
        return out;
    }

    // ---------- Клики ----------

    @EventHandler
    public void onClick(DisplayClickEvent e) {
        if (!SCREEN.equals(e.getScreenId()) || e.getWidgetId() == null) return;
        Player player = e.getPlayer();
        State st = states.get(player.getUniqueId());
        if (st == null) return;
        String id = e.getWidgetId();
        if ((id.startsWith("card_") || id.startsWith("wide_")) && id.indexOf('_', 5) < 0) {
            int n = Integer.parseInt(id.substring(5));
            int idx = id.startsWith("wide_") ? st.layout.hit(st.page, n, -1) : st.layout.hit(st.page, n / 2, n % 2);
            if (idx < 0) return;
            String npcId = st.npcIds.get(idx);
            st.selected = npcId.equals(st.selected) ? null : npcId;
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.5f, st.selected == null ? 0.8f : 1.6f);
            render(player, st, true);
            return;
        }
        switch (id) {
            case "btn_prev":
                if (st.page > 0) {
                    st.page--;
                    render(player, st, true);
                }
                break;
            case "btn_next":
                if (st.page + 1 < st.layout.pages()) {
                    st.page++;
                    render(player, st, true);
                }
                break;
            case "btn_go":
                go(player, st);
                break;
            default:
                break;
        }
    }

    private void go(Player player, State st) {
        GpsNpc npc = st.selected == null ? null : plugin.npcs().get(st.selected);
        if (npc == null) {
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.8f);
            return;
        }
        if (plugin.routes().isRouteTo(player, npc.id())) {
            plugin.routes().stop(player.getUniqueId(), true);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 1.2f);
            render(player, st, false);
            return;
        }
        if (plugin.routes().start(player, npc)) {
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.4f);
            states.remove(player.getUniqueId());
            // Закрываем на следующем тике — не посреди обработки клика DisplayLib.
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (screen(player) != null) UIManager.getInstance().closeScreen(player);
            });
        } else {
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.8f);
            render(player, st, false);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        states.remove(e.getPlayer().getUniqueId());
    }
}
