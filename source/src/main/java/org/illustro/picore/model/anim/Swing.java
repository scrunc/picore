package org.illustro.picore.model.anim;

import org.illustro.picore.model.MTransform;

/** Oscillating pendulum rotation about an axis. */
public final class Swing implements AnimationFunction {

    private static final double TWO_PI = Math.PI * 2;

    private final char axis;
    private final double amplitudeDeg;
    private final double period;
    private final double phase;

    public Swing(char axis, double amplitudeDeg, double period, double phase) {
        this.axis = Character.toLowerCase(axis);
        this.amplitudeDeg = amplitudeDeg;
        this.period = period <= 0 ? 1.0 : period;
        this.phase = phase;
    }

    @Override
    public int recommendedIntervalTicks() {
        return period >= 2.0 ? 6 : (period >= 1.0 ? 4 : 2);
    }

    @Override
    public MTransform apply(DriverContext ctx) {
        double angle = amplitudeDeg * Math.sin(TWO_PI * ctx.clock / period + phase);
        double[] euler = switch (axis) {
            case 'x' -> new double[]{0, angle, 0};
            case 'z' -> new double[]{0, 0, angle};
            default  -> new double[]{angle, 0, 0};
        };
        return MTransform.of(new double[]{0, 0, 0}, new double[]{1, 1, 1}, euler);
    }
}
