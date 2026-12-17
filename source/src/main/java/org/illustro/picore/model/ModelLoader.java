package org.illustro.picore.model;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.illustro.picore.model.anim.Bob;
import org.illustro.picore.model.anim.ContentSwap;
import org.illustro.picore.model.anim.Fill;
import org.illustro.picore.model.anim.FxEmitter;
import org.illustro.picore.model.anim.Pulse;
import org.illustro.picore.model.anim.Shake;
import org.illustro.picore.model.anim.Spin;
import org.illustro.picore.model.anim.Swing;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Parses a {@code model:} YAML section into a {@link Model} transform tree.
 * Supports {@code block:}, {@code item:} (with {@code item_model:} and {@code custom_model_data:}),
 * {@code head:}, {@code text:}, {@code parts:}, {@code lod:}, {@code octagon:}, {@code button:},
 * {@code animation:}, and {@code fx:}.
 */
public final class ModelLoader {

    private final Logger log;
    private Function<String, ItemStack> customItemResolver;

    public ModelLoader(Logger log) {
        this.log = log;
    }

    /** Optional hook for resolving custom item specs (e.g. {@code eco:id}, {@code itemsadder:id}). */
    public ModelLoader customItemResolver(Function<String, ItemStack> resolver) {
        this.customItemResolver = resolver;
        return this;
    }

    public Model load(String id, ConfigurationSection model) {
        ModelNode root = ModelNode.group(MTransform.identity());
        addChildren(root, id, model.getConfigurationSection("parts"));

        ModelNode lodRoot = null;
        double lodDist = 16.0;
        ConfigurationSection lodSec = model.getConfigurationSection("lod");
        if (lodSec != null) {
            lodDist = lodSec.getDouble("distance", 16.0);
            ConfigurationSection lodParts = lodSec.getConfigurationSection("parts");
            if (lodParts != null) {
                lodRoot = ModelNode.group(MTransform.identity());
                addChildren(lodRoot, id + ".lod", lodParts);
            }
        }
        return new Model(id, root, lodRoot, lodDist);
    }

    private ModelNode parseNode(String path, ConfigurationSection sec) {
        MTransform local = MTransform.of(
                vec(sec, "offset", 0, 0, 0),
                scale(sec),
                vec(sec, "rotation", 0, 0, 0));

        String rawItem = sec.getString("item");
        String bindKey = parseBindingKey(rawItem);
        byte bindDisplay = ItemContent.context(sec.getString("display", "fixed"));
        DisplayContent content = (bindKey != null)
                ? new ItemContent(new ItemStack(Material.AIR), bindDisplay)
                : parseContent(path, sec);

        ModelNode node = (content == null) ? ModelNode.group(local) : ModelNode.leaf(content, local);
        node.name(path.substring(path.lastIndexOf('.') + 1));
        if (bindKey != null) node.bind(bindKey, bindDisplay);

        ConfigurationSection btn = sec.getConfigurationSection("button");
        if (btn != null && content != null) {
            String action = btn.getString("action", "refresh");
            int hover = parseArgb(btn.getString("hover", "#35e0d0"));
            DisplayContent lit = null;
            String litBlock = btn.getString("lit");
            if (litBlock != null) {
                if (isHeadTexture(litBlock)) {
                    lit = new ItemContent(Heads.create(litBlock.trim()), ItemContent.context("fixed"));
                } else {
                    Material lm = Material.matchMaterial(litBlock.trim().toUpperCase().replace("MINECRAFT:", ""));
                    if (lm != null && lm.isBlock()) lit = new BlockContent(lm.createBlockData());
                    else log.warning("[PiModels] " + path + ": button lit block '" + litBlock + "' unknown.");
                }
            }
            String label = btn.getString("label");
            if (label == null && node.name() != null && node.name().startsWith("btn_")) {
                label = "lbl_" + node.name().substring(4);
            }
            double[] push;
            if (btn.isList("push")) {
                List<Double> pv = btn.getDoubleList("push");
                push = pv.size() == 3 ? new double[]{pv.get(0), pv.get(1), pv.get(2)} : new double[]{0, 0, 1};
            } else {
                push = ButtonSpec.direction(btn.getString("push"));
            }
            node.button(new ButtonSpec(action, hover, content, lit, btn.getString("lit_when"),
                    btn.getDouble("depth", 0.03), label, push, btn.getStringList("with")));
        }

        String bb = sec.getString("billboard");
        if (bb != null) node.billboard(billboard(bb));
        if (sec.contains("brightness")) node.brightness(sec.getInt("brightness", -1));
        else if (sec.getBoolean("fullbright", false)) node.brightness(15);
        if (sec.contains("render_distance")) node.renderDistance(sec.getDouble("render_distance"));

        if (sec.getBoolean("center", false)) {
            node.pivot(0.5, 0.5, 0.5);
        } else if (sec.contains("pivot")) {
            double[] p = vec(sec, "pivot", 0, 0, 0);
            node.pivot(p[0], p[1], p[2]);
        }

        ConfigurationSection anim = sec.getConfigurationSection("animation");
        if (anim != null) parseAnimations(path, node, anim, content);

        addChildren(node, path, sec.getConfigurationSection("parts"));
        return node;
    }

    private static String parseBindingKey(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.length() >= 3 && s.startsWith("<") && s.endsWith(">")) {
            return s.substring(1, s.length() - 1).trim().toLowerCase();
        }
        return null;
    }

    private void addChildren(ModelNode parent, String path, ConfigurationSection parts) {
        if (parts == null) return;
        for (String key : parts.getKeys(false)) {
            ConfigurationSection child = parts.getConfigurationSection(key);
            if (child == null) continue;
            parent.add(parseNode(path + "." + key, child));
            if (child.getBoolean("octagon", false)) parent.add(octagonTwin(path + "." + key + "$oct", child));
        }
    }

    private ModelNode octagonTwin(String path, ConfigurationSection sec) {
        double[] rot = vec(sec, "rotation", 0, 0, 0);
        rot[0] += 45;
        double[] off = vec(sec, "offset", 0, 0, 0);
        double[] scl = scale(sec);
        if (scl[1] > 4 * OCTAGON_Y_EPS) { off[1] += OCTAGON_Y_EPS; scl[1] -= 2 * OCTAGON_Y_EPS; }
        MTransform local = MTransform.of(off, scl, rot);
        DisplayContent content = parseContent(path, sec);
        if (content == null) return ModelNode.group(local);
        return ModelNode.leaf(content, local).pivot(0.5, 0.5, 0.5);
    }

    private static final double OCTAGON_Y_EPS = 0.0015;

    private void parseAnimations(String path, ModelNode node, ConfigurationSection anim, DisplayContent base) {
        for (String trigger : anim.getKeys(false)) {
            ConfigurationSection fns = anim.getConfigurationSection(trigger);
            if (fns == null) continue;
            for (String fn : fns.getKeys(false)) {
                ConfigurationSection p = fns.getConfigurationSection(fn);
                if (p == null) continue;
                switch (fn.toLowerCase()) {
                    case "spin" -> node.anim(trigger, new Spin(axis(p, 'y'), p.getDouble("speed", 60)));
                    case "bob" -> node.anim(trigger, new Bob(axis(p, 'y'),
                            p.getDouble("amplitude", 0.05), p.getDouble("period", 2.0)));
                    case "pulse" -> node.anim(trigger, new Pulse(
                            p.getDouble("from", 0.9), p.getDouble("to", 1.1), p.getDouble("period", 1.0)));
                    case "shake" -> node.anim(trigger, new Shake(
                            p.getDouble("amplitude", 0.05), p.getDouble("hz", 12)));
                    case "swing" -> node.anim(trigger, new Swing(axis(p, 'x'),
                            p.getDouble("amplitude", 12), p.getDouble("period", 2.0),
                            Math.toRadians(p.getDouble("phase", 0))));
                    case "fill" -> node.anim(trigger, new Fill(axis(p, 'y'),
                            p.getDouble("from", 0.0), p.getDouble("to", 1.0),
                            switch (p.getString("driver", "level").toLowerCase()) {
                                case "progress" -> Fill.Driver.PROGRESS;
                                case "tier" -> Fill.Driver.TIER;
                                default -> Fill.Driver.LEVEL;
                            }));
                    case "swap" -> {
                        ContentSwap sw = parseSwap(path, trigger, p, base);
                        if (sw != null) node.swap(trigger, sw);
                    }
                    case "particle" -> {
                        FxEmitter e = parseParticle(path, trigger, p);
                        if (e != null) node.fx(trigger, e);
                    }
                    case "sound" -> {
                        FxEmitter e = parseSound(path, trigger, p);
                        if (e != null) node.fx(trigger, e);
                    }
                    default -> log.warning("[PiModels] " + path + ": unknown animation '" + fn + "' (trigger " + trigger + ").");
                }
            }
        }
    }

    private ContentSwap parseSwap(String path, String trigger, ConfigurationSection p, DisplayContent base) {
        String where = "model " + path + " (swap, trigger " + trigger + ")";
        if (base == null) return null;
        List<Map<?, ?>> raw = p.getMapList("frames");
        if (raw.isEmpty()) return null;
        MemoryConfiguration tmp = new MemoryConfiguration();
        List<DisplayContent> frames = new ArrayList<>();
        int i = 0;
        for (Map<?, ?> m : raw) {
            ConfigurationSection fs = tmp.createSection("frame" + (i++), m);
            DisplayContent c = parseContent(path + ".swap", fs);
            if (c != null && c.entityType().equals(base.entityType())) frames.add(c);
            else if (c != null) log.warning("[PiModels] " + where + ": frame " + i + " type mismatch — skipped.");
        }
        if (frames.isEmpty()) return null;
        return new ContentSwap(
                ContentSwap.Mode.from(p.getString("mode", "cycle")),
                p.getDouble("period", 2.0),
                p.getDouble("interval", 0.5),
                frames);
    }

    private FxEmitter parseParticle(String path, String trigger, ConfigurationSection p) {
        Particle particle = matchParticle(p.getString("type"));
        if (particle == null) {
            log.warning("[PiModels] " + path + " (particle, trigger " + trigger + "): unknown particle '" + p.getString("type") + "'.");
            return null;
        }
        return FxEmitter.particle(particle, vec(p, "offset", 0, 0, 0), vec(p, "spread", 0, 0, 0),
                p.getInt("count", 1), p.getDouble("speed", 0.0), p.getDouble("rate", 0.0));
    }

    private FxEmitter parseSound(String path, String trigger, ConfigurationSection p) {
        String key = p.getString("type");
        if (key == null || key.isEmpty()) return null;
        return FxEmitter.sound(key.toLowerCase(), (float) p.getDouble("volume", 1.0),
                (float) p.getDouble("pitch", 1.0), vec(p, "offset", 0, 0, 0), p.getDouble("rate", 1.0));
    }

    private static Particle matchParticle(String name) {
        if (name == null) return null;
        try { return Particle.valueOf(name.toUpperCase().replace("MINECRAFT:", "").replace(':', '_')); }
        catch (IllegalArgumentException ex) { return null; }
    }

    public DisplayContent parseContent(String path, ConfigurationSection sec) {
        String block = sec.getString("block");
        if (block != null && isHeadTexture(block)) {
            return new ItemContent(Heads.create(block.trim()), ItemContent.context("fixed"));
        }
        if (block != null) {
            Material mat = matchBlock(block);
            if (mat == null || !mat.isBlock()) {
                log.warning("[PiModels] " + path + ": unknown block '" + block + "', using STONE.");
                mat = Material.STONE;
            }
            return new BlockContent(mat.createBlockData());
        }
        String item = sec.getString("item");
        if (item != null) {
            ItemStack stack = customItemResolver != null ? customItemResolver.apply(item) : null;
            if (stack == null) {
                Material mat = Material.matchMaterial(item);
                if (mat == null) {
                    log.warning("[PiModels] " + path + ": unknown item '" + item + "', using STONE.");
                    mat = Material.STONE;
                }
                stack = new ItemStack(mat);
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                String itemModel = sec.getString("item_model");
                if (itemModel != null && !itemModel.isBlank()) {
                    NamespacedKey key = NamespacedKey.fromString(itemModel.trim().toLowerCase());
                    if (key != null) meta.setItemModel(key);
                    else log.warning("[PiModels] " + path + ": bad item_model '" + itemModel + "'.");
                }
                if (sec.contains("custom_model_data")) {
                    meta.setCustomModelData(sec.getInt("custom_model_data"));
                }
                stack.setItemMeta(meta);
            }
            return new ItemContent(stack, ItemContent.context(sec.getString("display")));
        }
        String head = sec.getString("head");
        if (head != null) {
            return new ItemContent(Heads.create(head), ItemContent.context(sec.getString("display", "fixed")));
        }
        String text = sec.getString("text");
        if (text != null) {
            return new TextContent(text, sec.getInt("line-width", 200),
                    parseColor(sec.getString("background", "#40000000")),
                    sec.getInt("opacity", -1), textFlags(sec));
        }
        return null;
    }

    private static Material matchBlock(String name) {
        Material m = Material.matchMaterial(name);
        if (m != null && m.isBlock()) return m;
        String key = name.trim().toLowerCase().replace("minecraft:", "");
        if ("chain".equals(key)) return Material.matchMaterial("iron_chain");
        if ("iron_chain".equals(key)) return Material.matchMaterial("chain");
        return m;
    }

    public static boolean isHeadTexture(String v) {
        String s = v.trim();
        return s.startsWith("eyJ") || s.startsWith("http://") || s.startsWith("https://");
    }

    private static int parseArgb(String hex) {
        try {
            String h = hex.startsWith("#") ? hex.substring(1) : hex;
            if (h.length() == 6) return 0xFF000000 | Integer.parseInt(h, 16);
            if (h.length() == 8) return (int) Long.parseLong(h, 16);
        } catch (NumberFormatException ignored) { }
        return 0xFF35E0D0;
    }

    private static byte textFlags(ConfigurationSection sec) {
        int f = 0;
        if (sec.getBoolean("shadow", false)) f |= 0x01;
        if (sec.getBoolean("see-through", false)) f |= 0x02;
        String align = sec.getString("align", "center").trim().toLowerCase();
        if (align.equals("left")) f |= 0x08;
        else if (align.equals("right")) f |= 0x10;
        return (byte) f;
    }

    private static int parseColor(String s) {
        if (s == null) return 0;
        try { return (int) Long.parseLong(s.startsWith("#") ? s.substring(1) : s, 16); }
        catch (NumberFormatException e) { return 0; }
    }

    private static byte billboard(String name) {
        return switch (name.toLowerCase()) {
            case "vertical" -> 1;
            case "horizontal" -> 2;
            case "center" -> 3;
            default -> 0;
        };
    }

    private static char axis(ConfigurationSection sec, char def) {
        String a = sec.getString("axis");
        return (a == null || a.isEmpty()) ? def : Character.toLowerCase(a.charAt(0));
    }

    private static double[] vec(ConfigurationSection sec, String key, double dx, double dy, double dz) {
        if (!sec.contains(key)) return new double[]{dx, dy, dz};
        List<Double> l = sec.getDoubleList(key);
        if (l.size() == 3) return new double[]{finite(l.get(0), dx), finite(l.get(1), dy), finite(l.get(2), dz)};
        return new double[]{dx, dy, dz};
    }

    private static double[] scale(ConfigurationSection sec) {
        if (!sec.contains("scale")) return new double[]{1, 1, 1};
        if (sec.isList("scale")) {
            List<Double> l = sec.getDoubleList("scale");
            if (l.size() == 3) return new double[]{finite(l.get(0), 1), finite(l.get(1), 1), finite(l.get(2), 1)};
        }
        double s = finite(sec.getDouble("scale", 1.0), 1.0);
        return new double[]{s, s, s};
    }

    private static double finite(double v, double fallback) { return Double.isFinite(v) ? v : fallback; }
}
