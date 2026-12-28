package org.illustro.picore.pack;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.scheduler.BukkitTask;
import org.illustro.picore.PiCore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** The {@link PiPacks} implementation: registry, per-player state, status events and the HTTP host. */
public final class PiPackService implements PiPacks, Listener {

    /** Java protocol 765 = 1.20.3, the first client with several server packs at once. */
    private static final int MIN_PROTOCOL = 765;

    private final PiCore plugin;
    private final PackHttpServer http;
    private final PiPackCompiler compiler;
    private final Map<String, Entry> packs = new ConcurrentHashMap<>();          // owner:id (lower case)
    private final Map<UUID, Map<UUID, Sent>> players = new ConcurrentHashMap<>(); // player -> pack uuid -> state
    private final Map<UUID, Map<UUID, Integer>> expectedDiscards = new ConcurrentHashMap<>();
    private String baseUrl = "";
    private String prompt = "";
    private int timeoutSeconds = 45;
    private long maxBytes = 8L * 1024 * 1024;
    private List<String> autoSend = List.of();

    private record Entry(String owner, String id, UUID uuid, String url, String sha1, byte[] hash, long size, File file)
            implements Pack { }

    private static final class Sent {
        final Entry pack;
        final boolean keep;
        PackStatus status = PackStatus.PENDING;
        boolean removing;
        final List<CompletableFuture<PackStatus>> waiting = new ArrayList<>();
        BukkitTask timeout;

        Sent(Entry pack, boolean keep) { this.pack = pack; this.keep = keep; }
    }

    public PiPackService(PiCore plugin) {
        this.plugin = plugin;
        this.http = new PackHttpServer(plugin.getLogger());
        this.compiler = new PiPackCompiler(plugin);
        applyConfig(true);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getServicesManager().register(PiPacks.class, this, plugin, ServicePriority.Normal);
        PiPackCompiler.BuildResult built = compiler.build();
        if (built.zipFile() != null) {
            plugin.getLogger().info("[Packs] " + built.message());
        }
        int found = loadFolder();
        plugin.getLogger().info("[Packs] ready - HTTP host " + (http.running() ? "on " + baseUrl : "off")
                + ", " + found + " pack(s) from plugins/PiCore/packs/"
                + (autoSend.isEmpty() ? "" : ", auto-send: " + autoSend) + ".");
        // Re-compile once after all dependent plugins finish onEnable() so merged folders/assets are included on first boot.
        if (!plugin.getConfig().getStringList("packs.compiler.merge-folders").isEmpty()) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                PiPackCompiler.BuildResult post = buildAndReload(false);
                if (post.ok() && post.zipFile() != null) {
                    plugin.getLogger().info("[Packs] Post-boot unified rebuild: " + post.message());
                }
            });
        }
    }

    private void applyConfig(boolean startHttp) {
        ConfigurationSection c = plugin.getConfig().getConfigurationSection("packs");
        if (c == null) c = plugin.getConfig().createSection("packs");
        prompt = ChatColor.translateAlternateColorCodes('&', c.getString("prompt", ""));
        timeoutSeconds = Math.max(5, c.getInt("timeout-seconds", 45));
        maxBytes = Math.max(1, c.getInt("http.max-pack-mb", 8)) * 1024L * 1024L;
        List<String> rawAuto = c.getStringList("auto-send");
        List<String> cleaned = new ArrayList<>();
        for (String s : rawAuto) {
            if (s != null && !s.isBlank()) cleaned.add(s.trim().toLowerCase(Locale.ROOT));
        }
        autoSend = List.copyOf(cleaned);
        if (!startHttp) return;
        int port = c.getInt("http.port", 0);
        String publicUrl = c.getString("http.public-url", "");
        if (c.getBoolean("http.enabled", true) && port > 0 && http.start(c.getString("http.bind", "0.0.0.0"), port, c.getInt("http.threads", 2))) {
            if (publicUrl == null || publicUrl.isBlank()) {
                String ip = Bukkit.getIp();
                if (ip == null || ip.isBlank() || ip.equals("0.0.0.0")) {
                    plugin.getLogger().warning("[Packs] packs.http.public-url is blank and server-ip is 0.0.0.0 - set the public address "
                            + "players reach (e.g. http://1.2.3.4:" + port + "), or packs will point at an unreachable URL.");
                    ip = "127.0.0.1";
                }
                publicUrl = "http://" + ip + ":" + port;
            }
            baseUrl = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
        }
    }

    /** Re-reads prompt / timeout / auto-send, recompiles glyphs+assets, and re-scans plugins/PiCore/packs/. */
    public int reload() {
        applyConfig(!http.running());
        compiler.build();
        // Prune PiCore folder packs whose zip files were deleted.
        File dir = new File(plugin.getDataFolder(), "packs");
        String prefix = (plugin.getName() + ":").toLowerCase(Locale.ROOT);
        for (Entry e : List.copyOf(packs.values())) {
            if (e.key().startsWith(prefix) && e.file() != null && !e.file().isFile()) {
                unregister(plugin, e.id());
            }
        }
        return loadFolder();
    }

    public PiPackCompiler compiler() { return compiler; }

    @Override
    public String glyph(String id) { return compiler.glyphChar(id); }

    @Override
    public String space(int px) { return compiler.space(px); }

    /** Rebuilds the compiled pack from glyphs/*.yml + assets/, reloads the HTTP host, and optionally pushes to online players. */
    public PiPackCompiler.BuildResult buildAndReload(boolean pushOnline) {
        applyConfig(!http.running());
        PiPackCompiler.BuildResult res = compiler.build();
        loadFolder();
        if (pushOnline && res.ok() && res.zipFile() != null) {
            Pack pk = get(plugin, res.packId());
            if (pk != null) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (supports(p)) load(p, pk, true);
                }
            }
        }
        return res;
    }

    public String exportItemsAdder(String namespace) {
        return compiler.exportItemsAdder(namespace);
    }

    private int loadFolder() {
        File dir = new File(plugin.getDataFolder(), "packs");
        if (!dir.isDirectory() && !dir.mkdirs()) return 0;
        File[] zips = dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".zip"));
        int n = 0;
        if (zips != null) for (File z : zips) {
            String id = z.getName().substring(0, z.getName().length() - 4);
            if (register(plugin, id, z) != null) n++;
        }
        return n;
    }

    public void shutdown() {
        for (Map<UUID, Sent> m : players.values()) for (Sent s : m.values()) if (s.timeout != null) s.timeout.cancel();
        players.clear();
        expectedDiscards.clear();
        http.stop();
        plugin.getServer().getServicesManager().unregister(PiPacks.class, this);
    }

    @Override
    public boolean isHttpRunning() {
        return http.running();
    }

    // ------------------------------------------------------------------ registry

    private static String key(String owner, String id) { return (owner + ":" + id).toLowerCase(Locale.ROOT); }

    private static UUID uuidFor(String owner, String id) {
        return UUID.nameUUIDFromBytes(("picore-pack:" + key(owner, id)).getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Pack register(Plugin owner, String id, File zip) {
        if (!http.running()) {
            plugin.getLogger().warning("[Packs] " + owner.getName() + ":" + id + " not registered - the HTTP host is off "
                    + "(set packs.http.port + public-url in PiCore's config, or host it yourself and use registerUrl).");
            return null;
        }
        try {
            if (!zip.isFile()) throw new IOException("no such file " + zip);
            if (zip.length() > maxBytes) throw new IOException("larger than packs.http.max-pack-mb");
            byte[] hash = sha1(zip);
            String hex = HexFormat.of().formatHex(hash);
            Entry old = packs.get(key(owner.getName(), id));
            http.put(hex, zip);
            Entry e = new Entry(owner.getName(), id, uuidFor(owner.getName(), id), baseUrl + "/p/" + hex + ".zip", hex, hash, zip.length(), zip);
            packs.put(key(owner.getName(), id), e);
            if (!hex.equals(old == null ? hex : old.sha1())) stopServing(old);
            return e;
        } catch (IOException | RuntimeException ex) {
            plugin.getLogger().warning("[Packs] could not register " + owner.getName() + ":" + id + " - " + ex.getMessage());
            return null;
        }
    }

    @Override
    public Pack registerUrl(Plugin owner, String id, String url, String sha1Hex) {
        if (url == null || url.isBlank()) {
            plugin.getLogger().warning("[Packs] " + owner.getName() + ":" + id + " not registered - blank URL.");
            return null;
        }
        String cleanHex = sha1Hex == null ? "" : sha1Hex.trim().toLowerCase(Locale.ROOT);
        byte[] hash = null;
        if (!cleanHex.isEmpty()) {
            try {
                byte[] parsed = HexFormat.of().parseHex(cleanHex);
                if (parsed.length != 20) {
                    plugin.getLogger().warning("[Packs] " + owner.getName() + ":" + id + " invalid SHA-1 length (" + parsed.length + " bytes); expected 20.");
                    return null;
                }
                hash = parsed;
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("[Packs] " + owner.getName() + ":" + id + " invalid SHA-1 hex: " + ex.getMessage());
                return null;
            }
        }
        Entry e = new Entry(owner.getName(), id, uuidFor(owner.getName(), id), url, cleanHex, hash, -1, null);
        packs.put(key(owner.getName(), id), e);
        return e;
    }

    @Override
    public void unregister(Plugin owner, String id) {
        Entry e = packs.remove(key(owner.getName(), id));
        stopServing(e);
    }

    /** Takes a dropped pack's file off the host - unless another pack has the same content (same hash, same link). */
    private void stopServing(Entry gone) {
        if (gone == null || gone.file() == null) return;
        for (Entry other : packs.values()) {
            if (other.file() == null || !other.sha1().equals(gone.sha1()) || !other.file().isFile()) continue;
            try {
                http.put(gone.sha1(), other.file());
                return;
            } catch (IOException ignored) { }
        }
        http.remove(gone.sha1());
    }

    @Override public Pack get(Plugin owner, String id) { return packs.get(key(owner.getName(), id)); }

    /** By "owner:id" (commands). */
    public Pack get(String ownerAndId) { return packs.get(ownerAndId.toLowerCase(Locale.ROOT)); }

    @Override public Collection<Pack> packs() { return List.copyOf(packs.values()); }

    private static byte[] sha1(File f) throws IOException {
        try (InputStream in = Files.newInputStream(f.toPath())) {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] buf = new byte[65536];
            for (int r; (r = in.read(buf)) > 0; ) md.update(buf, 0, r);
            return md.digest();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    // ------------------------------------------------------------------ per player

    @Override
    public CompletableFuture<PackStatus> load(Player player, Plugin owner, String id, boolean keep) {
        return load(player, packs.get(key(owner.getName(), id)), keep);
    }

    public CompletableFuture<PackStatus> load(Player player, Pack pack, boolean keep) {
        CompletableFuture<PackStatus> f = new CompletableFuture<>();
        if (!(pack instanceof Entry e) || !player.isOnline()) { f.complete(PackStatus.FAILED); return f; }
        if (!supports(player)) { f.complete(PackStatus.UNSUPPORTED); return f; }
        Map<UUID, Sent> mine = players.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());
        Sent s = mine.get(e.uuid());
        if (s != null && s.pack.sha1().equals(e.sha1()) && !s.removing) {
            if (s.status == PackStatus.LOADED) { f.complete(PackStatus.LOADED); return f; }
            if (s.status == PackStatus.PENDING) { s.waiting.add(f); return f; }
        }
        if (s != null && s.timeout != null) s.timeout.cancel();
        // A temporary load never downgrades a pack the player already keeps.
        Sent next = new Sent(e, keep || (s != null && s.keep && s.status == PackStatus.LOADED));
        next.waiting.add(f);
        if (s != null) next.waiting.addAll(s.waiting);
        mine.put(e.uuid(), next);
        next.timeout = Bukkit.getScheduler().runTaskLater(plugin, () -> settle(player.getUniqueId(), e.uuid(), PackStatus.TIMEOUT), timeoutSeconds * 20L);
        try {
            player.addResourcePack(e.uuid(), e.url(), e.hash(), prompt.isBlank() ? null : prompt, false);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("[Packs] sending " + e.key() + " to " + player.getName() + " failed: " + ex.getMessage());
            settle(player.getUniqueId(), e.uuid(), PackStatus.FAILED);
        }
        return f;
    }

    @Override
    public void unload(Player player, Plugin owner, String id) {
        Entry e = packs.get(key(owner.getName(), id));
        if (e != null) unload(player, e);
        else unloadUuid(player, uuidFor(owner.getName(), id));
    }

    public void unload(Player player, Pack pack) {
        if (pack != null) unloadUuid(player, pack.uuid());
    }

    private void unloadUuid(Player player, UUID packUuid) {
        Map<UUID, Sent> mine = players.get(player.getUniqueId());
        Sent s = mine == null ? null : mine.remove(packUuid);
        if (s == null) return;
        s.removing = true;
        if (s.timeout != null) s.timeout.cancel();
        for (CompletableFuture<PackStatus> f : s.waiting) f.complete(PackStatus.NONE);
        if (player.isOnline()) {
            expectedDiscards.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>())
                    .merge(packUuid, 1, Integer::sum);
            player.removeResourcePack(packUuid);
        }
    }

    @Override
    public void unloadTemporary(Player player) {
        Map<UUID, Sent> mine = players.get(player.getUniqueId());
        if (mine == null) return;
        for (Sent s : List.copyOf(mine.values())) if (!s.keep) unload(player, s.pack);
    }

    @Override
    public PackStatus status(Player player, Plugin owner, String id) {
        Entry e = packs.get(key(owner.getName(), id));
        return e == null ? PackStatus.NONE : status(player, e);
    }

    public PackStatus status(Player player, Pack pack) {
        Map<UUID, Sent> mine = players.get(player.getUniqueId());
        Sent s = mine == null ? null : mine.get(pack.uuid());
        if (s == null) return PackStatus.NONE;
        // A loaded older version counts as "not this pack" so callers re-load the new one.
        return s.pack.sha1().equals(((Entry) pack).sha1()) ? s.status : PackStatus.NONE;
    }

    @Override
    public boolean supports(Player player) {
        if (isBedrock(player)) return false;
        int protocol = protocolOf(player);
        return protocol <= 0 || protocol >= MIN_PROTOCOL;
    }

    private static boolean isBedrock(Player p) {
        if (Bukkit.getPluginManager().getPlugin("floodgate") == null) return false;
        try {
            Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            Object inst = api.getMethod("getInstance").invoke(null);
            return (boolean) api.getMethod("isFloodgatePlayer", UUID.class).invoke(inst, p.getUniqueId());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return false;
        }
    }

    private static int protocolOf(Player p) {
        try {
            var v = com.github.retrooper.packetevents.PacketEvents.getAPI().getPlayerManager().getClientVersion(p);
            return v == null ? -1 : v.getProtocolVersion();
        } catch (RuntimeException | LinkageError e) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ client answers

    @EventHandler(priority = EventPriority.MONITOR)
    public void onStatus(PlayerResourcePackStatusEvent e) {
        UUID playerId = e.getPlayer().getUniqueId();
        UUID packId = e.getID();
        if (e.getStatus() == PlayerResourcePackStatusEvent.Status.DISCARDED) {
            Map<UUID, Integer> exp = expectedDiscards.get(playerId);
            if (exp != null) {
                Integer count = exp.get(packId);
                if (count != null && count > 0) {
                    if (count == 1) exp.remove(packId);
                    else exp.put(packId, count - 1);
                    return; // expected discard from our own unload(), do not disturb any newer load()
                }
            }
        }
        Map<UUID, Sent> mine = players.get(playerId);
        Sent s = mine == null ? null : mine.get(packId);
        if (s == null || s.removing) return;
        switch (e.getStatus()) {
            case SUCCESSFULLY_LOADED -> settle(playerId, packId, PackStatus.LOADED);
            case DECLINED -> settle(playerId, packId, PackStatus.DECLINED);
            case FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD -> settle(playerId, packId, PackStatus.FAILED);
            // Another plugin cleared every server pack (setResourcePack): ours is gone - forget it so the next load re-sends.
            case DISCARDED -> {
                if (s.status == PackStatus.PENDING) settle(playerId, packId, PackStatus.FAILED);
                mine.remove(packId);
            }
            default -> { }   // ACCEPTED, DOWNLOADED: still working
        }
    }

    private void settle(UUID player, UUID packId, PackStatus st) {
        Map<UUID, Sent> mine = players.get(player);
        Sent s = mine == null ? null : mine.get(packId);
        if (s == null || s.status != PackStatus.PENDING) return;
        s.status = st;
        if (s.timeout != null) { s.timeout.cancel(); s.timeout = null; }
        if (st != PackStatus.LOADED) mine.remove(packId);   // nothing on the client to keep track of
        List<CompletableFuture<PackStatus>> w = List.copyOf(s.waiting);
        s.waiting.clear();
        for (CompletableFuture<PackStatus> f : w) {
            try { f.complete(st); } catch (RuntimeException ex) { plugin.getLogger().warning("[Packs] callback failed: " + ex); }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (autoSend.isEmpty()) return;
        Player player = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline() || !supports(player)) return;
            boolean sendAllFolder = autoSend.contains("*");
            String folderPrefix = (plugin.getName() + ":").toLowerCase(Locale.ROOT);
            for (Entry pk : packs.values()) {
                String k = pk.key().toLowerCase(Locale.ROOT);
                boolean match = (sendAllFolder && k.startsWith(folderPrefix))
                        || autoSend.contains(k)
                        || autoSend.contains(pk.id().toLowerCase(Locale.ROOT));
                if (match) {
                    load(player, pk, true);
                }
            }
        }, 10L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        expectedDiscards.remove(e.getPlayer().getUniqueId());
        Map<UUID, Sent> mine = players.remove(e.getPlayer().getUniqueId());
        if (mine == null) return;
        for (Sent s : mine.values()) {
            if (s.timeout != null) s.timeout.cancel();
            for (CompletableFuture<PackStatus> f : s.waiting) f.complete(PackStatus.NONE);
        }
    }

    // ------------------------------------------------------------------ /picore packs

    public List<String> describe() {
        List<String> out = new ArrayList<>();
        out.add("§bPiPacks §7- HTTP host " + (http.running() ? "§a" + baseUrl + " §8(" + http.served() + " downloads)" : "§coff"));
        if (packs.isEmpty()) out.add("§8  (no packs registered)");
        for (Entry e : packs.values()) {
            int loaded = 0;
            for (Map<UUID, Sent> m : players.values()) {
                Sent s = m.get(e.uuid());
                if (s != null && s.status == PackStatus.LOADED) loaded++;
            }
            out.add("§8  • §e" + e.key() + " §7" + (e.size() < 0 ? "external" : (e.size() / 1024) + " KB")
                    + " §8sha1 " + e.sha1().substring(0, Math.min(8, e.sha1().length())) + " §7loaded by §f" + loaded);
        }
        return out;
    }
}
