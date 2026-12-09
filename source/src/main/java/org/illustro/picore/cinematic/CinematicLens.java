package org.illustro.picore.cinematic;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Equippable;
import net.kyori.adventure.key.Key;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Cinema "glass" drawn as camera overlays from the tour pack ({@code PiCore:cinema}, pushed per viewer by PiPacks).
 *
 * <p>The 26.2 HUD draws every equipped item's {@code equippable.camera_overlay} texture full-screen as its FIRST layer
 * (Hud.extractCameraOverlays), before boss bars, the scoreboard, titles, the action bar and chat - so those all stay
 * readable on top of the bars and fades. Each viewer gets client-only "armour" through equipment packets on their own
 * entity: HEAD = letterbox bars, CHEST = black fade, LEGS = white flash (drawn in that order: bars on top). Nothing
 * rides the camera, so nothing can flicker; viewers without the pack simply get no overlay (fades become cuts).
 */
final class CinematicLens {

    static final String PACK_ID = "cinema";
    static final int BAR_STEPS = 10, FADE_STEPS = 16;
    private static final int W = 256, H = 144;

    private final Predicate<Player> hasPack;

    // animated state (ticks on the playback's own clock)
    private double barFrom, barTo; private int barStart, barTicks;
    private double fadeFrom, fadeTo; private int fadeStart, fadeTicks;
    private int rgb;
    private final Map<UUID, int[]> sent = new HashMap<>();

    CinematicLens(Predicate<Player> hasPack, boolean black) {
        this.hasPack = hasPack;
        if (black) fadeFrom = fadeTo = 1;
    }

    void fade(int alpha, int rgb, int ticks, int now) {
        double target = Math.max(0, Math.min(255, alpha)) / 255.0;
        double current = fadeAt(now);
        if (rgb != this.rgb && current > 0.02 && target > 0) current = 0;    // new hue: start it from clear
        this.rgb = rgb;
        fadeFrom = current; fadeTo = target; fadeStart = now; fadeTicks = Math.max(0, ticks);
    }

    void letterbox(boolean on, int ticks, int now) {
        barFrom = barAt(now); barTo = on ? 1 : 0; barStart = now; barTicks = Math.max(0, ticks);
    }

    private double barAt(int now) { return lerp(barFrom, barTo, barStart, barTicks, now); }

    private double fadeAt(int now) { return lerp(fadeFrom, fadeTo, fadeStart, fadeTicks, now); }

    private static double lerp(double a, double b, int start, int ticks, int now) {
        if (ticks <= 0 || now >= start + ticks) return b;
        double t = Math.max(0, (now - start) / (double) ticks);
        t = t * t * (3 - 2 * t);
        return a + (b - a) * t;
    }

    /** Push this tick's overlay to every viewer whose state changed (and refresh every second in case of a resync). */
    void tick(int now, Collection<Player> viewers) {
        int bar = (int) Math.round(barAt(now) * BAR_STEPS);
        int fade = (int) Math.round(fadeAt(now) * FADE_STEPS);
        int black = rgb == 0xFFFFFF ? 0 : fade, white = rgb == 0xFFFFFF ? fade : 0;
        for (Player p : viewers) {
            if (!hasPack.test(p)) continue;
            int[] last = sent.get(p.getUniqueId());
            boolean changed = last == null || last[0] != bar || last[1] != black || last[2] != white;
            if (!changed && now % 20 != 0) continue;
            if (last == null || last[0] != bar || !changed) send(p, EquipmentSlot.HEAD, bar == 0 ? null : "bar_" + bar);
            if (last == null || last[1] != black || !changed) send(p, EquipmentSlot.CHEST, black == 0 ? null : "black_" + black);
            if (last == null || last[2] != white || !changed) send(p, EquipmentSlot.LEGS, white == 0 ? null : "white_" + white);
            sent.put(p.getUniqueId(), new int[]{bar, black, white});
        }
    }

    /** Give the viewer their real armour back (client view). */
    void clear(Player p) {
        if (sent.remove(p.getUniqueId()) == null) return;
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS}) send(p, slot, null);
    }

    void clearAll(Collection<Player> viewers) { for (Player p : viewers) clear(p); }

    private static void send(Player p, EquipmentSlot slot, String texture) {
        ItemStack item;
        if (texture == null) {
            item = p.getEquipment().getItem(slot);
        } else {
            item = new ItemStack(Material.PAPER);
            item.setData(DataComponentTypes.EQUIPPABLE, Equippable.equippable(slot)
                    .cameraOverlay(Key.key("picore", "cinema/" + texture)).build());
        }
        p.sendEquipmentChange(p, slot, item);
    }

    // ================================================================ the pack

    /** Writes the tour pack (bars, black and white fade steps) to {@code zip}. Deterministic, so its hash is stable. */
    static void buildPack(File zip, double barFraction) throws IOException {
        zip.getParentFile().mkdirs();
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            put(out, "pack.mcmeta", ("{\"pack\":{\"description\":\"PiCore cinema lens\",\"pack_format\":63,"
                    + "\"supported_formats\":[63,99999],\"min_format\":63,\"max_format\":99999}}").getBytes(StandardCharsets.UTF_8));
            for (int k = 1; k <= BAR_STEPS; k++) {
                BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
                int bar = (int) Math.round(H * barFraction * k / (double) BAR_STEPS);
                for (int y = 0; y < H; y++) {
                    boolean on = y < bar || y >= H - bar;
                    for (int x = 0; x < W; x++) img.setRGB(x, y, on ? 0xFF000000 : 0x00000000);
                }
                put(out, "assets/picore/textures/cinema/bar_" + k + ".png", png(img));
            }
            for (int k = 1; k <= FADE_STEPS; k++) {
                int a = (int) Math.round(255.0 * k / FADE_STEPS);
                put(out, "assets/picore/textures/cinema/black_" + k + ".png", png(solid((a << 24))));
                put(out, "assets/picore/textures/cinema/white_" + k + ".png", png(solid((a << 24) | 0xFFFFFF)));
            }
        }
    }

    private static BufferedImage solid(int argb) {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) img.setRGB(x, y, argb);
        return img;
    }

    private static byte[] png(BufferedImage img) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ImageIO.write(img, "png", b);
        return b.toByteArray();
    }

    private static void put(ZipOutputStream out, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(0L);                                                  // stable bytes -> stable SHA-1 -> client cache hits
        out.putNextEntry(e);
        out.write(data);
        out.closeEntry();
    }
}
