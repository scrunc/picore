package org.illustro.picore.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.illustro.picore.PiCore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Data-driven resource pack compiler & glyph registry for PiCore PiPacks.
 *
 * <p>Reads:
 * <ul>
 *   <li>{@code plugins/PiCore/glyphs/*.yml} — YAML glyph definitions (name, file, ascent, height, optional char/font)</li>
 *   <li>{@code plugins/PiCore/assets/**} — raw PNG textures, models, sounds, shaders, and optional {@code pack.png}</li>
 * </ul>
 *
 * <p>Produces:
 * <ul>
 *   <li>{@code plugins/PiCore/packs/<pack-id>.zip} — deterministic, SHA-1-stable vanilla resource pack hosted by {@link PiPackService}</li>
 *   <li>{@code plugins/PiCore/export-itemsadder/<ns>/} — on-demand ItemsAdder {@code font_images} + {@code resourcepack/assets/} dual export</li>
 * </ul>
 *
 * <p>Codepoint layout (Private Use Area, zero collision with PiDialogs U+F000+):
 * <ul>
 *   <li>{@code U+E000..U+E01F} — power-of-2 negative & positive space advances (-256..+256 px)</li>
 *   <li>{@code U+E100..U+EFFF} — persistent YAML glyph codepoints saved in {@code plugins/PiCore/.glyph-map.yml}</li>
 * </ul>
 */
public final class PiPackCompiler {

    private static final long FIXED_ZIP_TIME = 315532800000L;
    private static final int SPACE_BASE = 0xE000;
    private static final int GLYPH_START = 0xE100;
    private static final int GLYPH_MAX = 0xEFFF;
    private static final int[] SPACE_BITS = {1, 2, 4, 8, 16, 32, 64, 128, 256};
    private static final Pattern OVERLAY_RANGE = Pattern.compile(".*_(\\d+)_(\\d+)$");

    private record OverlayEntry(String directory, int minFormat, int maxFormat) {}

    public record GlyphDef(
            String id,
            String namespace,
            String font,
            String relFile,
            int ascent,
            int height,
            char codepoint
    ) {
        public String textureRef() {
            return namespace + ":" + relFile;
        }
        public String unicodeEscape() {
            return String.format("\\u%04X", (int) codepoint);
        }
    }

    public record BuildResult(
            boolean ok,
            File zipFile,
            String packId,
            int glyphCount,
            int assetCount,
            String message
    ) {}

    private final PiCore plugin;
    private final Map<String, GlyphDef> glyphs = new LinkedHashMap<>();
    private final Map<Integer, Character> spaceChars = new HashMap<>();

    public PiPackCompiler(PiCore plugin) {
        this.plugin = plugin;
        initSpaceTable();
    }

    private void initSpaceTable() {
        int cp = SPACE_BASE;
        for (int b : SPACE_BITS) {
            spaceChars.put(-b, (char) cp++);
            spaceChars.put(b, (char) cp++);
        }
    }

    public GlyphDef glyph(String id) {
        if (id == null) return null;
        return glyphs.get(id.trim().toLowerCase(Locale.ROOT));
    }

    public String glyphChar(String id) {
        GlyphDef g = glyph(id);
        return g == null ? "" : String.valueOf(g.codepoint());
    }

    public Map<String, GlyphDef> allGlyphs() {
        return Collections.unmodifiableMap(glyphs);
    }

    /** Composes any integer pixel shift (-511..+511) using power-of-2 space glyphs in minecraft:default. */
    public String space(int px) {
        if (px == 0) return "";
        int clamped = Math.max(-511, Math.min(511, px));
        int sign = clamped < 0 ? -1 : 1;
        int rem = Math.abs(clamped);
        StringBuilder sb = new StringBuilder();
        for (int i = SPACE_BITS.length - 1; i >= 0; i--) {
            int bit = SPACE_BITS[i];
            if (rem >= bit) {
                Character ch = spaceChars.get(sign * bit);
                if (ch != null) sb.append(ch);
                rem -= bit;
            }
        }
        return sb.toString();
    }

    public File glyphsDir() {
        return new File(plugin.getDataFolder(), "glyphs");
    }

    public File assetsDir() {
        return new File(plugin.getDataFolder(), "assets");
    }

    public File mapFile() {
        return new File(plugin.getDataFolder(), ".glyph-map.yml");
    }

    /**
     * Scans {@code plugins/PiCore/glyphs/*.yml} and {@code plugins/PiCore/assets/**},
     * builds {@code plugins/PiCore/packs/<pack-id>.zip}, and updates the in-memory glyph registry.
     */
    public BuildResult build() {
        File gDir = glyphsDir();
        File aDir = assetsDir();
        gDir.mkdirs();
        aDir.mkdirs();

        String packId = plugin.getConfig().getString("packs.compiler.pack-id", "server").trim();
        if (packId.isEmpty()) packId = "server";
        String defaultNs = plugin.getConfig().getString("packs.compiler.default-namespace", "pixeledge").trim().toLowerCase(Locale.ROOT);
        if (defaultNs.isEmpty()) defaultNs = "pixeledge";
        String description = plugin.getConfig().getString("packs.compiler.description", "PiCore Server Resource Pack");

        // Load persisted codepoint map so codepoints stay stable across edits
        YamlConfiguration persisted = org.illustro.picore.utils.SafeYaml.load(mapFile(), plugin.getLogger());
        Map<String, Character> savedMap = new HashMap<>();
        Set<Character> usedChars = new HashSet<>();
        ConfigurationSection mapSec = persisted.getConfigurationSection("glyphs");
        if (mapSec != null) {
            for (String k : mapSec.getKeys(false)) {
                int code = mapSec.getInt(k, -1);
                if (code >= GLYPH_START && code <= GLYPH_MAX) {
                    char ch = (char) code;
                    savedMap.put(k.toLowerCase(Locale.ROOT), ch);
                    usedChars.add(ch);
                }
            }
        }

        // Scan all *.yml files in plugins/PiCore/glyphs/ in sorted order
        File[] ymlFiles = gDir.listFiles((d, n) -> {
            String l = n.toLowerCase(Locale.ROOT);
            return l.endsWith(".yml") || l.endsWith(".yaml");
        });
        List<File> sortedYmls = new ArrayList<>();
        if (ymlFiles != null) {
            Collections.addAll(sortedYmls, ymlFiles);
            sortedYmls.sort(Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        }

        Map<String, GlyphDef> loaded = new LinkedHashMap<>();
        int nextCode = GLYPH_START;

        for (File yf : sortedYmls) {
            YamlConfiguration yc = YamlConfiguration.loadConfiguration(yf);
            String fileNs = yc.getString("namespace", defaultNs).trim().toLowerCase(Locale.ROOT);
            if (fileNs.isEmpty()) fileNs = defaultNs;
            String fileFont = yc.getString("font", "minecraft:default").trim().toLowerCase(Locale.ROOT);
            if (!fileFont.contains(":")) fileFont = "minecraft:" + fileFont;

            ConfigurationSection sec = yc.getConfigurationSection("glyphs");
            if (sec == null) continue;

            for (String rawId : sec.getKeys(false)) {
                ConfigurationSection gSec = sec.getConfigurationSection(rawId);
                if (gSec == null) continue;
                String id = rawId.trim().toLowerCase(Locale.ROOT);
                String rawFile = gSec.getString("file", "").trim().replace('\\', '/');
                if (rawFile.isEmpty()) continue;

                String ns = fileNs;
                String relFile = rawFile;
                int colon = rawFile.indexOf(':');
                if (colon > 0) {
                    ns = rawFile.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    relFile = rawFile.substring(colon + 1).trim();
                }
                if (relFile.startsWith("textures/")) {
                    relFile = relFile.substring("textures/".length());
                }
                if (!relFile.endsWith(".png")) relFile = relFile + ".png";

                String gFont = gSec.getString("font", fileFont).trim().toLowerCase(Locale.ROOT);
                if (!gFont.contains(":")) gFont = "minecraft:" + gFont;

                int ascent = gSec.getInt("ascent", 8);
                int height = gSec.getInt("height", 10);

                // Explicit char override or persisted / freshly assigned PUA char
                char cp;
                String explicit = gSec.getString("char", "");
                if (!explicit.isEmpty()) {
                    cp = explicit.charAt(0);
                    usedChars.add(cp);
                } else if (savedMap.containsKey(id)) {
                    cp = savedMap.get(id);
                } else {
                    while (nextCode <= GLYPH_MAX && usedChars.contains((char) nextCode)) nextCode++;
                    if (nextCode > GLYPH_MAX) {
                        plugin.getLogger().warning("[Packs] Out of PUA codepoints (E100-EFFF); skipping glyph " + id);
                        continue;
                    }
                    cp = (char) nextCode++;
                    usedChars.add(cp);
                    savedMap.put(id, cp);
                }

                loaded.put(id, new GlyphDef(id, ns, gFont, relFile, ascent, height, cp));
            }
        }

        // Persist codepoint map
        YamlConfiguration outMap = new YamlConfiguration();
        for (var e : new TreeMap<>(savedMap).entrySet()) {
            outMap.set("glyphs." + e.getKey(), (int) e.getValue());
        }
        try {
            outMap.save(mapFile());
        } catch (IOException ex) {
            plugin.getLogger().warning("[Packs] Could not save .glyph-map.yml: " + ex.getMessage());
        }

        // Collect all files for the resource pack zip
        TreeMap<String, byte[]> zipEntries = new TreeMap<>();

        // 1. Copy everything in plugins/PiCore/assets/
        int assetCount = 0;
        Path assetsRoot = aDir.toPath();
        try {
            if (Files.isDirectory(assetsRoot)) {
                List<Path> all = new ArrayList<>();
                try (var stream = Files.walk(assetsRoot)) {
                    stream.filter(Files::isRegularFile).forEach(all::add);
                }
                for (Path p : all) {
                    String rel = assetsRoot.relativize(p).toString().replace('\\', '/');
                    String target = rel.equalsIgnoreCase("pack.png") ? "pack.png" : "assets/" + rel;
                    zipEntries.put(target, Files.readAllBytes(p));
                    assetCount++;
                }
            }
        } catch (IOException ex) {
            return new BuildResult(false, null, packId, 0, 0, "Failed scanning assets/: " + ex.getMessage());
        }

        // 1b. Merge external pack folders listed in packs.compiler.merge-folders (e.g. entrance-pack, lens-pack)
        Map<String, OverlayEntry> mergedOverlays = new LinkedHashMap<>();
        List<String> mergeFolders = plugin.getConfig().getStringList("packs.compiler.merge-folders");
        for (String rawFolder : mergeFolders) {
            if (rawFolder == null || rawFolder.isBlank()) continue;
            File mf = new File(rawFolder.trim());
            if (!mf.isAbsolute()) mf = new File(plugin.getDataFolder(), rawFolder.trim());
            try {
                mf = mf.getCanonicalFile();
            } catch (IOException ignored) {
                continue;
            }
            if (!mf.isDirectory()) continue;
            Map<String, OverlayEntry> declared = parseMcmetaOverlays(new File(mf, "pack.mcmeta"));
            File[] topChildren = mf.listFiles();
            if (topChildren == null) continue;
            for (File child : topChildren) {
                if (!child.isDirectory()) continue;
                String name = child.getName();
                if (name.equalsIgnoreCase("assets")) {
                    assetCount += copyDirIntoZip(child.toPath(), "assets/", zipEntries, false);
                } else if (new File(child, "assets").isDirectory()) {
                    // Versioned pack overlay directory (e.g. pixelutilities_portal_75_88/)
                    int copied = copyDirIntoZip(child.toPath(), name + "/", zipEntries, false);
                    assetCount += copied;
                    if (copied > 0) {
                        OverlayEntry ov = declared.get(name);
                        if (ov == null) {
                            Matcher m = OVERLAY_RANGE.matcher(name);
                            int minF = m.matches() ? Integer.parseInt(m.group(1)) : 65;
                            int maxF = m.matches() ? Integer.parseInt(m.group(2)) : 99;
                            ov = new OverlayEntry(name, minF, maxF);
                        }
                        mergedOverlays.put(name, ov);
                    }
                }
            }
        }

        // Update in-memory registry even if no glyphs/assets exist yet
        glyphs.clear();
        glyphs.putAll(loaded);

        if (loaded.isEmpty() && assetCount == 0) {
            return new BuildResult(true, null, packId, 0, 0,
                    "No glyphs or assets found yet in plugins/PiCore/glyphs/ or plugins/PiCore/assets/.");
        }

        // 2. Generate font JSONs grouped by target font
        Map<String, List<GlyphDef>> byFont = new LinkedHashMap<>();
        byFont.computeIfAbsent("minecraft:default", k -> new ArrayList<>());
        for (GlyphDef g : loaded.values()) {
            byFont.computeIfAbsent(g.font(), k -> new ArrayList<>()).add(g);
        }

        for (var fe : byFont.entrySet()) {
            String fontKey = fe.getKey();
            int colon = fontKey.indexOf(':');
            String fNs = colon > 0 ? fontKey.substring(0, colon) : "minecraft";
            String fName = colon > 0 ? fontKey.substring(colon + 1) : fontKey;
            boolean isDefault = "minecraft".equals(fNs) && "default".equals(fName);

            StringBuilder json = new StringBuilder();
            json.append("{\n  \"providers\": [\n");
            List<String> providers = new ArrayList<>();

            // Space provider in minecraft:default for %picore_space_<px>%
            if (isDefault) {
                StringBuilder sp = new StringBuilder();
                sp.append("    {\n      \"type\": \"space\",\n      \"advances\": {\n");
                List<String> adv = new ArrayList<>();
                for (int b : SPACE_BITS) {
                    adv.add(String.format("        \"\\u%04X\": %d", (int) spaceChars.get(-b), -b));
                    adv.add(String.format("        \"\\u%04X\": %d", (int) spaceChars.get(b), b));
                }
                sp.append(String.join(",\n", adv)).append("\n      }\n    }");
                providers.add(sp.toString());
            }

            for (GlyphDef g : fe.getValue()) {
                providers.add(
                        "    {\n"
                                + "      \"type\": \"bitmap\",\n"
                                + "      \"file\": \"" + escapeJson(g.textureRef()) + "\",\n"
                                + "      \"ascent\": " + g.ascent() + ",\n"
                                + "      \"height\": " + g.height() + ",\n"
                                + "      \"chars\": [\"" + g.unicodeEscape() + "\"]\n"
                                + "    }"
                );
            }

            json.append(String.join(",\n", providers)).append("\n  ]\n}\n");
            zipEntries.put("assets/" + fNs + "/font/" + fName + ".json", json.toString().getBytes(StandardCharsets.UTF_8));
        }

        // 3. pack.mcmeta (supports MC 1.20.3 through 26.3+, plus any merged overlays)
        StringBuilder mcmeta = new StringBuilder();
        mcmeta.append("{\n")
                .append("  \"pack\": {\n")
                .append("    \"pack_format\": 63,\n")
                .append("    \"min_format\": 22,\n")
                .append("    \"max_format\": 99,\n")
                .append("    \"supported_formats\": [22, 99],\n")
                .append("    \"description\": \"").append(escapeJson(description)).append("\"\n")
                .append("  }");
        if (!mergedOverlays.isEmpty()) {
            mcmeta.append(",\n  \"overlays\": {\n    \"entries\": [\n");
            List<String> ovJson = new ArrayList<>();
            for (OverlayEntry ov : mergedOverlays.values()) {
                StringBuilder oj = new StringBuilder();
                oj.append("      {\n")
                        .append("        \"directory\": \"").append(escapeJson(ov.directory())).append("\",\n");
                // MC 1.21.9+ / 26.2+ rejects the legacy "formats" key when min_format >= 65
                if (ov.minFormat() < 65) {
                    oj.append("        \"formats\": [").append(ov.minFormat()).append(", ").append(ov.maxFormat()).append("],\n");
                }
                oj.append("        \"min_format\": ").append(ov.minFormat()).append(",\n")
                        .append("        \"max_format\": ").append(ov.maxFormat()).append("\n")
                        .append("      }");
                ovJson.add(oj.toString());
            }
            mcmeta.append(String.join(",\n", ovJson)).append("\n    ]\n  }");
        }
        mcmeta.append("\n}\n");
        zipEntries.put("pack.mcmeta", mcmeta.toString().getBytes(StandardCharsets.UTF_8));

        // 4. Write deterministic zip into plugins/PiCore/packs/<pack-id>.zip
        File packsDir = new File(plugin.getDataFolder(), "packs");
        packsDir.mkdirs();
        File outZip = new File(packsDir, packId + ".zip");
        File partZip = new File(packsDir, packId + ".zip.part");      // the live zip may be downloading right now
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(partZip))) {
            for (var e : zipEntries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                ze.setTime(FIXED_ZIP_TIME);
                zos.putNextEntry(ze);
                zos.write(e.getValue());
                zos.closeEntry();
            }
        } catch (IOException ex) {
            partZip.delete();
            return new BuildResult(false, null, packId, loaded.size(), assetCount, "Failed writing zip: " + ex.getMessage());
        }
        try {
            Files.move(partZip.toPath(), outZip.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            partZip.delete();
            return new BuildResult(false, null, packId, loaded.size(), assetCount, "Failed replacing " + outZip.getName() + ": " + ex.getMessage());
        }

        return new BuildResult(true, outZip, packId, loaded.size(), assetCount,
                "Built " + outZip.getName() + " (" + (outZip.length() / 1024) + " KB, "
                        + loaded.size() + " glyph(s), " + assetCount + " asset file(s)).");
    }

    /**
     * Exports all registered glyphs + raw assets into ItemsAdder's contents layout:
     * {@code plugins/PiCore/export-itemsadder/<namespace>/{configs/glyphs.yml, resourcepack/assets/...}}.
     * Drop the exported folder straight into {@code plugins/ItemsAdder/contents/} and run {@code /iazip}.
     */
    public String exportItemsAdder(String targetNamespace) {
        if (glyphs.isEmpty() && (!assetsDir().isDirectory())) {
            return "Nothing to export yet — add glyphs or assets and run /picore packs build first.";
        }
        String ns = (targetNamespace == null || targetNamespace.isBlank())
                ? plugin.getConfig().getString("packs.compiler.default-namespace", "pixeledge").trim().toLowerCase(Locale.ROOT)
                : targetNamespace.trim().toLowerCase(Locale.ROOT);
        File exportRoot = new File(plugin.getDataFolder(), "export-itemsadder/" + ns);
        File rpAssets = new File(exportRoot, "resourcepack/assets");
        File cfgDir = new File(exportRoot, "configs");
        rpAssets.mkdirs();
        cfgDir.mkdirs();

        int copied = 0;
        Path srcAssets = assetsDir().toPath();
        try {
            if (Files.isDirectory(srcAssets)) {
                List<Path> all = new ArrayList<>();
                try (var stream = Files.walk(srcAssets)) {
                    stream.filter(Files::isRegularFile).forEach(all::add);
                }
                for (Path p : all) {
                    String rel = srcAssets.relativize(p).toString().replace('\\', '/');
                    if (rel.equalsIgnoreCase("pack.png")) continue;
                    Path dest = rpAssets.toPath().resolve(rel);
                    Files.createDirectories(dest.getParent());
                    Files.write(dest, Files.readAllBytes(p));
                    copied++;
                }
            }

            // Write ItemsAdder font_images config
            StringBuilder yml = new StringBuilder();
            yml.append("info:\n  namespace: ").append(ns).append("\nfont_images:\n");
            for (GlyphDef g : glyphs.values()) {
                String iaPath = g.relFile().endsWith(".png")
                        ? g.relFile().substring(0, g.relFile().length() - 4)
                        : g.relFile();
                yml.append("  ").append(g.id()).append(":\n");
                yml.append("    permission: \"\"\n");
                yml.append("    show_in_gui: true\n");
                yml.append("    path: \"").append(iaPath).append("\"\n");
                yml.append("    scale_ratio: ").append(g.height()).append("\n");
                yml.append("    y_position: ").append(g.ascent()).append("\n");
                yml.append("    symbol: \"").append(g.unicodeEscape()).append("\"\n");
            }
            Files.writeString(new File(cfgDir, "glyphs.yml").toPath(), yml.toString(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return "ItemsAdder export failed: " + ex.getMessage();
        }
        return "Exported " + glyphs.size() + " glyph(s) and " + copied + " asset(s) to plugins/PiCore/export-itemsadder/" + ns
                + "/ — copy into plugins/ItemsAdder/contents/" + ns + "/ and run /iazip.";
    }

    private int copyDirIntoZip(Path dir, String zipPrefix, TreeMap<String, byte[]> zipEntries, boolean overwrite) {
        int count = 0;
        try {
            List<Path> all = new ArrayList<>();
            try (var stream = Files.walk(dir)) {
                stream.filter(Files::isRegularFile).forEach(all::add);
            }
            for (Path p : all) {
                String rel = dir.relativize(p).toString().replace('\\', '/');
                String target = zipPrefix + rel;
                if (!overwrite && zipEntries.containsKey(target)) continue;
                zipEntries.put(target, Files.readAllBytes(p));
                count++;
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("[Packs] Failed reading merge folder " + dir + ": " + ex.getMessage());
        }
        return count;
    }

    private Map<String, OverlayEntry> parseMcmetaOverlays(File mcmetaFile) {
        Map<String, OverlayEntry> out = new LinkedHashMap<>();
        if (!mcmetaFile.isFile()) return out;
        try {
            String raw = Files.readString(mcmetaFile.toPath(), StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            if (!root.has("overlays") || !root.get("overlays").isJsonObject()) return out;
            JsonObject ov = root.getAsJsonObject("overlays");
            if (!ov.has("entries") || !ov.get("entries").isJsonArray()) return out;
            JsonArray entries = ov.getAsJsonArray("entries");
            for (JsonElement el : entries) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                if (!obj.has("directory")) continue;
                String dir = obj.get("directory").getAsString();
                int minF = obj.has("min_format") ? obj.get("min_format").getAsInt() : 65;
                int maxF = obj.has("max_format") ? obj.get("max_format").getAsInt() : 99;
                out.put(dir, new OverlayEntry(dir, minF, maxF));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
