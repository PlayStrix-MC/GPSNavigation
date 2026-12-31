package padej.displayLib.ui;

import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Заглушка API DisplayLib 3.1.0 для компиляции. */
public class UIManager {
    protected UIManager() {}
    public static UIManager getInstance() { throw new UnsupportedOperationException("stub"); }
    public ScreenInstance getActiveScreen(Player player) { throw new UnsupportedOperationException("stub"); }
    public boolean openScreen(Player player, String id) { throw new UnsupportedOperationException("stub"); }
    public boolean openScreen(Player player, String id, Location at) { throw new UnsupportedOperationException("stub"); }
    public boolean openScreen(Player player, String id, Location at, Float yaw, Float pitch) { throw new UnsupportedOperationException("stub"); }
    public void closeScreen(Player player) { throw new UnsupportedOperationException("stub"); }
}
