package padej.displayLib.particles;

import org.bukkit.Location;
import org.bukkit.entity.Player;

/** Заглушка API DisplayLib 3.1.0 для компиляции. */
public final class Particles {
    private Particles() {}
    public static ParticleEmission play(String id, Location at) { throw new UnsupportedOperationException("stub"); }
    public static ParticleEmission play(String id, Location at, Player viewer) { throw new UnsupportedOperationException("stub"); }
    public static ParticleEmission play(ParticleEffect effect, Location at, Player viewer) { throw new UnsupportedOperationException("stub"); }
    public static ParticleEffect effect(String id) { throw new UnsupportedOperationException("stub"); }
}
