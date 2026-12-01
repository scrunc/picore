package org.illustro.picore.model.anim;

import org.illustro.picore.model.DisplayContent;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** Content (skin) selector channel: CYCLE, ONCE, RANDOM, or HOLD. */
public final class ContentSwap {

    public enum Mode {
        CYCLE, ONCE, RANDOM, HOLD;

        public static Mode from(String s) {
            if (s == null) return CYCLE;
            return switch (s.toLowerCase()) {
                case "once" -> ONCE;
                case "random" -> RANDOM;
                case "hold", "state" -> HOLD;
                default -> CYCLE;
            };
        }
    }

    private final Mode mode;
    private final double period;
    private final double interval;
    private final List<DisplayContent> frames;
    private final long seed;

    public ContentSwap(Mode mode, double period, double interval, List<DisplayContent> frames) {
        this.mode = mode;
        this.period = period;
        this.interval = interval;
        this.frames = frames;
        this.seed = ThreadLocalRandom.current().nextLong();
    }

    public DisplayContent pick(DriverContext ctx) {
        int n = frames.size();
        if (n == 0) return null;
        return switch (mode) {
            case HOLD -> frames.get(0);
            case ONCE -> {
                double frameDur = (period <= 0 ? 1.0 : period) / n;
                int idx = (int) Math.floor(Math.max(0.0, ctx.stateTime) / frameDur);
                yield frames.get(Math.min(n - 1, Math.max(0, idx)));
            }
            case CYCLE -> {
                double frameDur = (period <= 0 ? 1.0 : period) / n;
                int idx = (int) Math.floor(ctx.clock / frameDur);
                yield frames.get(((idx % n) + n) % n);
            }
            case RANDOM -> {
                double iv = interval <= 0 ? 0.5 : interval;
                long bucket = (long) Math.floor(ctx.clock / iv);
                int idx = (int) Math.floorMod(mix(bucket ^ seed), n);
                yield frames.get(idx);
            }
        };
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
