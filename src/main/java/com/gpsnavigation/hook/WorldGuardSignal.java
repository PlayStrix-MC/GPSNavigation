package com.gpsnavigation.hook;

import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.protection.flags.Flag;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.flags.registry.FlagConflictException;
import com.sk89q.worldguard.protection.flags.registry.FlagRegistry;
import java.util.logging.Logger;
import org.bukkit.entity.Player;

public final class WorldGuardSignal {
    public static final String FLAG = "gps-signal";
    private static StateFlag flag;

    private WorldGuardSignal() {
    }

    public static boolean register(Logger logger) {
        FlagRegistry registry = WorldGuard.getInstance().getFlagRegistry();
        try {
            StateFlag f = new StateFlag(FLAG, true);
            registry.register(f);
            flag = f;
        } catch (FlagConflictException | IllegalStateException e) {
            Flag<?> existing = registry.get(FLAG);
            if (existing instanceof StateFlag sf) {
                flag = sf;
            } else {
                logger.warning("Флаг WorldGuard «gps-signal» занят другим плагином или не зарегистрирован (" + e.getMessage() + ") — регионы без сигнала GPS не работают.");
                flag = null;
            }
        }
        return flag != null;
    }

    public static boolean registered() {
        return flag != null;
    }

    public static boolean noSignal(Player player) {
        if (flag == null) {
            return false;
        }
        LocalPlayer lp = WorldGuardPlugin.inst().wrapPlayer(player);
        return !WorldGuard.getInstance().getPlatform().getRegionContainer().createQuery().testState(lp.getLocation(), lp, flag);
    }
}
