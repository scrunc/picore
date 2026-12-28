package org.illustro.picore.device;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.scheduler.BukkitTask;
import org.illustro.picore.PiCore;
import org.illustro.picore.dynvar.DynVarManager;
import org.illustro.picore.dynvar.StaticVar;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Packet-level Java device selector (PC vs Mobile / Pojav / Mojo).
 * Disabled by default ({@code device-prompt.enabled: false}); toggleable live via {@code /picore device toggle}.
 * Stores the confirmed selection in PiCore's PrimalVar ({@code %picore_p_<variable>%}, default {@code device}).
 */
public final class DevicePromptService implements Listener {

    private final PiCore plugin;
    private final DynVarManager dynVars;
    private final Map<UUID, DeviceBooth> active = new ConcurrentHashMap<>();
    private final Map<Integer, UUID> frameOwners = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> hiddenPeers = new HashMap<>();
    private final Map<UUID, Long> lastClickMs = new ConcurrentHashMap<>();

    private PacketListenerAbstract packetListener;
    private BukkitTask hoverTask;

    private boolean enabled;
    private boolean promptOnJoin;
    private long joinDelayTicks;
    private String variableName;
    private String tierVariableName;
    private String tagVariableName;
    private String pcValue;
    private String mobileValue;
    private String pcTag;
    private String mobileTag;
    private String pcLowValue;
    private String pcAverageValue;
    private String pcHighValue;

    public DevicePromptService(PiCore plugin, DynVarManager dynVars) {
        this.plugin = plugin;
        this.dynVars = dynVars;
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        registerPacketListener();
        hoverTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickHover, 4L, 2L);
    }

    public void reload() {
        var cfg = plugin.getConfig();
        enabled = cfg.getBoolean("device-prompt.enabled", false);
        promptOnJoin = cfg.getBoolean("device-prompt.prompt-on-join", true);
        joinDelayTicks = Math.max(1L, cfg.getLong("device-prompt.join-delay-ticks", 20L));
        variableName = cfg.getString("device-prompt.variable", "device").trim().toLowerCase(Locale.ROOT);
        if (variableName.isEmpty()) variableName = "device";
        tierVariableName = cfg.getString("device-prompt.tier-variable", "device_tier").trim().toLowerCase(Locale.ROOT);
        if (tierVariableName.isEmpty()) tierVariableName = "device_tier";
        tagVariableName = cfg.getString("device-prompt.tag-variable", "device_tag").trim().toLowerCase(Locale.ROOT);
        if (tagVariableName.isEmpty()) tagVariableName = "device_tag";
        pcValue = cfg.getString("device-prompt.pc-value", "pc").trim();
        if (pcValue.isEmpty()) pcValue = "pc";
        mobileValue = cfg.getString("device-prompt.mobile-value", "mobile").trim();
        if (mobileValue.isEmpty()) mobileValue = "mobile";
        pcTag = cfg.getString("device-prompt.pc-tag", "[pc]");
        mobileTag = cfg.getString("device-prompt.mobile-tag", "[mb]");
        pcLowValue = cfg.getString("device-prompt.pc-low-value", "low").trim();
        if (pcLowValue.isEmpty()) pcLowValue = "low";
        pcAverageValue = cfg.getString("device-prompt.pc-average-value", "average").trim();
        if (pcAverageValue.isEmpty()) pcAverageValue = "average";
        pcHighValue = cfg.getString("device-prompt.pc-high-value", "high").trim();
        if (pcHighValue.isEmpty()) pcHighValue = "high";

        // Register the player-scoped PrimalVar definitions if not already defined
        if (dynVars != null && !dynVars.hasStatic(variableName)) {
            dynVars.createStatic(variableName, StaticVar.Scope.PLAYER, "none");
        }
        if (dynVars != null && !dynVars.hasStatic(tierVariableName)) {
            dynVars.createStatic(tierVariableName, StaticVar.Scope.PLAYER, "none");
        }
        if (dynVars != null && !dynVars.hasStatic(tagVariableName)) {
            dynVars.createStatic(tagVariableName, StaticVar.Scope.PLAYER, "");
        }
    }

    public void shutdown() {
        if (hoverTask != null) { hoverTask.cancel(); hoverTask = null; }
        unregisterPacketListener();
        HandlerList.unregisterAll(this);
        for (UUID id : new ArrayList<>(active.keySet())) {
            Player p = Bukkit.getPlayer(id);
            close(id, p);
        }
        active.clear();
        frameOwners.clear();
        hiddenPeers.clear();
        lastClickMs.clear();
    }

    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean value) {
        enabled = value;
        plugin.getConfig().set("device-prompt.enabled", value);
        plugin.saveConfig();
    }

    public boolean inBooth(UUID id) { return active.containsKey(id); }

    public String variableName() { return variableName; }

    public String getSelection(UUID id) {
        return dynVars == null ? "none" : dynVars.getPlayerValue(id, variableName);
    }

    public boolean hasSelection(UUID id) {
        String v = getSelection(id);
        return v != null && !v.isBlank() && !"none".equalsIgnoreCase(v);
    }

    /** True when this player selected Mobile or Low-End PC (used to skip heavy PiEffects at viewer/packet level). */
    public boolean isLowSpec(UUID id) {
        if (id == null || dynVars == null) return false;
        String dev = dynVars.getPlayerValue(id, variableName);
        if (mobileValue.equalsIgnoreCase(dev)) return true;
        String tier = dynVars.getPlayerValue(id, tierVariableName);
        return pcLowValue.equalsIgnoreCase(tier) || mobileValue.equalsIgnoreCase(tier);
    }

    /** Opens the isolated packet-level device selector booth for a Java player. Returns false if Bedrock or already open. */
    public boolean open(Player p) {
        if (p == null || !p.isOnline()) return false;
        if (isBedrock(p.getUniqueId())) return false;
        UUID id = p.getUniqueId();
        if (active.containsKey(id)) return false;

        p.closeInventory();
        Location base = p.getLocation().clone();
        base.setX(Math.floor(base.getX()) + 0.5);
        base.setZ(Math.floor(base.getZ()) + 0.5);
        base.setYaw(0f);
        base.setPitch(4f);
        p.teleport(base);

        DeviceBooth booth = new DeviceBooth(p, base);
        active.put(id, booth);
        for (int fid : booth.frameIds()) frameOwners.put(fid, id);

        hideOthers(p);
        booth.open();
        p.playSound(base, Sound.BLOCK_BEACON_ACTIVATE, 0.6f, 1.4f);
        return true;
    }

    public void close(UUID id, Player p) {
        DeviceBooth booth = active.remove(id);
        if (booth != null) {
            for (int fid : booth.frameIds()) frameOwners.remove(fid);
            booth.close();
        }
        lastClickMs.remove(id);
        showOthers(id, p);
    }

    // ============================ visibility isolation ============================

    private void hideOthers(Player viewer) {
        UUID vid = viewer.getUniqueId();
        Set<UUID> hidden = hiddenPeers.computeIfAbsent(vid, k -> ConcurrentHashMap.newKeySet());
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.getUniqueId().equals(vid)) continue;
            viewer.hidePlayer(plugin, other);
            other.hidePlayer(plugin, viewer);
            hidden.add(other.getUniqueId());
        }
    }

    private void showOthers(UUID vid, Player viewer) {
        Set<UUID> hidden = hiddenPeers.remove(vid);
        if (viewer == null || !viewer.isOnline()) return;
        if (hidden != null) {
            for (UUID oid : hidden) {
                Player other = Bukkit.getPlayer(oid);
                if (other != null && other.isOnline()) {
                    viewer.showPlayer(plugin, other);
                    other.showPlayer(plugin, viewer);
                }
            }
        }
    }

    // ============================ Floodgate (Java-only) check ============================

    private static volatile boolean floodgateChecked;
    private static volatile Object floodgateInstance;
    private static volatile Method floodgateIsPlayer;

    /** True if Floodgate reports this UUID as a Bedrock player; always false if Floodgate isn't installed. */
    public static boolean isBedrock(UUID uuid) {
        if (!floodgateChecked) {
            floodgateChecked = true;
            try {
                Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
                floodgateInstance = api.getMethod("getInstance").invoke(null);
                floodgateIsPlayer = api.getMethod("isFloodgatePlayer", UUID.class);
            } catch (Throwable ignored) {
                floodgateInstance = null;
                floodgateIsPlayer = null;
            }
        }
        if (floodgateInstance == null || floodgateIsPlayer == null) return false;
        try {
            return Boolean.TRUE.equals(floodgateIsPlayer.invoke(floodgateInstance, uuid));
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ============================ interaction + hover ============================

    private void tickHover() {
        if (active.isEmpty()) return;
        for (var entry : active.entrySet()) {
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p == null || !p.isOnline()) {
                close(entry.getKey(), null);
                continue;
            }
            entry.getValue().tickHover();
        }
    }

    private void onBoothClick(Player p) {
        UUID id = p.getUniqueId();
        DeviceBooth booth = active.get(id);
        if (booth == null) return;
        long now = System.currentTimeMillis();
        Long prev = lastClickMs.put(id, now);
        if (prev != null && now - prev < 200L) return;

        DeviceBooth.Stage before = booth.stage();
        DeviceBooth.Result confirmed = booth.handleClick();
        if (confirmed != null) {
            String platVal = confirmed.platform() == DeviceBooth.Platform.PC ? pcValue : mobileValue;
            String tagVal = confirmed.platform() == DeviceBooth.Platform.PC ? pcTag : mobileTag;
            String tierVal = confirmed.platform() == DeviceBooth.Platform.MOBILE ? mobileValue
                    : confirmed.tier() == DeviceBooth.PcTier.LOW ? pcLowValue
                    : confirmed.tier() == DeviceBooth.PcTier.HIGH ? pcHighValue : pcAverageValue;
            if (dynVars != null) {
                dynVars.setPlayerValue(id, variableName, platVal);
                dynVars.setPlayerValue(id, tierVariableName, tierVal);
                dynVars.setPlayerValue(id, tagVariableName, tagVal);
            }
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.35f);
            close(id, p);
            String label = confirmed.platform() == DeviceBooth.Platform.PC
                    ? ("PC (" + (confirmed.tier() == DeviceBooth.PcTier.LOW ? "Low-End"
                    : confirmed.tier() == DeviceBooth.PcTier.HIGH ? "High-End" : "Average") + ")")
                    : "MOBILE";
            p.sendMessage(ChatColor.AQUA + "[PiCore] " + ChatColor.GRAY + "Device set to "
                    + ChatColor.WHITE + ChatColor.BOLD + label + ChatColor.GRAY + ".");
        } else if (booth.stage() != before) {
            p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.7f, 1.4f);
        }
    }

    private void registerPacketListener() {
        if (!Bukkit.getPluginManager().isPluginEnabled("packetevents")) return;
        packetListener = new PacketListenerAbstract(PacketListenerPriority.NORMAL) {
            @Override
            public void onPacketReceive(PacketReceiveEvent event) {
                if (frameOwners.isEmpty() || event.getPacketType() != PacketType.Play.Client.INTERACT_ENTITY) return;
                WrapperPlayClientInteractEntity pkt = new WrapperPlayClientInteractEntity(event);
                UUID owner = frameOwners.get(pkt.getEntityId());
                if (owner == null) return;
                event.setCancelled(true);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    Player p = Bukkit.getPlayer(owner);
                    if (p != null && p.isOnline()) onBoothClick(p);
                });
            }
        };
        PacketEvents.getAPI().getEventManager().registerListener(packetListener);
    }

    private void unregisterPacketListener() {
        if (packetListener != null && Bukkit.getPluginManager().isPluginEnabled("packetevents")) {
            PacketEvents.getAPI().getEventManager().unregisterListener(packetListener);
        }
        packetListener = null;
    }

    // ============================ Bukkit listeners ============================

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        // Keep active booth viewers isolated from newly joined players
        for (UUID vid : active.keySet()) {
            Player viewer = Bukkit.getPlayer(vid);
            if (viewer != null && viewer.isOnline() && !vid.equals(p.getUniqueId())) {
                viewer.hidePlayer(plugin, p);
                p.hidePlayer(plugin, viewer);
                Set<UUID> hidden = hiddenPeers.get(vid);
                if (hidden != null) hidden.add(p.getUniqueId());
            }
        }
        if (!enabled || !promptOnJoin) return;
        if (isBedrock(p.getUniqueId()) || hasSelection(p.getUniqueId())) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!enabled || !p.isOnline() || isBedrock(p.getUniqueId()) || hasSelection(p.getUniqueId())) return;
            open(p);
        }, joinDelayTicks);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        close(e.getPlayer().getUniqueId(), e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        DeviceBooth booth = active.get(e.getPlayer().getUniqueId());
        if (booth == null) return;
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null) return;
        if (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ()) {
            Location locked = booth.anchor().clone();
            locked.setYaw(to.getYaw());
            locked.setPitch(to.getPitch());
            e.setTo(locked);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        if (!active.containsKey(e.getPlayer().getUniqueId())) return;
        if (e.getHand() == EquipmentSlot.HAND && e.getAction() != Action.PHYSICAL) {
            onBoothClick(e.getPlayer());
        }
        e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSwing(PlayerAnimationEvent e) {
        if (e.getAnimationType() != PlayerAnimationType.ARM_SWING) return;
        if (!active.containsKey(e.getPlayer().getUniqueId())) return;
        onBoothClick(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && active.containsKey(p.getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFood(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && active.containsKey(p.getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        if (active.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (active.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (active.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player p && active.containsKey(p.getUniqueId())) e.setCancelled(true);
    }

    // ============================ /picore device command ============================

    public boolean command(CommandSender sender, String[] args) {
        String op = args.length < 2 ? "status" : args[1].toLowerCase(Locale.ROOT);
        switch (op) {
            case "status" -> {
                int pcCount = dynVars != null ? dynVars.getPlayersWithValue(variableName, pcValue).size() : 0;
                int lowCount = dynVars != null ? dynVars.getPlayersWithValue(tierVariableName, pcLowValue).size() : 0;
                int avgCount = dynVars != null ? dynVars.getPlayersWithValue(tierVariableName, pcAverageValue).size() : 0;
                int highCount = dynVars != null ? dynVars.getPlayersWithValue(tierVariableName, pcHighValue).size() : 0;
                int mobCount = dynVars != null ? dynVars.getPlayersWithValue(variableName, mobileValue).size() : 0;
                sender.sendMessage(ChatColor.AQUA + "[PiCore Device] "
                        + (enabled ? ChatColor.GREEN + "ENABLED" : ChatColor.RED + "DISABLED")
                        + ChatColor.GRAY + " | Vars: " + ChatColor.WHITE + variableName + ", " + tierVariableName
                        + ChatColor.GRAY + " | PC: " + ChatColor.AQUA + pcCount
                        + ChatColor.DARK_GRAY + " (" + lowCount + "/" + avgCount + "/" + highCount + ")"
                        + ChatColor.GRAY + " | Mobile: " + ChatColor.LIGHT_PURPLE + mobCount
                        + ChatColor.GRAY + " | In booth: " + ChatColor.YELLOW + active.size());
                return true;
            }
            case "toggle" -> {
                setEnabled(!enabled);
                sender.sendMessage(ChatColor.AQUA + "[PiCore Device] "
                        + (enabled ? ChatColor.GREEN + "Enabled" : ChatColor.RED + "Disabled")
                        + ChatColor.GRAY + " (saved to config.yml).");
                return true;
            }
            case "on", "enable" -> {
                setEnabled(true);
                sender.sendMessage(ChatColor.AQUA + "[PiCore Device] " + ChatColor.GREEN + "Enabled" + ChatColor.GRAY + " (saved to config.yml).");
                return true;
            }
            case "off", "disable" -> {
                setEnabled(false);
                sender.sendMessage(ChatColor.AQUA + "[PiCore Device] " + ChatColor.RED + "Disabled" + ChatColor.GRAY + " (saved to config.yml).");
                return true;
            }
            case "open" -> {
                Player target = args.length >= 3 ? Bukkit.getPlayerExact(args[2])
                        : (sender instanceof Player p ? p : null);
                if (target == null) {
                    sender.sendMessage(ChatColor.RED + "Usage: /picore device open <player>");
                    return true;
                }
                if (isBedrock(target.getUniqueId())) {
                    sender.sendMessage(ChatColor.RED + target.getName() + " is a Bedrock (Floodgate) player — this prompt is Java-only.");
                    return true;
                }
                if (open(target)) {
                    sender.sendMessage(ChatColor.GREEN + "Opened packet device selector booth for " + target.getName() + ".");
                } else {
                    sender.sendMessage(ChatColor.YELLOW + target.getName() + " is already in the device selector booth.");
                }
                return true;
            }
            case "close" -> {
                Player target = args.length >= 3 ? Bukkit.getPlayerExact(args[2])
                        : (sender instanceof Player p ? p : null);
                if (target == null) {
                    sender.sendMessage(ChatColor.RED + "Usage: /picore device close <player>");
                    return true;
                }
                if (!active.containsKey(target.getUniqueId())) {
                    sender.sendMessage(ChatColor.GRAY + target.getName() + " is not in the device booth.");
                    return true;
                }
                close(target.getUniqueId(), target);
                sender.sendMessage(ChatColor.GREEN + "Closed device booth for " + target.getName() + ".");
                return true;
            }
            case "reset" -> {
                if (args.length < 3) {
                    sender.sendMessage(ChatColor.RED + "Usage: /picore device reset <player>");
                    return true;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
                if (dynVars != null) {
                    dynVars.setPlayerValue(target.getUniqueId(), variableName, "none");
                    dynVars.setPlayerValue(target.getUniqueId(), tierVariableName, "none");
                    dynVars.setPlayerValue(target.getUniqueId(), tagVariableName, "");
                }
                sender.sendMessage(ChatColor.GREEN + "Reset device selection for " + args[2] + ".");
                return true;
            }
            case "get" -> {
                if (args.length < 3) {
                    sender.sendMessage(ChatColor.RED + "Usage: /picore device get <player>");
                    return true;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
                String val = getSelection(target.getUniqueId());
                String tier = dynVars == null ? "none" : dynVars.getPlayerValue(target.getUniqueId(), tierVariableName);
                sender.sendMessage(ChatColor.AQUA + args[2] + ChatColor.GRAY + " -> " + ChatColor.WHITE + val
                        + (pcValue.equalsIgnoreCase(val) ? ChatColor.GRAY + " (tier: " + ChatColor.WHITE + tier + ChatColor.GRAY + ")" : ""));
                return true;
            }
            case "list" -> {
                String filter = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : "";
                String varToQuery;
                if (filter.equals(pcValue.toLowerCase(Locale.ROOT)) || filter.equals(mobileValue.toLowerCase(Locale.ROOT))) {
                    varToQuery = variableName;
                } else if (filter.equals(pcLowValue.toLowerCase(Locale.ROOT))
                        || filter.equals(pcAverageValue.toLowerCase(Locale.ROOT))
                        || filter.equals(pcHighValue.toLowerCase(Locale.ROOT))) {
                    varToQuery = tierVariableName;
                } else {
                    sender.sendMessage(ChatColor.RED + "Usage: /picore device list <" + pcValue + "|" + mobileValue
                            + "|" + pcLowValue + "|" + pcAverageValue + "|" + pcHighValue + ">");
                    return true;
                }
                List<UUID> uuids = dynVars != null ? dynVars.getPlayersWithValue(varToQuery, filter) : List.of();
                List<String> names = new ArrayList<>();
                for (UUID u : uuids) {
                    OfflinePlayer opPlayer = Bukkit.getOfflinePlayer(u);
                    names.add(opPlayer.getName() != null ? opPlayer.getName() : u.toString());
                }
                names.sort(String.CASE_INSENSITIVE_ORDER);
                sender.sendMessage(ChatColor.AQUA + "[PiCore Device] " + filter.toUpperCase(Locale.ROOT)
                        + ChatColor.GRAY + " (" + names.size() + "): "
                        + ChatColor.WHITE + (names.isEmpty() ? "(none)" : String.join(", ", names)));
                return true;
            }
            default -> {
                sender.sendMessage(ChatColor.RED + "Usage: /picore device <status|toggle|on|off|open|close|reset|get|list>");
                return true;
            }
        }
    }

    /** Player-facing {@code /device} command so Java players can select or reselect their platform anytime. */
    public boolean playerCommand(CommandSender sender) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage(ChatColor.RED + "This command can only be used by players.");
            return true;
        }
        if (!enabled && !p.hasPermission("picore.admin")) {
            p.sendMessage(ChatColor.GRAY + "Device selection is currently disabled.");
            return true;
        }
        if (isBedrock(p.getUniqueId())) {
            p.sendMessage(ChatColor.GRAY + "Device selection is only for Java Edition players.");
            return true;
        }
        if (active.containsKey(p.getUniqueId())) {
            p.sendMessage(ChatColor.YELLOW + "You are already in the device selector.");
            return true;
        }
        open(p);
        return true;
    }

    public List<String> complete(String[] args) {
        if (args.length == 2) return List.of("status", "toggle", "on", "off", "open", "close", "reset", "get", "list");
        if (args.length == 3) {
            String op = args[1].toLowerCase(Locale.ROOT);
            if (op.equals("list")) return List.of(pcValue, mobileValue, pcLowValue, pcAverageValue, pcHighValue);
            if (op.equals("open") || op.equals("close") || op.equals("reset") || op.equals("get")) {
                List<String> out = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
                return out;
            }
        }
        return List.of();
    }
}
