package padej.displayLib.pack;

import org.bukkit.plugin.Plugin;

import java.nio.file.Path;

/** Заглушка API DisplayLib 3.1.0 для компиляции. Настоящая реализация — в плагине DisplayLib. */
public final class ContentPacks {
    private ContentPacks() {}
    public static ContentPack register(Plugin plugin) { throw new UnsupportedOperationException("stub"); }
    public static ContentPack register(Plugin plugin, Path root) { throw new UnsupportedOperationException("stub"); }
    public static void unregister(Plugin plugin) { throw new UnsupportedOperationException("stub"); }
}
