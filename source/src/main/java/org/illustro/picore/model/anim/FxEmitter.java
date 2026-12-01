package org.illustro.picore.model.anim;

import org.bukkit.Particle;

/** Stateless rate-gated particle or sound emitter. */
public final class FxEmitter {

    public enum Kind { PARTICLE, SOUND }

    public final Kind kind;
    public final double[] offset;
    public final double rate;

    public final Particle particle;
    public final int count;
    public final double speed;
    public final double[] spread;

    public final String sound;
    public final float volume;
    public final float pitch;

    private FxEmitter(Kind kind, double[] offset, double rate,
                      Particle particle, int count, double speed, double[] spread,
                      String sound, float volume, float pitch) {
        this.kind = kind;
        this.offset = offset;
        this.rate = rate;
        this.particle = particle;
        this.count = count;
        this.speed = speed;
        this.spread = spread;
        this.sound = sound;
        this.volume = volume;
        this.pitch = pitch;
    }

    public static FxEmitter particle(Particle p, double[] offset, double[] spread,
                                     int count, double speed, double rate) {
        return new FxEmitter(Kind.PARTICLE, offset, rate, p, count, speed, spread, null, 0f, 0f);
    }

    public static FxEmitter sound(String key, float volume, float pitch, double[] offset, double rate) {
        return new FxEmitter(Kind.SOUND, offset, rate, null, 0, 0.0, new double[]{0, 0, 0},
                key, volume, pitch);
    }

    public boolean fires(DriverContext ctx) {
        if (rate <= 0) return true;
        long now = (long) Math.floor(ctx.clock / rate);
        long prev = (long) Math.floor((ctx.clock - ctx.dt) / rate);
        return now != prev;
    }
}
