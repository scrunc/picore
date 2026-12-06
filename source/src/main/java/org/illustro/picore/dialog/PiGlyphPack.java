package org.illustro.picore.dialog;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.kyori.adventure.key.Key;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds a Minecraft resource pack zip containing custom bitmap glyph textures, binary-shifted
 * space offsets, per-row ASCII bitmap fonts, and optional GUI-width probe shaders for {@link PiDialogCanvas}.
 *
 * <p>Textures can be supplied as PNG bytes or {@link BufferedImage} instances (procedural or extracted
 * from another pack). During priming, call {@link #glyphs} / {@link #textFont} by rendering every layout
 * once, then call {@link #seal()} and {@link #toZipBytes(String)} to publish through {@code PiPacks}.
 */
public final class PiGlyphPack {

    public static final int BASELINE = 7;
    public static final int POSITIVE_OFFSET = 0xE000;
    public static final int NEGATIVE_OFFSET = 0xE100;
    public static final int[] OFFSETS = {1024, 512, 256, 128, 64, 32, 16, 8, 4, 2, 1};

    private static final int FIRST_CHAR = 0xF0000;
    private static final int MAX_SIZE = 252;
    private static final int SPACE_ADVANCE = 4;
    private static final int MIN_FORMAT = 63;
    private static final int MAX_FORMAT = 99999;

    public record GlyphPiece(String text, int dx, int advance) { }

    private record GlyphKey(String texture, int y, Integer height) { }

    private final String namespace;
    private final PiDialogFont font;
    private final Map<String, byte[]> art = new ConcurrentHashMap<>();
    private final Map<String, BufferedImage> images = new ConcurrentHashMap<>();
    private final Map<GlyphKey, List<GlyphPiece>> glyphs = new ConcurrentHashMap<>();
    private final List<JsonObject> providers = new ArrayList<>();
    private final Map<String, byte[]> files = new TreeMap<>();
    private final Set<Integer> rows = new TreeSet<>();
    private final Map<String, byte[]> extraEntries = new TreeMap<>();
    private final List<JsonObject> overlays = new ArrayList<>();

    private final Key glyphFont;
    private final Key offsetFont;
    private int nextCodePoint = FIRST_CHAR;
    private volatile boolean sealed = false;

    public PiGlyphPack(String namespace) {
        this(namespace, PiDialogFont.bundled());
    }

    public PiGlyphPack(String namespace, PiDialogFont font) {
        this.namespace = namespace;
        this.font = font;
        this.glyphFont = Key.key(namespace, "glyphs");
        this.offsetFont = Key.key(namespace, "offset");
    }

    public String namespace() { return namespace; }
    public PiDialogFont font() { return font; }
    public Key glyphFont() { return glyphFont; }
    public Key offsetFont() { return offsetFont; }
    public boolean isSealed() { return sealed; }

    /** Registers a raw PNG texture under {@code name} (e.g. {@code "card.png"} or {@code "gun/aek_971.png"}). */
    public PiGlyphPack putPng(String name, byte[] pngBytes) {
        if (pngBytes != null && pngBytes.length > 0) {
            art.put(name, pngBytes);
            images.remove(name);
        }
        return this;
    }

    /** Registers a {@link BufferedImage} texture under {@code name}. */
    public PiGlyphPack putImage(String name, BufferedImage img) {
        if (img == null) return this;
        BufferedImage argb = toArgb(img);
        images.put(name, argb);
        art.put(name, encodePng(argb));
        return this;
    }

    /** Adds an arbitrary extra file to the generated zip (e.g. shader overlay files). */
    public PiGlyphPack putExtraEntry(String zipPath, byte[] bytes) {
        if (zipPath != null && bytes != null) extraEntries.put(zipPath, bytes);
        return this;
    }

    /** Declares a pack.mcmeta overlay entry (e.g. per-version core shader overlay). */
    public PiGlyphPack addOverlay(String directory, int minFormat, int maxFormat) {
        JsonObject entry = new JsonObject();
        // MC 1.21.9+ / 26.2+ rejects the legacy "formats" key on overlays starting from format 65+
        if (minFormat < 65) {
            JsonArray formats = new JsonArray();
            formats.add(minFormat);
            formats.add(maxFormat);
            entry.add("formats", formats);
        }
        entry.addProperty("min_format", minFormat);
        entry.addProperty("max_format", maxFormat);
        entry.addProperty("directory", directory);
        overlays.add(entry);
        return this;
    }

    public boolean has(String texture) {
        return art.containsKey(texture);
    }

    public int height(String texture, Integer overrideHeight) {
        if (overrideHeight != null) return overrideHeight;
        BufferedImage img = image(texture);
        return img == null ? 0 : img.getHeight() / density(texture);
    }

    public int width(String texture, Integer overrideHeight) {
        BufferedImage img = image(texture);
        if (img == null || img.getHeight() <= 0) return 0;
        return (int) Math.round(img.getWidth() * (double) height(texture, overrideHeight) / img.getHeight());
    }

    public synchronized List<GlyphPiece> glyphs(String texture, int y, Integer overrideHeight) {
        GlyphKey key = new GlyphKey(texture, y, overrideHeight);
        List<GlyphPiece> cached = glyphs.get(key);
        if (cached != null) return cached;
        if (sealed || !art.containsKey(texture)) return List.of();
        List<GlyphPiece> created = allocate(texture, y, overrideHeight);
        glyphs.put(key, created);
        return created;
    }

    public synchronized Key textFont(int y) {
        if (!rows.contains(y)) {
            if (sealed || y < -1) return null;
            rows.add(y);
        }
        return Key.key(namespace, "text/" + rowName(y));
    }

    public void seal() {
        this.sealed = true;
    }

    public synchronized byte[] toZipBytes(String description) {
        Map<String, byte[]> entries = new TreeMap<>();
        String assets = "assets/" + namespace;
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            entries.put(assets + "/textures/dialog/" + e.getKey(), e.getValue());
        }
        entries.put(assets + "/textures/dialog/ascii.png", PiDialogFont.asciiPng());

        JsonObject glyphRoot = new JsonObject();
        JsonArray provArr = new JsonArray();
        for (JsonObject p : providers) provArr.add(p);
        glyphRoot.add("providers", provArr);
        entries.put(assets + "/font/glyphs.json", jsonBytes(glyphRoot));
        entries.put(assets + "/font/offset.json", jsonBytes(buildOffsets()));
        for (int row : rows) {
            entries.put(assets + "/font/text/" + rowName(row) + ".json", jsonBytes(buildTextRow(row)));
        }
        entries.putAll(extraEntries);
        entries.put("pack.mcmeta", jsonBytes(buildMeta(description)));

        ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                ze.setTime(0L); // reproducible zip hash
                zos.putNextEntry(ze);
                zos.write(e.getValue());
                zos.closeEntry();
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to build PiGlyphPack zip", ex);
        }
        return baos.toByteArray();
    }

    private List<GlyphPiece> allocate(String texture, int y, Integer overrideHeight) {
        BufferedImage img = image(texture);
        if (img == null) return List.of();
        int targetH = height(texture, overrideHeight);
        if (targetH <= 0) return List.of();
        int targetW = width(texture, overrideHeight);
        if (targetW <= 0) return List.of();

        int srcW = img.getWidth();
        int srcH = img.getHeight();
        double scaleX = (double) targetW / srcW;
        double scaleY = (double) targetH / srcH;

        List<GlyphPiece> pieces = new ArrayList<>();
        // Tile into <= MAX_SIZE chunks if needed so Minecraft bitmap font ascent/height limits are never hit
        int tileSrcW = Math.max(1, (int) Math.floor(MAX_SIZE / Math.max(0.01, scaleX)));
        int tileSrcH = Math.max(1, (int) Math.floor(MAX_SIZE / Math.max(0.01, scaleY)));

        for (int sy = 0; sy < srcH; sy += tileSrcH) {
            int sh = Math.min(tileSrcH, srcH - sy);
            int topPx = (int) Math.round(sy * scaleY);
            int pieceH = Math.max(1, (int) Math.round((sy + sh) * scaleY) - topPx);
            int ascent = BASELINE - (y + topPx);
            // Minecraft requires ascent <= height; if ascent > pieceH, pad the bottom of the tile
            int paddedH = Math.max(pieceH, ascent);
            int extraSrcH = (paddedH > pieceH)
                    ? (int) Math.ceil(paddedH / scaleY)
                    : sh;

            for (int sx = 0; sx < srcW; sx += tileSrcW) {
                int sw = Math.min(tileSrcW, srcW - sx);
                int leftPx = (int) Math.round(sx * scaleX);
                BufferedImage sub = img.getSubimage(sx, sy, sw, sh);
                BufferedImage tile = (extraSrcH > sh) ? padBottom(sub, extraSrcH) : sub;

                int ow = opaqueWidth(tile);
                if (ow <= 0) continue;

                byte[] tileBytes = encodePng(tile);
                String hash = sha1Hex(tileBytes).substring(0, 12);
                String relPath = "t_" + hash + ".png";
                files.putIfAbsent(relPath, tileBytes);

                String ch = new String(Character.toChars(nextCodePoint++));
                JsonObject prov = new JsonObject();
                prov.addProperty("type", "bitmap");
                prov.addProperty("file", namespace + ":dialog/" + relPath);
                prov.addProperty("ascent", ascent);
                prov.addProperty("height", paddedH);
                JsonArray chars = new JsonArray();
                chars.add(ch);
                prov.add("chars", chars);
                providers.add(prov);

                double pScale = (double) paddedH / tile.getHeight();
                int advance = (int) (0.5 + ow * pScale) + 1;
                pieces.add(new GlyphPiece(ch, leftPx, advance));
            }
        }
        return pieces;
    }

    private BufferedImage image(String texture) {
        BufferedImage cached = images.get(texture);
        if (cached != null) return cached;
        byte[] bytes = art.get(texture);
        if (bytes == null) return null;
        try {
            BufferedImage read = ImageIO.read(new ByteArrayInputStream(bytes));
            if (read == null) return null;
            BufferedImage argb = toArgb(read);
            images.put(texture, argb);
            return argb;
        } catch (IOException e) {
            return null;
        }
    }

    private static BufferedImage toArgb(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_INT_ARGB) return src;
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }

    private static BufferedImage padBottom(BufferedImage src, int newHeight) {
        BufferedImage out = new BufferedImage(src.getWidth(), newHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return out;
    }

    private static int opaqueWidth(BufferedImage img) {
        for (int x = img.getWidth() - 1; x >= 0; x--) {
            for (int y = 0; y < img.getHeight(); y++) {
                if ((img.getRGB(x, y) >>> 24) != 0) return x + 1;
            }
        }
        return 0;
    }

    private JsonObject buildOffsets() {
        JsonObject advances = new JsonObject();
        for (int i = 0; i < OFFSETS.length; i++) {
            advances.addProperty(new String(Character.toChars(POSITIVE_OFFSET + i)), OFFSETS[i]);
            advances.addProperty(new String(Character.toChars(NEGATIVE_OFFSET + i)), -OFFSETS[i]);
        }
        JsonObject space = new JsonObject();
        space.addProperty("type", "space");
        space.add("advances", advances);
        JsonArray arr = new JsonArray();
        arr.add(space);
        JsonObject root = new JsonObject();
        root.add("providers", arr);
        return root;
    }

    private JsonObject buildTextRow(int y) {
        JsonObject spaceAdv = new JsonObject();
        spaceAdv.addProperty(" ", SPACE_ADVANCE);
        JsonObject space = new JsonObject();
        space.addProperty("type", "space");
        space.add("advances", spaceAdv);

        JsonObject bmp = new JsonObject();
        bmp.addProperty("type", "bitmap");
        bmp.addProperty("file", namespace + ":dialog/ascii.png");
        bmp.addProperty("ascent", BASELINE - y);
        JsonArray chars = new JsonArray();
        for (String r : font.rows()) chars.add(r);
        bmp.add("chars", chars);

        JsonArray arr = new JsonArray();
        arr.add(space);
        arr.add(bmp);
        JsonObject root = new JsonObject();
        root.add("providers", arr);
        return root;
    }

    private JsonObject buildMeta(String description) {
        JsonObject pack = new JsonObject();
        pack.addProperty("description", description);
        pack.addProperty("pack_format", MIN_FORMAT);
        JsonArray supported = new JsonArray();
        supported.add(MIN_FORMAT);
        supported.add(MAX_FORMAT);
        pack.add("supported_formats", supported);
        pack.addProperty("min_format", MIN_FORMAT);
        pack.addProperty("max_format", MAX_FORMAT);

        JsonObject root = new JsonObject();
        root.add("pack", pack);
        if (!overlays.isEmpty()) {
            JsonObject ov = new JsonObject();
            JsonArray arr = new JsonArray();
            for (JsonObject e : overlays) arr.add(e);
            ov.add("entries", arr);
            root.add("overlays", ov);
        }
        return root;
    }

    private static int density(String texture) {
        return texture.endsWith("_2x.png") ? 2 : 1;
    }

    private static String rowName(int y) {
        return y < 0 ? ("yn" + (-y)) : ("y" + y);
    }

    private static byte[] jsonBytes(JsonObject obj) {
        return obj.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] encodePng(BufferedImage img) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("PNG encode failed", e);
        }
    }

    private static String sha1Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
