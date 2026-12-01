package org.illustro.picore.replay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.illustro.picore.menu.PiButton;
import org.illustro.picore.menu.PiMenu;
import org.illustro.picore.utils.PiText;

import java.util.ArrayList;
import java.util.List;

/**
 * The replay timeline — migrated to PiCore universal menu engine:
 * every marker (alerts, notes, clips, joins, world changes) as a clickable item
 * —
 * click jumps a few seconds before it. Bottom row: page arrows, jump to
 * start/end, toggle the menu
 * mirror, and a card with the suspect's client info (brand, version, mod
 * channels) from the recording.
 */
public final class TimelineMenu {

    private static final int PREV = 45, START = 46, MIRROR = 48, INFO = 49, END = 50, NEXT = 53;

    public void open(ReplayViewer v, int page) {
        SessionData d = v.data();
        List<SessionData.Marker> ms = d.markers;
        int pages = Math.max(1, (int) Math.ceil(ms.size() / 45.0));
        int pg = Math.max(0, Math.min(pages - 1, page));

        PiMenu menu = new PiMenu(
                PiText.component("&8Timeline · " + d.player + " &7(" + (pg + 1) + "/" + pages + ")"),
                6);

        for (int i = 0; i < 45; i++) {
            int n = pg * 45 + i;
            if (n >= ms.size())
                break;
            SessionData.Marker m = ms.get(n);
            boolean past = m.t() <= v.time();
            long seekTarget = m.t() - 5000;

            menu.button(i,
                    PiButton.create(item(icon(m.kind()),
                            (past ? "&7" : "&f") + ReplayViewer.clock(m.wall()) + " &8· " + m.kind(),
                            m.text() == null ? "&8(no text)" : "&f" + m.text(),
                            m.by() == null ? "" : "&7by &f" + m.by(),
                            "&8at " + ReplayViewer.fmtDur(m.t() - d.from) + " into the recording",
                            "&aClick: jump 5s before"))
                            .onClick((p, e) -> {
                                p.closeInventory();
                                v.seek(seekTarget);
                            }));
        }

        if (pg > 0) {
            menu.button(PREV, PiButton.create(item(Material.ARROW, "&7◀ Previous page"))
                    .onClick((p, e) -> open(v, pg - 1)));
        }

        if (pg < pages - 1) {
            menu.button(NEXT, PiButton.create(item(Material.ARROW, "&7Next page ▶"))
                    .onClick((p, e) -> open(v, pg + 1)));
        }

        menu.button(START,
                PiButton.create(
                        item(Material.LIME_DYE, "&aJump to start", "&7" + ReplayViewer.clock(d.startWall + d.from)))
                        .onClick((p, e) -> {
                            p.closeInventory();
                            v.seek(d.from);
                        }));

        menu.button(END,
                PiButton.create(item(Material.GRAY_DYE, "&7Jump to end", "&7" + ReplayViewer.clock(d.startWall + d.to)))
                        .onClick((p, e) -> {
                            p.closeInventory();
                            v.seek(Math.max(d.from, d.to - 5000));
                        }));

        if (d.match) {
            menu.button(MIRROR,
                    PiButton.create(item(Material.ENDER_EYE, "&bSwitch camera player",
                            "&7Cycles which match participant", "&7FOLLOW / EYES camera tracks."))
                            .onClick((p, e) -> {
                                p.closeInventory();
                                v.cycleFocus();
                            }));
        } else {
            menu.button(MIRROR,
                    PiButton.create(item(Material.CHEST, "&bMirror the suspect's menus",
                            "&7Shows every container / GUI they open", "&7on your screen as it changes. Click to toggle."))
                            .onClick((p, e) -> {
                                p.closeInventory();
                                v.toggleMenuMirror();
                            }));
        }

        menu.button(INFO, PiButton.create(clientCard(d)));

        menu.open(v.viewer);
    }

    private ItemStack clientCard(SessionData d) {
        List<String> lore = new ArrayList<>();
        if (d.match) {
            if (!d.actors.isEmpty()) {
                lore.add("&7Players:");
                for (String name : d.actors.values()) lore.add("&8 • &f" + name);
            } else {
                lore.add("&8(match replay)");
            }
            lore.add("&7Views: &f" + d.views + " &8· &7Spectators: &f" + d.spectators.size());
            if (!d.spectators.isEmpty()) {
                int n = 0;
                for (String sp : d.spectators) {
                    if (n++ >= 8) { lore.add("&8 … +" + (d.spectators.size() - 8)); break; }
                    lore.add("&8 • &7" + sp);
                }
            }
            return item(Material.NAME_TAG, "&eMatch: &f" + d.player, lore.toArray(new String[0]));
        }
        JsonObject c = d.client;
        for (String k : List.of("brand", "version", "protocol", "locale", "viewDistance", "mainHand")) {
            if (c.has(k))
                lore.add("&7" + k + ": &f" + c.get(k).getAsString());
        }
        if (c.has("channels") && c.get("channels").isJsonArray()) {
            lore.add("&7channels:");
            int n = 0;
            for (JsonElement e : c.getAsJsonArray("channels")) {
                if (n++ >= 12) {
                    lore.add("&8 …");
                    break;
                }
                lore.add("&8 • &f" + e.getAsString());
            }
        }
        if (lore.isEmpty())
            lore.add("&8(no client info recorded)");
        return item(Material.NAME_TAG, "&eClient: &f" + d.player, lore.toArray(new String[0]));
    }

    private static Material icon(String kind) {
        return switch (kind) {
            case "alert" -> Material.REDSTONE_BLOCK;
            case "money-alert" -> Material.GOLD_BLOCK;
            case "gain-after-command" -> Material.ORANGE_DYE;
            case "note" -> Material.PAPER;
            case "clip" -> Material.SHEARS;
            case "start" -> Material.LIME_DYE;
            case "end" -> Material.GRAY_DYE;
            case "world" -> Material.ENDER_PEARL;
            case "kill" -> Material.IRON_SWORD;
            case "bed" -> Material.RED_BED;
            case "round" -> Material.NETHER_STAR;
            case "win" -> Material.TOTEM_OF_UNDYING;
            default -> Material.WHITE_DYE;
        };
    }

    private static ItemStack item(Material m, String name, String... lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            meta.displayName(PiText.component(name));
            List<net.kyori.adventure.text.Component> l = new ArrayList<>();
            for (String s : lore)
                if (s != null && !s.isEmpty())
                    l.add(PiText.component(s));
            meta.lore(l);
            it.setItemMeta(meta);
        }
        return it;
    }
}
