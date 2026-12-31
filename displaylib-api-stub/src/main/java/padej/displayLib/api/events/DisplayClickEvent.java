package padej.displayLib.api.events;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import padej.displayLib.ui.widgets.Widget;

/** Заглушка API DisplayLib 3.1.0 для компиляции. */
public class DisplayClickEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    protected DisplayClickEvent() { throw new UnsupportedOperationException("stub"); }
    public Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public Widget getWidget() { throw new UnsupportedOperationException("stub"); }
    public String getScreenId() { throw new UnsupportedOperationException("stub"); }
    public String getWidgetId() { throw new UnsupportedOperationException("stub"); }
    @Override public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    @Override public void setCancelled(boolean cancel) { throw new UnsupportedOperationException("stub"); }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
