package com.gpsnavigation.hook;

import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.protection.flags.Flag;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.flags.registry.FlagConflictException;
import com.sk89q.worldguard.protection.flags.registry.FlagRegistry;
import org.bukkit.entity.Player;

import java.util.logging.Logger;

/**
 * Флаг WorldGuard {@value #FLAG}: в регионах с {@code /rg flag <регион> gps-signal deny} у GPS «нет связи со спутниками» —
 * маршрут не строится, а активный приостанавливается до выхода из региона.
 * <p>
 * Единственный класс плагина, который трогает API WorldGuard: он загружается, только если WorldGuard установлен,
 * поэтому без WorldGuard плагин работает как раньше (сигнал есть везде).
 * Флаги WorldGuard можно регистрировать только до его включения — поэтому {@link #register} вызывается в onLoad.
 */
public final class WorldGuardSignal {

    public static final String FLAG = "gps-signal";

    private static StateFlag flag;

    private WorldGuardSignal() {}

    /** Регистрирует флаг (по умолчанию allow — сигнал есть). Возвращает true, если флаг доступен. */
    public static boolean register(Logger logger) {
        FlagRegistry registry = WorldGuard.getInstance().getFlagRegistry();
        try {
            StateFlag f = new StateFlag(FLAG, true);
            registry.register(f);
            flag = f;
        } catch (FlagConflictException | IllegalStateException e) {
            // Флаг с таким именем уже есть (перезагрузка плагина без перезапуска или другой плагин) —
            // используем его, если это тот же тип. IllegalStateException — WorldGuard уже включён.
            Flag<?> existing = registry.get(FLAG);
            if (existing instanceof StateFlag sf) {
                flag = sf;
            } else {
                logger.warning("Флаг WorldGuard «" + FLAG + "» занят другим плагином или не зарегистрирован ("
                        + e.getMessage() + ") — регионы без сигнала GPS не работают.");
                flag = null;
            }
        }
        return flag != null;
    }

    public static boolean registered() {
        return flag != null;
    }

    /** Нет сигнала: игрок в регионе, где флаг выставлен в deny (с учётом приоритетов и групп WorldGuard). */
    public static boolean noSignal(Player player) {
        if (flag == null) return false;
        LocalPlayer lp = WorldGuardPlugin.inst().wrapPlayer(player);
        return !WorldGuard.getInstance().getPlatform().getRegionContainer().createQuery()
                .testState(lp.getLocation(), lp, flag);
    }
}
