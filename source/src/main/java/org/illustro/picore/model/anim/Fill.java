package org.illustro.picore.model.anim;

import org.illustro.picore.model.MTransform;

/** Driver-mapped scaling along an axis from {@code from} to {@code to}. */
public final class Fill implements AnimationFunction {

    public enum Driver { LEVEL, PROGRESS, TIER }

    private final char axis;
    private final double from, to;
    private final Driver driver;

    public Fill(char axis, double from, double to, Driver driver) {
        this.axis = Character.toLowerCase(axis);
        this.from = from;
        this.to = to;
        this.driver = driver;
    }

    @Override
    public MTransform apply(DriverContext ctx) {
        double v = switch (driver) {
            case PROGRESS -> ctx.progress;
            case TIER -> ctx.tierLevel;
            default -> ctx.level;
        };
        if (v < 0) v = 0; else if (v > 1) v = 1;
        double f = from + (to - from) * v;
        double[] scale = switch (axis) {
            case 'x' -> new double[]{f, 1, 1};
            case 'z' -> new double[]{1, 1, f};
            default  -> new double[]{1, f, 1};
        };
        return MTransform.of(new double[]{0, 0, 0}, scale, new double[]{0, 0, 0});
    }
}
