package org.illustro.picore.replay;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.illustro.picore.utils.PiText;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * The replay hotbar. Each control is a tagged item; right-click is the main action, left-click the
 * alternate, sneak the bigger step.
 */
public final class ReplayControls {

    public static final String PLAY = "play", BACK = "back", FWD = "fwd", SPEED = "speed",
            PREV = "prev", NEXT = "next", CAMERA = "camera", TIMELINE = "timeline", EXIT = "exit";

    private final NamespacedKey key;
    private final UnaryOperator<ItemStack> tagger;

    public ReplayControls(JavaPlugin plugin) {
        this(plugin, "replay_ctl", null);
    }

    public ReplayControls(JavaPlugin plugin, String keyName) {
        this(plugin, keyName, null);
    }

    public ReplayControls(JavaPlugin plugin, String keyName, UnaryOperator<ItemStack> tagger) {
        this.key = new NamespacedKey(plugin, keyName);
        this.tagger = tagger;
    }

    public NamespacedKey key() { return key; }

    /** The control id of an item, or null if it isn't one of ours. */
    public String id(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING);
    }

    public void give(Player p, boolean playing, double speed, String camera) {
        var inv = p.getInventory();
        inv.setItem(0, item(playing ? Material.LIME_DYE : Material.GRAY_DYE, PLAY, playing ? "&a⏸ Pause" : "&a▶ Play", "&7Right-click to " + (playing ? "pause" : "play")));
        inv.setItem(1, item(Material.ARROW, BACK, "&e⏪ Back 10s", "&7Sneak + click: back 60s"));
        inv.setItem(2, item(Material.SPECTRAL_ARROW, FWD, "&e⏩ Forward 10s", "&7Sneak + click: forward 60s"));
        inv.setItem(3, item(Material.CLOCK, SPEED, "&b⏱ Speed x" + fmt(speed), "&7Right-click: faster", "&7Left-click: slower"));
        inv.setItem(4, item(Material.RED_DYE, PREV, "&c⏮ Previous marker", "&7Alerts, notes, clips, joins…"));
        inv.setItem(5, item(Material.ORANGE_DYE, NEXT, "&6⏭ Next marker", "&7Jumps a few seconds before it"));
        inv.setItem(6, item(Material.ENDER_EYE, CAMERA, "&d👁 Camera: &f" + camera,
                "&7Right-click: free → follow → eyes",
                "&7Left-click: switch player",
                "&7In eyes view: sneak to leave"));
        inv.setItem(7, item(Material.WRITABLE_BOOK, TIMELINE, "&f📖 Timeline", "&7Markers & jump to any moment"));
        inv.setItem(8, item(Material.BARRIER, EXIT, "&c✖ Exit replay", "&7Puts your inventory and position back"));
    }

    public ItemStack item(Material m, String id, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.displayName(PiText.component(name));
            List<Component> l = new ArrayList<>();
            for (String s : lore) l.add(PiText.component(s));
            meta.lore(l);
            meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, id);
            it.setItemMeta(meta);
        }
        return tagger != null ? tagger.apply(it) : it;
    }

    public static String fmt(double d) {
        return d == Math.floor(d) ? String.valueOf((int) d) : String.valueOf(d);
    }
}
