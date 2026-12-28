package org.illustro.picore.dialog;

import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.scheduler.BukkitTask;
import org.illustro.picore.PiCore;
import org.illustro.picore.pack.PackStatus;
import org.illustro.picore.pack.PiPacks;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runtime service for {@link PiDialogs}: Paper 1.21.6+ custom Dialog sessions, {@code PiPacks} glyph pack
 * publishing, and {@link PiDialogScaler} GUI-width detection.
 */
public final class PiDialogService implements PiDialogs, Listener {

    private static final int FIRST_DIALOG_PROTOCOL = 771; // Minecraft 1.21.6+
    private static final int KEPT_ACTIONS = 3;
    private static final long REFRESH_LIMIT_MS = 600_000L;
    private static final Pattern TOKEN_PATTERN = Pattern.compile("\"t\"?\\s*:\\s*\"([^\"]+)\"|t\\s*:\\s*\"([^\"]+)\"");

    private record Session(List<PiDialogActions> recent, Consumer<Player> refresh, long since) {
        HandlerHit find(String token) {
            for (PiDialogActions a : recent) {
                Consumer<Player> h = a.handler(token);
                if (h != null) return new HandlerHit(h, a.hasSound(token));
            }
            return null;
        }
    }

    private record HandlerHit(Consumer<Player> handler, boolean sound) { }

    private final PiCore plugin;
    private final PiDialogScaler scaler;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final AtomicLong counter = new AtomicLong();
    private final File generatedDir;
    private BukkitTask refreshTask;
    private Method viaVersionMethod;
    private Object viaApi;
    private boolean viaChecked;

    public PiDialogService(PiCore plugin) {
        this.plugin = plugin;
        this.scaler = new PiDialogScaler(plugin);
        this.generatedDir = new File(plugin.getDataFolder(), "packs-generated");
        this.generatedDir.mkdirs();

        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getServicesManager().register(PiDialogs.class, this, plugin, ServicePriority.Normal);
        for (Player p : Bukkit.getOnlinePlayers()) scaler.loadPlayer(p);
    }

    public void shutdown() {
        plugin.getServer().getServicesManager().unregister(PiDialogs.class, this);
        HandlerList.unregisterAll(this);
        if (refreshTask != null) {
            refreshTask.cancel();
            refreshTask = null;
        }
        for (UUID id : sessions.keySet()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                try { p.closeDialog(); } catch (Throwable ignored) { }
            }
        }
        sessions.clear();
        scaler.shutdown();
    }

    @Override
    public PiDialogActions actions() {
        return new PiDialogActions(counter.incrementAndGet());
    }

    @Override
    public void show(Player player, PiDialogView view, Consumer<Player> refresh) {
        if (player == null || !player.isOnline()) return;

        List<ActionButton> buttons = new ArrayList<>(view.footer().size());
        for (PiDialogView.FooterButton fb : view.footer()) {
            DialogAction action;
            if (fb.url() != null) {
                action = DialogAction.staticAction(ClickEvent.openUrl(fb.url()));
            } else if (fb.handler() == null) {
                action = DialogAction.customClick(CLICK_KEY, view.actions().payload(this::close, false));
            } else {
                action = DialogAction.customClick(CLICK_KEY, view.actions().payload(fb.handler(), true));
            }
            buttons.add(ActionButton.builder(fb.label()).width(fb.width()).action(action).build());
        }

        Component body = view.canvas().build();
        int bodyWidth = view.canvas().bodyWidth();

        Dialog dialog = Dialog.create(factory -> {
            DialogBase base = DialogBase.builder(view.title())
                    .canCloseWithEscape(true)
                    .pause(false)
                    .afterAction(DialogBase.DialogAfterAction.NONE)
                    .body(List.of(DialogBody.plainMessage(body, bodyWidth)))
                    .build();

            DialogType type;
            if (buttons.size() == 1) {
                type = DialogType.notice(buttons.get(0));
            } else {
                ActionButton exit = refresh != null
                        ? ActionButton.builder(Component.text("Close"))
                            .action(DialogAction.customClick(CLICK_KEY, view.actions().payload(this::close, false)))
                            .build()
                        : null;
                type = DialogType.multiAction(buttons, exit, Math.max(1, view.columns()));
            }
            factory.empty().base(base).type(type);
        });

        Runnable openTask = () -> {
            if (!player.isOnline()) return;
            Session cur = sessions.get(player.getUniqueId());
            long since = (cur != null && refresh != null && cur.refresh() != null) ? cur.since() : System.currentTimeMillis();
            List<PiDialogActions> recent = new ArrayList<>(KEPT_ACTIONS);
            recent.add(view.actions());
            if (cur != null) {
                for (int i = 0; i < Math.min(KEPT_ACTIONS - 1, cur.recent().size()); i++) {
                    recent.add(cur.recent().get(i));
                }
            }
            Session prev = sessions.put(player.getUniqueId(), new Session(recent, refresh, since));
            if (prev == null) player.closeInventory();
            player.showDialog(dialog);
            if (refresh != null) ensureRefreshTask();
        };

        if (Bukkit.isPrimaryThread()) openTask.run();
        else Bukkit.getScheduler().runTask(plugin, openTask);
    }

    @Override
    public void close(Player player) {
        if (player == null) return;
        sessions.remove(player.getUniqueId());
        maybeStopRefreshTask();
        Runnable task = () -> {
            if (player.isOnline()) {
                try { player.closeDialog(); } catch (Throwable ignored) { }
            }
        };
        if (Bukkit.isPrimaryThread()) task.run();
        else Bukkit.getScheduler().runTask(plugin, task);
    }

    @Override
    public boolean supports(Player player) {
        if (player == null || !player.isOnline()) return false;
        if (player.getUniqueId().getMostSignificantBits() == 0L) return false; // Floodgate Bedrock UUID
        String brand = player.getClientBrandName();
        if (brand != null && brand.toLowerCase().contains("geyser")) return false;
        int proto = resolveProtocol(player.getUniqueId());
        return proto < 0 || proto >= FIRST_DIALOG_PROTOCOL;
    }

    @Override
    public boolean registerPack(Plugin owner, String packId, PiGlyphPack pack, String description) {
        PiPacks packs = plugin.getPacks();
        if (packs == null || !packs.isHttpRunning()) {
            plugin.getLogger().warning("[PiDialogs] Cannot register pack '" + packId + "': PiPacks HTTP host is not running.");
            return false;
        }
        pack.seal();
        byte[] zipBytes = pack.toZipBytes(description != null ? description : packId);
        File target = new File(generatedDir, owner.getName().toLowerCase() + "_" + packId + ".zip");
        try {
            Files.write(target.toPath(), zipBytes);
        } catch (IOException e) {
            plugin.getLogger().warning("[PiDialogs] Failed writing generated pack " + target.getName() + ": " + e.getMessage());
            return false;
        }
        PiPacks.Pack reg = packs.register(owner, packId, target);
        if (reg != null) {
            plugin.getLogger().info("[PiDialogs] Published dialog pack " + reg.key() + " (" + (zipBytes.length / 1024) + " KB, sha1=" + reg.sha1().substring(0, 8) + ")");
            return true;
        }
        return false;
    }

    @Override
    public CompletableFuture<Boolean> ensurePack(Player player, Plugin owner, String packId) {
        PiPacks packs = plugin.getPacks();
        if (packs == null || !packs.supports(player) || packs.get(owner, packId) == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (packs.isLoaded(player, owner, packId)) {
            return CompletableFuture.completedFuture(true);
        }
        return packs.load(player, owner, packId, true).thenApply(st -> st == PackStatus.LOADED);
    }

    @Override
    public boolean isPackLoaded(Player player, Plugin owner, String packId) {
        PiPacks packs = plugin.getPacks();
        return packs != null && packs.isLoaded(player, owner, packId);
    }

    @Override
    public boolean isNarrow(Player player) {
        return scaler.isNarrow(player);
    }

    @Override
    public String layoutLabel(Player player) {
        return scaler.layoutLabel(player);
    }

    @Override
    public void setNarrowOverride(Player player, Boolean narrow) {
        scaler.setOverride(player, narrow);
    }

    @Override
    public void probeWidth(Player player, String namespace, int thresholdPx, Consumer<Player> onChange) {
        scaler.probe(player, namespace, thresholdPx, onChange);
    }

    @Override
    public void attachScalerShader(PiGlyphPack pack) {
        PiDialogScaler.attachShader(pack);
    }

    @EventHandler
    public void onCustomClick(PlayerCustomClickEvent event) {
        if (!CLICK_KEY.equals(event.getIdentifier())) return;
        if (!(event.getCommonConnection() instanceof PlayerGameConnection conn)) return;
        Player player = conn.getPlayer();
        var tag = event.getTag();
        if (tag == null) return;
        Matcher m = TOKEN_PATTERN.matcher(tag.string());
        if (!m.find()) return;
        String token = m.group(1) != null ? m.group(1) : m.group(2);
        Session session = sessions.get(player.getUniqueId());
        if (session == null) return;
        HandlerHit hit = session.find(token);
        if (hit == null) return;

        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            if (hit.sound()) player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 1.0f);
            hit.handler().accept(player);
        });
    }

    @EventHandler
    public void onInventoryOpen(InventoryOpenEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
        maybeStopRefreshTask();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        scaler.loadPlayer(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        sessions.remove(id);
        scaler.unloadPlayer(id);
        maybeStopRefreshTask();
    }

    private synchronized void ensureRefreshTask() {
        if (refreshTask != null) return;
        refreshTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (sessions.isEmpty()) {
                maybeStopRefreshTask();
                return;
            }
            long now = System.currentTimeMillis();
            for (Map.Entry<UUID, Session> e : sessions.entrySet()) {
                Session s = e.getValue();
                if (s.refresh() == null || now - s.since() > REFRESH_LIMIT_MS) continue;
                Player p = Bukkit.getPlayer(e.getKey());
                if (p == null || !p.isOnline()) continue;
                try {
                    s.refresh().accept(p);
                } catch (RuntimeException | LinkageError ex) {       // one player's screen must not freeze the others
                    org.illustro.picore.utils.FaultLog.warn(plugin, "[PiDialogs] refresh", ex);
                }
            }
        }, 20L, 20L);
    }

    private synchronized void maybeStopRefreshTask() {
        if (refreshTask == null) return;
        for (Session s : sessions.values()) {
            if (s.refresh() != null) return;
        }
        refreshTask.cancel();
        refreshTask = null;
    }

    private int resolveProtocol(UUID uuid) {
        if (!viaChecked) {
            viaChecked = true;
            if (Bukkit.getPluginManager().getPlugin("ViaVersion") != null) {
                try {
                    Class<?> via = Class.forName("com.viaversion.viaversion.api.Via");
                    viaApi = via.getMethod("getAPI").invoke(null);
                    viaVersionMethod = viaApi.getClass().getMethod("getPlayerVersion", UUID.class);
                } catch (Throwable ignored) {
                    viaApi = null;
                    viaVersionMethod = null;
                }
            }
        }
        if (viaApi == null || viaVersionMethod == null) return -1;
        try {
            return (int) viaVersionMethod.invoke(viaApi, uuid);
        } catch (Throwable ignored) {
            return -1;
        }
    }
}
