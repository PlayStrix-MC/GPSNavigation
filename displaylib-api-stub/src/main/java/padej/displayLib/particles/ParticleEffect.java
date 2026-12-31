package padej.displayLib.particles;

/** Заглушка API DisplayLib 3.1.0 для компиляции: сигнатуры совпадают с настоящими, тела не используются. */
public final class ParticleEffect {
    public enum Viewers { ALL }
    public record Render() {}
    public record Emitter() {}
    public record Animation() {}
    public record Motion(Range lifetime, Range speed, double[] direction, double spread, double gravity, double drag,
                         boolean collide, double bounce, double friction, double attract, boolean attractAxis,
                         double wander) {}

    public ParticleEffect(String id, Viewers viewers, int keyframeTicks, Render render, Emitter emitter,
                          Motion motion, Animation animation) {
        throw new UnsupportedOperationException("stub");
    }

    public String id() { throw new UnsupportedOperationException("stub"); }
    public Viewers viewers() { throw new UnsupportedOperationException("stub"); }
    public int keyframeTicks() { throw new UnsupportedOperationException("stub"); }
    public Render render() { throw new UnsupportedOperationException("stub"); }
    public Emitter emitter() { throw new UnsupportedOperationException("stub"); }
    public Motion motion() { throw new UnsupportedOperationException("stub"); }
    public Animation animation() { throw new UnsupportedOperationException("stub"); }
}
