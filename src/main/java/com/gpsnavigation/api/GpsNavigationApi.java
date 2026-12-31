package com.gpsnavigation.api;

import com.gpsnavigation.GPSNavigation;
import com.gpsnavigation.model.GpsNpc;
import com.gpsnavigation.model.TerrainMap;
import com.gpsnavigation.route.ActiveRoute;
import com.gpsnavigation.util.RichText;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Сервис Bukkit. Все вызовы выполняются в основном потоке сервера. */
public final class GpsNavigationApi {
    private final GPSNavigation plugin;

    public GpsNavigationApi(GPSNavigation plugin) {
        this.plugin = plugin;
    }

    /** Создаёт постоянную точку в меню. Существующий ID не перезаписывается. */
    public boolean createPoint(String id, String mapId, Location location, String name) {
        checkThread();
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,32}") || plugin.npcs().get(id) != null) return false;
        TerrainMap map = validatePoint(mapId, location, name);
        if (map == null) return false;
        GpsNpc npc = plugin.npcs().create(id, map.id(), map.world(),
                location.getX(), location.getY(), location.getZ(), name);
        plugin.roads().relinkNpc(npc);
        plugin.requestSave();
        return true;
    }

    /** Удаляет постоянную точку и останавливает все маршруты к ней. */
    public boolean removePoint(String id) {
        checkThread();
        GpsNpc npc = plugin.npcs().get(id);
        if (npc == null) return false;
        plugin.npcs().remove(npc);
        plugin.routes().onNpcRemoved(npc);
        plugin.debug().onNpcRemoved(npc.id());
        plugin.requestSave();
        return true;
    }

    /** Запускает расчёт пути к сохранённой точке. true означает принятие запроса. */
    public boolean startRoute(Player player, String pointId) {
        checkThread();
        GpsNpc npc = plugin.npcs().get(pointId);
        return npc != null && player.isOnline() && plugin.routes().start(player, npc);
    }

    /** Запускает расчёт пути к личной цели без записи в меню и на диск. */
    public boolean startRoute(Player player, String mapId, Location location, String name) {
        checkThread();
        TerrainMap map = validatePoint(mapId, location, name);
        if (map == null || !player.isOnline()) return false;
        // Двоеточие исключает совпадение с ID постоянной точки.
        GpsNpc target = new GpsNpc("api:" + player.getUniqueId(), map.id(), map.world(),
                location.getX(), location.getY(), location.getZ(), name);
        return plugin.routes().start(player, target);
    }

    /** Возвращает текущую цель, включая этап расчёта, или null при отсутствии маршрута. */
    public Location getDestination(Player player) {
        checkThread();
        ActiveRoute route = plugin.routes().get(player.getUniqueId());
        return route == null ? null : route.destinationLocation();
    }

    /** Останавливает текущий маршрут без сообщения в чат. */
    public void stopRoute(Player player) {
        checkThread();
        plugin.routes().stop(player.getUniqueId(), false);
    }

    private TerrainMap validatePoint(String mapId, Location location, String name) {
        TerrainMap map = plugin.maps().get(mapId);
        if (map == null || location == null || !location.isWorldLoaded()
                || !map.world().equals(location.getWorld().getName())
                || !Double.isFinite(location.getX()) || !Double.isFinite(location.getY())
                || !Double.isFinite(location.getZ()) || name == null || RichText.plain(name).isBlank()) return null;
        return map;
    }

    private void checkThread() {
        if (!Bukkit.isPrimaryThread() || !plugin.isEnabled()) {
            throw new IllegalStateException("GPSNavigation must be enabled and called on the server thread");
        }
    }
}
