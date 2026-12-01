package org.illustro.picore.model.anim;

import org.illustro.picore.model.MTransform;

/** Continuous rotation about an axis at {@code degPerSec}. */
public final class Spin implements AnimationFunction {

    private final char axis;
    private final double degPerSec;

    public Spin(char axis, double degPerSec) {
        this.axis = Character.toLowerCase(axis);
        this.degPerSec = degPerSec;
    }

    @Override
    public int recommendedIntervalTicks() {
        return Math.abs(degPerSec) <= 90.0 ? 8 : (Math.abs(degPerSec) <= 180.0 ? 4 : 2);
    }

    @Override
    public MTransform apply(DriverContext ctx) {
        double angle = ctx.clock * degPerSec;
        double[] euler = switch (axis) {
            case 'x' -> new double[]{0, angle, 0};
            case 'z' -> new double[]{0, 0, angle};
            default  -> new double[]{angle, 0, 0};
        };
        return MTransform.of(new double[]{0, 0, 0}, new double[]{1, 1, 1}, euler);
    }
}
