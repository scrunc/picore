package org.illustro.picore.model;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.illustro.picore.PiCore;
import org.illustro.picore.menu.PiButton;
import org.illustro.picore.menu.PiMenu;
import org.illustro.picore.utils.ItemBuilder;

/**
 * Interactive categorized settings GUI opened via {@code /picore settings}.
 * Edits {@code config.yml} and applies changes live to {@link PiModels}.
 */
public final class PiCoreSettingsGUI {

    private PiCoreSettingsGUI() {}

    public static void openCategories(Player player) {
        PiCore core = PiCore.getInstance();
        if (core == null) return;

        ItemStack border = ItemBuilder.of(Material.GRAY_STAINED_GLASS_PANE).name(" ").build();
        PiMenu menu = PiMenu.create(ChatColor.DARK_GRAY + "PiCore ➔ " + ChatColor.AQUA + "Settings", 4)
                .fillBorder(border);

        menu.button(10, categoryBtn(Material.SPYGLASS, ChatColor.AQUA + "Tracker & LOD",
                "Render distance, LOD bands, snap cadence.", p -> openTrackerLod(p)));

        menu.button(12, categoryBtn(Material.ENDER_CHEST, ChatColor.GOLD + "Packets & Bundling",
                "Packet bundling, per-tick cap, critical bypass.", p -> openPackets(p)));

        menu.button(14, categoryBtn(Material.GLASS, ChatColor.LIGHT_PURPLE + "Culling & Precision",
                "Origin baking, auto-distance culling, epsilon.", p -> openCulling(p)));

        menu.button(16, categoryBtn(Material.NETHER_STAR, ChatColor.GREEN + "Quality Tiers & Caps",
                "Default tier, display caps, exemptions.", p -> openQuality(p)));

        menu.button(22, categoryBtn(Material.CLOCK, ChatColor.YELLOW + "Animation & Status",
                "Adaptive cadence & live tracker stats.", p -> openAnimation(p)));

        menu.open(player);
    }

    private static void openTrackerLod(Player player) {
        PiCore core = PiCore.getInstance();
        DisplayTracker tracker = core.getModels() != null ? core.getModels().tracker() : null;
        PiMenu menu = subMenu("Tracker & LOD", 4);

        menu.button(10, toggleBtn("LOD Enabled", ModelSettings.lodEnabled,
                "Distance-based animation throttling.", p -> {
                    ModelSettings.lodEnabled = !ModelSettings.lodEnabled;
                    ModelSettings.saveAndApply(core, tracker);
                    openTrackerLod(p);
                }));

        menu.button(11, cycleBtn(Material.ENDER_EYE, "Full-Detail Distance",
                ModelSettings.fullDetailDistance + " blocks",
                "Left: +4 | Right: -4",
                left -> {
                    ModelSettings.fullDetailDistance = Math.max(4, Math.min(64, ModelSettings.fullDetailDistance + (left ? 4 : -4)));
                    if (ModelSettings.farDistance < ModelSettings.fullDetailDistance) {
                        ModelSettings.farDistance = ModelSettings.fullDetailDistance;
                    }
                    ModelSettings.saveAndApply(core, tracker);
                    openTrackerLod(player);
                }));

        menu.button(12, cycleBtn(Material.COMPASS, "Far Distance",
                ModelSettings.farDistance + " blocks",
                "Left: +4 | Right: -4",
                left -> {
                    ModelSettings.farDistance = Math.max(ModelSettings.fullDetailDistance, Math.min(96, ModelSettings.farDistance + (left ? 4 : -4)));
                    ModelSettings.saveAndApply(core, tracker);
                    openTrackerLod(player);
                }));

        menu.button(13, cycleBtn(Material.REPEATER, "Reduced Interval",
                ModelSettings.reducedIntervalTicks + " ticks",
                "Left: +2 | Right: -2",
                left -> {
                    ModelSettings.reducedIntervalTicks = Math.max(2, Math.min(40, ModelSettings.reducedIntervalTicks + (left ? 2 : -2)));
                    ModelSettings.saveAndApply(core, tracker);
                    openTrackerLod(player);
                }));

        menu.button(14, cycleBtn(Material.CLOCK, "Distant Snap Interval",
                ModelSettings.distantSnapMillis + " ms",
                "Left: +500ms | Right: -500ms (0 = static)",
                left -> {
                    ModelSettings.distantSnapMillis = Math.max(0, Math.min(5000, ModelSettings.distantSnapMillis + (left ? 500 : -500)));
                    ModelSettings.saveAndApply(core, tracker);
                    openTrackerLod(player);
                }));

        menu.button(31, backBtn());
        menu.open(player);
    }

    private static void openPackets(Player player) {
        PiCore core = PiCore.getInstance();
        DisplayTracker tracker = core.getModels() != null ? core.getModels().tracker() : null;
        PiMenu menu = subMenu("Packets & Bundling", 4);

        menu.button(11, toggleBtn("Bundle Packets", ModelSettings.bundleEnabled,
                "Wrap multi-part spawns/updates in Bundle delimiters.", p -> {
                    ModelSettings.bundleEnabled = !ModelSettings.bundleEnabled;
                    ModelSettings.saveAndApply(core, tracker);
                    openPackets(p);
                }));

        menu.button(13, cycleBtn(Material.HOPPER, "Max Packets / Player / Tick",
                ModelSettings.maxPacketsPerPlayerPerTick + " packets",
                "Left: +64 | Right: -64",
                left -> {
                    ModelSettings.maxPacketsPerPlayerPerTick = Math.max(64, Math.min(2048, ModelSettings.maxPacketsPerPlayerPerTick + (left ? 64 : -64)));
                    ModelSettings.saveAndApply(core, tracker);
                    openPackets(player);
                }));

        menu.button(15, toggleBtn("Critical Content Bypass", ModelSettings.criticalContentBypass,
                "Never drop text, content swaps, or teleports under cap.", p -> {
                    ModelSettings.criticalContentBypass = !ModelSettings.criticalContentBypass;
                    ModelSettings.saveAndApply(core, tracker);
                    openPackets(p);
                }));

        menu.button(31, backBtn());
        menu.open(player);
    }

    private static void openCulling(Player player) {
        PiCore core = PiCore.getInstance();
        DisplayTracker tracker = core.getModels() != null ? core.getModels().tracker() : null;
        PiMenu menu = subMenu("Culling & Precision", 4);

        menu.button(11, toggleBtn("Bake Static Origins", ModelSettings.bakeOrigin,
                "Bake static offsets into spawn coords for frustum culling.", p -> {
                    ModelSettings.bakeOrigin = !ModelSettings.bakeOrigin;
                    ModelSettings.saveAndApply(core, tracker);
                    openCulling(p);
                }));

        menu.button(13, toggleBtn("Auto Distance Culling", ModelSettings.autoDistanceCulling,
                "Tighten render distance for micro-parts & heads.", p -> {
                    ModelSettings.autoDistanceCulling = !ModelSettings.autoDistanceCulling;
                    ModelSettings.saveAndApply(core, tracker);
                    openCulling(p);
                }));

        menu.button(15, cycleBtn(Material.TARGET, "Transform Epsilon",
                String.format("%.4f blocks", ModelSettings.transformEpsilon),
                "Left: finer (x0.5) | Right: coarser (x2)",
                left -> {
                    float next = left ? ModelSettings.transformEpsilon * 0.5f : ModelSettings.transformEpsilon * 2.0f;
                    ModelSettings.transformEpsilon = Math.max(0.00005f, Math.min(0.01f, next));
                    ModelSettings.saveAndApply(core, tracker);
                    openCulling(player);
                }));

        menu.button(31, backBtn());
        menu.open(player);
    }

    private static void openQuality(Player player) {
        PiCore core = PiCore.getInstance();
        DisplayTracker tracker = core.getModels() != null ? core.getModels().tracker() : null;
        PiMenu menu = subMenu("Quality Tiers & Caps", 4);

        menu.button(10, cycleBtn(Material.BEACON, "Default Quality Tier",
                ModelSettings.defaultTier.name(),
                "Click to cycle HIGH -> MEDIUM -> LOW -> MINIMAL",
                left -> {
                    ClientQualityTier[] vals = ClientQualityTier.values();
                    int next = (ModelSettings.defaultTier.ordinal() + 1) % vals.length;
                    ModelSettings.defaultTier = vals[next];
                    ModelSettings.saveAndApply(core, tracker);
                    openQuality(player);
                }));

        menu.button(12, toggleBtn("Enforce Display Caps", ModelSettings.enforceDisplayCaps,
                "Cap max visible displays per player by tier.", p -> {
                    ModelSettings.enforceDisplayCaps = !ModelSettings.enforceDisplayCaps;
                    ModelSettings.saveAndApply(core, tracker);
                    openQuality(p);
                }));

        menu.button(13, toggleBtn("Exempt Text Displays", ModelSettings.exemptTextDisplays,
                "Never cap scoreboards, damage numbers, or labels.", p -> {
                    ModelSettings.exemptTextDisplays = !ModelSettings.exemptTextDisplays;
                    ModelSettings.saveAndApply(core, tracker);
                    openQuality(p);
                }));

        menu.button(14, toggleBtn("Exempt Moving Models", ModelSettings.exemptMovingModels,
                "Never cap moving pets, bosses, or vehicles.", p -> {
                    ModelSettings.exemptMovingModels = !ModelSettings.exemptMovingModels;
                    ModelSettings.saveAndApply(core, tracker);
                    openQuality(p);
                }));

        menu.button(16, cycleBtn(Material.CHEST, "HIGH Tier Max Displays",
                ModelSettings.highMaxDisplays + " displays",
                "Left: +100 | Right: -100",
                left -> {
                    ModelSettings.highMaxDisplays = Math.max(100, Math.min(5000, ModelSettings.highMaxDisplays + (left ? 100 : -100)));
                    ModelSettings.saveAndApply(core, tracker);
                    openQuality(player);
                }));

        menu.button(31, backBtn());
        menu.open(player);
    }

    private static void openAnimation(Player player) {
        PiCore core = PiCore.getInstance();
        DisplayTracker tracker = core.getModels() != null ? core.getModels().tracker() : null;
        PiMenu menu = subMenu("Animation & Status", 4);

        menu.button(12, toggleBtn("Adaptive Anim Cadence", ModelSettings.adaptiveCadence,
                "Slow ambient animations use 4–8 tick intervals + client lerp.", p -> {
                    ModelSettings.adaptiveCadence = !ModelSettings.adaptiveCadence;
                    ModelSettings.saveAndApply(core, tracker);
                    openAnimation(p);
                }));

        int total = tracker != null ? tracker.count() : 0;
        int visible = tracker != null ? tracker.visibleCount(player.getUniqueId()) : 0;
        menu.button(14, PiButton.create(ItemBuilder.of(Material.PAPER)
                .name(ChatColor.AQUA + "Live Tracker Metrics")
                .lore(
                        ChatColor.GRAY + "• Tracked Displays: " + ChatColor.WHITE + total,
                        ChatColor.GRAY + "• Visible To You: " + ChatColor.WHITE + visible,
                        ChatColor.GRAY + "• Your Quality Tier: " + ChatColor.GOLD
                                + (tracker != null ? tracker.qualityTier(player.getUniqueId()) : "N/A"))
                .build()));

        menu.button(31, backBtn());
        menu.open(player);
    }

    private static PiMenu subMenu(String title, int rows) {
        ItemStack border = ItemBuilder.of(Material.GRAY_STAINED_GLASS_PANE).name(" ").build();
        return PiMenu.create(ChatColor.DARK_GRAY + "PiCore ➔ " + ChatColor.AQUA + title, rows).fillBorder(border);
    }

    private static PiButton categoryBtn(Material mat, String title, String desc, java.util.function.Consumer<Player> open) {
        return PiButton.create(ItemBuilder.of(mat).name(title).lore(ChatColor.GRAY + desc, "", ChatColor.YELLOW + "Click to configure").build())
                .sound(Sound.UI_BUTTON_CLICK)
                .onClick((p, e) -> open.accept(p));
    }

    private static PiButton toggleBtn(String name, boolean on, String desc, java.util.function.Consumer<Player> onToggle) {
        return PiButton.create(ItemBuilder.of(on ? Material.LIME_DYE : Material.GRAY_DYE)
                .name((on ? ChatColor.GREEN + "✔ " : ChatColor.RED + "✖ ") + name)
                .lore(ChatColor.GRAY + desc, "", ChatColor.GRAY + "State: " + (on ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF"), ChatColor.YELLOW + "Click to toggle")
                .glow(on)
                .build())
                .sound(Sound.UI_BUTTON_CLICK)
                .onClick((p, e) -> onToggle.accept(p));
    }

    private static PiButton cycleBtn(Material mat, String name, String value, String hint, java.util.function.Consumer<Boolean> onAdjust) {
        return PiButton.create(ItemBuilder.of(mat)
                .name(ChatColor.AQUA + name)
                .lore(ChatColor.GRAY + "Current: " + ChatColor.WHITE + value, "", ChatColor.YELLOW + hint)
                .build())
                .sound(Sound.UI_BUTTON_CLICK)
                .onClick((p, e) -> onAdjust.accept(!e.isRightClick()));
    }

    private static PiButton backBtn() {
        return PiButton.create(ItemBuilder.of(Material.ARROW).name(ChatColor.YELLOW + "« Back to Categories").build())
                .sound(Sound.UI_BUTTON_CLICK)
                .onClick((p, e) -> openCategories(p));
    }
}
