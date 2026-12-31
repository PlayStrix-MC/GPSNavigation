package padej.displayLib.ui.widgets;

import org.bukkit.Location;

/** Заглушка API DisplayLib 3.1.0 для компиляции. */
public interface Widget {
    boolean isHovered();
    void handleClick();
    void remove();
    void update();
    Location getLocation();
    boolean isVisible();
    void setVisible(boolean visible);
    boolean isEnabled();
    void setEnabled(boolean enabled);
    String getTooltip();
    void setTooltip(String tooltip);
}
