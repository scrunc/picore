package org.illustro.picore.glipho;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.illustro.picore.PiCore;
import org.illustro.picore.glipho.GliphoDefaults.SpriteAnim;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Loads PiGlipho fonts, icons, animated sprites, palettes, placeholder encasers and per-player flags.
 * User config (plugins/PiCore/piglipho.yml) is merged over the built-in defaults.
 * <p>Everything loaded lives in one immutable {@link Data} that a reload swaps in at the end, because TAB and
 * PlaceholderAPI read it from their own threads while the server thread reloads.
 */
public final class GliphoRegistry {

    private static final Pattern TEXTURE_HASH = Pattern.compile("[0-9a-f]{20,80}");

    private final Logger log;
    private final Runnable saveDefaultConfig;
    private final File configFile;
    private final File playersFile;
    private final GliphoHeads heads = GliphoHeads.load();
    private final Map<UUID, String> playerFlags = new ConcurrentHashMap<>();
    private volatile Data data;

    /** One loaded state. {@code layouts} caches rendered text and is dropped together with the state. */
    record Data(Map<String, Map<Character, String>> fonts, Map<String, String> icons, Map<String, SpriteAnim> animations,
                Map<String, List<String>> palettes, Map<String, EncaserDef> encasers, Set<String> flags,
                String defaultFont, String defaultFlag, int defaultAnimInterval, Map<String, GliphoRenderer.Layout> layouts) {}

    public record EncaserDef(String template, Map<String, String> byGroup) {
        public boolean isGroupBased() { return byGroup != null && !byGroup.isEmpty(); }
    }

    public GliphoRegistry(PiCore plugin) {
        this(plugin.getDataFolder(), plugin.getLogger(), () -> plugin.saveResource("piglipho.yml", false));
    }

    GliphoRegistry(File folder, Logger log, Runnable saveDefaultConfig) {
        this.log = log;
        this.saveDefaultConfig = saveDefaultConfig;
        this.configFile = new File(folder, "piglipho.yml");
        this.playersFile = new File(folder, "piglipho-players.yml");
        reload();
    }

    public synchronized void reload() {
        if (!configFile.exists()) {
            try {
                saveDefaultConfig.run();
            } catch (IllegalArgumentException ignored) {
                // resource absent
            }
        }

        Map<String, Map<Character, String>> fonts = new LinkedHashMap<>();
        Map<String, String> icons = new LinkedHashMap<>();
        Map<String, SpriteAnim> animations = new LinkedHashMap<>();
        Map<String, List<String>> palettes = new LinkedHashMap<>(GliphoDefaults.defaultPalettes());
        Map<String, EncaserDef> encasers = new LinkedHashMap<>();
        Set<String> flags = new LinkedHashSet<>(GliphoDefaults.FLAG_CODES);
        String defaultFont = "white";
        String defaultFlag = "globe";
        int defaultInterval = 150;

        heads.fonts.forEach((name, glyphs) -> fonts.put(name, tags("font " + name, glyphs)));
        // The head pack only adds symbols to the original fonts; their letters and digits stay as they were.
        GliphoDefaults.defaultFonts().forEach((name, glyphs) -> {
            Map<Character, String> all = new HashMap<>(fonts.getOrDefault(name, Map.of()));
            all.putAll(tags("font " + name, glyphs));
            fonts.put(name, all);
        });
        GliphoDefaults.defaultIcons().forEach((name, value) -> putTag(icons, "icon " + name, name, value));
        heads.icons.forEach((group, all) -> all.forEach((name, hash) -> putTag(icons, group + " " + name, name, hash)));
        heads.flags.forEach((code, hash) -> {
            putTag(icons, "flag " + code, code, hash);
            flags.add(code);
        });
        GliphoHeads.ANIMATIONS.forEach((name, frames) -> {
            List<String> values = new ArrayList<>();
            for (String f : frames) {
                String tag = icons.containsKey(f) ? icons.get(f) : glyph(f);
                if (tag != null) values.add(tag);
            }
            if (!values.isEmpty()) animations.put(name, new SpriteAnim(GliphoHeads.interval(name), List.copyOf(values)));
        });
        GliphoDefaults.defaultAnimations().forEach((name, anim) -> putAnim(animations, name, anim.intervalMs(), anim.frames()));

        if (configFile.exists()) {
            YamlConfiguration cfg = new YamlConfiguration();
            try {
                cfg.load(configFile);
            } catch (IOException | InvalidConfigurationException e) {
                log.warning("[PiGlipho] piglipho.yml can't be read, " + (data != null ? "keeping the loaded settings: " : "using defaults: ") + e.getMessage());
                if (data != null) return;
            }
            defaultFont = cfg.getString("settings.default-font", "white").toLowerCase(Locale.ROOT);
            defaultFlag = cfg.getString("settings.default-flag", "globe").toLowerCase(Locale.ROOT);
            defaultInterval = Math.max(50, cfg.getInt("settings.default-interval-ms", 150));
            for (String extra : cfg.getStringList("settings.extra-flags")) flags.add(extra.toLowerCase(Locale.ROOT));

            ConfigurationSection iconSec = cfg.getConfigurationSection("icons");
            if (iconSec != null) {
                for (String key : iconSec.getKeys(false)) {
                    String val = iconSec.getString(key);
                    if (val != null && !val.isBlank()) putTag(icons, "icon " + key, key.toLowerCase(Locale.ROOT), val);
                }
            }

            ConfigurationSection animSec = cfg.getConfigurationSection("animations");
            if (animSec != null) {
                for (String key : animSec.getKeys(false)) {
                    ConfigurationSection a = animSec.getConfigurationSection(key);
                    if (a == null) continue;
                    putAnim(animations, key.toLowerCase(Locale.ROOT), Math.max(50, a.getInt("interval-ms", defaultInterval)), a.getStringList("frames"));
                }
            }

            ConfigurationSection palSec = cfg.getConfigurationSection("palettes");
            if (palSec != null) {
                for (String key : palSec.getKeys(false)) {
                    List<String> cols = new ArrayList<>();
                    for (String c : palSec.getStringList(key)) {
                        if (c.matches("#?[0-9a-fA-F]{6}")) cols.add((c.startsWith("#") ? c : "#" + c).toUpperCase(Locale.ROOT));
                        else log.warning("[PiGlipho] palette " + key + ": '" + c + "' is not a #RRGGBB colour, skipped.");
                    }
                    if (!cols.isEmpty()) palettes.put(key.toLowerCase(Locale.ROOT), List.copyOf(cols));
                }
            }

            ConfigurationSection fontSec = cfg.getConfigurationSection("fonts");
            if (fontSec != null) {
                for (String fname : fontSec.getKeys(false)) {
                    ConfigurationSection fsec = fontSec.getConfigurationSection(fname);
                    if (fsec == null) continue;
                    Map<Character, String> raw = new LinkedHashMap<>();
                    for (String chKey : fsec.getKeys(false)) {
                        String h = fsec.getString(chKey);
                        if (chKey.length() == 1 && h != null && !h.isBlank()) raw.put(Character.toUpperCase(chKey.charAt(0)), h);
                    }
                    Map<Character, String> map = new HashMap<>(fonts.getOrDefault(fname.toLowerCase(Locale.ROOT), Map.of()));
                    map.putAll(tags("font " + fname, raw));
                    fonts.put(fname.toLowerCase(Locale.ROOT), map);
                }
            }

            ConfigurationSection encSec = cfg.getConfigurationSection("encasers");
            if (encSec != null) {
                for (String key : encSec.getKeys(false)) {
                    String lk = key.toLowerCase(Locale.ROOT);
                    if (encSec.isConfigurationSection(key)) {
                        ConfigurationSection sub = encSec.getConfigurationSection(key);
                        ConfigurationSection bg = sub != null ? sub.getConfigurationSection("by-group") : null;
                        if (bg != null) {
                            Map<String, String> gm = new LinkedHashMap<>();
                            for (String g : bg.getKeys(false)) {
                                String t = bg.getString(g);
                                if (t != null) gm.put(g.toLowerCase(Locale.ROOT), t);
                            }
                            encasers.put(lk, new EncaserDef(sub.getString("default", ""), gm));
                        } else if (sub != null && sub.getString("template") != null) {
                            encasers.put(lk, new EncaserDef(sub.getString("template"), null));
                        }
                    } else {
                        String t = encSec.getString(key);
                        if (t != null) encasers.put(lk, new EncaserDef(t, null));
                    }
                }
            }
        }
        if (!fonts.containsKey(defaultFont)) {
            log.warning("[PiGlipho] settings.default-font '" + defaultFont + "' doesn't exist, using white.");
            defaultFont = "white";
        }
        data = new Data(fonts, icons, animations, palettes, encasers, flags, defaultFont, defaultFlag, defaultInterval, new ConcurrentHashMap<>());

        // 3. Per-player flags
        playerFlags.clear();
        if (playersFile.exists()) {
            YamlConfiguration pcfg = YamlConfiguration.loadConfiguration(playersFile);
            ConfigurationSection sec = pcfg.getConfigurationSection("flags");
            if (sec != null) {
                for (String u : sec.getKeys(false)) {
                    try {
                        String code = sec.getString(u);
                        if (code != null && !code.isBlank()) playerFlags.put(UUID.fromString(u), code.toLowerCase(Locale.ROOT));
                    } catch (IllegalArgumentException ignored) {}
                }
            }
        }
    }

    public void setPlayerFlag(UUID uuid, String code) {
        if (code == null || code.isBlank() || code.equalsIgnoreCase("clear") || code.equalsIgnoreCase("none")) {
            playerFlags.remove(uuid);
        } else {
            playerFlags.put(uuid, code.toLowerCase(Locale.ROOT));
        }
        savePlayerFlags();
    }

    public String getPlayerFlag(UUID uuid) {
        return playerFlags.get(uuid);
    }

    private synchronized void savePlayerFlags() {
        YamlConfiguration pcfg = new YamlConfiguration();
        for (Map.Entry<UUID, String> e : playerFlags.entrySet()) {
            pcfg.set("flags." + e.getKey().toString(), e.getValue());
        }
        try {
            pcfg.save(playersFile);
        } catch (IOException e) {
            log.warning("[PiGlipho] Failed to save piglipho-players.yml: " + e.getMessage());
        }
    }

    private Map<Character, String> tags(String where, Map<Character, String> raw) {
        Map<Character, String> out = new HashMap<>();
        raw.forEach((ch, value) -> {
            String tag = toTag(value);
            if (tag != null) out.put(ch, tag);
            else log.warning("[PiGlipho] " + where + ", '" + ch + "': no such texture or sprite: " + value);
        });
        return out;
    }

    private void putTag(Map<String, String> into, String where, String key, String value) {
        String tag = toTag(value);
        if (tag != null) into.put(key, tag);
        else log.warning("[PiGlipho] " + where + ": no such texture or sprite: " + value);
    }

    private void putAnim(Map<String, SpriteAnim> into, String key, int ms, List<String> raw) {
        List<String> frames = new ArrayList<>();
        for (String f : raw) {
            String tag = f == null ? null : toTag(f);
            if (tag != null) frames.add(tag);
            else log.warning("[PiGlipho] animation " + key + ": no such texture or sprite: " + f);
        }
        if (!frames.isEmpty()) into.put(key, new SpriteAnim(ms, List.copyOf(frames)));
    }

    /**
     * MiniMessage tag for a texture value: a vanilla sprite path ({@code item/diamond}), {@code sprite:atlas:key},
     * a Mojang texture hash, a textures.minecraft.net URL or a Base64 head value. Null when it is none of these.
     */
    public static String toTag(String value) {
        String v = value.trim();
        if (v.startsWith("sprite:") || (v.indexOf('/') > 0 && !v.startsWith("http") && !v.startsWith("eyJ"))) return GliphoSprites.tag(v);
        String hash = normalizeHash(v).toLowerCase(Locale.ROOT);
        return TEXTURE_HASH.matcher(hash).matches() ? "<head_texture:" + hash + ">" : null;
    }

    /** Accepts raw Mojang texture hash, full textures.minecraft.net URL, or Base64 JSON value. */
    public static String normalizeHash(String raw) {
        String s = raw.trim();
        if (s.startsWith("http://") || s.startsWith("https://")) {
            int idx = s.lastIndexOf('/');
            return idx >= 0 ? s.substring(idx + 1).trim() : s;
        }
        if (s.startsWith("eyJ")) {
            try {
                String decoded = new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
                int u = decoded.indexOf("textures.minecraft.net/texture/");
                if (u >= 0) {
                    String rest = decoded.substring(u + "textures.minecraft.net/texture/".length());
                    int end = rest.indexOf('"');
                    return end > 0 ? rest.substring(0, end).trim() : rest.trim();
                }
            } catch (Exception ignored) {}
        }
        return s;
    }

    Data data() { return data; }

    /** Glyph tags of a font; the default font when the name is unknown. */
    public Map<Character, String> font(String name) {
        Data d = data;
        Map<Character, String> f = name == null ? null : d.fonts().get(name.toLowerCase(Locale.ROOT));
        return f != null ? f : d.fonts().get(d.defaultFont());
    }

    /** A glyph of the head pack by path, such as {@code red/a}, {@code gold/15} or {@code ice/up}; null if there is none. */
    public String glyph(String path) {
        String hash = heads.glyphs.get(path.toLowerCase(Locale.ROOT));
        return hash != null ? "<head_texture:" + hash + ">" : null;
    }

    /** Icon names of the head pack by group (emoji, candy cubes, gems, ...), for browsing. */
    public Map<String, Set<String>> iconGroups() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        heads.icons.forEach((group, all) -> out.put(group, Collections.unmodifiableSet(all.keySet())));
        return out;
    }

    /** Icon names and glyph paths containing every word. */
    public List<String> search(String query) {
        String[] words = query.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<String> out = new ArrayList<>();
        for (Collection<String> names : List.of(iconNames(), heads.glyphs.keySet())) {
            for (String n : names) if (Arrays.stream(words).allMatch(n::contains)) out.add(n);
        }
        return out;
    }

    /** MiniMessage tag of a named icon, or null. */
    public String icon(String name) { return get(data.icons(), name); }
    public SpriteAnim animation(String name) { return get(data.animations(), name); }
    public List<String> palette(String name) { return get(data.palettes(), name); }
    public EncaserDef encaser(String name) { return get(data.encasers(), name); }

    private static <T> T get(Map<String, T> map, String name) {
        return name == null ? null : map.get(name.toLowerCase(Locale.ROOT));
    }

    public String defaultFont() { return data.defaultFont(); }
    public String defaultFlag() { return data.defaultFlag(); }
    public int defaultAnimInterval() { return data.defaultAnimInterval(); }

    /** Icons a player may pick with /piglipho flag: the country flags plus settings.extra-flags. */
    public Set<String> flagCodes() { return Collections.unmodifiableSet(data.flags()); }
    public Set<String> fontNames() { return Collections.unmodifiableSet(data.fonts().keySet()); }
    public Set<String> iconNames() { return Collections.unmodifiableSet(data.icons().keySet()); }
    public Set<String> animationNames() { return Collections.unmodifiableSet(data.animations().keySet()); }
    public Set<String> paletteNames() { return Collections.unmodifiableSet(data.palettes().keySet()); }
    public Set<String> encaserNames() { return Collections.unmodifiableSet(data.encasers().keySet()); }
}
