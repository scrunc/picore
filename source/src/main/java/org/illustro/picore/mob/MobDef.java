package org.illustro.picore.mob;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.EntityType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One mob definition (a top-level key of a mob YAML). Immutable once parsed.
 *
 * <pre>
 * bl_earth_spider:
 *   name: "&amp;6Earth Spider"
 *   type: SPIDER                  # hidden vanilla body (moves, pathfinds, takes hits)
 *   model: spider_den:bl_earth_spider
 *   health: 280
 *   damage: 0                     # plain melee hit (0 = the kit does all the damage)
 *   speed: 0.3
 *   follow-range: 32
 *   knockback-resistance: 1
 *   scale: auto                   # body scale: auto = sized to the model's hitbox bone
 *   head: {max-yaw: 25, max-pitch: 40}
 *   kit: earth_spider             # PiSkills kit
 *   brain: {every: 20, skills: [fangs_attack, web_attack]}
 *   ai: {wander: true, aggro: 24, melee-every: 20, line-of-sight: false}
 *   animations: {idle: idle, walk: walk, spawn: spawn, death: death, variants: [s1, s2]}
 *   sounds: {hurt: {vanilla: entity.spider.hurt}, death: [{vanilla: entity.spider.death, pitch: 0.6, delay: 8}],
 *            ambient: {vanilla: entity.spider.ambient, every: 80}, step: {vanilla: entity.spider.step, every: 15}}
 *   on-spawn: spawn               # kit skill run once on spawn (no cooldown / gates)
 *   on-death: death
 *   bossbar: {title: "&amp;6Earth Spider", color: RED, style: PROGRESS, range: 50, glyph: "", font: "spider_den:hud"}
 * </pre>
 */
public final class MobDef {

    public record Sound(String key, String vanilla, float volume, float pitch, int delay, int every) { }

    /** order: random (try all, shuffled, until one casts) | list (in order) | one (one random pick per think - MythicMobs randomskill). */
    public record Brain(int every, List<String> skills, boolean randomOrder, boolean single) { }

    public record Ai(boolean wander, double aggro, int meleeEvery, boolean lineOfSight, double meleeReach) { }

    public record Anims(String idle, String walk, String spawn, String death, List<String> variants, int deathTicks,
                        double lerp) { }

    public record Bar(String title, String color, String style, double range, String glyph, String font) { }

    public final String id;          // ns:id
    public final String namespace;
    public final String localId;
    public final String name;
    public final EntityType type;
    public final String model;
    public final double health, damage, speed, followRange, knockbackResistance;
    public final double scale;       // < 0 = auto from the model hitbox
    public final double modelScale;
    public final float maxHeadYaw, maxHeadPitch;
    public final String kit;
    public final Brain brain;
    public final Ai ai;
    public final Anims anims;
    public final Sound hurt, ambient, step;
    public final List<Sound> death;
    public final String onSpawn, onDeath;
    public final Bar bossbar;
    public final boolean collidable, gravity, invulnerable;
    public final int brightness;     // -1 = world light
    public final String soundNs;     // namespace for custom sound keys

    private MobDef(String namespace, String localId, ConfigurationSection s) {
        this.namespace = namespace;
        this.localId = localId;
        this.id = namespace + ":" + localId;
        this.name = s.getString("name", localId);
        EntityType t;
        try { t = EntityType.valueOf(s.getString("type", "ZOMBIE").toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException e) { t = EntityType.ZOMBIE; }
        this.type = t;
        String m = s.getString("model", localId);
        this.model = m.indexOf(':') >= 0 ? m : namespace + ":" + m;
        this.health = s.getDouble("health", 20);
        this.damage = s.getDouble("damage", 0);
        this.speed = s.getDouble("speed", 0.25);
        this.followRange = s.getDouble("follow-range", 32);
        this.knockbackResistance = s.getDouble("knockback-resistance", 0);
        Object sc = s.get("scale");
        this.scale = sc == null || "auto".equalsIgnoreCase(String.valueOf(sc)) ? -1 : s.getDouble("scale", 1);
        this.modelScale = s.getDouble("model-scale", 1);
        ConfigurationSection h = s.getConfigurationSection("head");
        this.maxHeadYaw = h == null ? 45f : (float) h.getDouble("max-yaw", 45);
        this.maxHeadPitch = h == null ? 30f : (float) h.getDouble("max-pitch", 30);
        this.kit = s.getString("kit", null);
        ConfigurationSection b = s.getConfigurationSection("brain");
        String order = b == null ? "random" : b.getString("order", "random").toLowerCase(Locale.ROOT);
        this.brain = b == null ? null : new Brain(Math.max(1, b.getInt("every", 20)), b.getStringList("skills"),
                !order.equals("list"), order.equals("one"));
        ConfigurationSection a = s.getConfigurationSection("ai");
        this.ai = a == null ? new Ai(true, followRange, 20, false, 2.2)
                : new Ai(a.getBoolean("wander", true), a.getDouble("aggro", followRange), Math.max(1, a.getInt("melee-every", 20)),
                a.getBoolean("line-of-sight", false), a.getDouble("melee-reach", 2.2));
        ConfigurationSection an = s.getConfigurationSection("animations");
        this.anims = an == null ? new Anims("idle", "walk", "spawn", "death", List.of(), 60, 0.2)
                : new Anims(an.getString("idle", "idle"), an.getString("walk", "walk"), an.getString("spawn", "spawn"),
                an.getString("death", "death"), an.getStringList("variants"), an.getInt("death-ticks", 0),
                an.getDouble("lerp", 0.2));
        ConfigurationSection snd = s.getConfigurationSection("sounds");
        this.soundNs = s.getString("sound-namespace", namespace);
        this.hurt = snd == null ? null : sound(snd.get("hurt"));
        this.ambient = snd == null ? null : sound(snd.get("ambient"));
        this.step = snd == null ? null : sound(snd.get("step"));
        this.death = snd == null ? List.of() : sounds(snd.get("death"));
        this.onSpawn = s.getString("on-spawn", null);
        this.onDeath = s.getString("on-death", null);
        ConfigurationSection bb = s.getConfigurationSection("bossbar");
        this.bossbar = bb == null ? null : new Bar(bb.getString("title", name), bb.getString("color", "RED"),
                bb.getString("style", "PROGRESS"), bb.getDouble("range", 48), bb.getString("glyph", null), bb.getString("font", null));
        this.collidable = s.getBoolean("collidable", true);
        this.gravity = s.getBoolean("gravity", true);
        this.invulnerable = s.getBoolean("invulnerable", false);
        this.brightness = s.getInt("brightness", -1);
    }

    static MobDef parse(String namespace, String localId, ConfigurationSection s) {
        return new MobDef(namespace, localId, s);
    }

    private static List<Sound> sounds(Object o) {
        if (o == null) return List.of();
        List<Sound> out = new ArrayList<>();
        if (o instanceof List<?> l) { for (Object e : l) { Sound x = sound(e); if (x != null) out.add(x); } }
        else { Sound x = sound(o); if (x != null) out.add(x); }
        return Collections.unmodifiableList(out);
    }

    private static Sound sound(Object o) {
        if (o == null) return null;
        if (o instanceof ConfigurationSection cs) o = cs.getValues(false);
        if (!(o instanceof Map<?, ?> m)) return new Sound(null, String.valueOf(o), 1f, 1f, 0, 0);
        return new Sound(m.get("key") == null ? null : String.valueOf(m.get("key")),
                m.get("vanilla") == null ? null : String.valueOf(m.get("vanilla")),
                f(m.get("volume"), 1f), f(m.get("pitch"), 1f), (int) f(m.get("delay"), 0), (int) f(m.get("every"), 0));
    }

    private static float f(Object o, float def) {
        if (o instanceof Number n) return n.floatValue();
        if (o == null) return def;
        try { return Float.parseFloat(String.valueOf(o)); } catch (NumberFormatException e) { return def; }
    }
}
