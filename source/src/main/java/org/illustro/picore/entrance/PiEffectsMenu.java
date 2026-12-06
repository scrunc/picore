package org.illustro.picore.entrance;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.util.Vector;
import org.illustro.picore.menu.PiButton;
import org.illustro.picore.menu.PiLayout;
import org.illustro.picore.menu.PiMenu;
import org.illustro.picore.menu.PiPaginatedMenu;
import org.illustro.picore.utils.PiText;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Central plugin-aware Effects & Entrances menu hosted by PiCore (/effects).
 * Automatically detects MorphicGames, PixelProfiler, and PixelUtilities and lets
 * players preview in-place and equip entrance cosmetics individually per feature.
 */
public final class PiEffectsMenu implements TabExecutor, Listener {

    public enum Slot {
        DUEL("duel", "Duel Entrances", Material.GOLDEN_HELMET, "morphicgames", "duel_entrance", false),
        RTP("rtp", "RTP Effect", Material.COMPASS, "pixelprofiler", "arrival_rtp", true),
        TPA("tpa", "TPA Effect", Material.ENDER_PEARL, "pixelprofiler", "arrival_tpa", true),
        SPAWN("spawn", "Spawn Effect", Material.BEACON, "pixelprofiler", "arrival_spawn", true),
        WARP("warp", "Warp Effect", Material.ENDER_EYE, "pixelprofiler", "arrival_warp", true);

        final String id;
        final String title;
        final Material icon;
        final NamespacedKey key;
        final boolean travelOnly;

        Slot(String id, String title, Material icon, String ns, String keyName, boolean travelOnly) {
            this.id = id;
            this.title = title;
            this.icon = icon;
            this.key = new NamespacedKey(ns, keyName);
            this.travelOnly = travelOnly;
        }

        public String id() { return id; }

        public static Slot byId(String id) {
            if (id == null) return null;
            for (Slot s : values()) if (s.id.equalsIgnoreCase(id)) return s;
            return null;
        }
    }

    private final Plugin plugin;
    private final PiEntrances entrances;
    private final Map<UUID, PiEntrances.Playback> previews = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> pages = new ConcurrentHashMap<>();

    public PiEffectsMenu(Plugin plugin, PiEntrances entrances) {
        this.plugin = plugin;
        this.entrances = entrances;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getServicesManager().register(PiEffectsMenu.class, this, plugin, ServicePriority.Normal);
    }

    public static PiEffectsMenu service() {
        return Bukkit.getServicesManager().load(PiEffectsMenu.class);
    }

    public void shutdown() {
        for (var p : List.copyOf(previews.values())) {
            try { p.close(); } catch (Throwable ignored) {}
        }
        previews.clear();
        Bukkit.getServicesManager().unregister(PiEffectsMenu.class, this);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancelPreview(event.getPlayer().getUniqueId());
    }

    private void cancelPreview(UUID id) {
        var old = previews.remove(id);
        if (old != null) {
            try { old.close(); } catch (Throwable ignored) {}
        }
    }

    public boolean isSlotAvailable(Slot slot) {
        var pm = Bukkit.getPluginManager();
        return switch (slot) {
            case DUEL -> pm.isPluginEnabled("MorphicGames");
            case RTP -> moduleEnabled("PixelProfiler", "settings.modules.rtp", true);
            case TPA -> moduleEnabled("PixelProfiler", "settings.modules.tpa", true);
            case SPAWN -> moduleEnabled("PixelUtilities", "modules.spawn.enabled", true);
            case WARP -> moduleEnabled("PixelUtilities", "modules.warp.enabled", true);
        };
    }

    private static boolean moduleEnabled(String pluginName, String path, boolean def) {
        Plugin p = Bukkit.getPluginManager().getPlugin(pluginName);
        return p != null && p.isEnabled() && p.getConfig().getBoolean(path, def);
    }

    /** PixelUtilities' walk-through portal entrances (/tpportal): on only where its module is enabled. */
    private static boolean portalsAvailable(Player player) {
        return moduleEnabled("PixelUtilities", "modules.entrance.enabled", false)
                && player.hasPermission("pixelutilities.entrance");
    }

    private static PiButton portalButton() {
        return PiButton.create(Material.END_PORTAL_FRAME, "&b&lPortal Entrance",
                        "&7Open a walk-through portal for",
                        "&7/rtp and /tpa instead of an effect.",
                        "&7Pick its shape, the scene inside,",
                        "&7a screen transition and who may enter.",
                        "",
                        "&eClick to set up")
                .glow(true)
                .onClick((p, e) -> {
                    p.closeInventory();
                    p.performCommand("tpportal");
                });
    }

    private boolean isFinishersAvailable() {
        return Bukkit.getPluginManager().isPluginEnabled("MorphicGames");
    }

    public void openHub(Player player) {
        List<PiButton> items = new ArrayList<>();

        for (Slot slot : Slot.values()) {
            if (!isSlotAvailable(slot)) continue;
            EntranceStyle equipped = equipped(player, slot);
            String current = equipped != null ? equipped.title() : (slot == Slot.DUEL ? "Classic" : "Default Pillars");
            items.add(PiButton.create(slot.icon, "&6&l" + slot.title,
                            "&7Equipped: &f" + current,
                            "",
                            "&eClick to browse & equip")
                    .onClick((p, e) -> openSlot(p, slot, 0)));
        }

        if (isFinishersAvailable()) {
            items.add(PiButton.create(Material.BLAZE_POWDER, "&d&lDuel Finishers",
                            "&7Kill effects played when you",
                            "&7win or score a kill in duels.",
                            "",
                            "&eClick to browse & equip")
                    .onClick((p, e) -> {
                        p.closeInventory();
                        p.performCommand("mg effect");
                    }));
        }

        PiMenu menu = PiMenu.create("&8» &b&lEffects & Entrances", 4)
                .frame(Material.BLACK_STAINED_GLASS_PANE);

        if (items.isEmpty()) {
            menu.button(13, PiButton.create(Material.BARRIER, "&cNo Effect Modules Active",
                    "&7Install MorphicGames, PixelProfiler,",
                    "&7or PixelUtilities to customize effects."));
        } else {
            int[] centered = centeredSlots(items.size());
            for (int i = 0; i < Math.min(items.size(), centered.length); i++) {
                menu.button(centered[i], items.get(i));
            }
        }

        menu.button(31, PiButton.create(Material.BARRIER, "&cClose")
                .onClick((p, e) -> p.closeInventory()));
        if (portalsAvailable(player)) menu.button(29, portalButton());
        menu.open(player);
    }

    public boolean openSlot(Player player, String slotId) {
        Slot slot = Slot.byId(slotId);
        if (slot == null || !isSlotAvailable(slot)) return false;
        openSlot(player, slot, 0);
        return true;
    }

    public void openSlot(Player player, Slot slot, int page) {
        List<EntranceStyle> standard = new ArrayList<>();
        List<EntranceStyle> legendary = new ArrayList<>();
        for (EntranceStyle style : EntranceStyle.values()) {
            if (style == EntranceStyle.CLASSIC) continue;
            if (slot.travelOnly && !style.travelCosmetic()) continue;
            if (style.legendary()) legendary.add(style);
            else standard.add(style);
        }
        List<EntranceStyle> ordered = new ArrayList<>(standard.size() + legendary.size());
        ordered.addAll(standard);
        ordered.addAll(legendary);

        EntranceStyle eq = equipped(player, slot);

        PiButton headerBtn;
        if (slot == Slot.DUEL) {
            EntranceStyle classic = EntranceStyle.CLASSIC;
            boolean isEq = eq == null || eq == classic;
            headerBtn = PiButton.create(classic.icon(), "&6" + classic.title() + (isEq ? " &a(Equipped)" : ""),
                            "&7" + classic.description(),
                            "",
                            isEq ? "&a✔ Currently equipped" : "&a✔ Unlocked",
                            "&aRight-click &7to equip")
                    .glow(isEq)
                    .onRightClick((p, e) -> {
                        equip(p, slot, classic);
                        openSlot(p, slot, page);
                    });
        } else {
            boolean isEq = eq == null;
            headerBtn = PiButton.create(Material.SEA_LANTERN, "&bDefault Pillars" + (isEq ? " &a(Equipped)" : ""),
                            "&7Uses the standard orbiting warp pillars.",
                            "",
                            isEq ? "&a✔ Currently equipped" : "&a✔ Unlocked",
                            "&aRight-click &7to reset to default")
                    .glow(isEq)
                    .onRightClick((p, e) -> {
                        clear(p, slot);
                        openSlot(p, slot, page);
                    });
        }

        pages.put(player.getUniqueId(), page);
        PiPaginatedMenu<EntranceStyle> paged = PiPaginatedMenu.<EntranceStyle>create("&8» &6" + slot.title + " &8(%page%/%max_pages%)", PiLayout.FRAMED_6ROW,
                        style -> entranceButton(player, slot, style, eq))
                .items(ordered)
                .borderPane(Material.BLACK_STAINED_GLASS_PANE)
                .header(headerBtn)
                .onPageChange((p, newPage) -> pages.put(p.getUniqueId(), newPage))
                .onReturn(this::openHub)
                .toolbar(50, PiButton.create(Material.BARRIER, "&cClose")
                        .onClick((p, e) -> p.closeInventory()));
        if ((slot == Slot.RTP || slot == Slot.TPA) && portalsAvailable(player)) paged.toolbar(47, portalButton());
        paged.openPage(player, page);
    }

    private PiButton entranceButton(Player player, Slot slot, EntranceStyle style, EntranceStyle equipped) {
        boolean unlocked = unlocked(player, slot, style);
        boolean isEq = equipped == style;
        String tier = style.legendary()
                ? "&d★ Legendary &8· &7" + (style.duration() / 20.0) + "s"
                : style.closeUpTicks() > 0 ? "&7Standard &8· &7" + (style.duration() / 20.0) + "s" : "&7Standard &8· &7Short";
        String lockLine = isEq
                ? "&a✔ Equipped"
                : unlocked
                    ? "&a✔ Unlocked"
                    : (slot == Slot.DUEL && style == EntranceStyle.CHAMPION
                        ? "&c✖ Locked &8— &7Earn a tournament win"
                        : "&c✖ Locked &8— &7Rank unlock required");
        String equipHint = unlocked
                ? "&aRight-click &7to equip"
                : "&8Right-click unavailable (locked)";

        return PiButton.create(style.icon(), (isEq ? "&a" : unlocked ? "&6" : "&c") + style.title(),
                        "&7" + style.description(),
                        tier,
                        "",
                        lockLine,
                        "&eLeft-click &7to preview",
                        equipHint)
                .glow(isEq)
                .onLeftClick((p, e) -> previewInPlace(p, slot, style))
                .onRightClick((p, e) -> {
                    equip(p, slot, style);
                    openSlot(p, slot, pages.getOrDefault(p.getUniqueId(), 0));
                });
    }

    private void previewInPlace(Player player, Slot slot, EntranceStyle style) {
        player.closeInventory();
        cancelPreview(player.getUniqueId());

        Location eye = player.getLocation();
        Vector dir = eye.getDirection().setY(0);
        if (dir.lengthSquared() < 0.01) dir = new Vector(0, 0, 1);
        dir.normalize();

        Location at = eye.clone().add(dir.clone().multiply(3.5));
        // Face back toward the viewer
        Vector back = eye.toVector().subtract(at.toVector()).setY(0);
        if (back.lengthSquared() > 0.01) at.setDirection(back);

        var profile = (slot == Slot.DUEL && entrances.supportsAvatar(player)) ? player.getPlayerProfile() : null;
        ItemStack hand = player.getInventory().getItemInMainHand();
        ItemStack prop = profile != null ? (hand.isEmpty() ? new ItemStack(Material.IRON_SWORD) : hand.clone()) : null;
        String award = (profile != null && style == EntranceStyle.CHAMPION) ? "Champion preview" : null;

        UUID id = player.getUniqueId();
        var pb = entrances.play(plugin,
                new PiEntrances.Scene(style, at, profile, prop, award),
                () -> player.isOnline() && player.getWorld().equals(at.getWorld()) ? List.of(player) : List.of(),
                style.duration(), 0, () -> previews.remove(id));
        previews.put(id, pb);
        player.sendMessage(PiText.component("&ePreviewing &f" + style.title() + " &ein front of you."));
    }

    private EntranceStyle equipped(Player player, Slot slot) {
        String id = player.getPersistentDataContainer().get(slot.key, PersistentDataType.STRING);
        if (id == null || id.isBlank()) return null;
        EntranceStyle style = EntranceStyle.byId(id);
        return (style != null && unlocked(player, slot, style)) ? style : null;
    }

    private boolean unlocked(Player player, Slot slot, EntranceStyle style) {
        if (style == null) return false;
        if (slot == Slot.DUEL) {
            if (style == EntranceStyle.CLASSIC) return true;
            if (style == EntranceStyle.CHAMPION) {
                return player.hasPermission("morphicgames.duelentrance.champion");
            }
            return player.hasPermission("morphicgames.duelentrance.all")
                    || player.hasPermission("morphicgames.duelentrance." + style.id())
                    || player.hasPermission("picore.entrance.all")
                    || player.hasPermission("picore.entrance." + style.id());
        }
        return style.travelCosmetic() && (
                player.hasPermission("pixelprofiler.teleport-entrance.all")
                        || player.hasPermission("pixelprofiler.teleport-entrance." + style.id())
                        || player.hasPermission("picore.entrance.all")
                        || player.hasPermission("picore.entrance." + style.id()));
    }

    private void equip(Player player, Slot slot, EntranceStyle style) {
        if (!unlocked(player, slot, style)) {
            player.sendMessage(PiText.component("&cThis entrance is locked for your rank."));
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 0.7f);
            return;
        }
        player.getPersistentDataContainer().set(slot.key, PersistentDataType.STRING, style.id());
        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.2f);
        player.sendMessage(PiText.component("&aEquipped &f" + style.title() + " &afor &e" + slot.title + "&a."));
    }

    private void clear(Player player, Slot slot) {
        player.getPersistentDataContainer().remove(slot.key);
        player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.0f);
        player.sendMessage(PiText.component("&aReset &e" + slot.title + " &ato default."));
    }

    private static int[] centeredSlots(int count) {
        return switch (count) {
            case 1 -> new int[]{13};
            case 2 -> new int[]{12, 14};
            case 3 -> new int[]{11, 13, 15};
            case 4 -> new int[]{11, 12, 14, 15};
            case 5 -> new int[]{11, 12, 13, 14, 15};
            case 6 -> new int[]{10, 11, 12, 14, 15, 16};
            default -> new int[]{10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};
        };
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("This command is for players only.");
            return true;
        }
        if (args.length == 0) {
            openHub(player);
            return true;
        }
        Slot slot = Slot.byId(args[0]);
        if (slot == null || !isSlotAvailable(slot)) {
            openHub(player);
            return true;
        }
        openSlot(player, slot, 0);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) return List.of();
        String q = args[0].toLowerCase(Locale.ROOT);
        return Arrays.stream(Slot.values())
                .filter(this::isSlotAvailable)
                .map(Slot::id)
                .filter(id -> id.startsWith(q))
                .toList();
    }
}
