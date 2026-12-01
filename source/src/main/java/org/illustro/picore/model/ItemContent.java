package org.illustro.picore.model;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;

import java.util.List;

/**
 * An {@code item_display} payload — vanilla item, player head, {@code item_model}, or {@code custom_model_data}.
 */
public final class ItemContent implements DisplayContent {

    private static final int META_ITEM = 23;
    private static final int META_DISPLAY_TYPE = 24;

    private final ItemStack item;
    private final byte displayType;
    private final float[] fill;
    private final boolean centerAnchored;

    public ItemContent(org.bukkit.inventory.ItemStack bukkit, byte displayType) {
        this(bukkit, displayType, true);
    }

    public ItemContent(org.bukkit.inventory.ItemStack bukkit, byte displayType, boolean centerAnchored) {
        this.item = SpigotConversionUtil.fromBukkitItemStack(bukkit);
        this.displayType = displayType;
        this.centerAnchored = centerAnchored;
        this.fill = bukkit.getType() == org.bukkit.Material.PLAYER_HEAD
                ? new float[]{2f, 2f, 2f} : new float[]{1f, 1f, 1f};
    }

    public byte displayType() { return displayType; }

    public static byte context(String name) {
        if (name == null) return 8;
        return switch (name.toLowerCase()) {
            case "none" -> 0;
            case "thirdperson_lefthand" -> 1;
            case "thirdperson_righthand" -> 2;
            case "firstperson_lefthand" -> 3;
            case "firstperson_righthand" -> 4;
            case "head" -> 5;
            case "gui" -> 6;
            case "ground" -> 7;
            default -> 8; // fixed
        };
    }

    @Override
    public boolean centerAnchored() { return centerAnchored; }

    @Override
    public float[] intrinsicFill() { return fill; }

    @Override
    public EntityType entityType() { return EntityTypes.ITEM_DISPLAY; }

    @Override
    public void appendMeta(List<EntityData<?>> data) {
        data.add(new EntityData<>(META_ITEM, EntityDataTypes.ITEMSTACK, item));
        data.add(new EntityData<>(META_DISPLAY_TYPE, EntityDataTypes.BYTE, displayType));
    }
}
