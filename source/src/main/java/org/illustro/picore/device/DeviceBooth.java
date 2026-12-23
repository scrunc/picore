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
 * Spawns zero real blocks and zero real server entities; everything is sent via PacketEvents
 * and destroyed cleanly on close.
 */
final class DeviceBooth {

    enum Choice { PC, MOBILE }
    enum Stage { SELECT, CONFIRM }

    static final int COLS = 4;
    static final int ROWS = 2;
    private static final int TILE = 128;
    private static final int W = COLS * TILE;   // 512
    private static final int H = ROWS * TILE;   // 256
    private static final int FIRST_MAP_ID = 1_910_000_000;
    private static final byte[] PALETTE = new byte[65536];
    private static int frameItemIndex = -1;

    // Button hitboxes on the 512x256 canvas: {x, y, w, h}
    private static final int[] BTN_PC      = { 36,  72, 206, 152 };
    private static final int[] BTN_MOBILE  = { 270, 72, 206, 152 };
    private static final int[] BTN_CONFIRM = { 56,  166, 190, 56 };
    private static final int[] BTN_BACK    = { 266, 166, 190, 56 };

    private final Player viewer;
    private final Location anchor;       // locked player standing location (facing SOUTH: yaw 0)
    private final Location screenTopLeft;
    private final PiCanvas canvas = new PiCanvas(W, H);
    private final int[] frameIds = new int[COLS * ROWS];
    private final byte[][] tiles = new byte[COLS * ROWS][];
    private final List<Integer> allEntityIds = new ArrayList<>();

    private Stage stage = Stage.SELECT;
    private Choice selected;
    private String hovered = "";
    private boolean open;

    DeviceBooth(Player viewer, Location anchor) {
        this.viewer = viewer;
        this.anchor = anchor.clone();
        this.anchor.setYaw(0f);
        this.anchor.setPitch(4f);
        // Screen sits 3 blocks south of player (+Z), centered horizontally (cols=4 -> x-2..x+1), eye-level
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
    Choice selected() { return selected; }
    int[] frameIds() { return frameIds; }
    boolean isOpen() { return open; }

    void open() {
        if (open) return;
        open = true;
        spawnRoomAndChassis();
        spawnScreenFrames();
        redraw(true);
    }

    void close() {
        if (!open) return;
        open = false;
        if (viewer.isOnline() && !allEntityIds.isEmpty()) {
            int[] ids = allEntityIds.stream().mapToInt(Integer::intValue).toArray();
            send(viewer, new WrapperPlayServerDestroyEntities(ids));
        }
        allEntityIds.clear();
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
     * Returns the confirmed {@link Choice} if the player clicked CONFIRM, otherwise {@code null}.
     */
    Choice handleClick() {
        if (!open || !viewer.isOnline()) return null;
        int[] px = pixelAt(viewer);
        if (px == null) return null;
        String hit = hitName(px[0], px[1]);
        if (hit.isEmpty()) return null;

        if (stage == Stage.SELECT) {
            if ("pc".equals(hit)) {
                selected = Choice.PC;
                stage = Stage.CONFIRM;
                hovered = "";
                redraw(false);
            } else if ("mobile".equals(hit)) {
                selected = Choice.MOBILE;
                stage = Stage.CONFIRM;
                hovered = "";
                redraw(false);
            }
            return null;
        } else {
            if ("confirm".equals(hit) && selected != null) {
                return selected;
            } else if ("back".equals(hit)) {
                stage = Stage.SELECT;
                selected = null;
                hovered = "";
                redraw(false);
            }
            return null;
        }
    }

    private String hitName(int x, int y) {
        if (stage == Stage.SELECT) {
            if (inside(x, y, BTN_PC)) return "pc";
            if (inside(x, y, BTN_MOBILE)) return "mobile";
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

        // Enclosed dark room shell (7x5x7) built from scaled BlockDisplays so the player sees only the studio booth
        spawnBlockDisplay(bx - 3.5, by - 0.5, bz - 3.0, 8.0f, 0.5f, 7.5f, Material.POLISHED_DEEPSLATE);   // floor
        spawnBlockDisplay(bx - 3.5, by + 4.2, bz - 3.0, 8.0f, 0.5f, 7.5f, Material.BLACK_CONCRETE);       // ceiling
        spawnBlockDisplay(bx - 3.5, by - 0.5, bz + 4.0, 8.0f, 5.2f, 0.5f, Material.BLACK_CONCRETE);       // front wall (behind machine)
        spawnBlockDisplay(bx - 3.5, by - 0.5, bz - 3.0, 8.0f, 5.2f, 0.5f, Material.BLACK_CONCRETE);       // back wall
        spawnBlockDisplay(bx - 3.5, by - 0.5, bz - 3.0, 0.5f, 5.2f, 7.5f, Material.DEEPSLATE_TILES);      // left wall
        spawnBlockDisplay(bx + 4.0, by - 0.5, bz - 3.0, 0.5f, 5.2f, 7.5f, Material.DEEPSLATE_TILES);      // right wall

        // Machine console backing + bezel around the 4x2 map screen (screen spans x: bx-2..bx+2, y: by+1..by+3, z: bz+3)
        spawnBlockDisplay(bx - 2.0, by + 1.0, bz + 3.02, 4.0f, 2.0f, 0.4f, Material.BLACK_CONCRETE);       // screen backing
        spawnBlockDisplay(bx - 2.25, by + 0.0, bz + 2.85, 4.5f, 1.0f, 0.75f, Material.POLISHED_BLACKSTONE_BRICKS); // console base
        spawnBlockDisplay(bx - 2.25, by + 3.0, bz + 2.90, 4.5f, 0.35f, 0.65f, Material.POLISHED_BLACKSTONE_BRICKS); // top header bar
        spawnBlockDisplay(bx - 2.30, by + 0.0, bz + 2.90, 0.30f, 3.35f, 0.65f, Material.CYAN_TERRACOTTA); // left frame pillar
        spawnBlockDisplay(bx + 2.00, by + 0.0, bz + 2.90, 0.30f, 3.35f, 0.65f, Material.CYAN_TERRACOTTA); // right frame pillar

        // Neon accent strips flanking the machine
        spawnBlockDisplay(bx - 2.42, by + 0.2, bz + 2.88, 0.12f, 3.0f, 0.12f, Material.SEA_LANTERN);
        spawnBlockDisplay(bx + 2.30, by + 0.2, bz + 2.88, 0.12f, 3.0f, 0.12f, Material.SEA_LANTERN);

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
                new EntityData<>(15, EntityDataTypes.BYTE, (byte) 3), // CENTER billboard
                new EntityData<>(23, EntityDataTypes.ADV_COMPONENT, title),
                new EntityData<>(25, EntityDataTypes.INT, 0x990A0E1C),
                new EntityData<>(27, EntityDataTypes.BYTE, (byte) 1)))); // shadow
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
                new EntityData<>(23, EntityDataTypes.BLOCK_STATE, state.getGlobalId()))));
    }

    // ============================ packet map screen ============================

    private void spawnScreenFrames() {
        // Screen faces NORTH (toward the player standing at smaller Z looking toward +Z)
        Location firstAnchor = screenTopLeft.clone().add(0, 0, -1);
        int itemIndex = frameItemIndex(firstAnchor);
        int direction = 2; // BlockFace.NORTH
        for (int i = 0; i < frameIds.length; i++) {
            int col = i % COLS;
            int row = i / COLS;
            // Looking SOUTH (+Z), left-to-right on the screen is +X to -X
            Location at = firstAnchor.clone().add(-col, -row, 0);
            spawn(viewer, frameIds[i], EntityTypes.ITEM_FRAME, at, direction);
            send(viewer, new WrapperPlayServerEntityMetadata(frameIds[i], List.of(
                    new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0x20), // invisible frame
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
        if (dir.getZ() <= 1e-6) return null; // looking away from +Z screen
        double planeZ = screenTopLeft.getZ(); // front face of the backing block
        double t = (planeZ - eye.getZ()) / dir.getZ();
        if (t < 0 || t > 8.0) return null;
        Vector hit = eye.add(dir.multiply(t));
        // Left edge of col 0 is screenTopLeft.x + 1, right edge of col 3 is screenTopLeft.x - 3
        double u = (screenTopLeft.getX() + 1.0 - hit.getX()) / COLS;
        // Top edge of row 0 is screenTopLeft.y + 1, bottom edge of row 1 is screenTopLeft.y - 1
        double v = (screenTopLeft.getY() + 1.0 - hit.getY()) / ROWS;
        if (u < 0 || u >= 1 || v < 0 || v >= 1) return null;
        return new int[]{(int) (u * W), (int) (v * H)};
    }

    // ============================ canvas rendering ============================

    private void redraw(boolean forceAll) {
        canvas.gradient(0, 0, W, H, 0x0B0F1E, 0x151B33);
        canvas.rect(0, 0, W, H, 3, 0x263252);

        // Top header bar
        canvas.gradient(3, 3, W - 6, 48, 0x131B36, 0x0F152B);
        canvas.fill(3, 51, W - 6, 2, 0x38BDF8);

        if (stage == Stage.SELECT) {
            canvas.textCentered(W / 2, 12, "SELECT YOUR PLATFORM", 0xFFFFFF, 2, true);
            canvas.textCentered(W / 2, 34, "&7Java Edition  -  Look at a card and Click", 0x94A3B8, 1, false);
            drawOptionCard(BTN_PC, "PC", "Desktop / Laptop", "Keyboard & Mouse",
                    0x38BDF8, 0x0C4A6E, "pc".equals(hovered), true);
            drawOptionCard(BTN_MOBILE, "MOBILE", "Pojav / Mojo Launcher", "Touch / Mobile",
                    0xC084FC, 0x4C1D95, "mobile".equals(hovered), false);
        } else {
            canvas.textCentered(W / 2, 12, "CONFIRM SELECTION", 0xFFFFFF, 2, true);
            canvas.textCentered(W / 2, 34, "&7Make sure this matches the device you play on", 0x94A3B8, 1, false);

            boolean isPc = selected == Choice.PC;
            int accent = isPc ? 0x38BDF8 : 0xC084FC;
            canvas.fill(56, 66, W - 112, 82, 0x131A30);
            canvas.rect(56, 66, W - 112, 82, 2, accent);
            if (isPc) drawPcIcon(92, 82, accent);
            else drawMobileIcon(98, 80, accent);

            canvas.text(164, 82, isPc ? "PC" : "MOBILE", 0xFFFFFF, 3, true);
            canvas.text(164, 114, isPc ? "Desktop / Laptop  (Keyboard & Mouse)" : "Pojav / Mojo Launcher  (Mobile)", 0xCBD5E1, 1, false);
            canvas.text(164, 129, "Saved to your profile for server matchmaking & UI", 0x64748B, 1, false);

            drawActionButton(BTN_CONFIRM, "CONFIRM", 0x22C55E, 0x14532D, "confirm".equals(hovered));
            drawActionButton(BTN_BACK, "BACK", 0x94A3B8, 0x1E293B, "back".equals(hovered));
        }

        push(forceAll);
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

    private void drawActionButton(int[] b, String label, int accent, int bg, boolean hover) {
        int x = b[0], y = b[1], w = b[2], h = b[3];
        canvas.gradient(x, y, w, h, hover ? accent : bg, hover ? PiCanvas.mix(accent, bg, 0.5) : 0x0F172A);
        canvas.rect(x, y, w, h, hover ? 3 : 2, hover ? 0xFFFFFF : accent);
        canvas.textCentered(x + w / 2, y + (h - PiCanvas.lineHeight(2)) / 2, label, 0xFFFFFF, 2, true);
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
