package org.illustro.picore.replay;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Marker holder for the read-only mirror of a recorded player's open menu. */
public final class ReplayMirrorHolder implements InventoryHolder {
    @Override
    public Inventory getInventory() {
        return null;
    }
}
