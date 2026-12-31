package padej.displayLib.ui;

import org.bukkit.entity.Player;
import padej.displayLib.ui.widgets.Widget;

/** Заглушка API DisplayLib 3.1.0 для компиляции. */
public class ScreenInstance {
    protected ScreenInstance() {}
    public Widget getWidget(String id) { throw new UnsupportedOperationException("stub"); }
    public String getScreenId() { throw new UnsupportedOperationException("stub"); }
    public Player getViewer() { throw new UnsupportedOperationException("stub"); }
}
