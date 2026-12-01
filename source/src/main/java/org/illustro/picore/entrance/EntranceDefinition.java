package org.illustro.picore.entrance;

import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Pose;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Immutable YAML-driven entrance choreography definition parsed from {@code plugins/PiCore/entrances/*.yml}.
 */
final class EntranceDefinition {

    record Vec3(double x, double y, double z) {
        static final Vec3 ZERO = new Vec3(0, 0, 0);

        static Vec3 from(Object raw, Vec3 fallback) {
            if (raw instanceof List<?> list && list.size() >= 3) {
                return new Vec3(num(list.get(0), fallback.x), num(list.get(1), fallback.y), num(list.get(2), fallback.z));
            }
            return fallback;
        }
    }

    record SoundCue(Sound sound, float volume, float pitch) { }

    record ParticleCue(Particle particle, Vec3 pos, int count, boolean safePos, String target, double yOffset) { }

    record ParticleRingCue(Particle particle, double y, double radius, double z, int points, double rotation) { }

    record LightningCue(double x, double z) { }

    record ShatterCue(Material material, String clearGroup) { }

    record TweenCue(String target, Vec3 size, Vec3 offset, float turn, double durationFraction) { }

    record UpdateItemCue(String target, Material material, boolean glowing) { }

    record PropSpec(
            String id,
            String group,
            double beat,
            String type,          // BLOCK, TEXT, ITEM, RING
            Material material,
            String itemsAdder,
            String text,
            Vec3 pos,
            Vec3 size,
            boolean glowing,
            int ringCount,
            double ringRadius
    ) { }

    record MoveSpec(double fromBeat, double toBeat, double arcY, boolean safe) { }

    record EchoSpec(
            double spawnBeat,
            Pose initialPose,
            double standBeat,
            double swingBeat,
            double collapseFromBeat,
            double collapseToBeat,
            double collapseScale,
            double clearBeat,
            Particle clearParticle,
            int clearCount,
            Particle emitterParticle,
            double emitterYOffset,
            List<Vec3> positions
    ) { }

    record FighterSpec(
            double spawnBeat,
            Vec3 start,
            boolean safeStart,
            Pose initialPose,
            double standBeat,
            boolean swingOnStand,
            boolean swingAtMid,
            MoveSpec move,
            EchoSpec echoes
    ) { }

    record CueSpec(
            double beat,
            List<SoundCue> sounds,
            List<ParticleCue> particles,
            List<ParticleRingCue> particleRings,
            List<LightningCue> lightning,
            ShatterCue shatter,
            String clearGroup,
            List<TweenCue> tweens,
            List<PropSpec> props,
            UpdateItemCue updateItem,
            List<String> removeIds,
            boolean swingFighter,
            Vec3 teleportFighter,
            boolean finishBurst
    ) { }

    record EmitterSpec(
            String type,         // RING, POINT, ORBIT
            double fromBeat,
            double toBeat,
            int interval,
            Particle particle,
            double y,
            double yGrow,
            double radius,
            double radiusGrow,
            double z,
            int points,
            double speed,
            double xAmp
    ) { }

    record AnimationSpec(
            String id,
            String type,         // ORBIT, DUAL_ORBIT, HELIX, WINGS, GEARS, IMPLODE, SPIN_ITEM, KEYFRAMES
            double spawnBeat,
            double clearBeat,
            List<Material> materials,
            String itemsAdder,
            List<Float> sizes,
            int count,
            float size,
            float sizeStep,
            // Orbit / Dial / Dual-orbit
            double y,
            double yStep,
            int yMod,
            double z,
            double zStep,
            double radius,
            double radiusExpandFrom,
            double radiusExpandRate,
            double radiusRampSpeed,
            double speed,
            double innerSpeed,
            double innerRadius,
            double innerZ,
            int outerCount,
            double tilt,
            // Helix
            Material headMaterial,
            float headSize,
            int arms,
            double radiusStep,
            double yWaveAmp,
            double yWaveFreq,
            double zScale,
            double phaseStep,
            double scatterFrom,
            double scatterRate,
            // Wings
            double spreadFrom,
            double spreadSpeed,
            boolean splitSubTier,
            double xBase,
            double xStep,
            double flapSpeed,
            double flapAmp,
            double burstFrom,
            double burstRate,
            // Gears
            double gearOffsetX,
            double gearRadius,
            double reverseBeat,
            double stopBeat,
            Material pendulumMaterial,
            float pendulumSize,
            double pendulumY,
            double pendulumYAmp,
            double pendulumXamp,
            double pendulumZ,
            // Implode
            Material coreMaterial,
            float coreSize,
            double pivotBeat,
            double minScale,
            double expandRate,
            double tiltA,
            double tiltB,
            double speedA,
            double speedB,
            // Spin item
            Vec3 pos,
            float scale,
            double riseFrom,
            double riseSpeed,
            float itemTilt,
            // Keyframes
            Vec3 endPos,
            // Particle trails & clear
            Particle particle,
            int particleEvery,
            Particle clearParticle,
            int clearCount
    ) { }

    final String id;
    final int order;
    final String title;
    final Material icon;
    final String description;
    final Color color;
    final int closeUpTicks;
    final boolean legendary;
    final boolean travelCosmetic;
    final boolean awardLabel;
    final int tickInterval;
    final boolean classicMode;
    final FighterSpec fighter;
    final List<PropSpec> props;
    final List<AnimationSpec> animations;
    final List<CueSpec> cues;
    final List<EmitterSpec> emitters;

    EntranceDefinition(
            String id, int order, String title, Material icon, String description, Color color,
            int closeUpTicks, boolean legendary, boolean travelCosmetic, boolean awardLabel,
            int tickInterval, boolean classicMode, FighterSpec fighter,
            List<PropSpec> props, List<AnimationSpec> animations, List<CueSpec> cues, List<EmitterSpec> emitters
    ) {
        this.id = id;
        this.order = order;
        this.title = title;
        this.icon = icon;
        this.description = description;
        this.color = color;
        this.closeUpTicks = closeUpTicks;
        this.legendary = legendary;
        this.travelCosmetic = travelCosmetic;
        this.awardLabel = awardLabel;
        this.tickInterval = Math.max(1, tickInterval);
        this.classicMode = classicMode;
        this.fighter = fighter;
        this.props = List.copyOf(props);
        this.animations = List.copyOf(animations);
        this.cues = List.copyOf(cues);
        this.emitters = List.copyOf(emitters);
    }

    int duration() { return Math.max(28, closeUpTicks); }

    static EntranceDefinition from(String fileId, YamlConfiguration cfg, Logger log) {
        String id = cfg.getString("id", fileId).trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty()) return null;

        int order = cfg.getInt("order", 999);
        String title = cfg.getString("title", id);
        Material icon = parseMaterial(cfg.getString("icon"), Material.NETHER_STAR, log, id);
        String description = cfg.getString("description", "");
        Color color = parseColor(cfg.get("color"));
        int closeUpTicks = Math.max(0, cfg.getInt("close-up-ticks", 0));
        boolean legendary = cfg.getBoolean("legendary", false);
        boolean travelCosmetic = cfg.getBoolean("travel-cosmetic", true);
        boolean awardLabel = cfg.getBoolean("award-label", false);
        int tickInterval = cfg.getInt("tick-interval", legendary ? 3 : (closeUpTicks > 0 ? 4 : 1));
        boolean classicMode = cfg.getBoolean("classic-mode", false);

        FighterSpec fighter = parseFighter(cfg.getConfigurationSection("fighter"));
        List<PropSpec> props = parseProps(cfg.getMapList("props"), log, id);
        List<AnimationSpec> animations = parseAnimations(cfg.getMapList("animations"), log, id);
        List<CueSpec> cues = parseCues(cfg.getMapList("cues"), log, id);
        List<EmitterSpec> emitters = parseEmitters(cfg.getMapList("emitters"), log, id);

        return new EntranceDefinition(id, order, title, icon, description, color, closeUpTicks, legendary,
                travelCosmetic, awardLabel, tickInterval, classicMode, fighter, props, animations, cues, emitters);
    }

    private static FighterSpec parseFighter(ConfigurationSection sec) {
        if (sec == null) {
            return new FighterSpec(0.25, new Vec3(0, 0, -0.85), true, Pose.STANDING, -1, true, false,
                    new MoveSpec(0.25, 0.75, 0, true), null);
        }
        double spawnBeat = sec.getDouble("spawn-beat", 0.25);
        Vec3 start = Vec3.from(sec.get("start"), new Vec3(0, 0, -0.85));
        boolean safeStart = sec.getBoolean("safe", true);
        Pose initialPose = parsePose(sec.getString("initial-pose"), Pose.STANDING);
        double standBeat = sec.getDouble("stand-beat", -1);
        boolean swingOnStand = sec.getBoolean("swing-on-stand", true);
        boolean swingAtMid = sec.getBoolean("swing-at-mid", false);

        MoveSpec move = null;
        ConfigurationSection moveSec = sec.getConfigurationSection("move");
        if (moveSec != null) {
            move = new MoveSpec(
                    moveSec.getDouble("from-beat", spawnBeat),
                    moveSec.getDouble("to-beat", 0.67),
                    moveSec.getDouble("arc-y", 0),
                    moveSec.getBoolean("safe", safeStart)
            );
        }

        EchoSpec echoes = null;
        ConfigurationSection echoSec = sec.getConfigurationSection("echoes");
        if (echoSec != null) {
            List<Vec3> positions = new ArrayList<>();
            for (Object item : echoSec.getList("positions", List.of())) {
                positions.add(Vec3.from(item, Vec3.ZERO));
            }
            echoes = new EchoSpec(
                    echoSec.getDouble("spawn-beat", 0.0),
                    parsePose(echoSec.getString("pose"), Pose.STANDING),
                    echoSec.getDouble("stand-beat", -1),
                    echoSec.getDouble("swing-beat", -1),
                    echoSec.getDouble("collapse-from-beat", -1),
                    echoSec.getDouble("collapse-to-beat", 0.81),
                    echoSec.getDouble("collapse-scale", 0.25),
                    echoSec.getDouble("clear-beat", -1),
                    parseParticle(echoSec.getString("clear-particle"), null),
                    echoSec.getInt("clear-count", 24),
                    parseParticle(echoSec.getString("emitter-particle"), null),
                    echoSec.getDouble("emitter-y-offset", 1.55),
                    positions
            );
        }

        return new FighterSpec(spawnBeat, start, safeStart, initialPose, standBeat, swingOnStand, swingAtMid, move, echoes);
    }

    private static List<PropSpec> parseProps(List<Map<?, ?>> rawList, Logger log, String styleId) {
        List<PropSpec> out = new ArrayList<>();
        for (Map<?, ?> m : rawList) {
            out.add(parseProp(m, log, styleId));
        }
        return out;
    }

    private static PropSpec parseProp(Map<?, ?> m, Logger log, String styleId) {
        String type = str(m.get("type"), "BLOCK").toUpperCase(Locale.ROOT);
        Material mat = m.containsKey("material")
                ? parseMaterial(str(m.get("material"), "STONE"), Material.STONE, log, styleId)
                : Material.STONE;
        return new PropSpec(
                str(m.get("id"), null),
                str(m.get("group"), null),
                num(m.get("beat"), 0.0),
                type,
                mat,
                str(m.get("itemsadder"), null),
                str(m.get("text"), ""),
                Vec3.from(m.get("pos"), Vec3.ZERO),
                Vec3.from(m.get("size"), new Vec3(0.2, 0.2, 0.2)),
                bool(m.get("glowing"), false),
                intVal(m.get("count"), 10),
                num(m.get("radius"), 1.0)
        );
    }

    private static List<AnimationSpec> parseAnimations(List<Map<?, ?>> rawList, Logger log, String styleId) {
        List<AnimationSpec> out = new ArrayList<>();
        for (Map<?, ?> m : rawList) {
            String id = str(m.get("id"), "anim_" + out.size());
            String type = str(m.get("type"), "ORBIT").toUpperCase(Locale.ROOT);
            List<Material> materials = new ArrayList<>();
            if (m.get("materials") instanceof List<?> ml) {
                for (Object o : ml) materials.add(parseMaterial(str(o, "STONE"), Material.STONE, log, styleId));
            } else if (m.containsKey("material")) {
                materials.add(parseMaterial(str(m.get("material"), "STONE"), Material.STONE, log, styleId));
            }
            if (materials.isEmpty()) materials.add(Material.GOLD_BLOCK);

            List<Float> sizes = new ArrayList<>();
            if (m.get("sizes") instanceof List<?> sl) {
                for (Object o : sl) sizes.add((float) num(o, 0.2));
            }

            Material headMat = m.containsKey("head-material")
                    ? parseMaterial(str(m.get("head-material"), "SEA_LANTERN"), Material.SEA_LANTERN, log, styleId)
                    : null;
            Material pendMat = m.containsKey("pendulum-material")
                    ? parseMaterial(str(m.get("pendulum-material"), "GOLD_BLOCK"), Material.GOLD_BLOCK, log, styleId)
                    : null;
            Material coreMat = m.containsKey("core-material")
                    ? parseMaterial(str(m.get("core-material"), "MAGMA_BLOCK"), Material.MAGMA_BLOCK, log, styleId)
                    : null;

            out.add(new AnimationSpec(
                    id, type,
                    num(m.get("spawn-beat"), 0.0),
                    num(m.get("clear-beat"), -1),
                    materials, str(m.get("itemsadder"), null), sizes,
                    intVal(m.get("count"), 12),
                    (float) num(m.get("size"), 0.20),
                    (float) num(m.get("size-step"), 0.0),
                    num(m.get("y"), 1.5),
                    num(m.get("y-step"), 0.0),
                    intVal(m.get("y-mod"), 1),
                    num(m.get("z"), -0.7),
                    num(m.get("z-step"), 0.0),
                    num(m.get("radius"), 1.2),
                    num(m.get("radius-expand-from"), -1),
                    num(m.get("radius-expand-rate"), 0.0),
                    num(m.get("radius-ramp-speed"), 0.0),
                    num(m.get("speed"), 2.0),
                    num(m.get("inner-speed"), -11.0),
                    num(m.get("inner-radius"), 0.89),
                    num(m.get("inner-z"), -0.83),
                    intVal(m.get("outer-count"), 12),
                    num(m.get("tilt"), 0.0),
                    headMat,
                    (float) num(m.get("head-size"), 0.45),
                    intVal(m.get("arms"), 1),
                    num(m.get("radius-step"), 0.023),
                    num(m.get("y-wave-amp"), 0.80),
                    num(m.get("y-wave-freq"), 1.44),
                    num(m.get("z-scale"), ("HELIX".equals(type) || "IMPLODE".equals(type)) ? 0.66 : 0.0),
                    num(m.get("phase-step"), 0.22),
                    num(m.get("scatter-from"), 0.80),
                    num(m.get("scatter-rate"), 5.0),
                    num(m.get("spread-from"), 0.16),
                    num(m.get("spread-speed"), 5.5),
                    bool(m.get("split-sub-tier"), false),
                    num(m.get("x-base"), 0.22),
                    num(m.get("x-step"), 0.40),
                    num(m.get("flap-speed"), 28.0),
                    num(m.get("flap-amp"), 0.055),
                    num(m.get("burst-from"), -1),
                    num(m.get("burst-rate"), 0.0),
                    num(m.get("gear-offset-x"), 1.02),
                    num(m.get("gear-radius"), 0.81),
                    num(m.get("reverse-beat"), 0.76),
                    num(m.get("stop-beat"), 0.62),
                    pendMat,
                    (float) num(m.get("pendulum-size"), 0.30),
                    num(m.get("pendulum-y"), 0.78),
                    num(m.get("pendulum-y-amp"), 0.30),
                    num(m.get("pendulum-x-amp"), 0.58),
                    num(m.get("pendulum-z"), -0.91),
                    coreMat,
                    (float) num(m.get("core-size"), 0.42),
                    num(m.get("pivot-beat"), 0.62),
                    num(m.get("min-scale"), 0.32),
                    num(m.get("expand-rate"), 2.4),
                    num(m.get("tilt-a"), 0.55),
                    num(m.get("tilt-b"), -0.55),
                    num(m.get("speed-a"), 13.0),
                    num(m.get("speed-b"), -10.0),
                    Vec3.from(m.get("pos"), new Vec3(0, 1.02, 0.03)),
                    (float) num(m.get("scale"), 1.40),
                    num(m.get("rise-from"), 0.46),
                    num(m.get("rise-speed"), 1.9),
                    (float) num(m.get("item-tilt"), 0.55),
                    Vec3.from(m.get("end-pos"), new Vec3(0, 1.5, 0)),
                    parseParticle(str(m.get("particle"), null), null),
                    intVal(m.get("particle-every"), 3),
                    parseParticle(str(m.get("clear-particle"), null), null),
                    intVal(m.get("clear-count"), 4)
            ));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<CueSpec> parseCues(List<Map<?, ?>> rawList, Logger log, String styleId) {
        List<CueSpec> out = new ArrayList<>();
        for (Map<?, ?> m : rawList) {
            double beat = num(m.get("beat"), 0.0);
            List<SoundCue> sounds = new ArrayList<>();
            if (m.get("sounds") instanceof List<?> sl) {
                for (Object o : sl) if (o instanceof Map<?, ?> sm) sounds.add(parseSound(sm, log, styleId));
            } else if (m.containsKey("sound")) {
                sounds.add(parseSound(m, log, styleId));
            }

            List<ParticleCue> particles = new ArrayList<>();
            if (m.get("particles") instanceof List<?> pl) {
                for (Object o : pl) if (o instanceof Map<?, ?> pm) particles.add(parseParticleCue(pm));
            } else if (m.containsKey("particle")) {
                particles.add(parseParticleCue(m));
            }

            List<ParticleRingCue> particleRings = new ArrayList<>();
            if (m.get("particle-rings") instanceof List<?> prl) {
                for (Object o : prl) {
                    if (o instanceof Map<?, ?> prm) {
                        particleRings.add(new ParticleRingCue(
                                parseParticle(str(prm.get("particle"), "DUST"), Particle.DUST),
                                num(prm.get("y"), 1.29),
                                num(prm.get("radius"), 1.85),
                                num(prm.get("z"), -0.29),
                                intVal(prm.get("points"), 20),
                                num(prm.get("rotation"), 0.0)
                        ));
                    }
                }
            }

            List<LightningCue> lightning = new ArrayList<>();
            if (m.get("lightning") instanceof List<?> ll) {
                for (Object o : ll) {
                    if (o instanceof List<?> pair && pair.size() >= 2) {
                        lightning.add(new LightningCue(num(pair.get(0), 0), num(pair.get(1), 0)));
                    }
                }
            }

            ShatterCue shatter = null;
            if (m.get("shatter") instanceof Map<?, ?> sm) {
                shatter = new ShatterCue(
                        parseMaterial(str(sm.get("material"), "STONE"), Material.STONE, log, styleId),
                        str(sm.get("clear-group"), null)
                );
            }

            List<TweenCue> tweens = new ArrayList<>();
            if (m.get("tweens") instanceof List<?> tl) {
                for (Object o : tl) {
                    if (o instanceof Map<?, ?> tm) {
                        tweens.add(new TweenCue(
                                str(tm.get("target"), ""),
                                Vec3.from(tm.get("size"), new Vec3(1, 1, 1)),
                                Vec3.from(tm.get("offset"), Vec3.ZERO),
                                (float) num(tm.get("turn"), 0.0),
                                num(tm.get("duration-fraction"), 0.333)
                        ));
                    }
                }
            }

            List<PropSpec> props = new ArrayList<>();
            if (m.get("props") instanceof List<?> ppl) {
                for (Object o : ppl) if (o instanceof Map<?, ?> pm) props.add(parseProp(pm, log, styleId));
            }

            UpdateItemCue updateItem = null;
            if (m.get("update-item") instanceof Map<?, ?> uim) {
                updateItem = new UpdateItemCue(
                        str(uim.get("target"), ""),
                        parseMaterial(str(uim.get("material"), "NETHERITE_SWORD"), Material.NETHERITE_SWORD, log, styleId),
                        bool(uim.get("glowing"), true)
                );
            }

            List<String> removeIds = new ArrayList<>();
            if (m.get("remove") instanceof List<?> rl) {
                for (Object o : rl) removeIds.add(String.valueOf(o));
            }

            Vec3 teleportFighter = m.containsKey("teleport-fighter") ? Vec3.from(m.get("teleport-fighter"), Vec3.ZERO) : null;

            out.add(new CueSpec(
                    beat, sounds, particles, particleRings, lightning, shatter,
                    str(m.get("clear-group"), null), tweens, props, updateItem, removeIds,
                    bool(m.get("swing-fighter"), false), teleportFighter, bool(m.get("finish-burst"), false)
            ));
        }
        return out;
    }

    private static List<EmitterSpec> parseEmitters(List<Map<?, ?>> rawList, Logger log, String styleId) {
        List<EmitterSpec> out = new ArrayList<>();
        for (Map<?, ?> m : rawList) {
            out.add(new EmitterSpec(
                    str(m.get("type"), "RING").toUpperCase(Locale.ROOT),
                    num(m.get("from-beat"), 0.0),
                    num(m.get("to-beat"), 1.0),
                    Math.max(1, intVal(m.get("interval"), 3)),
                    parseParticle(str(m.get("particle"), "DUST"), Particle.DUST),
                    num(m.get("y"), 1.0),
                    num(m.get("y-grow"), 0.0),
                    num(m.get("radius"), 1.0),
                    num(m.get("radius-grow"), 0.0),
                    num(m.get("z"), 0.0),
                    Math.max(1, intVal(m.get("points"), 12)),
                    num(m.get("speed"), 6.0),
                    num(m.get("x-amp"), 1.0)
            ));
        }
        return out;
    }

    private static SoundCue parseSound(Map<?, ?> m, Logger log, String styleId) {
        Sound sound = parseSoundName(str(m.get("sound"), "BLOCK_NOTE_BLOCK_PLING"), log, styleId);
        return new SoundCue(sound, (float) num(m.get("volume"), 0.78), (float) num(m.get("pitch"), 1.12));
    }

    private static ParticleCue parseParticleCue(Map<?, ?> m) {
        return new ParticleCue(
                parseParticle(str(m.get("particle"), "DUST"), Particle.DUST),
                Vec3.from(m.get("pos"), Vec3.ZERO),
                intVal(m.get("count"), 24),
                bool(m.get("safe-pos"), false),
                str(m.get("target"), null),
                num(m.get("y-offset"), 0.0)
        );
    }

    static Material parseMaterial(String name, Material fallback, Logger log, String styleId) {
        if (name == null || name.isBlank()) return fallback;
        Material mat = Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
        if (mat == null) {
            if (log != null) log.warning("[PiEntrances] Unknown material '" + name + "' in " + styleId + ", using " + fallback);
            return fallback;
        }
        return mat;
    }

    static Particle parseParticle(String name, Particle fallback) {
        if (name == null || name.isBlank()) return fallback;
        try { return Particle.valueOf(name.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { return fallback; }
    }

    static Sound parseSoundName(String name, Logger log, String styleId) {
        if (name != null && !name.isBlank()) {
            try { return Sound.valueOf(name.trim().toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException ignored) { }
        }
        if (log != null) log.warning("[PiEntrances] Unknown sound '" + name + "' in " + styleId);
        return Sound.BLOCK_NOTE_BLOCK_PLING;
    }

    static Pose parsePose(String name, Pose fallback) {
        if (name == null || name.isBlank()) return fallback;
        try { return Pose.valueOf(name.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { return fallback; }
    }

    static Color parseColor(Object raw) {
        if (raw instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.startsWith("#") && trimmed.length() == 7) {
                try {
                    return Color.fromRGB(
                            Integer.parseInt(trimmed.substring(1, 3), 16),
                            Integer.parseInt(trimmed.substring(3, 5), 16),
                            Integer.parseInt(trimmed.substring(5, 7), 16));
                } catch (NumberFormatException ignored) { }
            }
            String[] parts = trimmed.split("[,\\s]+");
            if (parts.length >= 3) {
                try {
                    return Color.fromRGB(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                } catch (NumberFormatException ignored) { }
            }
        } else if (raw instanceof List<?> list && list.size() >= 3) {
            return Color.fromRGB(intVal(list.get(0), 255), intVal(list.get(1), 255), intVal(list.get(2), 255));
        }
        return Color.WHITE;
    }

    private static String str(Object o, String def) { return o == null ? def : String.valueOf(o); }
    private static double num(Object o, double def) { return o instanceof Number n ? n.doubleValue() : def; }
    private static int intVal(Object o, int def) { return o instanceof Number n ? n.intValue() : def; }
    private static boolean bool(Object o, boolean def) { return o instanceof Boolean b ? b : def; }
}
