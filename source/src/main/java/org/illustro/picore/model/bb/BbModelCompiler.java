package org.illustro.picore.model.bb;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.illustro.picore.model.DisplayContent;
import org.illustro.picore.model.ItemContent;
import org.illustro.picore.model.MTransform;
import org.illustro.picore.model.Model;
import org.illustro.picore.model.ModelNode;
import org.illustro.picore.model.anim.ContentSwap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Compiles Blockbench {@code .bbmodel} blueprints (plus optional raw resource-pack assets)
 * into a deduplicated Minecraft resource-pack {@code .zip} and a lightweight {@code bb_manifest.json},
 * and reconstructs {@link Model} transform trees on demand with zero idle heap overhead.
 */
public final class BbModelCompiler {

    public static final String MANIFEST_ENTRY = "bb_manifest.json";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern FRAME_SUFFIX = Pattern.compile("^(.+?)_(\\d+)$");
    private static final String[] FACES = {"north", "east", "south", "west", "up", "down"};

    private BbModelCompiler() { }

    /** Configuration for compiling a folder of {@code .bbmodel} files into a pack zip. */
    public record CompileRequest(
            String namespace,
            List<Path> bbmodels,
            Map<String, byte[]> extraZipEntries,
            boolean fullbright,
            double defaultFrameSeconds
    ) { }

    private record ParsedTex(String hash, byte[] png, int uvW, int uvH, java.awt.image.BufferedImage img) { }

    /**
     * ModelEngine bone names that are never drawn: {@code hitbox} sizes the entity, {@code tag_name} anchors the
     * nametag. Their cubes are measured ({@code hitbox}) and dropped.
     */
    private static boolean isHitboxBone(String name) { return name != null && name.equalsIgnoreCase("hitbox"); }

    /** True when every face of the cube samples only fully transparent texels (ModelEngine "locator" cubes). */
    private static boolean fullyTransparent(Map<String, FaceData> faces, List<ParsedTex> textures) {
        if (faces.isEmpty()) return true;
        for (FaceData fd : faces.values()) {
            ParsedTex pt = textures.get(fd.texIdx);
            java.awt.image.BufferedImage img = pt.img();
            if (img == null) return false;                       // can't tell: keep it
            double sx = img.getWidth() / (double) pt.uvW();
            double frameH = img.getWidth() * (double) pt.uvH() / pt.uvW();
            double sy = img.getHeight() >= frameH * 2 - 0.5 ? sx : img.getHeight() / (double) pt.uvH();
            int x0 = (int) Math.floor(Math.min(fd.uv[0], fd.uv[2]) * sx), x1 = (int) Math.ceil(Math.max(fd.uv[0], fd.uv[2]) * sx);
            int y0 = (int) Math.floor(Math.min(fd.uv[1], fd.uv[3]) * sy), y1 = (int) Math.ceil(Math.max(fd.uv[1], fd.uv[3]) * sy);
            x0 = Math.max(0, Math.min(img.getWidth() - 1, x0)); y0 = Math.max(0, Math.min(img.getHeight() - 1, y0));
            x1 = Math.max(x0 + 1, Math.min(img.getWidth(), x1)); y1 = Math.max(y0 + 1, Math.min(img.getHeight(), y1));
            for (int y = y0; y < y1; y++) {
                for (int x = x0; x < x1; x++) {
                    if ((img.getRGB(x, y) >>> 24) != 0) return false;
                }
            }
        }
        return true;
    }

    private static java.awt.image.BufferedImage decodePng(byte[] png) {
        if (png == null || png.length == 0) return null;
        try { return javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png)); }
        catch (IOException | RuntimeException e) { return null; }
    }

    private record CubeData(
            String uuid,
            double[] from,
            double[] to,
            double[] origin,
            double[] rot,
            boolean visible,
            Map<String, FaceData> faces
    ) { }

    private record FaceData(double[] uv, int texIdx, int rot) { }

    private static final class BoneNode {
        String uuid;
        String name;
        double[] origin = new double[]{0, 0, 0};
        double[] rot = new double[]{0, 0, 0};
        boolean visible = true;
        final List<String> cubeUuids = new ArrayList<>();
        final List<BoneNode> children = new ArrayList<>();
    }

    /**
     * Compiles all requested {@code .bbmodel} files and extra zip entries into {@code outZip}.
     * Deduplicates textures and identical bone item models across frames/models.
     */
    public static void compileToZip(CompileRequest req, Path outZip) throws IOException {
        Files.createDirectories(outZip.getParent());
        String ns = sanitize(req.namespace());
        Map<String, byte[]> entries = new LinkedHashMap<>();
        if (req.extraZipEntries() != null) entries.putAll(req.extraZipEntries());

        if (!entries.containsKey("pack.mcmeta")) {
            JsonObject meta = new JsonObject();
            JsonObject pack = new JsonObject();
            pack.addProperty("pack_format", 46);
            JsonArray sup = new JsonArray();
            sup.add(46); sup.add(255);
            pack.add("supported_formats", sup);
            pack.addProperty("min_format", 46);
            pack.addProperty("max_format", 255);
            pack.addProperty("description", ns + " (PiCore BbModel Pack)");
            meta.add("pack", pack);
            entries.put("pack.mcmeta", GSON.toJson(meta).getBytes(StandardCharsets.UTF_8));
        }

        // Compile each .bbmodel into intermediate bone records, deduplicating textures & models by hash
        Map<String, String> writtenTexHashes = new HashMap<>();
        Map<String, String> writtenModelJsonToId = new HashMap<>();
        List<JsonObject> rawModels = new ArrayList<>();

        for (Path bbPath : req.bbmodels()) {
            JsonObject root;
            try (var reader = Files.newBufferedReader(bbPath, StandardCharsets.UTF_8)) {
                root = JsonParser.parseReader(reader).getAsJsonObject();
            }
            String fileBase = bbPath.getFileName().toString();
            if (fileBase.endsWith(".bbmodel")) fileBase = fileBase.substring(0, fileBase.length() - 8);
            String modelId = sanitize(fileBase);

            JsonObject compiled = compileSingle(ns, modelId, root, entries, writtenTexHashes, writtenModelJsonToId, req.fullbright());
            rawModels.add(compiled);
        }

        // Collapse numbered frame sequences (e.g. vfx_hellflare_burst_1..7) into a single animated sequence model
        // alongside individual access if needed.
        JsonObject manifest = buildManifest(ns, rawModels, req.defaultFrameSeconds() > 0 ? req.defaultFrameSeconds() : 0.05);
        entries.put(MANIFEST_ENTRY, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));

        Path tmp = outZip.resolveSibling(outZip.getFileName() + ".tmp");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp))) {
            for (var e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                zos.putNextEntry(ze);
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        Files.move(tmp, outZip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Compiles all {@code .bbmodel} files under {@code bbDir} (recursively) into an unpacked
     * resource-pack folder {@code outDir}, preserving any existing non-{@code bb} entries under {@code outDir}.
     */
    public static void compileIntoDirectory(String namespace, Path bbDir, Path outDir,
                                            boolean fullbright, double defaultFrameSeconds) throws IOException {
        List<Path> bbmodels = new ArrayList<>();
        try (var stream = Files.walk(bbDir)) {
            stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".bbmodel"))
                    .sorted()
                    .forEach(bbmodels::add);
        }
        Path tmpZip = Files.createTempFile("picore-bb-", ".zip");
        try {
            compileToZip(new CompileRequest(namespace, bbmodels, Map.of(), fullbright, defaultFrameSeconds), tmpZip);
            try (ZipFile zf = new ZipFile(tmpZip.toFile())) {
                var en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry ze = en.nextElement();
                    if (ze.isDirectory()) continue;
                    String name = ze.getName();
                    // Do not clobber a custom pack.mcmeta if already present in outDir
                    Path target = outDir.resolve(name).normalize();
                    if (!target.startsWith(outDir.normalize())) continue;
                    if ("pack.mcmeta".equals(name) && Files.exists(target)) continue;
                    Files.createDirectories(target.getParent());
                    try (InputStream in = zf.getInputStream(ze)) {
                        Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } finally {
            Files.deleteIfExists(tmpZip);
        }
    }

    /** CLI entry point: {@code <namespace> <bbmodelsDir> <outZipOrDir> [frameSeconds]} */
    public static void main(String[] args) throws IOException {
        if (args.length < 3) {
            System.err.println("Usage: BbModelCompiler <namespace> <bbmodelsDir> <outZipOrDir> [frameSeconds]");
            System.exit(2);
        }
        String ns = args[0];
        Path bbDir = Path.of(args[1]);
        Path out = Path.of(args[2]);
        double frameSec = args.length >= 4 ? Double.parseDouble(args[3]) : 0.05;
        if (out.toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            List<Path> bbmodels = new ArrayList<>();
            try (var stream = Files.walk(bbDir)) {
                stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".bbmodel"))
                        .sorted()
                        .forEach(bbmodels::add);
            }
            compileToZip(new CompileRequest(ns, bbmodels, Map.of(), true, frameSec), out);
        } else {
            compileIntoDirectory(ns, bbDir, out, true, frameSec);
        }
        System.out.println("Compiled BbModel bundle '" + ns + "' -> " + out);
    }

    private static JsonObject compileSingle(
            String ns,
            String modelId,
            JsonObject bb,
            Map<String, byte[]> entries,
            Map<String, String> writtenTexHashes,
            Map<String, String> writtenModelJsonToId,
            boolean fullbright
    ) {
        int resW = bb.has("resolution") ? bb.getAsJsonObject("resolution").get("width").getAsInt() : 16;
        int resH = bb.has("resolution") ? bb.getAsJsonObject("resolution").get("height").getAsInt() : 16;

        // 1. Textures
        List<ParsedTex> textures = new ArrayList<>();
        if (bb.has("textures")) {
            for (JsonElement te : bb.getAsJsonArray("textures")) {
                JsonObject t = te.getAsJsonObject();
                String src = t.has("source") ? t.get("source").getAsString() : "";
                byte[] png = decodeDataUri(src);
                int uvW = t.has("uv_width") ? t.get("uv_width").getAsInt() : resW;
                int uvH = t.has("uv_height") ? t.get("uv_height").getAsInt() : resH;
                String hash = sha256Short(png);
                if (png.length > 0 && !writtenTexHashes.containsKey(hash)) {
                    writtenTexHashes.put(hash, hash);
                    entries.put("assets/" + ns + "/textures/item/bb/" + hash + ".png", png);
                    // Blockbench animated texture (frames stacked vertically): Minecraft needs a .png.mcmeta
                    int w = t.has("width") ? t.get("width").getAsInt() : 0, h = t.has("height") ? t.get("height").getAsInt() : 0;
                    int frameH = w > 0 ? Math.round(w * (float) uvH / Math.max(1, uvW)) : 0;
                    if (frameH > 0 && h >= frameH * 2 && h % frameH == 0) {
                        int ft = t.has("frame_time") ? Math.max(1, t.get("frame_time").getAsInt()) : 1;
                        boolean interp = t.has("frame_interpolate") && t.get("frame_interpolate").getAsBoolean();
                        String meta = "{\"animation\":{\"frametime\":" + ft + (interp ? ",\"interpolate\":true" : "")
                                + (frameH != w ? ",\"width\":" + w + ",\"height\":" + frameH : "") + "}}";
                        entries.put("assets/" + ns + "/textures/item/bb/" + hash + ".png.mcmeta", meta.getBytes(StandardCharsets.UTF_8));
                    }
                }
                textures.add(new ParsedTex(hash, png, Math.max(1, uvW), Math.max(1, uvH), decodePng(png)));
            }
        }

        // 2. Elements (cubes)
        Map<String, CubeData> cubes = new LinkedHashMap<>();
        if (bb.has("elements")) {
            for (JsonElement ee : bb.getAsJsonArray("elements")) {
                JsonObject el = ee.getAsJsonObject();
                if (el.has("type") && !"cube".equals(el.get("type").getAsString())) continue;
                boolean vis = !el.has("visibility") || el.get("visibility").getAsBoolean();
                String uuid = el.get("uuid").getAsString();
                double[] from = vec3(el, "from", 0, 0, 0);
                double[] to = vec3(el, "to", 0, 0, 0);
                double[] origin = vec3(el, "origin", 0, 0, 0);
                double[] rot = vec3(el, "rotation", 0, 0, 0);
                Map<String, FaceData> faces = new LinkedHashMap<>();
                if (el.has("faces")) {
                    JsonObject fObj = el.getAsJsonObject("faces");
                    for (String face : FACES) {
                        if (!fObj.has(face)) continue;
                        JsonObject f = fObj.getAsJsonObject(face);
                        if (!f.has("texture") || f.get("texture").isJsonNull()) continue;
                        int texIdx = f.get("texture").getAsInt();
                        if (texIdx < 0 || texIdx >= textures.size()) continue;
                        double[] uv = vec4(f, "uv");
                        int fRot = f.has("rotation") ? f.get("rotation").getAsInt() : 0;
                        faces.put(face, new FaceData(uv, texIdx, fRot));
                    }
                }
                if (vis && fullyTransparent(faces, textures)) vis = false;   // invisible locator: no display entity
                cubes.put(uuid, new CubeData(uuid, from, to, origin, rot, vis, faces));
            }
        }

        // 3. Groups / Outliner (handles both Blockbench 4.x inline and 5.0 groups[]+outliner[])
        Map<String, JsonObject> groupMeta = new HashMap<>();
        if (bb.has("groups")) {
            for (JsonElement ge : bb.getAsJsonArray("groups")) {
                JsonObject g = ge.getAsJsonObject();
                if (g.has("uuid")) groupMeta.put(g.get("uuid").getAsString(), g);
            }
        }

        BoneNode rootBone = new BoneNode();
        rootBone.uuid = "__root__";
        rootBone.name = "root";
        if (bb.has("outliner")) {
            for (JsonElement oe : bb.getAsJsonArray("outliner")) {
                parseOutlinerChild(oe, rootBone, groupMeta);
            }
        }

        // 4. Emit MC item models per bone & serialize manifest node tree
        JsonObject treeJson = serializeBone(ns, rootBone, null, cubes, textures, entries, writtenModelJsonToId);

        // 5. Animations
        JsonArray animsJson = new JsonArray();
        if (bb.has("animations")) {
            for (JsonElement ae : bb.getAsJsonArray("animations")) {
                JsonObject a = ae.getAsJsonObject();
                JsonObject outA = new JsonObject();
                outA.addProperty("name", a.has("name") ? a.get("name").getAsString().toLowerCase(Locale.ROOT) : "animation");
                outA.addProperty("loop", a.has("loop") ? a.get("loop").getAsString().toLowerCase(Locale.ROOT) : "once");
                outA.addProperty("length", a.has("length") ? a.get("length").getAsDouble() : 0.0);
                // Blockbench "override": the animation replaces lower layers on the bones it animates instead of adding
                outA.addProperty("override", a.has("override") && a.get("override").isJsonPrimitive() && a.get("override").getAsBoolean());

                JsonObject outAnimators = new JsonObject();
                JsonArray events = new JsonArray();
                if (a.has("animators")) {
                    for (var entry : a.getAsJsonObject("animators").entrySet()) {
                        String boneUuid = entry.getKey();
                        JsonObject animator = entry.getValue().getAsJsonObject();
                        if (!animator.has("keyframes") || animator.getAsJsonArray("keyframes").size() == 0) continue;
                        if ("effect".equals(animator.has("type") ? animator.get("type").getAsString() : "")
                                || "effects".equals(boneUuid)) {
                            // timeline keyframes ("mm:<skill>", "pi:<skill>" ...) become animation events
                            for (JsonElement ke : animator.getAsJsonArray("keyframes")) {
                                JsonObject kf = ke.getAsJsonObject();
                                if (!"timeline".equals(kf.has("channel") ? kf.get("channel").getAsString() : "")) continue;
                                if (!kf.has("data_points")) continue;
                                for (JsonElement dpe : kf.getAsJsonArray("data_points")) {
                                    JsonObject dp = dpe.getAsJsonObject();
                                    String script = dp.has("script") ? dp.get("script").getAsString().trim() : "";
                                    if (script.isEmpty()) continue;
                                    for (String line : script.split("[\\r\\n;]+")) {
                                        if (line.isBlank()) continue;
                                        JsonObject ev = new JsonObject();
                                        ev.addProperty("t", round4(kf.get("time").getAsDouble()));
                                        ev.addProperty("script", line.trim());
                                        events.add(ev);
                                    }
                                }
                            }
                            continue;
                        }

                        JsonObject ch = new JsonObject();
                        JsonArray posArr = new JsonArray();
                        JsonArray rotArr = new JsonArray();
                        JsonArray sclArr = new JsonArray();

                        List<JsonObject> kfs = new ArrayList<>();
                        for (JsonElement ke : animator.getAsJsonArray("keyframes")) kfs.add(ke.getAsJsonObject());
                        kfs.sort(Comparator.comparingDouble(k -> k.get("time").getAsDouble()));

                        for (JsonObject kf : kfs) {
                            String channel = kf.has("channel") ? kf.get("channel").getAsString() : "";
                            double time = kf.get("time").getAsDouble();
                            String interp = kf.has("interpolation") ? kf.get("interpolation").getAsString() : "linear";
                            double[] vals = extractDataPoint(kf, "scale".equals(channel) ? 1.0 : 0.0);
                            if ("position".equals(channel)) {
                                vals[0] /= 16.0; vals[1] /= 16.0; vals[2] /= 16.0;
                            }
                            JsonObject kOut = new JsonObject();
                            kOut.addProperty("t", round4(time));
                            kOut.addProperty("x", round4(vals[0]));
                            kOut.addProperty("y", round4(vals[1]));
                            kOut.addProperty("z", round4(vals[2]));
                            if (!"linear".equals(interp)) kOut.addProperty("i", interp);
                            switch (channel) {
                                case "position" -> posArr.add(kOut);
                                case "rotation" -> rotArr.add(kOut);
                                case "scale" -> sclArr.add(kOut);
                            }
                        }
                        if (posArr.size() > 0) ch.add("p", posArr);
                        if (rotArr.size() > 0) ch.add("r", rotArr);
                        if (sclArr.size() > 0) ch.add("s", sclArr);
                        if (ch.size() > 0) outAnimators.add(boneUuid, ch);
                    }
                }
                outA.add("animators", outAnimators);
                if (!events.isEmpty()) outA.add("events", events);
                animsJson.add(outA);
            }
        }

        JsonObject modelObj = new JsonObject();
        modelObj.addProperty("id", modelId);
        modelObj.addProperty("fullbright", fullbright);
        double[] hb = hitboxSize(rootBone, cubes);
        if (hb != null) {
            JsonArray hba = new JsonArray();
            hba.add(round4(hb[0]));
            hba.add(round4(hb[1]));
            modelObj.add("hitbox", hba);
        }
        modelObj.add("root", treeJson);
        modelObj.add("animations", animsJson);
        return modelObj;
    }

    /** {width, height} in blocks of the cubes in the first {@code hitbox} bone (ModelEngine convention), or null. */
    private static double[] hitboxSize(BoneNode bone, Map<String, CubeData> cubes) {
        if (isHitboxBone(bone.name) && !bone.cubeUuids.isEmpty()) {
            double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
            double[] hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
            boolean any = false;
            for (String cu : bone.cubeUuids) {
                CubeData c = cubes.get(cu);
                if (c == null) continue;
                any = true;
                for (int a = 0; a < 3; a++) {
                    lo[a] = Math.min(lo[a], Math.min(c.from[a], c.to[a]));
                    hi[a] = Math.max(hi[a], Math.max(c.from[a], c.to[a]));
                }
            }
            if (any) return new double[]{Math.max(hi[0] - lo[0], hi[2] - lo[2]) / 16.0, (hi[1] - lo[1]) / 16.0};
        }
        for (BoneNode c : bone.children) {
            double[] r = hitboxSize(c, cubes);
            if (r != null) return r;
        }
        return null;
    }

    private static void parseOutlinerChild(JsonElement oe, BoneNode parent, Map<String, JsonObject> groupMeta) {
        if (oe.isJsonPrimitive()) {
            parent.cubeUuids.add(oe.getAsString());
            return;
        }
        if (!oe.isJsonObject()) return;
        JsonObject o = oe.getAsJsonObject();
        String uuid = o.has("uuid") ? o.get("uuid").getAsString() : "";
        JsonObject meta = groupMeta.getOrDefault(uuid, o);

        BoneNode bone = new BoneNode();
        bone.uuid = uuid;
        bone.name = meta.has("name") ? meta.get("name").getAsString() : uuid;
        bone.origin = vec3(meta, "origin", 0, 0, 0);
        bone.rot = vec3(meta, "rotation", 0, 0, 0);
        bone.visible = !meta.has("visibility") || meta.get("visibility").getAsBoolean();

        if (o.has("children")) {
            for (JsonElement ce : o.getAsJsonArray("children")) {
                parseOutlinerChild(ce, bone, groupMeta);
            }
        }
        parent.children.add(bone);
    }

    private static JsonObject serializeBone(
            String ns,
            BoneNode bone,
            BoneNode parent,
            Map<String, CubeData> cubes,
            List<ParsedTex> textures,
            Map<String, byte[]> entries,
            Map<String, String> writtenModelJsonToId
    ) {
        double px = parent == null ? 0.0 : parent.origin[0];
        double py = parent == null ? 0.0 : parent.origin[1];
        double pz = parent == null ? 0.0 : parent.origin[2];

        double localX = (bone.origin[0] - px) / 16.0;
        double localY = (bone.origin[1] - py) / 16.0;
        double localZ = (bone.origin[2] - pz) / 16.0;

        String itemKey = null;
        double fitScale = 1.0;

        if (bone.visible && !bone.cubeUuids.isEmpty() && !isHitboxBone(bone.name)) {
            List<CubeData> visCubes = new ArrayList<>();
            for (String cu : bone.cubeUuids) {
                CubeData c = cubes.get(cu);
                if (c != null && c.visible && !c.faces.isEmpty()) visCubes.add(c);
            }
            if (!visCubes.isEmpty()) {
                double maxDist = 0.0;
                for (CubeData c : visCubes) {
                    for (int axis = 0; axis < 3; axis++) {
                        maxDist = Math.max(maxDist, Math.abs(c.from[axis] - bone.origin[axis]));
                        maxDist = Math.max(maxDist, Math.abs(c.to[axis] - bone.origin[axis]));
                    }
                }
                if (maxDist > 24.0) {
                    fitScale = maxDist / 24.0;
                }

                JsonObject mcModel = new JsonObject();
                JsonObject texMap = new JsonObject();
                Map<Integer, String> localTexKeys = new LinkedHashMap<>();
                JsonArray elements = new JsonArray();

                for (CubeData c : visCubes) {
                    JsonObject el = new JsonObject();
                    JsonArray from = new JsonArray();
                    JsonArray to = new JsonArray();
                    for (int a = 0; a < 3; a++) {
                        from.add(round4(8.0 + (c.from[a] - bone.origin[a]) / fitScale));
                        to.add(round4(8.0 + (c.to[a] - bone.origin[a]) / fitScale));
                    }
                    el.add("from", from);
                    el.add("to", to);

                    // Cube single-axis rotation
                    int rotAxis = -1;
                    double rotAngle = 0;
                    for (int a = 0; a < 3; a++) {
                        if (Math.abs(c.rot[a]) > 1e-4) {
                            rotAxis = a;
                            rotAngle = c.rot[a];
                            break;
                        }
                    }
                    if (rotAxis >= 0) {
                        JsonObject rObj = new JsonObject();
                        rObj.addProperty("angle", round4(rotAngle));
                        rObj.addProperty("axis", rotAxis == 0 ? "x" : (rotAxis == 1 ? "y" : "z"));
                        JsonArray orig = new JsonArray();
                        for (int a = 0; a < 3; a++) orig.add(round4(8.0 + (c.origin[a] - bone.origin[a]) / fitScale));
                        rObj.add("origin", orig);
                        el.add("rotation", rObj);
                    }

                    JsonObject facesOut = new JsonObject();
                    for (var fe : c.faces.entrySet()) {
                        FaceData fd = fe.getValue();
                        ParsedTex pt = textures.get(fd.texIdx);
                        String tk = localTexKeys.computeIfAbsent(fd.texIdx, idx -> {
                            String id = String.valueOf(localTexKeys.size());
                            texMap.addProperty(id, ns + ":item/bb/" + pt.hash);
                            return id;
                        });
                        JsonObject fOut = new JsonObject();
                        JsonArray uvArr = new JsonArray();
                        uvArr.add(round4(fd.uv[0] * 16.0 / pt.uvW));
                        uvArr.add(round4(fd.uv[1] * 16.0 / pt.uvH));
                        uvArr.add(round4(fd.uv[2] * 16.0 / pt.uvW));
                        uvArr.add(round4(fd.uv[3] * 16.0 / pt.uvH));
                        fOut.add("uv", uvArr);
                        fOut.addProperty("texture", "#" + tk);
                        if (fd.rot != 0) fOut.addProperty("rotation", fd.rot);
                        facesOut.add(fe.getKey(), fOut);
                    }
                    el.add("faces", facesOut);
                    elements.add(el);
                }

                mcModel.add("textures", texMap);
                mcModel.add("elements", elements);
                byte[] modelBytes = GSON.toJson(mcModel).getBytes(StandardCharsets.UTF_8);
                String modelHash = sha256Short(modelBytes);
                itemKey = writtenModelJsonToId.computeIfAbsent(modelHash, h -> {
                    String path = "bb/" + h;
                    entries.put("assets/" + ns + "/models/" + path + ".json", modelBytes);
                    JsonObject itemDef = new JsonObject();
                    JsonObject inner = new JsonObject();
                    inner.addProperty("type", "minecraft:model");
                    inner.addProperty("model", ns + ":" + path);
                    itemDef.add("model", inner);
                    entries.put("assets/" + ns + "/items/" + path + ".json", GSON.toJson(itemDef).getBytes(StandardCharsets.UTF_8));
                    return path;
                });
            }
        }

        JsonObject node = new JsonObject();
        node.addProperty("uuid", bone.uuid);
        node.addProperty("name", bone.name);
        node.addProperty("tx", round4(localX));
        node.addProperty("ty", round4(localY));
        node.addProperty("tz", round4(localZ));
        node.addProperty("rx", round4(bone.rot[0]));
        node.addProperty("ry", round4(bone.rot[1]));
        node.addProperty("rz", round4(bone.rot[2]));
        if (fitScale != 1.0) node.addProperty("fs", round4(fitScale));
        if (itemKey != null) node.addProperty("item", itemKey);

        JsonArray ch = new JsonArray();
        for (BoneNode c : bone.children) {
            if (!c.visible && c.children.isEmpty()) continue;
            ch.add(serializeBone(ns, c, bone, cubes, textures, entries, writtenModelJsonToId));
        }
        if (ch.size() > 0) node.add("children", ch);
        return node;
    }

    private static JsonObject buildManifest(String ns, List<JsonObject> rawModels, double defaultFrameSeconds) {
        Map<String, JsonObject> byId = new LinkedHashMap<>();
        for (JsonObject m : rawModels) byId.put(m.get("id").getAsString(), m);

        // Detect numbered frame sequences <base>_1 .. <base>_N
        Map<String, List<Map.Entry<Integer, JsonObject>>> seqCandidates = new LinkedHashMap<>();
        for (JsonObject m : rawModels) {
            String id = m.get("id").getAsString();
            Matcher mat = FRAME_SUFFIX.matcher(id);
            if (mat.matches()) {
                String base = mat.group(1);
                int idx = Integer.parseInt(mat.group(2));
                seqCandidates.computeIfAbsent(base, k -> new ArrayList<>()).add(Map.entry(idx, m));
            }
        }

        JsonObject out = new JsonObject();
        out.addProperty("namespace", ns);
        JsonObject modelsOut = new JsonObject();
        for (JsonObject m : rawModels) modelsOut.add(m.get("id").getAsString(), m);

        JsonObject seqOut = new JsonObject();
        for (var e : seqCandidates.entrySet()) {
            List<Map.Entry<Integer, JsonObject>> list = e.getValue();
            if (list.size() < 2) continue;
            list.sort(Comparator.comparingInt(Map.Entry::getKey));
            if (list.get(0).getKey() != 1) continue;
            // Verify contiguous 1..N
            boolean contiguous = true;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).getKey() != i + 1) { contiguous = false; break; }
            }
            if (!contiguous) continue;
            JsonObject seq = new JsonObject();
            seq.addProperty("frameSeconds", defaultFrameSeconds);
            JsonArray frames = new JsonArray();
            for (var item : list) frames.add(item.getValue().get("id").getAsString());
            seq.add("frames", frames);
            seqOut.add(e.getKey(), seq);
        }

        out.add("models", modelsOut);
        out.add("sequences", seqOut);
        return out;
    }

    // ------------------------------------------------------------------ runtime loading

    /**
     * Reads {@code bb_manifest.json} from a compiled zip pack and builds reusable {@link Model} objects.
     * Callers may pass only the model IDs they need, or {@code null} to load all models + sequences in the pack.
     */
    public static Map<String, Model> loadModelsFromZip(Path zipPath) throws IOException {
        try (ZipFile zf = new ZipFile(zipPath.toFile())) {
            ZipEntry ze = zf.getEntry(MANIFEST_ENTRY);
            if (ze == null) return Map.of();
            JsonObject manifest;
            try (InputStream in = zf.getInputStream(ze);
                 var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                manifest = JsonParser.parseReader(reader).getAsJsonObject();
            }
            String ns = manifest.get("namespace").getAsString();
            JsonObject modelsObj = manifest.getAsJsonObject("models");
            JsonObject seqObj = manifest.has("sequences") ? manifest.getAsJsonObject("sequences") : new JsonObject();

            Map<String, Model> result = new LinkedHashMap<>();
            for (var e : modelsObj.entrySet()) {
                String id = e.getKey();
                Model m = buildModel(ns, id, List.of(e.getValue().getAsJsonObject()), 0.05);
                result.put(id, m);
            }
            for (var e : seqObj.entrySet()) {
                String seqId = e.getKey();
                JsonObject s = e.getValue().getAsJsonObject();
                double frameSec = s.has("frameSeconds") ? s.get("frameSeconds").getAsDouble() : 0.05;
                List<JsonObject> frames = new ArrayList<>();
                for (JsonElement fe : s.getAsJsonArray("frames")) {
                    JsonObject fm = modelsObj.getAsJsonObject(fe.getAsString());
                    if (fm != null) frames.add(fm);
                }
                if (!frames.isEmpty()) {
                    result.put(seqId, buildModel(ns, seqId, frames, frameSec));
                }
            }
            return result;
        }
    }

    private static Model buildModel(String ns, String id, List<JsonObject> frames, double frameSeconds) {
        JsonObject primary = frames.get(0);
        boolean fullbright = !primary.has("fullbright") || primary.get("fullbright").getAsBoolean();

        // Collect frame node maps by bone path (uuid -> node across frames)
        List<Map<String, JsonObject>> frameNodes = new ArrayList<>(frames.size());
        for (JsonObject f : frames) {
            Map<String, JsonObject> map = new HashMap<>();
            indexBones(f.getAsJsonObject("root"), "", map);
            frameNodes.add(map);
        }

        // Collect animations from primary (and fallback to frame 0's animations under "always" + named states)
        Map<String, Map<String, KeyframeAnimator>> animsByBone = parseAnimations(primary);

        ModelNode root = buildRuntimeNode(ns, primary.getAsJsonObject("root"), "", frameNodes, animsByBone, frameSeconds, fullbright, false);
        Model model = new Model(id, root).animations(parseAnimInfo(primary));
        if (primary.has("hitbox") && primary.get("hitbox").isJsonArray()) {
            JsonArray hb = primary.getAsJsonArray("hitbox");
            if (hb.size() >= 2) model.hitbox(hb.get(0).getAsDouble(), hb.get(1).getAsDouble());
        }
        return model;
    }

    private static Map<String, Model.AnimInfo> parseAnimInfo(JsonObject modelJson) {
        Map<String, Model.AnimInfo> out = new LinkedHashMap<>();
        if (!modelJson.has("animations")) return out;
        for (JsonElement ae : modelJson.getAsJsonArray("animations")) {
            JsonObject a = ae.getAsJsonObject();
            String state = a.get("name").getAsString().toLowerCase(Locale.ROOT);
            KeyframeAnimator.LoopMode loop = switch (a.get("loop").getAsString().toLowerCase(Locale.ROOT)) {
                case "loop" -> KeyframeAnimator.LoopMode.LOOP;
                case "hold" -> KeyframeAnimator.LoopMode.HOLD;
                default -> KeyframeAnimator.LoopMode.ONCE;
            };
            boolean override = a.has("override") && a.get("override").getAsBoolean();
            List<Model.AnimEvent> events = new ArrayList<>();
            if (a.has("events")) {
                for (JsonElement ee : a.getAsJsonArray("events")) {
                    JsonObject ev = ee.getAsJsonObject();
                    events.add(new Model.AnimEvent(ev.get("t").getAsDouble(), ev.get("script").getAsString()));
                }
                events.sort(Comparator.comparingDouble(Model.AnimEvent::time));
            }
            out.put(state, new Model.AnimInfo(state, a.get("length").getAsDouble(), loop, override, events));
        }
        return out;
    }

    private static void indexBones(JsonObject node, String path, Map<String, JsonObject> out) {
        out.put(path, node);
        if (node.has("children")) {
            JsonArray arr = node.getAsJsonArray("children");
            for (int i = 0; i < arr.size(); i++) {
                JsonObject c = arr.get(i).getAsJsonObject();
                String name = c.has("name") ? c.get("name").getAsString() : "b";
                indexBones(c, path + "/" + i + ":" + name, out);
            }
        }
    }

    private static ModelNode buildRuntimeNode(
            String ns,
            JsonObject nodeJson,
            String path,
            List<Map<String, JsonObject>> frameNodes,
            Map<String, Map<String, KeyframeAnimator>> animsByBone,
            double frameSeconds,
            boolean fullbright,
            boolean underHead
    ) {
        String name = nodeJson.has("name") ? nodeJson.get("name").getAsString() : "b";
        String lname = name.toLowerCase(Locale.ROOT);
        // ModelEngine: h_/hi_ bones follow the head; only the outermost one turns (the rest inherit it)
        boolean head = !underHead && (lname.startsWith("h_") || lname.startsWith("hi_"));
        String uuid = nodeJson.get("uuid").getAsString();

        float tx = nodeJson.get("tx").getAsFloat();
        float ty = nodeJson.get("ty").getAsFloat();
        float tz = nodeJson.get("tz").getAsFloat();
        float rx = nodeJson.get("rx").getAsFloat();
        float ry = nodeJson.get("ry").getAsFloat();
        float rz = nodeJson.get("rz").getAsFloat();
        float fs = nodeJson.has("fs") ? nodeJson.get("fs").getAsFloat() : 1.0f;

        MTransform local = MTransform.ofEulerXYZ(tx, ty, tz, fs, fs, fs, rx, ry, rz);

        DisplayContent baseContent = null;
        List<DisplayContent> swapFrames = null;
        if (nodeJson.has("item")) {
            baseContent = itemContent(ns, nodeJson.get("item").getAsString());
            if (frameNodes.size() > 1) {
                boolean differs = false;
                String firstItem = nodeJson.get("item").getAsString();
                List<DisplayContent> list = new ArrayList<>(frameNodes.size());
                for (Map<String, JsonObject> fnMap : frameNodes) {
                    JsonObject alt = fnMap.get(path);
                    String altItem = (alt != null && alt.has("item")) ? alt.get("item").getAsString() : firstItem;
                    if (!altItem.equals(firstItem)) differs = true;
                    list.add(itemContent(ns, altItem));
                }
                if (differs) swapFrames = list;
            }
        }

        ModelNode node = baseContent != null ? ModelNode.leaf(baseContent, local) : ModelNode.group(local);
        node.name(name).inheritScale(true);
        if (head) node.headBone(true);
        if (fullbright && baseContent != null) node.brightness(15);

        if (swapFrames != null) {
            double period = frameSeconds * swapFrames.size();
            node.swap("always", new ContentSwap(ContentSwap.Mode.ONCE, period, frameSeconds, swapFrames));
        }

        Map<String, KeyframeAnimator> boneAnims = animsByBone.get(uuid);
        if (boneAnims != null) {
            for (var ae : boneAnims.entrySet()) {
                node.anim(ae.getKey(), ae.getValue());
            }
        }

        if (nodeJson.has("children")) {
            JsonArray arr = nodeJson.getAsJsonArray("children");
            for (int i = 0; i < arr.size(); i++) {
                JsonObject c = arr.get(i).getAsJsonObject();
                String cname = c.has("name") ? c.get("name").getAsString() : "b";
                node.add(buildRuntimeNode(ns, c, path + "/" + i + ":" + cname, frameNodes, animsByBone, frameSeconds, fullbright,
                        underHead || head));
            }
        }
        return node;
    }

    private static Map<String, Map<String, KeyframeAnimator>> parseAnimations(JsonObject modelJson) {
        Map<String, Map<String, KeyframeAnimator>> out = new HashMap<>();
        if (!modelJson.has("animations")) return out;
        for (JsonElement ae : modelJson.getAsJsonArray("animations")) {
            JsonObject a = ae.getAsJsonObject();
            String state = a.get("name").getAsString().toLowerCase(Locale.ROOT);
            String loopStr = a.get("loop").getAsString().toLowerCase(Locale.ROOT);
            KeyframeAnimator.LoopMode loop = switch (loopStr) {
                case "loop" -> KeyframeAnimator.LoopMode.LOOP;
                case "hold" -> KeyframeAnimator.LoopMode.HOLD;
                default -> KeyframeAnimator.LoopMode.ONCE;
            };
            double len = a.get("length").getAsDouble();
            JsonObject animators = a.getAsJsonObject("animators");
            for (var entry : animators.entrySet()) {
                String boneUuid = entry.getKey();
                JsonObject ch = entry.getValue().getAsJsonObject();
                List<KeyframeAnimator.Keyframe> pos = parseChannel(ch.getAsJsonArray("p"));
                List<KeyframeAnimator.Keyframe> rot = parseChannel(ch.getAsJsonArray("r"));
                List<KeyframeAnimator.Keyframe> scl = parseChannel(ch.getAsJsonArray("s"));
                if (pos == null && rot == null && scl == null) continue;
                out.computeIfAbsent(boneUuid, k -> new HashMap<>())
                        .put(state, new KeyframeAnimator(len, loop, pos, rot, scl));
            }
        }
        return out;
    }

    private static List<KeyframeAnimator.Keyframe> parseChannel(JsonArray arr) {
        if (arr == null || arr.isEmpty()) return null;
        List<KeyframeAnimator.Keyframe> out = new ArrayList<>(arr.size());
        for (JsonElement e : arr) {
            JsonObject o = e.getAsJsonObject();
            KeyframeAnimator.Interp interp = KeyframeAnimator.Interp.LINEAR;
            if (o.has("i")) {
                String s = o.get("i").getAsString();
                if ("catmullrom".equals(s)) interp = KeyframeAnimator.Interp.CATMULLROM;
                else if ("step".equals(s)) interp = KeyframeAnimator.Interp.STEP;
            }
            out.add(new KeyframeAnimator.Keyframe(
                    o.get("t").getAsDouble(),
                    o.get("x").getAsFloat(),
                    o.get("y").getAsFloat(),
                    o.get("z").getAsFloat(),
                    interp));
        }
        return out;
    }

    private static DisplayContent itemContent(String ns, String itemPath) {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(new NamespacedKey(ns, itemPath));
            stack.setItemMeta(meta);
        }
        return new ItemContent(stack, ItemContent.context("none"), false);
    }

    // ------------------------------------------------------------------ helpers

    private static double[] vec3(JsonObject o, String key, double dx, double dy, double dz) {
        if (!o.has(key) || !o.get(key).isJsonArray()) return new double[]{dx, dy, dz};
        JsonArray a = o.getAsJsonArray(key);
        return new double[]{
                a.size() > 0 ? a.get(0).getAsDouble() : dx,
                a.size() > 1 ? a.get(1).getAsDouble() : dy,
                a.size() > 2 ? a.get(2).getAsDouble() : dz
        };
    }

    private static double[] vec4(JsonObject o, String key) {
        if (!o.has(key) || !o.get(key).isJsonArray()) return new double[]{0, 0, 16, 16};
        JsonArray a = o.getAsJsonArray(key);
        return new double[]{
                a.size() > 0 ? a.get(0).getAsDouble() : 0,
                a.size() > 1 ? a.get(1).getAsDouble() : 0,
                a.size() > 2 ? a.get(2).getAsDouble() : 16,
                a.size() > 3 ? a.get(3).getAsDouble() : 16
        };
    }

    private static double[] extractDataPoint(JsonObject kf, double def) {
        if (!kf.has("data_points") || kf.getAsJsonArray("data_points").size() == 0) {
            return new double[]{def, def, def};
        }
        JsonObject dp = kf.getAsJsonArray("data_points").get(0).getAsJsonObject();
        return new double[]{parseNum(dp.get("x"), def), parseNum(dp.get("y"), def), parseNum(dp.get("z"), def)};
    }

    private static double parseNum(JsonElement e, double def) {
        if (e == null || e.isJsonNull()) return def;
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) return e.getAsDouble();
        try { return Double.parseDouble(e.getAsString().trim()); }
        catch (NumberFormatException ex) { return def; }
    }

    private static byte[] decodeDataUri(String src) {
        if (src == null || src.isEmpty()) return new byte[0];
        int comma = src.indexOf(',');
        String b64 = comma >= 0 ? src.substring(comma + 1) : src;
        try { return Base64.getDecoder().decode(b64.trim()); }
        catch (IllegalArgumentException e) { return new byte[0]; }
    }

    private static String sha256Short(byte[] bytes) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(d).substring(0, 12);
        } catch (Exception e) {
            return Integer.toHexString(java.util.Arrays.hashCode(bytes));
        }
    }

    private static String sanitize(String raw) {
        return raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
