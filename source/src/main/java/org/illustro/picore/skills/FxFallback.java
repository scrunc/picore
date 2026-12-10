package org.illustro.picore.skills;

import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.util.Vector;
import org.illustro.picore.fx.WorldFx;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Palette-coloured dust shapes standing in for a shader effect (no WorldFx provider, or every slot taken nearby).
 * One-shot and cheap: a few dozen particles per effect.
 */
final class FxFallback {
    private FxFallback() { }

    static Particle.DustOptions dust(int palette, float size) {
        int rgb = WorldFx.PALETTE_RGB[Math.floorMod(palette, WorldFx.PALETTE_RGB.length)];
        return new Particle.DustOptions(Color.fromRGB(rgb), size);
    }

    static void trail(Location at, int palette) {
        if (at.getWorld() == null) return;
        at.getWorld().spawnParticle(Particle.DUST, at, 4, 0.12, 0.12, 0.12, 0, dust(palette, 1.4f));
    }

    static void draw(WorldFx.Spec s) {
        Location at = s.follow() != null ? s.follow().getLocation() : s.at();
        if (at == null || at.getWorld() == null) return;
        World w = at.getWorld();
        Particle.DustOptions d = dust(s.palette(), 1.6f);
        double r = Math.max(0.2, s.radius());
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        switch (s.program()) {
            case WorldFx.BEAM, WorldFx.ARC, WorldFx.CONE, WorldFx.METEOR, WorldFx.SPEAR -> {
                if (s.to() == null || s.to().getWorld() != w) return;
                Vector step = s.to().toVector().subtract(at.toVector());
                int n = (int) Math.min(60, Math.max(4, step.length() * 3));
                step.multiply(1.0 / n);
                Location p = at.clone();
                for (int i = 0; i <= n; i++) {
                    Location q = p.clone();
                    if (s.program() == WorldFx.ARC) q.add(rnd.nextDouble(-0.25, 0.25), rnd.nextDouble(-0.25, 0.25), rnd.nextDouble(-0.25, 0.25));
                    w.spawnParticle(Particle.DUST, q, 1, 0, 0, 0, 0, d);
                    p.add(step);
                }
            }
            case WorldFx.NOVA, WorldFx.SIGIL, WorldFx.CRESCENT, WorldFx.CLOUD, WorldFx.HALO, WorldFx.SLASH -> {
                int n = (int) Math.min(64, 12 + r * 10);
                for (int i = 0; i < n; i++) {
                    double a = i * Math.PI * 2 / n;
                    w.spawnParticle(Particle.DUST, at.clone().add(Math.cos(a) * r, 0.15, Math.sin(a) * r), 1, 0, 0.05, 0, 0, d);
                }
            }
            case WorldFx.PILLAR, WorldFx.VORTEX, WorldFx.AURA -> {
                double h = Math.max(1, s.height());
                for (int i = 0; i < 30; i++) {
                    double a = rnd.nextDouble(Math.PI * 2), y = rnd.nextDouble(h);
                    w.spawnParticle(Particle.DUST, at.clone().add(Math.cos(a) * r, y, Math.sin(a) * r), 1, 0, 0, 0, 0, d);
                }
            }
            case WorldFx.WALL, WorldFx.RIFT -> {
                Vector f = s.facing() == null ? new Vector(0, 0, 1) : s.facing().clone().setY(0);
                if (f.lengthSquared() < 1e-6) f = new Vector(0, 0, 1);
                f.normalize();
                Vector side = new Vector(-f.getZ(), 0, f.getX());
                double h = Math.max(1, s.height());
                for (int i = 0; i < 40; i++) {
                    Location p = at.clone().add(side.clone().multiply(rnd.nextDouble(-r, r))).add(0, rnd.nextDouble(h), 0);
                    w.spawnParticle(Particle.DUST, p, 1, 0, 0, 0, 0, d);
                }
            }
            default -> {   // bolt, burst, dome
                int n = s.program() == WorldFx.BOLT ? 8 : (int) Math.min(60, 10 + r * 12);
                w.spawnParticle(Particle.DUST, at, n, r * 0.5, r * 0.5, r * 0.5, 0, d);
                if (s.program() == WorldFx.BURST) w.spawnParticle(Particle.EXPLOSION, at, 1, 0, 0, 0, 0);
            }
        }
    }
}
