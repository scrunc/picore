package org.illustro.picore.device;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.WeatherType;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapPalette;
import org.bukkit.util.Vector;
import org.illustro.picore.screen.PiCanvas;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 100% packet-level isolated dark room + interactive kiosk machine for a single player.
 * Spawns zero real blocks and zero real server entities; hides interior world blocks client-side
 * and clears client weather while open, restoring everything cleanly on close.
 */
final class DeviceBooth {

    enum Platform { PC, MOBILE }
    enum PcTier { LOW, AVERAGE, HIGH }
    enum Stage { SELECT_PLATFORM, SELECT_PC_TIER, CONFIRM }

    record Result(Platform platform, PcTier tier) {}

    static final int COLS = 4;
    static final int ROWS = 2;
    private static final int TILE = 128;
    private static final int W = COLS * TILE;   // 512
    private static final int H = ROWS * TILE;   // 256
    private static final int FIRST_MAP_ID = 1_910_000_000;
    private static final byte[] PALETTE = new byte[65536];
    private static final int FULL_BRIGHT = (15 << 4) | (15 << 20);
    private static int frameItemIndex = -1;

    // Stage 1 (SELECT_PLATFORM) hitboxes: {x, y, w, h}
    private static final int[] BTN_PC      = { 36,  72, 206, 152 };
    private static final int[] BTN_MOBILE  = { 270, 72, 206, 152 };

    // Stage 2 (SELECT_PC_TIER) hitboxes
    private static final int[] BTN_PC_LOW  = { 24,  70, 146, 122 };
    private static final int[] BTN_PC_AVG  = { 183, 70, 146, 122 };
    private static final int[] BTN_PC_HIGH = { 342, 70, 146, 122 };
    private static final int[] BTN_TIER_BACK = { 196, 204, 120, 36 };

    // Stage 3 (CONFIRM) hitboxes
    private static final int[] BTN_CONFIRM = { 56,  166, 190, 56 };
    private static final int[] BTN_BACK    = { 266, 166, 190, 56 };

    private final Player viewer;
    private final Location anchor;       // locked player standing location (facing SOUTH: yaw 0)
    private final Location screenTopLeft;
    private final PiCanvas canvas = new PiCanvas(W, H);
    private final int[] frameIds = new int[COLS * ROWS];
    private final byte[][] tiles = new byte[COLS * ROWS][];
    private final List<Integer> allEntityIds = new ArrayList<>();
    private final List<Location> maskedBlocks = new ArrayList<>();

    private Stage stage = Stage.SELECT_PLATFORM;
    private Platform selectedPlatform;
    private PcTier selectedTier;
    private String hovered = "";
    private boolean open;

    DeviceBooth(Player viewer, Location anchor) {
        this.viewer = viewer;
        this.anchor = anchor.clone();
        this.anchor.setYaw(0f);
        this.anchor.setPitch(4f);
        this.screenTopLeft = new Location(
                anchor.getWorld(),
                Math.floor(anchor.getX()) + 1.0,
                Math.floor(anchor.getY()) + 2.0,
                Math.floor(anchor.getZ()) + 3.0);
        Arrays.setAll(frameIds, i -> SpigotReflectionUtil.generateEntityId());
        for (int id : frameIds) allEntityIds.add(id);
    }

    Location anchor() { return anchor; }
    Stage stage() { return stage; }
    int[] frameIds() { return frameIds; }
    boolean isOpen() { return open; }

    void open() {
        if (open) return;
        open = true;
        maskSurroundingWorld();
        spawnRoomAndChassis();
        spawnScreenFrames();
        redraw(true);
    }

    void close() {
        if (!open) return;
        open = false;
        if (viewer.isOnline()) {
            if (!allEntityIds.isEmpty()) {
                int[] ids = allEntityIds.stream().mapToInt(Integer::intValue).toArray();
                send(viewer, new WrapperPlayServerDestroyEntities(ids));
            }
            restoreSurroundingWorld();
        }
        allEntityIds.clear();
        maskedBlocks.clear();
    }

    /** Hides interior foliage/blocks client-side and sets clear studio weather without modifying the real world. */
    private void maskSurroundingWorld() {
        World w = anchor.getWorld();
        if (w == null) return;
        int bx = (int) Math.floor(anchor.getX());
        int by = (int) Math.floor(anchor.getY());
        int bz = (int) Math.floor(anchor.getZ());
        BlockData air = Material.AIR.createBlockData();

        // Clear all non-air blocks inside the booth volume
        for (int x = bx - 4; x <= bx + 4; x++) {
            for (int y = by; y <= by + 4; y++) {
                for (int z = bz - 3; z <= bz + 4; z++) {
                    Block b = w.getBlockAt(x, y, z);
                    if (!b.getType().isAir()) {
                        Location loc = b.getLocation();
                        maskedBlocks.add(loc);
                        viewer.sendBlockChange(loc, air);
                    }
                }
            }
        }
        // Client-side invisible light blocks (level 15) so the player model & map screen are cleanly lit
        BlockData light15 = Material.LIGHT.createBlockData("[level=15]");
        int[][] lightSpots = { {bx, by + 2, bz}, {bx, by + 2, bz + 2}, {bx - 2, by + 3, bz + 1}, {bx + 2, by + 3, bz + 1} };
        for (int[] s : lightSpots) {
            Location loc = new Location(w, s[0], s[1], s[2]);
            if (!maskedBlocks.contains(loc)) maskedBlocks.add(loc);
            viewer.sendBlockChange(loc, light15);
        }
        viewer.setPlayerWeather(WeatherType.CLEAR);
        viewer.setPlayerTime(18000L, false);
    }

    private void restoreSurroundingWorld() {
        for (Location loc : maskedBlocks) {
            viewer.sendBlockChange(loc, loc.getBlock().getBlockData());
        }
        viewer.resetPlayerWeather();
        viewer.resetPlayerTime();
    }

    /** Updates hover highlight based on where the player is looking. */
    void tickHover() {
        if (!open || !viewer.isOnline()) return;
        int[] px = pixelAt(viewer);
        String now = px == null ? "" : hitName(px[0], px[1]);
        if (!now.equals(hovered)) {
            hovered = now;
            redraw(false);
        }
    }

    /**
     * Handles a click anywhere on the screen.
     * Returns the confirmed {@link Result} when CONFIRM is clicked, otherwise {@code null}.
     */
    Result handleClick() {
        if (!open || !viewer.isOnline()) return null;
        int[] px = pixelAt(viewer);
        if (px == null) return null;
        String hit = hitName(px[0], px[1]);
        if (hit.isEmpty()) return null;

        if (stage == Stage.SELECT_PLATFORM) {
            if ("pc".equals(hit)) {
                selectedPlatform = Platform.PC;
                selectedTier = null;
                stage = Stage.SELECT_PC_TIER;
                hovered = "";
                redraw(false);
            } else if ("mobile".equals(hit)) {
                selectedPlatform = Platform.MOBILE;
                selectedTier = null;
                stage = Stage.CONFIRM;
                hovered = "";
                redraw(false);
            }
            return null;
        } else if (stage == Stage.SELECT_PC_TIER) {
            switch (hit) {
                case "pc_low" -> {
                    selectedTier = PcTier.LOW;
                    stage = Stage.CONFIRM;
                    hovered = "";
                    redraw(false);
                }
                case "pc_avg" -> {
                    selectedTier = PcTier.AVERAGE;
                    stage = Stage.CONFIRM;
                    hovered = "";
                    redraw(false);
                }
                case "pc_high" -> {
                    selectedTier = PcTier.HIGH;
                    stage = Stage.CONFIRM;
                    hovered = "";
                    redraw(false);
                }
                case "tier_back" -> {
                    selectedPlatform = null;
                    selectedTier = null;
                    stage = Stage.SELECT_PLATFORM;
                    hovered = "";
                    redraw(false);
                }
            }
            return null;
        } else {
            if ("confirm".equals(hit) && selectedPlatform != null) {
                return new Result(selectedPlatform, selectedTier);
            } else if ("back".equals(hit)) {
                if (selectedPlatform == Platform.PC) {
                    stage = Stage.SELECT_PC_TIER;
                    selectedTier = null;
                } else {
                    stage = Stage.SELECT_PLATFORM;
                    selectedPlatform = null;
                }
                hovered = "";
                redraw(false);
            }
            return null;
        }
    }

    private String hitName(int x, int y) {
        if (stage == Stage.SELECT_PLATFORM) {
            if (inside(x, y, BTN_PC)) return "pc";
            if (inside(x, y, BTN_MOBILE)) return "mobile";
        } else if (stage == Stage.SELECT_PC_TIER) {
            if (inside(x, y, BTN_PC_LOW)) return "pc_low";
            if (inside(x, y, BTN_PC_AVG)) return "pc_avg";
            if (inside(x, y, BTN_PC_HIGH)) return "pc_high";
            if (inside(x, y, BTN_TIER_BACK)) return "tier_back";
        } else {
            if (inside(x, y, BTN_CONFIRM)) return "confirm";
            if (inside(x, y, BTN_BACK)) return "back";
        }
        return "";
    }

    private static boolean inside(int x, int y, int[] box) {
        return x >= box[0] && x < box[0] + box[2] && y >= box[1] && y < box[1] + box[3];
    }

    // ============================ packet room + machine chassis ============================

    private void spawnRoomAndChassis() {
        double bx = Math.floor(anchor.getX());
        double by = Math.floor(anchor.getY());
        double bz = Math.floor(anchor.getZ());

        // Clean all-concrete enclosed studio room shell (non-coplanar offsets prevent z-fighting)
        spawnBlockDisplay(bx - 3.50, by - 0.48, bz - 3.00, 8.00f, 0.50f, 7.50f, Material.GRAY_CONCRETE);      // floor (top at by+0.02)
        spawnBlockDisplay(bx - 3.50, by + 4.22, bz - 3.00, 8.00f, 0.50f, 7.50f, Material.BLACK_CONCRETE);     // ceiling
        spawnBlockDisplay(bx - 3.52, by - 0.52, bz + 4.02, 8.04f, 5.26f, 0.50f, Material.BLACK_CONCRETE);     // front wall
        spawnBlockDisplay(bx - 3.52, by - 0.52, bz - 3.02, 8.04f, 5.26f, 0.50f, Material.BLACK_CONCRETE);     // back wall
        spawnBlockDisplay(bx - 3.54, by - 0.50, bz - 3.00, 0.50f, 5.22f, 7.50f, Material.GRAY_CONCRETE);      // left wall
        spawnBlockDisplay(bx + 4.04, by - 0.50, bz - 3.00, 0.50f, 5.22f, 7.50f, Material.GRAY_CONCRETE);      // right wall

        // Studio lighting: overhead ceiling light bars + recessed side-wall light strips
        spawnBlockDisplay(bx - 2.20, by + 4.14, bz - 1.50, 0.35f, 0.08f, 4.80f, Material.SEA_LANTERN);        // ceiling left light bar
        spawnBlockDisplay(bx + 1.85, by + 4.14, bz - 1.50, 0.35f, 0.08f, 4.80f, Material.SEA_LANTERN);        // ceiling right light bar
        spawnBlockDisplay(bx - 1.60, by + 4.14, bz + 2.50, 3.20f, 0.08f, 0.35f, Material.SEA_LANTERN);        // overhead machine key light
        spawnBlockDisplay(bx - 3.02, by + 0.04, bz - 2.20, 0.08f, 0.14f, 5.80f, Material.LIGHT_BLUE_CONCRETE);// floor-left glow trim
        spawnBlockDisplay(bx + 3.94, by + 0.04, bz - 2.20, 0.08f, 0.14f, 5.80f, Material.LIGHT_BLUE_CONCRETE);// floor-right glow trim

        // All-concrete machine console backing + bezel around the 4x2 map screen
        spawnBlockDisplay(bx - 2.00, by + 1.00, bz + 3.02, 4.00f, 2.00f, 0.40f, Material.BLACK_CONCRETE);
        spawnBlockDisplay(bx - 2.00, by + 0.02, bz + 2.86, 4.00f, 0.98f, 0.72f, Material.GRAY_CONCRETE);
        spawnBlockDisplay(bx - 2.00, by + 3.00, bz + 2.90, 4.00f, 0.35f, 0.65f, Material.GRAY_CONCRETE);
        spawnBlockDisplay(bx - 2.31, by + 0.02, bz + 2.88, 0.30f, 3.34f, 0.68f, Material.CYAN_CONCRETE);
        spawnBlockDisplay(bx + 2.01, by + 0.02, bz + 2.88, 0.30f, 3.34f, 0.68f, Material.CYAN_CONCRETE);

        // Neon accent strips flanking the machine
        spawnBlockDisplay(bx - 2.44, by + 0.20, bz + 2.87, 0.12f, 3.00f, 0.12f, Material.SEA_LANTERN);
        spawnBlockDisplay(bx + 2.32, by + 0.20, bz + 2.87, 0.12f, 3.00f, 0.12f, Material.SEA_LANTERN);

        // Floating title nameplate above the machine
        int textId = SpigotReflectionUtil.generateEntityId();
        allEntityIds.add(textId);
        Location titleAt = new Location(anchor.getWorld(), bx, by + 3.65, bz + 2.95);
        spawn(viewer, textId, EntityTypes.TEXT_DISPLAY, titleAt, 0);
        Component title = Component.text("✦ ", NamedTextColor.AQUA)
                .append(Component.text("DEVICE SELECTOR", NamedTextColor.WHITE, TextDecoration.BOLD))
                .append(Component.text(" ✦", NamedTextColor.AQUA));
        send(viewer, new WrapperPlayServerEntityMetadata(textId, List.of(
                new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(1.25f, 1.25f, 1.25f)),
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3),
                new EntityData<>(16, EntityDataTypes.INT, FULL_BRIGHT),
                new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, title),
                new EntityData<>(25, EntityDataTypes.INT, 0x990A0E1C),
                new EntityData<>(27, EntityDataTypes.BYTE, (byte) 1))));
    }

    private void spawnBlockDisplay(double x, double y, double z, float sx, float sy, float sz, Material mat) {
        int id = SpigotReflectionUtil.generateEntityId();
        allEntityIds.add(id);
        Location at = new Location(anchor.getWorld(), x, y, z);
        spawn(viewer, id, EntityTypes.BLOCK_DISPLAY, at, 0);
        BlockData bd = mat.createBlockData();
        WrappedBlockState state = SpigotConversionUtil.fromBukkitBlockData(bd);
        send(viewer, new WrapperPlayServerEntityMetadata(id, List.of(
                new EntityData<>(12, EntityDataTypes.VECTOR3F, new Vector3f(sx, sy, sz)),
                new EntityData<>(16, EntityDataTypes.INT, FULL_BRIGHT),
                new EntityData<>(23, EntityDataTypes.BLOCK_STATE, state.getGlobalId()))));
    }

    // ============================ packet map screen ============================

    private void spawnScreenFrames() {
        Location firstAnchor = screenTopLeft.clone().add(0, 0, -1);
        int itemIndex = frameItemIndex(firstAnchor);
        int direction = 2; // BlockFace.NORTH
        for (int i = 0; i < frameIds.length; i++) {
            int col = i % COLS;
            int row = i / COLS;
            Location at = firstAnchor.clone().add(-col, -row, 0);
            spawn(viewer, frameIds[i], EntityTypes.ITEM_FRAME, at, direction);
            send(viewer, new WrapperPlayServerEntityMetadata(frameIds[i], List.of(
                    new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x20),
                    new EntityData<>(itemIndex, EntityDataTypes.ITEMSTACK, mapItem(i)))));
        }
    }

    private static int frameItemIndex(Location anchor) {
        if (frameItemIndex >= 0) return frameItemIndex;
        ItemFrame template = anchor.getWorld().createEntity(anchor, ItemFrame.class);
        frameItemIndex = SpigotConversionUtil.getEntityMetadata(template).stream()
                .filter(entry -> entry.getType() == EntityDataTypes.ITEMSTACK)
                .mapToInt(EntityData::getIndex)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing item-frame item metadata"));
        return frameItemIndex;
    }

    /** Intersects the player's eye ray with the virtual 4x2 screen; returns {px, py} or null. */
    int[] pixelAt(Player p) {
        if (!anchor.getWorld().equals(p.getWorld())) return null;
        Vector eye = p.getEyeLocation().toVector();
        Vector dir = p.getEyeLocation().getDirection();
        if (dir.getZ() <= 1e-6) return null;
        double planeZ = screenTopLeft.getZ();
        double t = (planeZ - eye.getZ()) / dir.getZ();
        if (t < 0 || t > 8.0) return null;
        Vector hit = eye.add(dir.multiply(t));
        double u = (screenTopLeft.getX() + 1.0 - hit.getX()) / COLS;
        double v = (screenTopLeft.getY() + 1.0 - hit.getY()) / ROWS;
        if (u < 0 || u >= 1 || v < 0 || v >= 1) return null;
        return new int[]{(int) (u * W), (int) (v * H)};
    }

    // ============================ canvas rendering ============================

    private void redraw(boolean forceAll) {
        canvas.gradient(0, 0, W, H, 0x0B0F1E, 0x151B33);
        canvas.rect(0, 0, W, H, 3, 0x263252);

        canvas.gradient(3, 3, W - 6, 48, 0x131B36, 0x0F152B);
        canvas.fill(3, 51, W - 6, 2, 0x38BDF8);

        if (stage == Stage.SELECT_PLATFORM) {
            canvas.textCentered(W / 2, 12, "SELECT YOUR PLATFORM", 0xFFFFFF, 2, true);
            canvas.textCentered(W / 2, 34, "&7Java Edition  -  Look at a card and Click", 0x94A3B8, 1, false);
            drawOptionCard(BTN_PC, "PC", "Desktop / Laptop", "Keyboard & Mouse",
                    0x38BDF8, 0x0C4A6E, "pc".equals(hovered), true);
            drawOptionCard(BTN_MOBILE, "MOBILE", "Pojav / Mojo Launcher", "Touch / Mobile",
                    0xC084FC, 0x4C1D95, "mobile".equals(hovered), false);
        } else if (stage == Stage.SELECT_PC_TIER) {
            canvas.textCentered(W / 2, 12, "SELECT YOUR PC TIER", 0xFFFFFF, 2, true);
            canvas.textCentered(W / 2, 34, "&7Helps optimize visuals & effects for your PC", 0x94A3B8, 1, false);
            drawTierCard(BTN_PC_LOW, "LOW-END", "Basic / Integrated", "Low FPS", 1,
                    0xF59E0B, 0x78350F, "pc_low".equals(hovered));
            drawTierCard(BTN_PC_AVG, "AVERAGE", "Mid-Range PC", "Smooth 60+ FPS", 2,
                    0x38BDF8, 0x0C4A6E, "pc_avg".equals(hovered));
            drawTierCard(BTN_PC_HIGH, "HIGH-END", "Gaming PC", "High FPS / Shaders", 3,
                    0x22C55E, 0x14532D, "pc_high".equals(hovered));
            drawActionButton(BTN_TIER_BACK, "BACK", 0x94A3B8, 0x1E293B, "tier_back".equals(hovered), 1);
        } else {
            canvas.textCentered(W / 2, 12, "CONFIRM SELECTION", 0xFFFFFF, 2, true);
            canvas.textCentered(W / 2, 34, "&7Make sure this matches the device you play on", 0x94A3B8, 1, false);

            boolean isPc = selectedPlatform == Platform.PC;
            int accent = !isPc ? 0xC084FC
                    : selectedTier == PcTier.LOW ? 0xF59E0B
                    : selectedTier == PcTier.HIGH ? 0x22C55E : 0x38BDF8;

            canvas.fill(56, 66, W - 112, 82, 0x131A30);
            canvas.rect(56, 66, W - 112, 82, 2, accent);
            if (isPc) drawPcIcon(86, 82, accent);
            else drawMobileIcon(94, 80, accent);

            String title = isPc ? ("PC - " + tierLabel(selectedTier)) : "MOBILE";
            String desc = isPc ? tierDesc(selectedTier) : "Pojav / Mojo Launcher  (Mobile)";
            canvas.text(158, 84, title, 0xFFFFFF, 2, true);
            canvas.text(158, 110, desc, 0xCBD5E1, 1, false);
            canvas.text(158, 126, "Saved to your player profile", 0x64748B, 1, false);

            drawActionButton(BTN_CONFIRM, "CONFIRM", 0x22C55E, 0x14532D, "confirm".equals(hovered), 2);
            drawActionButton(BTN_BACK, "BACK", 0x94A3B8, 0x1E293B, "back".equals(hovered), 2);
        }

        push(forceAll);
    }

    private static String tierLabel(PcTier tier) {
        if (tier == PcTier.LOW) return "LOW-END";
        if (tier == PcTier.HIGH) return "HIGH-END";
        return "AVERAGE";
    }

    private static String tierDesc(PcTier tier) {
        if (tier == PcTier.LOW) return "Low-End PC  (Basic / Integrated GPU)";
        if (tier == PcTier.HIGH) return "High-End PC  (Gaming / High FPS)";
        return "Average PC  (Mid-Range / Smooth 60+ FPS)";
    }

    private void drawOptionCard(int[] b, String title, String sub1, String sub2,
                                int accent, int tint, boolean hover, boolean pcIcon) {
        int x = b[0], y = b[1], w = b[2], h = b[3];
        canvas.gradient(x, y, w, h, hover ? PiCanvas.mix(tint, 0x1E293B, 0.35) : 0x11172A, 0x0D1222);
        canvas.rect(x, y, w, h, hover ? 4 : 2, hover ? 0xFFFFFF : accent);
        canvas.fill(x + 2, y + 2, w - 4, 6, accent);

        if (pcIcon) drawPcIcon(x + w / 2 - 28, y + 22, hover ? 0xFFFFFF : accent);
        else drawMobileIcon(x + w / 2 - 18, y + 18, hover ? 0xFFFFFF : accent);

        canvas.textCentered(x + w / 2, y + 84, title, 0xFFFFFF, 3, true);
        canvas.textCentered(x + w / 2, y + 114, sub1, 0xCBD5E1, 1, false);
        canvas.textCentered(x + w / 2, y + 128, hover ? "> CLICK TO SELECT <" : sub2, hover ? accent : 0x64748B, 1, false);
    }

    private void drawTierCard(int[] b, String title, String sub1, String sub2, int bars,
                              int accent, int tint, boolean hover) {
        int x = b[0], y = b[1], w = b[2], h = b[3];
        canvas.gradient(x, y, w, h, hover ? PiCanvas.mix(tint, 0x1E293B, 0.35) : 0x11172A, 0x0D1222);
        canvas.rect(x, y, w, h, hover ? 4 : 2, hover ? 0xFFFFFF : accent);
        canvas.fill(x + 2, y + 2, w - 4, 5, accent);

        // 3-bar performance meter icon
        int mx = x + w / 2 - 21;
        int my = y + 48;
        for (int i = 0; i < 3; i++) {
            int bh = 12 + i * 10;
            int col = i < bars ? (hover ? 0xFFFFFF : accent) : 0x263252;
            canvas.fill(mx + i * 16, my - bh, 10, bh, col);
        }

        canvas.textCentered(x + w / 2, y + 60, title, 0xFFFFFF, 2, true);
        canvas.textCentered(x + w / 2, y + 84, sub1, 0xCBD5E1, 1, false);
        canvas.textCentered(x + w / 2, y + 98, hover ? "> SELECT <" : sub2, hover ? accent : 0x64748B, 1, false);
    }

    private void drawActionButton(int[] b, String label, int accent, int bg, boolean hover, int scale) {
        int x = b[0], y = b[1], w = b[2], h = b[3];
        canvas.gradient(x, y, w, h, hover ? accent : bg, hover ? PiCanvas.mix(accent, bg, 0.5) : 0x0F172A);
        canvas.rect(x, y, w, h, hover ? 3 : 2, hover ? 0xFFFFFF : accent);
        canvas.textCentered(x + w / 2, y + (h - PiCanvas.lineHeight(scale)) / 2, label, 0xFFFFFF, scale, true);
    }

    private void drawPcIcon(int x, int y, int col) {
        canvas.rect(x, y, 56, 36, 3, col);
        canvas.fill(x + 5, y + 5, 46, 26, 0x0B1220);
        canvas.fill(x + 10, y + 10, 18, 3, col);
        canvas.fill(x + 10, y + 16, 30, 3, 0x64748B);
        canvas.fill(x + 10, y + 22, 22, 3, 0x64748B);
        canvas.fill(x + 23, y + 36, 10, 7, col);
        canvas.fill(x + 12, y + 43, 32, 4, col);
    }

    private void drawMobileIcon(int x, int y, int col) {
        canvas.rect(x, y, 36, 52, 3, col);
        canvas.fill(x + 4, y + 7, 28, 36, 0x0B1220);
        canvas.fill(x + 13, y + 3, 10, 2, 0x94A3B8);
        canvas.fill(x + 15, y + 46, 6, 3, col);
        canvas.fill(x + 8, y + 14, 20, 4, col);
        canvas.fill(x + 8, y + 22, 14, 3, 0x64748B);
        canvas.fill(x + 8, y + 28, 18, 3, 0x64748B);
    }

    private void push(boolean forceAll) {
        for (int i = 0; i < tiles.length; i++) {
            byte[] pixels = new byte[TILE * TILE];
            int left = (i % COLS) * TILE;
            int top = (i / COLS) * TILE;
            for (int y = 0; y < TILE; y++) {
                for (int x = 0; x < TILE; x++) {
                    pixels[y * TILE + x] = palette(canvas.get(left + x, top + y));
                }
            }
            if (!forceAll && Arrays.equals(tiles[i], pixels)) continue;
            tiles[i] = pixels;
            send(viewer, new WrapperPlayServerMapData(FIRST_MAP_ID + i, (byte) 0, false, true,
                    null, TILE, TILE, 0, 0, pixels));
        }
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static byte palette(int argb) {
        int index = ((argb & 0xF80000) >> 8) | ((argb & 0xFC00) >> 5) | ((argb & 0xF8) >> 3);
        byte color = PALETTE[index];
        if (color == 0) {
            int r = (index >> 11) & 31, g = (index >> 5) & 63, b = index & 31;
            color = MapPalette.matchColor(new Color((r << 3) | (r >> 2), (g << 2) | (g >> 4), (b << 3) | (b >> 2)));
            PALETTE[index] = color;
        }
        return color;
    }

    @SuppressWarnings("deprecation")
    private static com.github.retrooper.packetevents.protocol.item.ItemStack mapItem(int tile) {
        ItemStack stack = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) stack.getItemMeta();
        meta.setMapId(FIRST_MAP_ID + tile);
        stack.setItemMeta(meta);
        return SpigotConversionUtil.fromBukkitItemStack(stack);
    }

    private static void send(Player player, PacketWrapper<?> packet) {
        PacketEvents.getAPI().getPlayerManager().sendPacket(player, packet);
    }

    private static void spawn(Player player, int id, EntityType type, Location at, int data) {
        var pos = new com.github.retrooper.packetevents.protocol.world.Location(at.getX(), at.getY(), at.getZ(), 0, 0);
        send(player, new WrapperPlayServerSpawnEntity(id, UUID.randomUUID(), type, pos, 0, data, null));
    }
}
