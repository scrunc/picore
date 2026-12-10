package org.illustro.picore.skills;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A compiled kit (ADR 0121). Built from {@code kit.yml} + {@code skills.yml} (+ {@code hud.yml}) by
 * {@link Compiler}; immutable afterwards and shared by every session that leases it.
 */
public final class Kit {

    /** Inputs a kit can bind. Number keys go through the item in that hotbar slot. */
    public enum Input {
        LEFT, RIGHT, SHIFT_LEFT, SHIFT_RIGHT, SWAP, DROP;

        static Input parse(String s) {
            try { return valueOf(s.trim().toUpperCase(Locale.ROOT).replace('-', '_')); }
            catch (IllegalArgumentException e) { return null; }
        }
    }

    record ItemSpec(int slot, Material material, String model, String name, Template[] lore, Template[] plainLore,
                    int card, String footer, boolean unbreakable, int cast, String tag, Map<String, Integer> enchants) { }

    /** Inventory indexes for the non-hotbar item keys. */
    static final Map<String, Integer> SLOT_NAMES = Map.of("boots", 36, "leggings", 37, "chestplate", 38, "helmet", 39, "offhand", 40);

    record StatusSpec(String id, int every, Expr damage, String particle, String model, String state,
                      double offsetY, Step[] onTick) { }

    final String id;
    final File dir;
    final String display;
    final String modelPrefix;     // models are "<prefix>:<model>" in PiModels
    final String soundNs;         // custom sounds are "<ns>:<key>"
    final File modelsZip;         // optional compiled model zip this kit acquires itself; null = consumer provides
    final double nearRange;
    final int heldSlot;
    final boolean lockHotbar;
    final String idleFeed;
    final double[] varDefaults;
    final Skill[] skills;
    final ItemSpec[] items;
    final int[] bindings = new int[Input.values().length];
    final Map<String, StatusSpec> statuses;
    final double[] scaleAt, scaleMul;   // distance steps
    final double scaleElse;
    final SkillHud hud;
    final List<String> warnings;
    private final Map<String, Integer> varIndex;
    private final Map<String, Integer> skillIndex;
    private final Map<String, Integer> pointIndex;
    final int castVar;                  // built-in vars: "cast" (channel lock), "invuln" (no damage), "nofall"
    final int invulnVar, nofallVar;
    final double health;                // max health while using the kit; 0 = leave as is
    final int fxPalette;                // default palette for fx steps (fx-palette: fire|frost|...)
    final Step[] onHit;                 // after every hit the caster lands (target = victim, "hit" = amount)
    final int[] passiveSkill, passiveEvery;

    private Kit(Compiler c) {
        this.id = c.id;
        this.dir = c.dir;
        this.display = c.display;
        this.modelPrefix = c.modelPrefix;
        this.soundNs = c.soundNs;
        this.fxPalette = c.fxPalette;
        this.modelsZip = c.modelsZip;
        this.nearRange = c.nearRange;
        this.heldSlot = c.heldSlot;
        this.lockHotbar = c.lockHotbar;
        this.idleFeed = c.idleFeed;
        this.varIndex = Map.copyOf(c.varIndex);
        this.varDefaults = c.varDefaults;
        this.skillIndex = Map.copyOf(c.skillIndex);
        this.skills = c.skills;
        this.items = c.items.toArray(new ItemSpec[0]);
        System.arraycopy(c.bindings, 0, bindings, 0, bindings.length);
        this.statuses = Map.copyOf(c.statuses);
        this.scaleAt = c.scaleAt;
        this.scaleMul = c.scaleMul;
        this.scaleElse = c.scaleElse;
        this.pointIndex = Map.copyOf(c.pointIndex);
        this.castVar = c.varIndex.get("cast");
        this.invulnVar = c.varIndex.get("invuln");
        this.nofallVar = c.varIndex.get("nofall");
        this.health = c.health;
        this.onHit = c.onHit;
        this.passiveSkill = c.passiveSkill;
        this.passiveEvery = c.passiveEvery;
        this.hud = c.hud;
        this.warnings = List.copyOf(c.warnings);
    }

    public String id() { return id; }
    public String display() { return display; }
    public String modelPrefix() { return modelPrefix; }
    public SkillHud hud() { return hud; }
    public List<String> warnings() { return warnings; }
    public int heldSlot() { return heldSlot; }
    public Skill[] skills() { return skills.clone(); }

    int varIndex(String name) { Integer i = varIndex.get(name); return i == null ? -1 : i; }
    int skillIndex(String name) { Integer i = skillIndex.get(name); return i == null ? -1 : i; }
    int pointSlots() { return pointIndex.size(); }

    double scale(double dist) {
        for (int i = 0; i < scaleAt.length; i++) if (dist < scaleAt[i]) return scaleMul[i];
        return scaleElse;
    }

    /** The item spec in a hotbar slot, or null. */
    ItemSpec itemAt(int slot) {
        for (ItemSpec s : items) if (s.slot == slot) return s;
        return null;
    }

    static Kit load(String id, File dir) {
        return new Compiler(id, dir).compile();
    }

    // ------------------------------------------------------------------ compiler

    /** Turns the YAML into a {@link Kit}. Also the {@link Expr.Binder} for every expression in the kit. */
    public static final class Compiler implements Expr.Binder {
        final String id;
        final File dir;
        String display;
        String modelPrefix, soundNs, idleFeed;
        File modelsZip;
        double nearRange = 120;
        int heldSlot = 0;
        boolean lockHotbar = true;
        final Map<String, Integer> varIndex = new LinkedHashMap<>();
        double[] varDefaults;
        final Map<String, Integer> skillIndex = new LinkedHashMap<>();
        Skill[] skills;
        final List<ItemSpec> items = new ArrayList<>();
        final int[] bindings = new int[Input.values().length];
        final Map<String, StatusSpec> statuses = new HashMap<>();
        final Map<String, Integer> pointIndex = new HashMap<>();
        double[] scaleAt = new double[0], scaleMul = new double[0];
        double scaleElse = 1;
        SkillHud hud;
        double health;
        int fxPalette;
        Step[] onHit = Steps.NONE;
        int[] passiveSkill = new int[0], passiveEvery = new int[0];
        final List<String> warnings = new ArrayList<>();
        private String where = "kit.yml";

        Compiler(String id, File dir) {
            this.id = id;
            this.dir = dir;
            java.util.Arrays.fill(bindings, -1);
        }

        void warn(String msg) { warnings.add(where + ": " + msg); }

        int pointSlot(String name) { return pointIndex.computeIfAbsent(name, k -> pointIndex.size()); }

        Kit compile() {
            YamlConfiguration kit = YamlConfiguration.loadConfiguration(new File(dir, "kit.yml"));
            YamlConfiguration sk = YamlConfiguration.loadConfiguration(new File(dir, "skills.yml"));
            display = kit.getString("name", id);
            modelPrefix = kit.getString("models.prefix", id);
            soundNs = kit.getString("sounds.namespace", modelPrefix);
            String zip = kit.getString("models.zip");
            if (zip != null && !zip.isBlank()) modelsZip = new File(dir, zip);
            nearRange = kit.getDouble("near-range", 120);
            heldSlot = kit.getInt("held-slot", 0);
            lockHotbar = kit.getBoolean("lock-hotbar", true);
            idleFeed = kit.getString("idle-feed", "");
            String fxp = kit.getString("fx-palette");
            if (fxp != null) {
                fxPalette = org.illustro.picore.fx.WorldFx.palette(fxp);
                if (fxPalette < 0) { warn("unknown fx-palette '" + fxp + "'"); fxPalette = 0; }
            }

            // vars: declared + built-in "cast" (channel lock until tick)
            List<Double> defs = new ArrayList<>();
            for (String builtin : new String[]{"cast", "invuln", "nofall"}) {
                varIndex.put(builtin, defs.size());
                defs.add(0.0);
            }
            health = kit.getDouble("health", 0);
            ConfigurationSection vs = kit.getConfigurationSection("vars");
            if (vs != null) for (String k : vs.getKeys(false)) {
                if (varIndex.containsKey(k)) continue;
                varIndex.put(k, defs.size());
                defs.add(vs.getDouble(k));
            }
            varDefaults = new double[defs.size()];
            for (int i = 0; i < varDefaults.length; i++) varDefaults[i] = defs.get(i);

            // skill ids first, so expressions can refer to any skill
            List<String> ids = new ArrayList<>(sk.getKeys(false));
            for (int i = 0; i < ids.size(); i++) skillIndex.put(ids.get(i), i);

            // scaling
            List<?> steps = kit.getList("scaling.steps");
            if (steps != null) {
                scaleAt = new double[steps.size()];
                scaleMul = new double[steps.size()];
                for (int i = 0; i < steps.size(); i++) {
                    if (steps.get(i) instanceof List<?> pair && pair.size() >= 2) {
                        scaleAt[i] = num(pair.get(0));
                        scaleMul[i] = num(pair.get(1));
                    }
                }
            }
            scaleElse = kit.getDouble("scaling.else", 1);

            // statuses
            ConfigurationSection ss = kit.getConfigurationSection("statuses");
            if (ss != null) for (String k : ss.getKeys(false)) {
                ConfigurationSection s = ss.getConfigurationSection(k);
                if (s == null) continue;
                where = "kit.yml statuses." + k;
                statuses.put(k, new StatusSpec(k, Math.max(1, s.getInt("every", 20)),
                        Expr.of(s.get("damage"), this, Expr.ZERO), s.getString("particle"),
                        s.getString("vfx.model"), s.getString("vfx.state", "animation"), s.getDouble("vfx.offset-y", 0),
                        Steps.compile(s.getList("on-tick"), this)));
            }

            // skills
            skills = new Skill[ids.size()];
            for (int i = 0; i < ids.size(); i++) {
                String sid = ids.get(i);
                where = "skills.yml " + sid;
                ConfigurationSection s = sk.getConfigurationSection(sid);
                if (s == null) { skills[i] = new Skill(sid, i, sid, Expr.ZERO, null, false, null, new Step[0]); continue; }
                Expr req = s.contains("requires") ? Expr.of(s.get("requires"), this, null) : null;
                String feed = s.getString("feed", "&eCast: &f{$skill}");
                skills[i] = new Skill(sid, i, s.getString("name", sid), Expr.of(s.get("cooldown"), this, Expr.ZERO),
                        req, s.getBoolean("ignore-lock", false), feed.isEmpty() ? null : Template.compile(feed, this),
                        Steps.compile(s.getList("steps"), this));
            }

            // items + bindings
            where = "kit.yml items";
            ConfigurationSection is = kit.getConfigurationSection("items");
            if (is != null) for (String k : is.getKeys(false)) {
                ConfigurationSection s = is.getConfigurationSection(k);
                if (s == null) continue;
                int slot;
                Integer named = SLOT_NAMES.get(k.toLowerCase(Locale.ROOT));
                if (named != null) slot = named;
                else try { slot = Integer.parseInt(k); } catch (NumberFormatException e) { warn("item key '" + k + "' is not a slot (0-8, helmet, chestplate, leggings, boots, offhand)"); continue; }
                Map<String, Integer> ench = new LinkedHashMap<>();
                ConfigurationSection es = s.getConfigurationSection("enchants");
                if (es != null) for (String en : es.getKeys(false)) ench.put(en.toLowerCase(Locale.ROOT), es.getInt(en, 1));
                String cast = s.getString("cast");
                int ci = cast == null ? -1 : skillIndex.getOrDefault(cast, -1);
                if (cast != null && ci < 0) warn("item " + k + " casts unknown skill '" + cast + "'");
                Material mat = Material.matchMaterial(s.getString("material", "PAPER"));
                String name = s.getString("name", ci >= 0 ? skills[ci].name : "");
                items.add(new ItemSpec(slot, mat == null ? Material.PAPER : mat, s.getString("model"), name,
                        templates(s.getStringList("lore")), templates(s.getStringList("plain-lore")), s.getInt("card", -1),
                        s.getString("footer"), s.getBoolean("unbreakable", false), ci, s.getString("tag", k), Map.copyOf(ench)));
            }
            ConfigurationSection bs = kit.getConfigurationSection("bindings");
            if (bs != null) for (String k : bs.getKeys(false)) {
                Input in = Input.parse(k);
                String target = bs.getString(k);
                int ci = target == null ? -1 : skillIndex.getOrDefault(target, -1);
                if (in == null) warn("unknown binding '" + k + "'");
                else if (ci < 0) warn("binding " + k + " -> unknown skill '" + target + "'");
                else bindings[in.ordinal()] = ci;
            }

            where = "kit.yml on-hit";
            onHit = Steps.compile(kit.getList("on-hit"), this);
            List<Map<?, ?>> pas = kit.getMapList("passives");
            passiveSkill = new int[pas.size()];
            passiveEvery = new int[pas.size()];
            for (int i = 0; i < pas.size(); i++) {
                Object sk2 = pas.get(i).get("skill");
                int si = sk2 == null ? -1 : skillIndex.getOrDefault(String.valueOf(sk2), -1);
                if (si < 0) warn("passive -> unknown skill '" + sk2 + "'");
                passiveSkill[i] = si;
                passiveEvery[i] = Math.max(1, (int) num(pas.get(i).get("every") == null ? 20 : pas.get(i).get("every")));
            }

            File hudFile = new File(dir, "hud.yml");
            if (hudFile.isFile()) {
                where = "hud.yml";
                hud = SkillHud.compile(YamlConfiguration.loadConfiguration(hudFile), dir, this);
            }
            return new Kit(this);
        }

        private Template[] templates(List<String> lines) {
            Template[] out = new Template[lines.size()];
            for (int i = 0; i < out.length; i++) out[i] = Template.compile(lines.get(i), this);
            return out;
        }

        static double num(Object o) {
            if (o instanceof Number n) return n.doubleValue();
            try { return Double.parseDouble(String.valueOf(o)); } catch (NumberFormatException e) { return 0; }
        }

        // ------------------------------------------------------------------ name binding

        @Override
        public Expr bind(String name) {
            switch (name) {
                case "now": return Ctx::now;
                case "i": return c -> c.index;
                case "hit": return c -> c.amount;
                case "hp": return c -> c.caster.entity.getHealth();
                case "maxhp": return c -> maxHp(c.caster.entity);
                case "dealt": return c -> c.caster.dealt;
                case "casting": return c -> c.caster.vars[0] > c.now() ? 1 : 0;
                case "has.target": return c -> c.target != null && c.target.isValid() ? 1 : 0;
                case "moving": return c -> {
                    var v = c.caster.entity.getVelocity();
                    return v.getX() * v.getX() + v.getZ() * v.getZ() > 0.0004 ? 1 : 0;
                };
                case "hp.pct": return c -> c.caster.entity.getHealth() / Math.max(1, maxHp(c.caster.entity));
                case "target.player": return c -> c.target instanceof org.bukkit.entity.Player ? 1 : 0;
                case "target.hp": return c -> c.target == null ? 0 : c.target.getHealth();
                case "target.maxhp": return c -> c.target == null ? 20 : maxHp(c.target);
                case "self.x": return c -> c.caster.entity.getLocation().getX();
                case "self.y": return c -> c.caster.entity.getLocation().getY();
                case "self.z": return c -> c.caster.entity.getLocation().getZ();
                case "point.x": return c -> c.point == null ? 0 : c.point.getX();
                case "point.y": return c -> c.point == null ? 0 : c.point.getY();
                case "point.z": return c -> c.point == null ? 0 : c.point.getZ();
                case "target.dist": return c -> c.target == null ? -1 : c.caster.entity.getLocation().distance(c.target.getLocation());
                case "has.near": return c -> c.near() != null ? 1 : 0;
                case "near.dist": return c -> { var n = c.near(); return n == null ? -1 : c.caster.entity.getLocation().distance(n.getLocation()); };
                case "near.hp": return c -> { var n = c.near(); return n == null ? 0 : n.getHealth(); };
                case "dist": return c -> {
                    var from = c.origin != null ? c.origin : c.caster.entity.getLocation();
                    var to = c.target != null ? c.target.getLocation() : c.point;
                    return to == null || to.getWorld() != from.getWorld() ? -1 : from.distance(to);
                };
                default: break;
            }
            int dot = name.indexOf('.');
            String head = dot < 0 ? null : name.substring(0, dot), tail = dot < 0 ? name : name.substring(dot + 1);
            if (head == null || head.equals("var")) {
                Integer vi = varIndex.get(tail);
                if (vi != null) { int v = vi; return c -> c.caster.vars[v]; }
                return null;
            }
            if (head.equals("left")) {
                Integer vi = varIndex.get(tail);
                if (vi == null) return null;
                int v = vi;
                return c -> Math.max(0, c.caster.vars[v] - c.now());
            }
            Integer si = skillIndex.get(tail);
            if (si == null) return null;
            int s = si;
            return switch (head) {
                case "cd" -> c -> Math.max(0, c.caster.readyAt[s] - c.now());
                case "cdmax" -> c -> c.caster.cdLength[s];
                case "ready" -> c -> c.now() >= c.caster.readyAt[s] ? 1 : 0;
                default -> null;
            };
        }

        @Override
        public Expr bindFn(String name, List<Expr> args) {
            if (name.equals("scale") && args.size() == 1) {
                Expr d = args.get(0);
                return c -> c.caster.kit.scale(d.eval(c));
            }
            return null;
        }

        private static double maxHp(org.bukkit.entity.LivingEntity e) {
            var a = e.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            return a == null ? 20 : a.getValue();
        }
    }

    /** Index of each input for {@link #bindings} (kept public for consumers wiring custom inputs). */
    public static Map<Input, Integer> inputOrder() {
        Map<Input, Integer> m = new EnumMap<>(Input.class);
        for (Input in : Input.values()) m.put(in, in.ordinal());
        return m;
    }
}
