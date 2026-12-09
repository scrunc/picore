package org.illustro.picore.dialog;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPong;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Pure-Java server-side GUI width detector inspired by {@code ssquadteam/kScaler}.
 *
 * <p>Uses a core {@code rendertype_text} shader (compatible with MorphicGames {@code mg_anchor}) that stalls
 * the GPU on an invisible action-bar marker when {@code 2.0 / ProjMat[0][0] < threshold}. Rapid PacketEvents
 * ping/pong bursts measure frame-time delta between NARROW and WIDE A/B blocks, and persist the calibrated
 * result in player PDC. Players can also manually toggle Wide/Compact at any time.
 */
final class PiDialogScaler {

    static final String MARKER = "\uE900";
    private static final int RED_NARROW = 241;
    private static final int RED_WIDE = 242;
    private static final int WIDTH_UNIT = 4;

    private final Plugin plugin;
    private final NamespacedKey keyFit;
    private final NamespacedKey keyStrength;
    private final NamespacedKey keyOverride;

    private final Map<UUID, Boolean> detectedNarrow = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> manualOverride = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> calibratedStrength = new ConcurrentHashMap<>();
    private final Set<UUID> probing = ConcurrentHashMap.newKeySet();

    private final Map<UUID, ProbeCollector> activeCollectors = new ConcurrentHashMap<>();
    private final AtomicInteger pingSeq = new AtomicInteger(710_000);
    private final ScheduledExecutorService worker;
    private PacketListenerAbstract pongListener;

    PiDialogScaler(Plugin plugin) {
        this.plugin = plugin;
        this.keyFit = new NamespacedKey(plugin, "ui_scale_fit");
        this.keyStrength = new NamespacedKey(plugin, "ui_scale_strength");
        this.keyOverride = new NamespacedKey(plugin, "ui_scale_override");
        this.worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "PiCore-UiScaler");
            t.setDaemon(true);
            return t;
        });
        registerPongListener();
    }

    private void registerPongListener() {
        try {
            pongListener = new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
                @Override
                public void onPacketReceive(PacketReceiveEvent event) {
                    if (event.getPacketType() != PacketType.Play.Client.PONG) return;
                    UUID uid = event.getUser().getUUID();
                    if (uid == null) return;
                    ProbeCollector col = activeCollectors.get(uid);
                    if (col == null) return;
                    WrapperPlayClientPong pong = new WrapperPlayClientPong(event);
                    col.onPong(pong.getId(), System.nanoTime());
                }
            };
            PacketEvents.getAPI().getEventManager().registerListener(pongListener);
        } catch (Throwable ignored) {
            pongListener = null;
        }
    }

    void shutdown() {
        if (pongListener != null) {
            try {
                PacketEvents.getAPI().getEventManager().unregisterListener(pongListener);
            } catch (Throwable ignored) { }
            pongListener = null;
        }
        activeCollectors.clear();
        worker.shutdownNow();
    }

    void loadPlayer(Player p) {
        PersistentDataContainer pdc = p.getPersistentDataContainer();
        Byte ov = pdc.get(keyOverride, PersistentDataType.BYTE);
        if (ov != null) manualOverride.put(p.getUniqueId(), ov != 0);
        Byte fit = pdc.get(keyFit, PersistentDataType.BYTE);
        if (fit != null) detectedNarrow.put(p.getUniqueId(), fit != 0);
        Integer str = pdc.get(keyStrength, PersistentDataType.INTEGER);
        if (str != null) calibratedStrength.put(p.getUniqueId(), str);
    }

    void unloadPlayer(UUID id) {
        probedThisSession.remove(id);
        activeCollectors.remove(id);
        probing.remove(id);
        detectedNarrow.remove(id);
        manualOverride.remove(id);
        calibratedStrength.remove(id);
    }

    boolean isNarrow(Player p) {
        Boolean ov = manualOverride.get(p.getUniqueId());
        if (ov != null) return ov;
        Boolean det = detectedNarrow.get(p.getUniqueId());
        return det != null && det;
    }

    String layoutLabel(Player p) {
        Boolean ov = manualOverride.get(p.getUniqueId());
        if (ov != null) return ov ? "COMPACT (manual)" : "WIDE (manual)";
        Boolean det = detectedNarrow.get(p.getUniqueId());
        if (det != null) return det ? "COMPACT (auto)" : "WIDE (auto)";
        return "WIDE (auto)";
    }

    void setOverride(Player p, Boolean narrow) {
        PersistentDataContainer pdc = p.getPersistentDataContainer();
        if (narrow == null) {
            manualOverride.remove(p.getUniqueId());
            pdc.remove(keyOverride);
        } else {
            manualOverride.put(p.getUniqueId(), narrow);
            pdc.set(keyOverride, PersistentDataType.BYTE, (byte) (narrow ? 1 : 0));
        }
    }

    /**
     * Runs a lightweight asynchronous A/B shader timing probe to detect if the client's scaled GUI width
     * is narrower than {@code thresholdPx}. Never interrupts gameplay; fires {@code onChange} only on change.
     */
    /** Players probed since they joined (one probe per session at most, even when it couldn't decide). */
    private final java.util.Set<UUID> probedThisSession = java.util.concurrent.ConcurrentHashMap.newKeySet();

    void probe(Player player, String namespace, int thresholdPx, Consumer<Player> onChange) {
        if (pongListener == null || !player.isOnline()) return;
        UUID id = player.getUniqueId();
        if (manualOverride.containsKey(id)) return;
        // The probe stalls the client GPU on purpose (~1 s of frame-time A/B blocks): run it only when we don't know
        // the answer yet - never again once it's stored on the player (the dialog's Shape button switches by hand)
        if (detectedNarrow.containsKey(id) || !probedThisSession.add(id)) return;
        if (!probing.add(id)) return;

        worker.execute(() -> {
            try {
                Key fontKey = Key.key(namespace, "scale");
                int green = Math.max(1, Math.min(254, thresholdPx / WIDTH_UNIT));
                int strength = calibratedStrength.getOrDefault(id, 175);
                boolean previous = isNarrow(player);

                double narrowMs = sampleBlock(player, fontKey, RED_NARROW, green, strength);
                if (narrowMs < 0) return;
                Thread.sleep(160);
                double wideMs = sampleBlock(player, fontKey, RED_WIDE, green, strength);
                if (wideMs < 0) return;

                // Clear action bar marker
                sendActionBar(player, Component.empty());

                double diff = narrowMs - wideMs;
                double base = Math.min(narrowMs, wideMs);
                double minDiff = Math.max(1.2, base * 0.10);
                if (Math.abs(diff) < minDiff) {
                    // Bump strength for next probe if GPU was too fast to stall noticeably
                    if (strength < 230) calibratedStrength.put(id, Math.min(235, strength + 15));
                    return;
                }

                boolean nowNarrow = diff > 0;
                detectedNarrow.put(id, nowNarrow);
                calibratedStrength.put(id, strength);

                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!player.isOnline()) return;
                    PersistentDataContainer pdc = player.getPersistentDataContainer();
                    pdc.set(keyFit, PersistentDataType.BYTE, (byte) (nowNarrow ? 1 : 0));
                    pdc.set(keyStrength, PersistentDataType.INTEGER, strength);
                    if (nowNarrow != previous && onChange != null && !manualOverride.containsKey(id)) {
                        onChange.accept(player);
                    }
                });
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (Throwable ignored) {
            } finally {
                activeCollectors.remove(id);
                probing.remove(id);
            }
        });
    }

    private double sampleBlock(Player player, Key fontKey, int red, int green, int strength) throws InterruptedException {
        if (!player.isOnline()) return -1;
        TextColor color = TextColor.color(red, green, Math.max(100, Math.min(245, strength)));
        Component marker = Component.text(MARKER).font(fontKey).color(color).shadowColor(ShadowColor.none());
        sendActionBar(player, marker);
        Thread.sleep(120); // warmup

        ProbeCollector col = new ProbeCollector();
        activeCollectors.put(player.getUniqueId(), col);
        try {
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(320);
            while (System.nanoTime() < end && player.isOnline()) {
                int pid = pingSeq.incrementAndGet();
                col.onPing(pid, System.nanoTime());
                PacketEvents.getAPI().getPlayerManager().sendPacket(player, new WrapperPlayServerPing(pid));
                Thread.sleep(4);
            }
            Thread.sleep(45);
        } finally {
            activeCollectors.remove(player.getUniqueId());
        }
        return col.medianRttMs();
    }

    private void sendActionBar(Player p, Component c) {
        if (p.isOnline()) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (p.isOnline()) p.sendActionBar(c);
            });
        }
    }

    /**
     * Embeds the kScaler probe font + 1.21.11 core text shader (preserving MorphicGames {@code mg_anchor})
     * inside a {@link PiGlyphPack} so no separate shader pack is needed.
     */
    static void attachShader(PiGlyphPack pack) {
        String ns = pack.namespace();
        // 1x1 white probe texture
        BufferedImage px = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        px.setRGB(0, 0, 0xFFFFFFFF);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        try {
            ImageIO.write(px, "png", baos);
        } catch (IOException ignored) { }
        pack.putExtraEntry("assets/" + ns + "/textures/dialog/probe.png", baos.toByteArray());

        JsonObject bmp = new JsonObject();
        bmp.addProperty("type", "bitmap");
        bmp.addProperty("file", ns + ":dialog/probe.png");
        bmp.addProperty("ascent", 7);
        bmp.addProperty("height", 8);
        JsonArray chars = new JsonArray();
        chars.add(MARKER);
        bmp.add("chars", chars);
        JsonArray prov = new JsonArray();
        prov.add(bmp);
        JsonObject fontRoot = new JsonObject();
        fontRoot.add("providers", prov);
        pack.putExtraEntry("assets/" + ns + "/font/scale.json", fontRoot.toString().getBytes(StandardCharsets.UTF_8));

        // 1.21.11 (pack format 75) core text shader combining mg_anchor + kScaler probe
        pack.addOverlay("picore_scaler_75", 75, 75);
        pack.putExtraEntry("picore_scaler_75/assets/minecraft/shaders/core/rendertype_text.vsh",
                SHADER_VSH_75.getBytes(StandardCharsets.UTF_8));
        pack.putExtraEntry("picore_scaler_75/assets/minecraft/shaders/core/rendertype_text.fsh",
                SHADER_FSH_75.getBytes(StandardCharsets.UTF_8));

        // 26.2 (pack format 88) core text shader combining mg_anchor + kScaler probe
        pack.addOverlay("picore_scaler_88", 88, 96);
        pack.putExtraEntry("picore_scaler_88/assets/minecraft/shaders/core/text.vsh",
                SHADER_VSH_88.getBytes(StandardCharsets.UTF_8));
        pack.putExtraEntry("picore_scaler_88/assets/minecraft/shaders/core/text.fsh",
                SHADER_FSH_88.getBytes(StandardCharsets.UTF_8));
    }

    private static final class ProbeCollector {
        private final Map<Integer, Long> sent = new ConcurrentHashMap<>();
        private final List<Double> rtts = new ArrayList<>();

        void onPing(int id, long nanos) {
            sent.put(id, nanos);
        }

        void onPong(int id, long nanos) {
            Long s = sent.remove(id);
            if (s != null) {
                double ms = (nanos - s) / 1_000_000.0;
                synchronized (rtts) { rtts.add(ms); }
            }
        }

        double medianRttMs() {
            double[] arr;
            synchronized (rtts) {
                if (rtts.size() < 6) return -1;
                arr = new double[rtts.size()];
                for (int i = 0; i < arr.length; i++) arr[i] = rtts.get(i);
            }
            Arrays.sort(arr);
            return arr[arr.length / 2];
        }
    }

    private static final String SHADER_VSH_75 = """
            #version 330

            #moj_import <minecraft:fog.glsl>
            #moj_import <minecraft:dynamictransforms.glsl>
            #moj_import <minecraft:globals.glsl>
            #moj_import <minecraft:projection.glsl>

            in vec3 Position;
            in vec4 Color;
            in vec2 UV0;
            in ivec2 UV2;

            uniform sampler2D Sampler2;

            out float sphericalVertexDistance;
            out float cylindricalVertexDistance;
            out vec4 vertexColor;
            out vec2 texCoord0;
            flat out int probeWork;

            const float MG_EDGE = 236.0;
            const float MG_MARGIN = 3.0;
            const float MG_BOTTOM = 91.0;
            vec3 mg_anchor(vec3 pos, vec4 color) {
                if (ProjMat[2][3] != 0.0) return pos;
                ivec3 c = ivec3(round(color.rgb * 255.0)) & 7;
                bool bottom = c == ivec3(3, 4, 2);
                if (c != ivec3(3, 4, 1) && !bottom) return pos;
                float cx = floor(1.0 / ProjMat[0][0]);
                float shift = cx - MG_EDGE - MG_MARGIN;
                pos.x += pos.x < cx ? -shift : shift;
                if (bottom) pos.y += floor(2.0 / abs(ProjMat[1][1])) - MG_BOTTOM;
                return pos;
            }

            // --- PiCore animated glyphs: colour #F4 ii nn = frame ii of nn at 10 fps; the other frames collapse (no fsh change)
            bool pi_anim_hidden(vec4 color, float gameTime) {
                ivec3 c = ivec3(round(color.rgb * 255.0));
                if (c.r != 244 || c.b < 2 || c.g >= c.b) return false;
                return int(mod(floor(gameTime * 12000.0), float(c.b))) != c.g;
            }
            bool pi_anim_tag(vec4 color) {
                ivec3 c = ivec3(round(color.rgb * 255.0));
                return c.r == 244 && c.b >= 2 && c.g < c.b;
            }

            void main() {
                gl_Position = ProjMat * ModelViewMat * vec4(mg_anchor(Position, Color), 1.0);

                sphericalVertexDistance = fog_spherical_distance(Position);
                cylindricalVertexDistance = fog_cylindrical_distance(Position);
                vertexColor = Color * texelFetch(Sampler2, UV2 / 16, 0);
                texCoord0 = UV0;
                if (pi_anim_tag(Color)) {
                    vertexColor = vec4(vertexColor.rgb / max(Color.rgb, vec3(1.0 / 255.0)), vertexColor.a);
                    if (pi_anim_hidden(Color, GameTime)) gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
                }
                probeWork = -1;

                ivec3 probeRgb = ivec3(round(Color.rgb * 255.0));
                if ((probeRgb.r == 241 || probeRgb.r == 242) && probeRgb.b >= 100 && ProjMat[3][3] == 1.0) {
                    bool narrow = 2.0 / ProjMat[0][0] < float(probeRgb.g) * 4.0;
                    bool hit = probeRgb.r == 241 ? narrow : !narrow;
                    probeWork = hit ? int(exp2(float(probeRgb.b) / 10.0)) : 0;
                    int corner = gl_VertexID % 4;
                    vec2 probeCorner = vec2(corner >= 2 ? 1.0 : 0.0, (corner == 1 || corner == 2) ? 1.0 : 0.0);
                    gl_Position = vec4(-1.0 + 0.03 * probeCorner.x, 1.0 - 0.03 * probeCorner.y, 0.0, 1.0);
                }
            }
""";

    private static final String SHADER_FSH_75 = """
            #version 330

            #moj_import <minecraft:fog.glsl>
            #moj_import <minecraft:dynamictransforms.glsl>

            uniform sampler2D Sampler0;

            in float sphericalVertexDistance;
            in float cylindricalVertexDistance;
            in vec4 vertexColor;
            in vec2 texCoord0;
            flat in int probeWork;

            out vec4 fragColor;

            void main() {
                if (probeWork >= 0) {
                    float acc = gl_FragCoord.x * 0.001;
                    for (int i = 0; i < probeWork; i++) {
                        acc = acc * 1.000001 + 0.5;
                    }
                    if (acc < 0.0) {
                        fragColor = vec4(acc);
                        return;
                    }
                    discard;
                }

                vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
                if (color.a < 0.1) {
                    discard;
                }
                fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance,
                        FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
            }
            """;

    private static final String SHADER_VSH_88 = """
            #version 330

            #if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
            #moj_import <minecraft:fog.glsl>
            #moj_import <minecraft:sample_lightmap.glsl>
            #endif

            #moj_import <minecraft:dynamictransforms.glsl>
            #moj_import <minecraft:globals.glsl>
            #moj_import <minecraft:projection.glsl>

            in vec3 Position;
            in vec4 Color;
            in vec2 UV0;
            #if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
            in ivec2 UV2;
            #endif

            #if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
            uniform sampler2D Sampler2;
            out float sphericalVertexDistance;
            out float cylindricalVertexDistance;
            #endif

            out vec4 vertexColor;
            out vec2 texCoord0;
            flat out int probeWork;

            const float MG_EDGE = 236.0;
            const float MG_MARGIN = 3.0;
            const float MG_BOTTOM = 91.0;
            vec3 mg_anchor(vec3 pos, vec4 color) {
                if (ProjMat[2][3] != 0.0) return pos;
                ivec3 c = ivec3(round(color.rgb * 255.0)) & 7;
                bool bottom = c == ivec3(3, 4, 2);
                if (c != ivec3(3, 4, 1) && !bottom) return pos;
                float cx = floor(1.0 / ProjMat[0][0]);
                float shift = cx - MG_EDGE - MG_MARGIN;
                pos.x += pos.x < cx ? -shift : shift;
                if (bottom) pos.y += floor(2.0 / abs(ProjMat[1][1])) - MG_BOTTOM;
                return pos;
            }

            // --- PiCore animated glyphs: colour #F4 ii nn = frame ii of nn at 10 fps; the other frames collapse (no fsh change)
            bool pi_anim_hidden(vec4 color, float gameTime) {
                ivec3 c = ivec3(round(color.rgb * 255.0));
                if (c.r != 244 || c.b < 2 || c.g >= c.b) return false;
                return int(mod(floor(gameTime * 12000.0), float(c.b))) != c.g;
            }
            bool pi_anim_tag(vec4 color) {
                ivec3 c = ivec3(round(color.rgb * 255.0));
                return c.r == 244 && c.b >= 2 && c.g < c.b;
            }

            void main() {
                gl_Position = ProjMat * ModelViewMat * vec4(mg_anchor(Position, Color), 1.0);

            #if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
                sphericalVertexDistance = fog_spherical_distance(Position);
                cylindricalVertexDistance = fog_cylindrical_distance(Position);
                vertexColor = Color * sample_lightmap(Sampler2, UV2);
            #else
                vertexColor = Color;
            #endif
                texCoord0 = UV0;
                if (pi_anim_tag(Color)) {
                    vertexColor = vec4(vertexColor.rgb / max(Color.rgb, vec3(1.0 / 255.0)), vertexColor.a);
                    if (pi_anim_hidden(Color, GameTime)) gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
                }
                probeWork = -1;
            #ifdef IS_GUI
                ivec3 probeRgb = ivec3(round(Color.rgb * 255.0));
                if ((probeRgb.r == 241 || probeRgb.r == 242) && probeRgb.b >= 100) {
                    bool narrow = 2.0 / ProjMat[0][0] < float(probeRgb.g) * 4.0;
                    bool hit = probeRgb.r == 241 ? narrow : !narrow;
                    probeWork = hit ? int(exp2(float(probeRgb.b) / 10.0)) : 0;
                    int corner = gl_VertexID % 4;
                    vec2 probeCorner = vec2(corner >= 2 ? 1.0 : 0.0, (corner == 1 || corner == 2) ? 1.0 : 0.0);
                    gl_Position = vec4(-1.0 + 0.03 * probeCorner.x, 1.0 - 0.03 * probeCorner.y, 0.0, 1.0);
                }
            #endif
            }
""";

    private static final String SHADER_FSH_88 = """
            #version 330

            #if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
            #moj_import <minecraft:fog.glsl>
            #endif

            #moj_import <minecraft:dynamictransforms.glsl>

            uniform sampler2D Sampler0;

            #if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
            in float sphericalVertexDistance;
            in float cylindricalVertexDistance;
            #endif

            in vec4 vertexColor;
            in vec2 texCoord0;
            flat in int probeWork;

            out vec4 fragColor;

            void main() {
                if (probeWork >= 0) {
                    float acc = gl_FragCoord.x * 0.001;
                    for (int i = 0; i < probeWork; i++) {
                        acc = acc * 1.000001 + 0.5;
                    }
                    if (acc < 0.0) {
                        fragColor = vec4(acc);
                        return;
                    }
                    discard;
                }

            #ifdef IS_GRAYSCALE
                vec4 texColor = texture(Sampler0, texCoord0).rrrr;
            #else
                vec4 texColor = texture(Sampler0, texCoord0);
            #endif

            #ifdef IS_SEE_THROUGH
                vec4 color = texColor * vertexColor;
            #else
                vec4 color = texColor * vertexColor * ColorModulator;
            #endif
                if (color.a < 0.1) {
                    discard;
                }

            #ifdef IS_SEE_THROUGH
                fragColor = color * ColorModulator;
            #elif defined(IS_GUI)
                fragColor = color;
            #else
                fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance,
                        FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
            #endif
            }
            """;
}
