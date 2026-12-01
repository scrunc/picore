package org.illustro.picore.entrance;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Pose;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.illustro.picore.entrance.EntranceDefinition.*;
import org.illustro.picore.entrance.PiEntrances.Stage;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Executes any YAML-defined {@link EntranceDefinition} on a {@link Stage} without per-style Java code.
 */
final class EntrancePlayer {
    private static final double TURN = Math.PI * 2;

    private final Stage stage;
    private final EntranceDefinition def;
    private final String award;
    private final Map<String, Entity> namedEntities = new HashMap<>();
    private final Map<String, List<Entity>> groups = new HashMap<>();
    private final Map<String, List<Display>> animEntities = new HashMap<>();
    private final Set<Integer> firedProps = new HashSet<>();
    private final Set<Integer> firedCues = new HashSet<>();
    private final Set<String> spawnedAnims = new HashSet<>();
    private final Set<String> clearedAnims = new HashSet<>();
    private boolean fighterSpawned, fighterStood, fighterMidSwung;
    private boolean echoesSpawned, echoesStood, echoesSwung, echoesCleared;

    EntrancePlayer(Stage stage, EntranceDefinition def, String award) {
        this.stage = stage;
        this.def = def;
        this.award = award == null ? "" : award;
    }

    void tick(int tick, int duration) {
        double beat = (double) tick / duration;

        // 1. Scheduled props
        for (int i = 0; i < def.props.size(); i++) {
            if (!firedProps.contains(i) && reached(tick, duration, def.props.get(i).beat())) {
                firedProps.add(i);
                spawnProp(def.props.get(i));
            }
        }

        // 2. Scheduled animation groups (spawn / clear)
        for (AnimationSpec anim : def.animations) {
            if (!spawnedAnims.contains(anim.id()) && reached(tick, duration, anim.spawnBeat())) {
                spawnedAnims.add(anim.id());
                spawnAnimation(anim);
            }
            if (anim.clearBeat() >= 0 && !clearedAnims.contains(anim.id()) && reached(tick, duration, anim.clearBeat())) {
                clearedAnims.add(anim.id());
                clearAnimation(anim);
            }
        }

        // 3. Echo doubles
        EchoSpec echoes = def.fighter.echoes();
        if (echoes != null) {
            if (!echoesSpawned && reached(tick, duration, echoes.spawnBeat())) {
                echoesSpawned = true;
                if (stage.hasAvatar()) {
                    for (Vec3 pos : echoes.positions()) {
                        Mannequin echo = stage.stand(stage.startAt(pos.x(), pos.y(), pos.z()), true);
                        if (echo != null) {
                            echo.setPose(echoes.initialPose(), true);
                            stage.echoes.add(echo);
                        }
                    }
                }
            }
            if (echoes.standBeat() >= 0 && !echoesStood && reached(tick, duration, echoes.standBeat())) {
                echoesStood = true;
                for (Mannequin echo : stage.echoes) echo.setPose(Pose.STANDING, true);
            }
            if (echoes.swingBeat() >= 0 && !echoesSwung && reached(tick, duration, echoes.swingBeat())) {
                echoesSwung = true;
                for (Mannequin echo : stage.echoes) echo.swingMainHand();
            }
            if (echoes.clearBeat() >= 0 && !echoesCleared && reached(tick, duration, echoes.clearBeat())) {
                echoesCleared = true;
                if (echoes.clearParticle() != null) {
                    for (Mannequin echo : stage.echoes) {
                        stage.burst(echoes.clearParticle(), echo.getLocation().add(0, 0.8, 0), echoes.clearCount());
                    }
                }
                stage.clearEchoes();
            }
            if (!echoesCleared && tick % def.tickInterval == 0 && echoes.emitterParticle() != null) {
                for (Mannequin echo : stage.echoes) {
                    stage.point(echoes.emitterParticle(), echo.getLocation().add(0, echoes.emitterYOffset(), 0));
                }
            }
            if (!echoesCleared && echoes.collapseFromBeat() >= 0 && beat > echoes.collapseFromBeat()) {
                double span = Math.max(0.01, echoes.collapseToBeat() - echoes.collapseFromBeat());
                double collapse = 1.0 - Math.clamp((beat - echoes.collapseFromBeat()) / span, 0, 1) * (1.0 - echoes.collapseScale());
                for (int i = 0; i < stage.echoes.size() && i < echoes.positions().size(); i++) {
                    Vec3 p = echoes.positions().get(i);
                    stage.echoes.get(i).teleport(stage.startAt(p.x() * collapse, p.y(), p.z() * collapse));
                }
            }
        }

        // 4. Fighter spawn, movement, stand-up
        FighterSpec fighter = def.fighter;
        if (!fighterSpawned && reached(tick, duration, fighter.spawnBeat())) {
            fighterSpawned = true;
            Vec3 s = fighter.start();
            Location loc = fighter.safeStart() ? stage.startAt(s.x(), s.y(), s.z()) : stage.at(s.x(), s.y(), s.z());
            stage.body = stage.stand(loc, false);
            if (stage.body != null && fighter.initialPose() != Pose.STANDING) {
                stage.body.setPose(fighter.initialPose(), true);
            }
        }
        if (fighter.standBeat() >= 0 && !fighterStood && reached(tick, duration, fighter.standBeat())) {
            fighterStood = true;
            if (stage.body != null) {
                stage.body.setPose(Pose.STANDING, true);
                if (fighter.swingOnStand()) stage.body.swingMainHand();
            }
        }
        if (fighter.swingAtMid() && !fighterMidSwung && reached(tick, duration, 0.50)) {
            fighterMidSwung = true;
            if (stage.body != null) stage.body.swingMainHand();
        }
        if (stage.body != null && fighter.move() != null) {
            MoveSpec move = fighter.move();
            if (beat >= move.fromBeat() && beat <= move.toBeat() + 0.03) {
                double span = Math.max(0.01, move.toBeat() - move.fromBeat());
                double step = Math.clamp((beat - move.fromBeat()) / span, 0, 1);
                Vec3 s = fighter.start();
                double x = s.x() * (1 - step);
                double y = s.y() * (1 - step) + (move.arcY() != 0 ? move.arcY() * Math.sin(Math.PI * step) : 0);
                double z = s.z() * (1 - step);
                Location target = move.safe() ? stage.startAt(x, y, z) : stage.at(x, y, z);
                stage.body.teleport(target);
            }
        }

        // 5. Timeline cues
        for (int i = 0; i < def.cues.size(); i++) {
            if (!firedCues.contains(i) && reached(tick, duration, def.cues.get(i).beat())) {
                firedCues.add(i);
                runCue(def.cues.get(i), duration);
            }
        }

        // 6. Active animations & continuous particle emitters
        if (tick % def.tickInterval == 0) {
            for (AnimationSpec anim : def.animations) {
                if (spawnedAnims.contains(anim.id()) && !clearedAnims.contains(anim.id())) {
                    animate(anim, beat);
                }
            }
            for (EmitterSpec em : def.emitters) {
                if (tick % em.interval() == 0 && beat >= em.fromBeat() && beat <= em.toBeat()) {
                    emit(em, beat);
                }
            }
        }
    }

    private static boolean reached(int tick, int duration, double beat) {
        if (beat <= 0) return tick >= 0;
        int target = Math.min(duration - 1, (int) Math.floor(beat * duration + 1e-6));
        return tick >= target;
    }

    private void spawnProp(PropSpec spec) {
        if ("RING".equals(spec.type())) {
            for (int i = 0; i < spec.ringCount(); i++) {
                double angle = TURN * i / spec.ringCount();
                BlockDisplay b = stage.block(
                        spec.material(),
                        Math.cos(angle) * spec.ringRadius(),
                        spec.pos().y() + Math.sin(angle) * spec.ringRadius(),
                        spec.pos().z(),
                        (float) spec.size().x(), (float) spec.size().y(), (float) spec.size().z()
                );
                registerGroup(spec.group(), b);
            }
            return;
        }
        if ("TEXT".equals(spec.type())) {
            String rendered = spec.text().replace("{award}", award);
            var display = stage.labelDisplay(rendered, spec.pos().x(), spec.pos().y(), spec.pos().z());
            if (spec.id() != null) namedEntities.put(spec.id(), display);
            registerGroup(spec.group(), display);
            return;
        }
        if ("ITEM".equals(spec.type())) {
            ItemDisplay item = spawnItemDisplay(spec.material(), spec.itemsAdder(), spec.pos(),
                    (float) spec.size().x(), spec.glowing());
            if (spec.id() != null) namedEntities.put(spec.id(), item);
            registerGroup(spec.group(), item);
            return;
        }
        BlockDisplay b = stage.block(
                spec.material(),
                spec.pos().x(), spec.pos().y(), spec.pos().z(),
                (float) spec.size().x(), (float) spec.size().y(), (float) spec.size().z()
        );
        if (spec.id() != null) namedEntities.put(spec.id(), b);
        registerGroup(spec.group(), b);
    }

    private ItemDisplay spawnItemDisplay(Material material, String customId, Vec3 pos, float scale, boolean glowing) {
        ItemStack stack = resolveItem(material, customId);
        ItemDisplay display = stage.center.getWorld().spawn(stage.at(pos.x(), pos.y(), pos.z()), ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setItemStack(stack);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setInterpolationDuration(4);
            d.setTeleportDuration(4);
            d.setGlowing(glowing);
            d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(scale, scale, scale), new AxisAngle4f()));
        });
        stage.prop(display);
        return display;
    }

    private static ItemStack resolveItem(Material fallback, String customId) {
        // Resolve at playback so an ItemsAdder data reload can replace the registered item.
        var itemsAdder = customId == null ? null : Bukkit.getPluginManager().getPlugin("ItemsAdder");
        if (itemsAdder != null && itemsAdder.isEnabled()) {
            try {
                Class<?> api = itemsAdder.getClass().getClassLoader().loadClass("dev.lone.itemsadder.api.CustomStack");
                Object customStack = api.getMethod("getInstance", String.class).invoke(null, customId);
                if (customStack != null && api.getMethod("getItemStack").invoke(customStack) instanceof ItemStack item) {
                    return item;
                }
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // The vanilla material keeps the scene playable if the optional API is unavailable.
            }
        }
        return new ItemStack(fallback);
    }

    private void registerGroup(String group, Entity entity) {
        if (group != null && !group.isEmpty()) {
            groups.computeIfAbsent(group, k -> new ArrayList<>()).add(entity);
        }
    }

    private void runCue(CueSpec cue, int duration) {
        for (PropSpec p : cue.props()) spawnProp(p);

        if (cue.clearGroup() != null) {
            clearGroup(cue.clearGroup());
        }

        if (cue.shatter() != null) {
            if (cue.shatter().clearGroup() != null) clearGroup(cue.shatter().clearGroup());
            stage.shatter(cue.shatter().material());
        }

        if (cue.updateItem() != null) {
            Entity e = namedEntities.get(cue.updateItem().target());
            if (e instanceof ItemDisplay item && item.isValid()) {
                item.setItemStack(new ItemStack(cue.updateItem().material()));
                item.setGlowing(cue.updateItem().glowing());
            }
        }

        for (String removeId : cue.removeIds()) {
            Entity e = namedEntities.remove(removeId);
            if (e != null) e.remove();
            List<Display> animList = animEntities.remove(removeId);
            if (animList != null) animList.forEach(Entity::remove);
        }

        for (TweenCue t : cue.tweens()) {
            Entity e = namedEntities.get(t.target());
            if ((e instanceof BlockDisplay || e instanceof ItemDisplay) && e instanceof Display display && display.isValid()) {
                display.setInterpolationDelay(0);
                display.setInterpolationDuration(Math.max(3, (int) Math.round(duration * t.durationFraction())));
                display.setTransformation(PiEntrances.pose(
                        (float) t.size().x(), (float) t.size().y(), (float) t.size().z(),
                        t.offset().x(), t.offset().y(), t.offset().z(), t.turn()));
            }
        }

        if (cue.teleportFighter() != null && stage.body != null && stage.body.isValid()) {
            Vec3 tf = cue.teleportFighter();
            stage.body.teleport(stage.at(tf.x(), tf.y(), tf.z()));
        }

        if (cue.swingFighter() && stage.body != null && stage.body.isValid()) {
            stage.body.swingMainHand();
        }

        for (LightningCue bolt : cue.lightning()) {
            lightning(bolt.x(), bolt.z());
        }

        for (ParticleCue pc : cue.particles()) {
            if ("ornaments".equalsIgnoreCase(pc.target())) {
                for (List<Display> list : animEntities.values()) {
                    for (int i = 0; i < list.size(); i += 3) {
                        if (list.get(i).isValid()) stage.burst(pc.particle(), list.get(i).getLocation(), pc.count());
                    }
                }
            } else if ("first_ornament".equalsIgnoreCase(pc.target())) {
                for (List<Display> list : animEntities.values()) {
                    if (!list.isEmpty() && list.getFirst().isValid()) {
                        stage.burst(pc.particle(), list.getFirst().getLocation(), pc.count());
                        break;
                    }
                }
            } else {
                Vec3 p = pc.pos();
                Location loc = pc.safePos() ? stage.startAt(p.x(), p.y(), p.z()).add(0, pc.yOffset(), 0)
                        : stage.at(p.x(), p.y(), p.z()).add(0, pc.yOffset(), 0);
                stage.burst(pc.particle(), loc, pc.count());
            }
        }

        for (ParticleRingCue pr : cue.particleRings()) {
            particleDial(pr.particle(), pr.y(), pr.radius(), pr.z(), pr.rotation(), pr.points());
        }

        for (SoundCue sc : cue.sounds()) {
            stage.sound(sc.sound(), sc.volume(), sc.pitch());
        }
    }

    private void clearGroup(String group) {
        if ("all".equalsIgnoreCase(group)) {
            stage.clearProps();
            groups.clear();
            namedEntities.clear();
            animEntities.clear();
            return;
        }
        List<Entity> list = groups.remove(group);
        if (list != null) {
            list.forEach(Entity::remove);
        }
    }

    private void spawnAnimation(AnimationSpec anim) {
        List<Display> spawned = new ArrayList<>();
        switch (anim.type()) {
            case "SPIN_ITEM" -> {
                ItemDisplay item = spawnItemDisplay(anim.materials().getFirst(), anim.itemsAdder(), anim.pos(), anim.scale(), false);
                namedEntities.put(anim.id(), item);
                spawned.add(item);
            }
            case "HELIX" -> {
                if (anim.headMaterial() != null) {
                    spawned.add(spawnOrnament(anim.headMaterial(), anim.headSize(), 0, 1.6, -0.75, 3));
                }
                for (int i = 1; i <= anim.count(); i++) {
                    Material mat = anim.materials().get((i - 1) % anim.materials().size());
                    float sz = anim.sizes().isEmpty() ? Math.max(0.08f, anim.size() - i * anim.sizeStep())
                            : anim.sizes().get((i - 1) % anim.sizes().size());
                    spawned.add(spawnOrnament(mat, sz, 0, 1.6, -0.75, 3));
                }
            }
            case "GEARS" -> {
                for (int i = 0; i < anim.count(); i++) {
                    Material mat = anim.materials().get(i % anim.materials().size());
                    float sz = anim.sizes().isEmpty() ? anim.size() : anim.sizes().get(i % anim.sizes().size());
                    spawned.add(spawnOrnament(mat, sz, 0, 1.6, -0.75, 3));
                }
                if (anim.pendulumMaterial() != null) {
                    spawned.add(spawnOrnament(anim.pendulumMaterial(), anim.pendulumSize(), 0, 1.6, -0.75, 3));
                }
            }
            case "IMPLODE" -> {
                if (anim.coreMaterial() != null) {
                    spawned.add(spawnOrnament(anim.coreMaterial(), anim.coreSize(), 0, 1.55, -0.65, 3));
                }
                for (int i = 0; i < anim.count(); i++) {
                    Material mat = anim.materials().get(i % anim.materials().size());
                    float sz = anim.sizes().isEmpty() ? anim.size() : anim.sizes().get(i % anim.sizes().size());
                    spawned.add(spawnOrnament(mat, sz, 0, 1.55, -0.65, 3));
                }
            }
            default -> {
                for (int i = 0; i < anim.count(); i++) {
                    Material mat = anim.materials().get(i % anim.materials().size());
                    float sz = anim.sizes().isEmpty()
                            ? Math.max(0.08f, anim.size() - (i % Math.max(1, anim.count() / 2)) * anim.sizeStep())
                            : anim.sizes().get(i % anim.sizes().size());
                    spawned.add(spawnOrnament(mat, sz, anim.pos().x(), anim.pos().y(), anim.pos().z(), 4));
                }
            }
        }
        animEntities.put(anim.id(), spawned);
    }

    private BlockDisplay spawnOrnament(Material mat, float size, double x, double y, double z, int teleportDuration) {
        BlockDisplay b = stage.block(mat, x, y, z, size, size, size);
        b.setTeleportDuration(teleportDuration);
        return b;
    }

    private void clearAnimation(AnimationSpec anim) {
        List<Display> list = animEntities.remove(anim.id());
        if (list == null) return;
        for (Display d : list) {
            if (d.isValid() && anim.clearParticle() != null) {
                stage.burst(anim.clearParticle(), d.getLocation(), anim.clearCount());
            }
            d.remove();
        }
    }

    private void animate(AnimationSpec anim, double beat) {
        List<Display> list = animEntities.get(anim.id());
        if (list == null || list.isEmpty()) return;

        switch (anim.type()) {
            case "ORBIT" -> animateOrbit(anim, list, beat);
            case "DUAL_ORBIT" -> animateDualOrbit(anim, list, beat);
            case "HELIX" -> animateHelix(anim, list, beat);
            case "WINGS" -> animateWings(anim, list, beat);
            case "GEARS" -> animateGears(anim, list, beat);
            case "IMPLODE" -> animateImplode(anim, list, beat);
            case "SPIN_ITEM" -> animateSpinItem(anim, list, beat);
            case "KEYFRAMES" -> animateKeyframes(anim, list, beat);
            default -> animateOrbit(anim, list, beat);
        }
    }

    private void animateOrbit(AnimationSpec anim, List<Display> list, double beat) {
        double r = anim.radius();
        if (anim.radiusExpandFrom() >= 0 && beat >= anim.radiusExpandFrom()) {
            r += (beat - anim.radiusExpandFrom()) * anim.radiusExpandRate();
        }
        double yBase = anim.y() + beat * anim.yStep();
        double zBase = anim.z();
        for (int i = 0; i < list.size(); i++) {
            Display d = list.get(i);
            if (!d.isValid()) continue;
            double angle = (i / (double) list.size()) * TURN + anim.speed() * beat * (anim.tilt() == 0 && anim.zScale() != 0 ? 1 : TURN);
            if (anim.zScale() != 0 && anim.tilt() == 0) {
                // Horizontal cloud/orbit ring (like Storm)
                double a = beat * anim.speed() + i * TURN / list.size();
                double yy = anim.y() + (anim.yMod() > 1 ? (i % anim.yMod()) * anim.yStep() : 0);
                Location loc = stage.at(r * Math.cos(a), yy, zBase + anim.zScale() * Math.sin(a));
                d.teleport(loc);
                emitTrail(anim, i, loc);
            } else {
                double a = (i / (double) list.size() + anim.speed() * beat) * TURN;
                double wave = Math.sin(a) * r;
                double rScaled = r + beat * anim.radiusRampSpeed();
                Location loc = stage.at(Math.cos(a) * rScaled, yBase + wave * (1 - anim.tilt() / 3.0), zBase + wave * anim.tilt());
                d.teleport(loc);
                emitTrail(anim, i, loc);
            }
        }
    }

    private void animateDualOrbit(AnimationSpec anim, List<Display> list, double beat) {
        double ramp = anim.radiusRampSpeed() > 0 ? (0.4 + 0.6 * Math.min(1, beat * anim.radiusRampSpeed())) : 1.0;
        int outerCount = anim.outerCount();
        int innerCount = Math.max(1, list.size() - outerCount);
        for (int i = 0; i < list.size(); i++) {
            Display d = list.get(i);
            if (!d.isValid()) continue;
            boolean outer = i < outerCount;
            double phase = i * TURN / (outer ? outerCount : innerCount) + beat * (outer ? anim.speed() : anim.innerSpeed());
            double radius = (outer ? anim.radius() : anim.innerRadius()) * ramp;
            double z = outer ? anim.z() : anim.innerZ();
            Location point = stage.at(Math.cos(phase) * radius, anim.y() + Math.sin(phase) * radius * 0.8, z);
            d.teleport(point);
            emitTrail(anim, i, point);
        }
    }

    private void animateHelix(AnimationSpec anim, List<Display> list, double beat) {
        double scatter = Math.max(0, beat - anim.scatterFrom()) * anim.scatterRate();
        int arms = Math.max(1, anim.arms());
        for (int i = 0; i < list.size(); i++) {
            Display d = list.get(i);
            if (!d.isValid()) continue;
            int arm = i % arms;
            int idx = arms > 1 ? i / arms : i;
            double angle = beat * anim.speed() + arm * Math.PI - idx * anim.phaseStep() + scatter * (i % 3 - 1) * 0.48;
            double radius = Math.max(0.4, anim.radius() - idx * anim.radiusStep() - beat * anim.radiusRampSpeed())
                    + scatter * (0.35 + (i % 4) * 0.18);
            double y = anim.y() + idx * anim.yStep() + Math.sin(angle * anim.yWaveFreq() + idx * 0.4) * anim.yWaveAmp()
                    + scatter * (i % 5 - 2) * 0.37;
            Location point = stage.at(Math.cos(angle) * radius, y, anim.z() + Math.sin(angle) * radius * anim.zScale());
            d.teleport(point);
            emitTrail(anim, i, point);
        }
    }

    private void animateWings(AnimationSpec anim, List<Display> list, double beat) {
        double spread = Math.clamp((beat - anim.spreadFrom()) * anim.spreadSpeed(), 0, 1);
        double burst = anim.burstFrom() >= 0 ? Math.max(0, beat - anim.burstFrom()) * anim.burstRate() : 0;
        int half = Math.max(1, list.size() / 2);
        for (int i = 0; i < list.size(); i++) {
            Display d = list.get(i);
            if (!d.isValid()) continue;
            int feather = i % half;
            double side = i < half ? -1 : 1;
            double x, y, z;
            if (anim.splitSubTier()) {
                int span = feather % 5;
                x = side * (anim.xBase() + span * anim.xStep()) * spread;
                double flap = Math.sin(beat * anim.flapSpeed()) * span * anim.flapAmp();
                y = anim.y() + span * anim.yStep() * spread + flap - (feather >= 5 ? 0.52 : 0);
                z = anim.z() - span * anim.zStep();
            } else {
                x = side * (anim.xBase() + feather * anim.xStep() + burst * 0.42) * spread;
                double flap = Math.sin(beat * anim.flapSpeed()) * anim.flapAmp() * (feather * 0.25);
                y = anim.y() + Math.sin(feather * 0.35) * 0.65 + feather * anim.yStep() + flap;
                z = anim.z() - feather * anim.zStep() + burst * 0.25;
            }
            Location loc = stage.at(x, y, z);
            d.teleport(loc);
            emitTrail(anim, i, loc);
        }
    }

    private void animateGears(AnimationSpec anim, List<Display> list, double beat) {
        double phase = beat <= anim.stopBeat()
                ? beat * anim.speed()
                : anim.stopBeat() * anim.speed() - Math.max(0, beat - anim.reverseBeat()) * anim.speed() * 2.0;
        double scatter = Math.max(0, beat - anim.scatterFrom()) * anim.scatterRate();
        int cogCount = anim.pendulumMaterial() != null ? list.size() - 1 : list.size();
        int perGear = Math.max(1, cogCount / 2);
        for (int i = 0; i < cogCount; i++) {
            Display d = list.get(i);
            if (!d.isValid()) continue;
            int gear = i / perGear;
            double sign = gear == 0 ? -1 : 1;
            double angle = i * TURN / perGear + sign * phase + scatter * (i % 3 - 1) * 0.34;
            double radius = anim.gearRadius() + scatter * (0.26 + (i % 4) * 0.12);
            Location cog = stage.at(sign * anim.gearOffsetX() + Math.cos(angle) * radius, anim.y() + Math.sin(angle) * radius, anim.z());
            d.teleport(cog);
            emitTrail(anim, i, cog);
        }
        if (anim.pendulumMaterial() != null && !list.isEmpty()) {
            Display pend = list.getLast();
            if (pend.isValid()) {
                double swing = Math.sin(phase * 1.5);
                pend.teleport(stage.at(swing * anim.pendulumXamp(), anim.pendulumY() + anim.pendulumYAmp() * Math.abs(swing), anim.pendulumZ()));
            }
        }
    }

    private void animateImplode(AnimationSpec anim, List<Display> list, double beat) {
        double pivot = Math.max(0.05, anim.pivotBeat());
        double collapse = beat < pivot
                ? 1.0 - (beat / pivot) * (1.0 - anim.minScale())
                : anim.minScale() + ((beat - pivot) / Math.max(0.05, 1.0 - pivot)) * anim.expandRate();
        int startIdx = anim.coreMaterial() != null ? 1 : 0;
        if (startIdx == 1 && list.getFirst().isValid()) {
            list.getFirst().teleport(stage.at(0, anim.y(), anim.z()));
        }
        int ringCount = Math.max(1, (list.size() - startIdx) / 2);
        for (int i = startIdx; i < list.size(); i++) {
            Display d = list.get(i);
            if (!d.isValid()) continue;
            boolean ringA = i % 2 == 0;
            double angle = i * TURN / ringCount + beat * (ringA ? anim.speedA() : anim.speedB());
            double radius = anim.radius() * collapse;
            double tilt = ringA ? anim.tiltA() : anim.tiltB();
            Location shard = stage.at(Math.cos(angle) * radius, anim.y() + Math.sin(angle) * radius * tilt, anim.z() + Math.sin(angle) * radius * anim.zScale());
            d.teleport(shard);
            emitTrail(anim, i, shard);
        }
    }

    private void animateSpinItem(AnimationSpec anim, List<Display> list, double beat) {
        Display d = list.getFirst();
        if (!(d instanceof ItemDisplay item) || !item.isValid()) return;
        double rise = Math.max(0, beat - anim.riseFrom()) * anim.riseSpeed();
        item.teleport(stage.at(anim.pos().x(), anim.pos().y() + rise, anim.pos().z() + 0.07));
        item.setInterpolationDelay(0);
        item.setTransformation(new Transformation(
                new Vector3f(),
                new AxisAngle4f((float) (beat * anim.speed()), 0, 1, 0),
                new Vector3f(anim.scale(), anim.scale(), anim.scale()),
                new AxisAngle4f(anim.itemTilt(), 0, 0, 1)));
    }

    private void animateKeyframes(AnimationSpec anim, List<Display> list, double beat) {
        double endBeat = anim.clearBeat() > anim.spawnBeat() ? anim.clearBeat() : 1.0;
        double t = Math.clamp((beat - anim.spawnBeat()) / Math.max(0.01, endBeat - anim.spawnBeat()), 0, 1);
        double x = lerp(anim.pos().x(), anim.endPos().x(), t);
        double y = lerp(anim.pos().y(), anim.endPos().y(), t);
        double z = lerp(anim.pos().z(), anim.endPos().z(), t);
        for (int i = 0; i < list.size(); i++) {
            Display d = list.get(i);
            if (!d.isValid()) continue;
            Location loc = stage.at(x, y, z);
            d.teleport(loc);
            emitTrail(anim, i, loc);
        }
    }

    private void emitTrail(AnimationSpec anim, int index, Location where) {
        if (anim.particle() != null && index % Math.max(1, anim.particleEvery()) == 0) {
            stage.point(anim.particle(), where);
        }
    }

    private void emit(EmitterSpec em, double beat) {
        switch (em.type()) {
            case "POINT" -> stage.point(em.particle(), stage.at(Math.sin(beat * em.speed()) * em.xAmp(), em.y(), em.z()));
            case "ORBIT" -> {
                double a = beat * em.speed();
                stage.point(em.particle(), stage.at(em.radius() * Math.cos(a), em.y(), em.z() + Math.sin(a) * em.xAmp()));
            }
            case "FLOOR_RING" -> {
                double r = em.radius() + (beat - em.fromBeat()) * em.radiusGrow();
                double y = em.y() + beat * em.yGrow();
                for (int i = 0; i < em.points(); i++) {
                    double a = TURN * i / em.points() + beat * em.speed();
                    stage.point(em.particle(), stage.at(r * Math.cos(a), y, em.z() + r * Math.sin(a)));
                }
            }
            default -> {
                double r = em.radius() + (beat - em.fromBeat()) * em.radiusGrow();
                double y = em.y() + (beat - em.fromBeat()) * em.yGrow();
                particleDial(em.particle(), y, r, em.z(), beat * em.speed(), em.points());
            }
        }
    }

    private void particleDial(Particle particle, double y, double radius, double z, double rotation, int points) {
        for (int i = 0; i < points; i++) {
            double angle = TURN * i / points + rotation;
            stage.point(particle, stage.at(Math.cos(angle) * radius, y + Math.sin(angle) * radius * 0.62, z));
        }
    }

    private void lightning(double x, double z) {
        Location top = stage.at(x + 0.45, 2.88, z);
        Location middle = stage.at(x - 0.28, 1.76, z);
        Location bottom = stage.at(x + 0.11, 0.21, z);
        line(Particle.ELECTRIC_SPARK, top, middle, 7);
        line(Particle.DUST, middle, bottom, 8);
        line(Particle.ELECTRIC_SPARK, middle, stage.at(x - 0.79, 0.94, z), 5);
    }

    private void line(Particle particle, Location start, Location end, int steps) {
        var distance = end.toVector().subtract(start.toVector());
        for (int i = 0; i <= steps; i++) stage.point(particle, start.clone().add(distance.clone().multiply((double) i / steps)));
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
}
