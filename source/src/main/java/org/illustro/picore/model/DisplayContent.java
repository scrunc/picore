package org.illustro.picore.model;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * Type-specific payload of a {@link PacketDisplay} (block, item/head/resource-pack model, or text).
 */
public interface DisplayContent {

    EntityType entityType();

    void appendMeta(List<EntityData<?>> data);

    default void appendMeta(List<EntityData<?>> data, Player viewer) {
        appendMeta(data);
    }

    default boolean centerAnchored() {
        return false;
    }

    default float[] intrinsicFill() {
        return new float[]{1f, 1f, 1f};
    }
}
