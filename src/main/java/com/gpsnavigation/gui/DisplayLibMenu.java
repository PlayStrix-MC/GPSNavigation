package com.gpsnavigation.gui;

import com.gpsnavigation.GPSNavigation;
import com.gpsnavigation.data.NpcManager;
import com.gpsnavigation.model.GpsNpc;
import com.gpsnavigation.model.TerrainMap;
import com.gpsnavigation.route.ActiveRoute;
import com.gpsnavigation.util.Msg;
import com.gpsnavigation.util.RichText;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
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

public final class DisplayLibMenu implements Listener {
    public static final String SCREEN = "gps_navigator";
    private static final double PX = 0.025;
    private static final double K = 0.4;
    private static final double T = 1.3;
    private static final double NAME_SCALE = 0.26;
    private static final double DESC_SCALE = 0.1872;
    private static final double SUB_SCALE = 0.1872;
    private static final double CHECK_SCALE = 0.44200000000000006;
    private static final double ACCENT_SX = 0.0163265306122449;
    private static final double ACCENT_SY = 0.768;
    private static final double TEXT_AREA = 0.45600000000000007;
    private static final double WIDE_TEXT_AREA = 1.088;
    private static final double WIDE_ACCENT_SY = 0.6;
    private static final double ICON_SCALE = 0.6400000000000001;
    private static final double ICON_WIDTH = 0.12800000000000003;
    private static final double ICON_GAP = 0.04000000000000001;
    private final GPSNavigation plugin;
    private final Map<UUID, State> states = new HashMap<>();
    private final Map<ScreenInstance, Map<String, Object>> drawn = new WeakHashMap<>();

    public DisplayLibMenu(GPSNavigation plugin) {
        this.plugin = plugin;
    }

    public boolean open(Player player) {
        State st = new State();
        List<Boolean> wide = new ArrayList<>();
        for (GpsNpc npc : this.visibleNpcs(player)) {
            st.npcIds.add(npc.id());
            wide.add(npc.highlight());
        }
        st.layout = new MenuLayout(wide);
        ActiveRoute r = this.plugin.routes().get(player.getUniqueId());
        if (r != null && st.npcIds.contains(r.npcId())) {
            st.selected = r.npcId();
            st.page = st.layout.pageOf(st.npcIds.indexOf(r.npcId()));
        }
        if (UIManager.getInstance().getActiveScreen(player) != null) {
            UIManager.getInstance().closeScreen(player);
        }
        if (!UIManager.getInstance().openScreen(player, SCREEN, this.spawnLocation(player), Float.valueOf(player.getLocation().getYaw() + 180.0f), Float.valueOf(0.0f))) {
            return false;
        }
        this.states.put(player.getUniqueId(), st);
        this.render(player, st, true);
        return true;
    }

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

    private List<GpsNpc> visibleNpcs(Player player) {
        List<GpsNpc> list = new ArrayList<>();
        for (TerrainMap map : this.plugin.maps().inWorld(player.getWorld().getName())) {
            list.addAll(this.plugin.npcs().ofMap(map.id()));
        }
        if (list.isEmpty()) {
            list.addAll(this.plugin.npcs().all());
        }
        list.sort(NpcManager.MENU_ORDER);
        return list;
    }

    private ScreenInstance screen(Player player) {
        ScreenInstance si = UIManager.getInstance().getActiveScreen(player);
        return si != null && SCREEN.equals(si.getScreenId()) ? si : null;
    }

    private static WidgetAPI w(ScreenInstance si, String id) {
        Widget widget = si.getWidget(id);
        return widget == null ? null : new WidgetAPI(id, widget);
    }

    private void render(Player player, State st, boolean animate) {
        int[] bar;
        String color;
        String text;
        ScreenInstance si = this.screen(player);
        if (si == null) {
            return;
        }
        int pages = st.layout.pages();
        st.page = Math.max(0, Math.min(st.page, pages - 1));
        ActiveRoute route = this.plugin.routes().get(player.getUniqueId());
        String active = route == null ? null : route.npcId();
        for (int r = 0; r < 3; ++r) {
            MenuLayout.Row row = st.layout.row(st.page, r);
            boolean wide = row != null && row.wide();
            this.card(si, "wide_" + r, true, st, wide ? row.left() : -1, active, animate);
            this.card(si, "card_" + r * 2, false, st, row == null || wide ? -1 : row.left(), active, animate);
            this.card(si, "card_" + (r * 2 + 1), false, st, row == null || wide ? -1 : row.right(), active, animate);
        }
        DisplayLibMenu.set(si, "empty_lbl", w -> w.visible(st.npcIds.isEmpty()));
        boolean paged = pages > 1;
        for (String id : new String[]{"btn_prev", "btn_prev_lbl", "btn_next", "btn_next_lbl", "page_lbl"}) {
            boolean show = !(!paged || id.startsWith("btn_prev") && st.page == 0 || id.startsWith("btn_next") && st.page >= pages - 1);
            DisplayLibMenu.set(si, id, w -> w.visible(show));
        }
        this.update(si, "page_lbl", "text", DisplayLibMenu.seg("Страница " + (st.page + 1) + " из " + pages, "#8b93a7"), WidgetAPI::text);
        String sub = st.selected != null && this.plugin.npcs().get(st.selected) != null ? "Цель: " + Msg.name(this.plugin.npcs().get(st.selected).displayName()) : (active != null && this.plugin.npcs().get(active) != null ? "Сейчас: " + Msg.name(this.plugin.npcs().get(active).displayName()) : "Выберите, куда идти");
        this.setText(si, "hdr_sub", DisplayLibMenu.fit(RichText.segments(sub, "#8b93a7"), 1.4400000000000002, 0.1872), 0.1872, false);
        GpsNpc sel = st.selected == null ? null : this.plugin.npcs().get(st.selected);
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
        this.update(si, "btn_go_lbl", "text", DisplayLibMenu.seg(text, color), WidgetAPI::text);
        this.update(si, "btn_go_bar", "color", List.of(Integer.valueOf(bar[0]), Integer.valueOf(bar[1]), Integer.valueOf(bar[2])), (w, c) -> w.bgColor((double)((Integer)c.get(0)).intValue(), (double)((Integer)c.get(1)).intValue(), (double)((Integer)c.get(2)).intValue()));
    }

    private void card(ScreenInstance si, String p, boolean wide, State st, int index, String active, boolean animate) {
        GpsNpc npc = index < 0 ? null : this.plugin.npcs().get(st.npcIds.get(index));
        this.renderCard(si, p, wide, npc, npc != null && npc.id().equals(st.selected), npc != null && npc.id().equals(active), animate);
    }

    private void renderCard(ScreenInstance si, String p, boolean wide, GpsNpc npc, boolean selected, boolean active, boolean animate) {
        String descColor;
        String desc;
        boolean show;
        show = npc != null;
        if (!show) {
            DisplayLibMenu.showCard(si, p, wide, false);
            DisplayLibMenu.set(si, p + "_accent", w -> w.visible(false));
            DisplayLibMenu.set(si, p + "_check", w -> w.visible(false));
            return;
        }
        List<String> sprite = List.of(DisplayLibMenu.sprite(npc.icon()));
        this.update(si, p + "_icon", "sprite", sprite, (w, s) -> w.sprite((String)s.get(0), (String)s.get(1)));
        double area = wide ? 1.088 : 0.45600000000000007;
        List<RichText.Seg> name = DisplayLibMenu.fit(RichText.segments(npc.displayName(), selected ? "#7dffb0" : "#ffffff"), area, 0.26);
        this.setText(si, p + "_name", name, 0.26, wide);
        if (active) {
            desc = "● Маршрут активен";
            descColor = "#55e6ff";
        } else if (this.plugin.network().get(npc.linkedMarker()) == null) {
            desc = "Нет дороги к NPC";
            descColor = "#ff7b7b";
        } else if (!npc.description().isEmpty()) {
            desc = npc.description().get(0);
            descColor = "#8b93a7";
        } else {
            TerrainMap map = this.plugin.maps().get(npc.mapId());
            desc = map == null ? npc.mapId() : map.displayName();
            descColor = "#8b93a7";
        }
        List<RichText.Seg> descText = DisplayLibMenu.fit(List.of(new RichText.Seg(desc, descColor)), area, 0.1872);
        this.setText(si, p + "_desc", descText, 0.1872, wide);
        if (wide) {
            double half = Math.max((double)DisplayLibMenu.textWidth(name) * 0.26, (double)DisplayLibMenu.textWidth(descText) * 0.1872) * 0.025 / 2.0;
            double dx = half + 0.04000000000000001 + 0.06400000000000002;
            double shift = -0.016000000000000004;
            this.update(si, p + "_icon2", "sprite", sprite, (w, s) -> w.sprite((String)s.get(0), (String)s.get(1)));
            this.update(si, p + "_icon", "x", shift - dx, (w, x) -> w.translation(x.doubleValue(), 0.0, 0.0));
            this.update(si, p + "_icon2", "x", shift + dx, (w, x) -> w.translation(x.doubleValue(), 0.0, 0.0));
        }
        DisplayLibMenu.showCard(si, p, wide, true);
        WidgetAPI accent = DisplayLibMenu.w(si, p + "_accent");
        WidgetAPI check = DisplayLibMenu.w(si, p + "_check");
        if (accent == null || check == null) {
            return;
        }
        double accentSy = wide ? 0.6 : 0.768;
        boolean wasShown = check.visible();
        accent.visible(selected);
        check.visible(selected);
        if (selected && animate && !wasShown) {
            check.scale(0.01, 0.01, 1.0);
            accent.scale(0.0163265306122449, 0.01, 1.0);
            Bukkit.getScheduler().runTask(this.plugin, () -> {
                check.scale(0.44200000000000006, 0.44200000000000006, 1.0, 4);
                accent.scale(0.0163265306122449, accentSy, 1.0, 4);
            });
        } else if (selected && !wasShown) {
            check.scale(0.44200000000000006, 0.44200000000000006, 1.0);
            accent.scale(0.0163265306122449, accentSy, 1.0);
        }
    }

    private static void showCard(ScreenInstance si, String p, boolean wide, boolean show) {
        for (String suffix : new String[]{"", "_icon", "_name", "_desc"}) {
            DisplayLibMenu.set(si, p + suffix, w -> w.visible(show));
        }
        if (wide) {
            DisplayLibMenu.set(si, p + "_icon2", w -> w.visible(show));
        }
    }

    private void setText(ScreenInstance si, String id, List<RichText.Seg> segs, double scale, boolean centered) {
        int k = DisplayLibMenu.textWidth(segs);
        List<Map<String, Object>> parts = new ArrayList<>();
        for (RichText.Seg s : segs) {
            parts.addAll(DisplayLibMenu.seg(s.text(), s.color()));
        }
        this.update(si, id, "text", parts, WidgetAPI::text);
        this.update(si, id, "x", (centered ? -1.0 : (double)k / 2.0 - 1.0) * 0.025 * scale, (w, x) -> w.translation(x.doubleValue(), 0.0, 0.0));
    }

    private static void set(ScreenInstance si, String id, Op op) {
        WidgetAPI w = w(si, id);
        if (w != null) op.apply(w);
    }

    private <V> void update(ScreenInstance si, String id, String property, V value, BiConsumer<WidgetAPI, V> op) {
        WidgetAPI w = DisplayLibMenu.w(si, id);
        if (w == null) {
            return;
        }
        Object old = this.drawn.computeIfAbsent(si, s -> new HashMap<>()).put(id + "/" + property, value);
        if (!value.equals(old)) {
            op.accept(w, value);
        }
    }

    private static List<Map<String, Object>> seg(String text, String color) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("color", color);
        return List.of(m);
    }

    private static String[] sprite(Material m) {
        if (m == null || m == Material.PLAYER_HEAD || m.isAir()) return new String[]{"minecraft:items", "item/name_tag"};
        String key = m.name().toLowerCase(Locale.ROOT);
        return m.isBlock() ? new String[]{"minecraft:blocks", "block/" + key} : new String[]{"minecraft:items", "item/" + key};
    }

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
        for (RichText.Seg s : segs) {
            w += DisplayLibMenu.textWidth(s.text());
        }
        return w;
    }

    static int textWidth(String s) {
        int cp;
        int w = 0;
        for (int i = 0; i < s.length(); i += Character.charCount(cp)) {
            cp = s.codePointAt(i);
            w += DisplayLibMenu.charWidth(cp);
        }
        return w;
    }

    static List<RichText.Seg> fit(List<RichText.Seg> segs, double maxBlocks, double scale) {
        int maxPx = (int)Math.floor(maxBlocks / (0.025 * scale));
        if (DisplayLibMenu.textWidth(segs) <= maxPx) {
            return segs;
        }
        int ell = DisplayLibMenu.charWidth(8230);
        List<RichText.Seg> out = new ArrayList<>();
        int w = 0;
        for (RichText.Seg seg : segs) {
            int cp;
            String s = seg.text();
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < s.length(); i += Character.charCount(cp)) {
                cp = s.codePointAt(i);
                int cw = DisplayLibMenu.charWidth(cp);
                if (w + cw + ell > maxPx) {
                    out.add(new RichText.Seg(b.toString().stripTrailing() + "…", seg.color()));
                    return out;
                }
                b.appendCodePoint(cp);
                w += cw;
            }
            out.add(seg);
        }
        return out;
    }

    @EventHandler
    public void onClick(DisplayClickEvent e) {
        if (!SCREEN.equals(e.getScreenId()) || e.getWidgetId() == null) {
            return;
        }
        Player player = e.getPlayer();
        State st = this.states.get(player.getUniqueId());
        if (st == null) {
            return;
        }
        String id = e.getWidgetId();
        if ((id.startsWith("card_") || id.startsWith("wide_")) && id.indexOf(95, 5) < 0) {
            int idx;
            int n = Integer.parseInt(id.substring(5));
            idx = id.startsWith("wide_") ? st.layout.hit(st.page, n, -1) : st.layout.hit(st.page, n / 2, n % 2);
            if (idx < 0) {
                return;
            }
            String npcId = st.npcIds.get(idx);
            st.selected = npcId.equals(st.selected) ? null : npcId;
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.5f, st.selected == null ? 0.8f : 1.6f);
            this.render(player, st, true);
            return;
        }
        switch (id) {
            case "btn_prev": {
                if (st.page <= 0) break;
                --st.page;
                this.render(player, st, true);
                break;
            }
            case "btn_next": {
                if (st.page + 1 >= st.layout.pages()) break;
                ++st.page;
                this.render(player, st, true);
                break;
            }
            case "btn_go": {
                this.go(player, st);
                break;
            }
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

    private static final class State {
        final List<String> npcIds = new ArrayList<>();
        MenuLayout layout;
        int page;
        String selected;

        private State() {
        }
    }

    private static interface Op {
        public void apply(WidgetAPI widget);
    }
}
