package padej.displayLib.particles;

/** Заглушка API DisplayLib 3.1.0 для компиляции. */
public record Range(double min, double max) {
    public static final Range ZERO = new Range(0, 0);
    public static Range of(double v) { return new Range(v, v); }
}
