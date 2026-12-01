package org.illustro.picore.music;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@code /music} — player and admin CLI over {@link TrackLibrary}, {@link PlaylistLibrary}, and
 * {@link MusicPlayer} powered by PiCore's Simple Voice Chat bridge ({@code PiAudio}).
 */
public final class MusicCommand implements TabExecutor {

    private static final String BRAND = "§x§d§4§a§f§3§7Music §8» ";

    private static final class DownloadJob {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final List<String> doneIds = new ArrayList<>();
        final Set<String> used = new HashSet<>();
        String plName;
        int index;
        int total;
        int skipped;
        int consecFails;
        int consecAuthFails;
    }

    private final JavaPlugin plugin;
    private final MusicIngest ingest;
    private final TrackLibrary library;
    private final PlaylistLibrary playlists;
    private final MusicPlayer player;
    private volatile DownloadJob activeJob;

    public MusicCommand(JavaPlugin plugin, MusicIngest ingest, TrackLibrary library,
                        PlaylistLibrary playlists, MusicPlayer player) {
        this.plugin = plugin;
        this.ingest = ingest;
        this.library = library;
        this.playlists = playlists;
        this.player = player;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) { usage(sender); return true; }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "list" -> doList(sender, args);
            case "scan" -> {
                if (admin(sender)) {
                    library.load();
                    playlists.load();
                    sender.sendMessage(BRAND + "§arescanned — §f" + library.size() + "§a track(s), §f" + playlists.size() + "§a playlist(s).");
                }
            }
            case "login", "cookies", "auth" -> { if (admin(sender)) doLogin(sender); }
            case "setup", "tools" -> doSetup(sender);
            case "download", "dl" -> doDownload(sender, args);
            case "cancel", "stopdl", "abort" -> doCancel(sender);
            case "remove", "delete" -> doRemove(sender, args);
            case "play" -> doPlay(sender, args, Target.LOCATIONAL);
            case "radio" -> { if (admin(sender)) doPlay(sender, args, Target.RADIO); }
            case "personal", "me" -> doPlay(sender, args, Target.PERSONAL);
            case "pause" -> doPause(sender);
            case "resume" -> doResume(sender);
            case "skip", "next" -> doSkip(sender);
            case "stop" -> doStop(sender, args);
            case "playlist", "pl" -> doPlaylist(sender, args);
            default -> usage(sender);
        }
        return true;
    }

    private enum Target { LOCATIONAL, RADIO, PERSONAL }

    private void doLogin(CommandSender sender) {
        MiniMessage mm = MiniMessage.miniMessage();
        boolean has = ingest.cookiesFile() != null;
        sender.sendMessage(mm.deserialize("<gradient:#f9d423:#ff4e50>♪ YouTube login</gradient> <dark_gray>— status: " + (has ? "<green>cookies detected ✔" : "<red>no cookies yet ✘")));
        sender.sendMessage(mm.deserialize("<gray>YouTube blocks downloads from servers until you add a login cookie. It's 3 clicks:"));
        sender.sendMessage(mm.deserialize("<white>1) <gray>Install <click:open_url:'https://chromewebstore.google.com/detail/get-cookiestxt-locally/cclelndahbckbenkjhflpdbgdldlbecc'><aqua><u>Get cookies.txt LOCALLY</u></aqua></click> <dark_gray>(Chrome)<gray> or <click:open_url:'https://addons.mozilla.org/en-US/firefox/addon/cookies-txt/'><aqua><u>cookies.txt</u></aqua></click> <dark_gray>(Firefox)"));
        sender.sendMessage(mm.deserialize("<white>2) <gray>Open <click:open_url:'https://www.youtube.com'><aqua><u>YouTube</u></aqua></click> <gray>logged in <dark_gray>(use a throwaway Google account)<gray>, click the extension → <white>Export</white> → saves <white>cookies.txt</white>"));
        sender.sendMessage(mm.deserialize("<white>3) <gray>Upload <white>cookies.txt</white> into <white>plugins/PiCore/</white> <dark_gray>(panel file manager or SFTP)<gray> — it's picked up automatically."));
        sender.sendMessage(mm.deserialize("<dark_gray>Then retry your download. Re-check with <white>/music login</white>."));
    }

    private void doList(CommandSender sender, String[] args) {
        if (args.length > 1 && (args[1].equalsIgnoreCase("playlists") || args[1].equalsIgnoreCase("pl"))) {
            List<String> names = playlists.names();
            if (names.isEmpty()) { sender.sendMessage(BRAND + "§7no playlists yet — §f/music playlist create <name>"); return; }
            sender.sendMessage(BRAND + "§7playlists (§f" + names.size() + "§7):");
            for (String n : names) sender.sendMessage("§8• §f" + n + " §7(" + playlists.get(n).size() + " tracks)");
            return;
        }
        List<TrackLibrary.Track> all = library.all();
        if (all.isEmpty()) { sender.sendMessage(BRAND + "§7no saved tracks yet — §f/music download <url>"); return; }
        sender.sendMessage(BRAND + "§7saved tracks (§f" + all.size() + "§7):");
        for (TrackLibrary.Track t : all) sender.sendMessage("§8• §f" + t.id + " §7" + t.title + dur(t.durationMs));
    }

    private void doSetup(CommandSender sender) {
        if (!admin(sender)) return;
        if (ingest.allToolsReady()) {
            sender.sendMessage(BRAND + "§aall audio tools ready (ffmpeg, yt-dlp, deno) at §f" + ingest.toolsSource());
            return;
        }
        sender.sendMessage(BRAND + "§7downloading missing tools (ffmpeg / yt-dlp / deno) from GitHub…");
        ingest.ensureToolsAsync(msg -> plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage(BRAND + "§7" + msg)))
                .thenAccept(err -> plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (err == null) sender.sendMessage(BRAND + "§atools ready at §f" + ingest.toolsSource());
                    else sender.sendMessage(BRAND + "§ctool download error: §f" + err);
                }));
    }

    private void doDownload(CommandSender sender, String[] args) {
        if (!admin(sender)) return;
        if (args.length >= 2 && (args[1].equalsIgnoreCase("cancel") || args[1].equalsIgnoreCase("stop"))) {
            doCancel(sender);
            return;
        }
        if (args.length < 2) { sender.sendMessage(BRAND + "§7usage: §f/music download <url> [id|name] [all] §7| §fcancel"); return; }
        DownloadJob cur = activeJob;
        if (cur != null && !cur.cancelled.get()) {
            sender.sendMessage(BRAND + "§ca download is already running (§f" + cur.index + "/" + cur.total + "§c) — run §f/music cancel §cfirst.");
            return;
        }
        if (!ingest.allToolsReady()) {
            if (!plugin.getConfig().getBoolean("music.auto-download-tools", true)) {
                sender.sendMessage(BRAND + "§cffmpeg/yt-dlp not found — run §f/music setup §cor drop binaries in plugins/PiCore/bin/.");
                return;
            }
            sender.sendMessage(BRAND + "§7downloading missing tools (ffmpeg / yt-dlp / deno) from GitHub first…");
            ingest.ensureToolsAsync(msg -> plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage(BRAND + "§7" + msg)))
                    .thenAccept(err -> plugin.getServer().getScheduler().runTask(plugin, () -> {
                        if (err != null) {
                            sender.sendMessage(BRAND + "§ccouldn't fetch tools: §f" + err);
                            return;
                        }
                        runDownload(sender, args);
                    }));
            return;
        }
        runDownload(sender, args);
    }

    private void doCancel(CommandSender sender) {
        if (!admin(sender)) return;
        DownloadJob job = activeJob;
        if (job == null || job.cancelled.getAndSet(true)) {
            ingest.cancelAll();
            sender.sendMessage(BRAND + "§7no active download.");
            return;
        }
        activeJob = null;
        ingest.cancelAll();
        savePartialPlaylist(job);
        sender.sendMessage(BRAND + "§ccancelled download at §f" + job.index + "/" + job.total
                + " §7(§a" + job.doneIds.size() + " saved§7, §c" + job.skipped + " skipped§7"
                + (job.plName != null && !job.doneIds.isEmpty() ? ", partial playlist §f" + job.plName + "§7 saved" : "") + ").");
    }

    private void savePartialPlaylist(DownloadJob job) {
        if (job.plName != null && !job.doneIds.isEmpty()) playlists.set(job.plName, job.doneIds);
    }

    private void runDownload(CommandSender sender, String[] args) {
        String url = args[1];

        if (MusicIngest.isPlaylistUrl(url)) {
            boolean all = flag(args, "all");
            String plNameArg = (args.length > 2 && !args[2].equalsIgnoreCase("all")) ? args[2] : null;
            int max = Math.max(1, plugin.getConfig().getInt("music.max-playlist-tracks", 50));
            DownloadJob job = new DownloadJob();
            activeJob = job;
            sender.sendMessage(BRAND + "§7reading playlist… §8(run §f/music cancel §8to abort)");
            ingest.enumeratePlaylist(url, (plTitle, entries, err) -> plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (job.cancelled.get() || activeJob != job) return;
                if (entries == null || entries.isEmpty()) {
                    activeJob = null;
                    sender.sendMessage(BRAND + "§ccouldn't read playlist: §f" + MusicIngest.cleanError(err) + botHint(err));
                    return;
                }
                List<MusicIngest.Entry> trimmed = entries;
                if (!all && entries.size() > max) {
                    trimmed = new ArrayList<>(entries.subList(0, max));
                    sender.sendMessage(BRAND + "§eplaylist has §f" + entries.size() + " §etracks — capping at §f" + max
                            + " §7(append §fall §7to override).");
                }
                String name = PlaylistLibrary.sanitize(plNameArg != null ? plNameArg : (plTitle != null ? plTitle : "playlist"));
                job.plName = name;
                job.total = trimmed.size();
                sender.sendMessage(MiniMessage.miniMessage().deserialize(
                        "<#d4af37>Music</#d4af37> <dark_gray>»</dark_gray> <green>downloading <white>" + trimmed.size()
                                + "</white> tracks into playlist <white>" + name + "</white></green> "
                                + "<click:run_command:'/music cancel'><hover:show_text:'<gray>Stop this download immediately</gray>'><red>[✖ Cancel]</red></hover></click>"));
                downloadSequential(sender, job, trimmed, 0);
            }));
            return;
        }

        if (args.length >= 3) {
            String id = TrackLibrary.sanitize(args[2]);
            String title = args.length > 3 ? String.join(" ", Arrays.copyOfRange(args, 3, args.length)) : id;
            startSingleDownload(sender, url, id, title);
        } else {
            sender.sendMessage(BRAND + "§7fetching title…");
            ingest.fetchTitle(url, (title, err) -> plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (title == null) {
                    sender.sendMessage(BRAND + "§ccouldn't read title: §f" + MusicIngest.cleanError(err)
                            + " §7— give an id: §f/music download <url> <id>");
                    return;
                }
                startSingleDownload(sender, url, TrackLibrary.sanitize(title), title);
            }));
        }
    }

    private void startSingleDownload(CommandSender sender, String url, String id, String title) {
        DownloadJob job = new DownloadJob();
        job.total = 1;
        activeJob = job;
        sender.sendMessage(BRAND + "§7downloading §f" + id + "§7…");
        library.downloadUrl(url, id, title, sender.getName(), job.cancelled, (ok, err) ->
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (activeJob == job) activeJob = null;
                    if (job.cancelled.get()) return;
                    sender.sendMessage(ok
                            ? BRAND + "§asaved §f" + id + "§a — §f/music play " + id
                            : BRAND + "§cdownload failed: §f" + MusicIngest.cleanError(err) + botHint(err));
                }));
    }

    private void downloadSequential(CommandSender sender, DownloadJob job, List<MusicIngest.Entry> entries, int i) {
        while (true) {
            if (job.cancelled.get() || activeJob != job) return;
            job.index = i;
            if (i >= entries.size()) {
                activeJob = null;
                savePartialPlaylist(job);
                sender.sendMessage(BRAND + "§aplaylist §f" + job.plName + "§a ready — §f" + job.doneIds.size()
                        + "§a tracks" + (job.skipped > 0 ? " §7(" + job.skipped + " skipped)" : "")
                        + ". §7Play: §f/music play pl:" + job.plName);
                return;
            }
            MusicIngest.Entry e = entries.get(i);
            TrackLibrary.Track existing = library.findByUrl(e.url);
            if (existing != null && !job.used.contains(existing.id)) {
                job.used.add(existing.id);
                job.doneIds.add(existing.id);
                job.consecFails = 0;
                job.consecAuthFails = 0;
                sender.sendMessage(BRAND + "§8[" + (i + 1) + "/" + entries.size() + "] §7reused §f" + existing.id);
                i++;
                continue;
            }
            break;
        }
        MusicIngest.Entry e = entries.get(i);
        final int curIdx = i;
        String base = TrackLibrary.sanitize(e.title);
        String id = base;
        int n = 2;
        while (job.used.contains(id) || library.has(id)) id = base + "-" + (n++);
        job.used.add(id);
        final String fid = id;
        library.downloadUrl(e.url, fid, e.title, sender.getName(), job.cancelled, (ok, err) ->
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (job.cancelled.get() || activeJob != job) return;
                    if (ok) {
                        job.doneIds.add(fid);
                        job.consecFails = 0;
                        job.consecAuthFails = 0;
                        sender.sendMessage(BRAND + "§8[" + (curIdx + 1) + "/" + entries.size() + "] §asaved §f" + fid);
                    } else {
                        job.skipped++;
                        job.consecFails++;
                        if (MusicIngest.isAuthOrRateError(err)) job.consecAuthFails++;
                        sender.sendMessage(BRAND + "§8[" + (curIdx + 1) + "/" + entries.size() + "] §cskipped §f" + fid
                                + " §8(" + MusicIngest.cleanError(err) + ")");
                        if (job.consecAuthFails >= 2) {
                            activeJob = null;
                            job.cancelled.set(true);
                            savePartialPlaylist(job);
                            sender.sendMessage(BRAND + "§caborted playlist: §fYouTube blocked further downloads (bot check / rate-limit) — update §ecookies.txt §f(/music login)."
                                    + (!job.doneIds.isEmpty() ? " §7Saved §f" + job.doneIds.size() + "§7 tracks to §f" + job.plName : ""));
                            return;
                        }
                        if (job.consecFails >= 5) {
                            activeJob = null;
                            job.cancelled.set(true);
                            savePartialPlaylist(job);
                            sender.sendMessage(BRAND + "§caborted playlist after 5 consecutive failures."
                                    + (!job.doneIds.isEmpty() ? " §7Saved §f" + job.doneIds.size() + "§7 tracks to §f" + job.plName : ""));
                            return;
                        }
                    }
                    downloadSequential(sender, job, entries, curIdx + 1);
                }));
    }

    private void doRemove(CommandSender sender, String[] args) {
        if (!admin(sender)) return;
        if (args.length < 2) { sender.sendMessage(BRAND + "§7usage: §f/music remove <id>"); return; }
        String id = TrackLibrary.sanitize(args[1]);
        if (library.remove(id)) {
            playlists.purgeTrack(id);
            sender.sendMessage(BRAND + "§aremoved §f" + id + "§a.");
        } else {
            sender.sendMessage(BRAND + "§cno track '§f" + args[1] + "§c'.");
        }
    }

    private void doPlay(CommandSender sender, String[] args, Target target) {
        boolean needsPlayer = target != Target.RADIO;
        if (needsPlayer && !(sender instanceof Player)) { sender.sendMessage(BRAND + "§cplayer only."); return; }
        if (args.length < 2) { sender.sendMessage(BRAND + "§7usage: §f/music " + args[0].toLowerCase(Locale.ROOT) + " <id|pl:name> [loop]"); return; }
        if (!player.available()) { sender.sendMessage(BRAND + "§cSimple Voice Chat isn't active — can't play audio."); return; }
        List<String> queue = resolveQueue(sender, args[1]);
        if (queue == null) return;
        boolean loop = flag(args, "loop");
        switch (target) {
            case LOCATIONAL -> {
                Player p = (Player) sender;
                float dist = (float) plugin.getConfig().getDouble("music.command-distance", 48.0);
                boolean shuffle = args[1].toLowerCase(Locale.ROOT).startsWith("pl:");
                player.playLocational("cmd:" + p.getUniqueId(), queue, p.getLocation(), dist, loop, shuffle, 1.0, null,
                        ok -> p.sendMessage(ok ? BRAND + "§aplaying §f" + args[1] + "§a here." : BRAND + "§ccouldn't play that."));
            }
            case PERSONAL -> {
                Player p = (Player) sender;
                player.playPersonal(p, queue, loop,
                        ok -> p.sendMessage(ok ? BRAND + "§aplaying §f" + args[1] + "§a just for you." : BRAND + "§ccouldn't play that."));
            }
            case RADIO -> player.startRadio(queue, loop,
                    ok -> sender.sendMessage(ok ? BRAND + "§abroadcasting §f" + args[1] + "§a to everyone." : BRAND + "§ccouldn't start radio."));
        }
    }

    private List<String> resolveQueue(CommandSender sender, String arg) {
        if (arg.regionMatches(true, 0, "pl:", 0, 3)) {
            String name = arg.substring(3);
            List<String> ids = playlists.get(name);
            if (ids == null) { sender.sendMessage(BRAND + "§cno playlist '§f" + name + "§c'. §7Try §f/music list playlists"); return null; }
            List<String> live = new ArrayList<>();
            for (String id : ids) if (library.get(id) != null) live.add(id);
            if (live.isEmpty()) { sender.sendMessage(BRAND + "§cplaylist '§f" + name + "§c' has no playable tracks."); return null; }
            return live;
        }
        if (library.get(arg) == null) { sender.sendMessage(BRAND + "§cno track '§f" + arg + "§c'. §7Try §f/music list"); return null; }
        return List.of(TrackLibrary.sanitize(arg));
    }

    private void doPause(CommandSender sender) {
        if (!(sender instanceof Player p)) { sender.sendMessage(BRAND + "§cplayer only."); return; }
        boolean any = player.pause("cmd:" + p.getUniqueId()) | player.pause("personal:" + p.getUniqueId());
        p.sendMessage(any ? BRAND + "§7paused." : BRAND + "§7nothing playing.");
    }

    private void doResume(CommandSender sender) {
        if (!(sender instanceof Player p)) { sender.sendMessage(BRAND + "§cplayer only."); return; }
        boolean any = player.resume("cmd:" + p.getUniqueId()) | player.resume("personal:" + p.getUniqueId());
        p.sendMessage(any ? BRAND + "§aresumed." : BRAND + "§7nothing paused.");
    }

    private void doSkip(CommandSender sender) {
        if (!(sender instanceof Player p)) { sender.sendMessage(BRAND + "§cplayer only."); return; }
        boolean any = player.skip("cmd:" + p.getUniqueId()) | player.skip("personal:" + p.getUniqueId());
        p.sendMessage(any ? BRAND + "§7skipped." : BRAND + "§7nothing to skip.");
    }

    private void doStop(CommandSender sender, String[] args) {
        String what = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (what.equals("all")) {
            if (!admin(sender)) return;
            player.stopAll();
            sender.sendMessage(BRAND + "§7stopped ALL music.");
            return;
        }
        if (what.equals("radio")) {
            if (!admin(sender)) return;
            player.stop(MusicPlayer.RADIO_KEY);
            sender.sendMessage(BRAND + "§7radio stopped.");
            return;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage(BRAND + "§7use §f/music stop radio§7 or §f/music stop all§7 from console.");
            return;
        }
        player.stop("cmd:" + p.getUniqueId());
        player.stop("personal:" + p.getUniqueId());
        p.sendMessage(BRAND + "§7stopped your music.");
    }

    private void doPlaylist(CommandSender sender, String[] args) {
        if (args.length < 2) { sender.sendMessage(BRAND + "§7/music playlist §fcreate|delete|add|remove|list|play §7<name> [args]"); return; }
        String sub = args[1].toLowerCase(Locale.ROOT);
        if (sub.equals("list")) {
            if (args.length < 3) { doList(sender, new String[]{ "list", "playlists" }); return; }
            List<String> ids = playlists.get(args[2]);
            if (ids == null) { sender.sendMessage(BRAND + "§cno playlist '§f" + args[2] + "§c'."); return; }
            sender.sendMessage(BRAND + "§7playlist §f" + PlaylistLibrary.sanitize(args[2]) + "§7 (" + ids.size() + "):");
            for (String id : ids) {
                TrackLibrary.Track t = library.get(id);
                sender.sendMessage("§8• §f" + id + (t == null ? " §c(missing)" : " §7" + t.title));
            }
            return;
        }
        if (sub.equals("play")) {
            if (args.length < 3) { sender.sendMessage(BRAND + "§7usage: §f/music playlist play <name> [radio|me] [loop]"); return; }
            String dest = args.length > 3 ? args[3].toLowerCase(Locale.ROOT) : "here";
            Target target = dest.equals("radio") ? Target.RADIO : (dest.equals("me") || dest.equals("personal")) ? Target.PERSONAL : Target.LOCATIONAL;
            if (target == Target.RADIO && !admin(sender)) return;
            doPlay(sender, new String[]{ args[0], "pl:" + args[2], flag(args, "loop") ? "loop" : "" }, target);
            return;
        }
        if (!admin(sender)) return;
        switch (sub) {
            case "create" -> {
                if (args.length < 3) { sender.sendMessage(BRAND + "§7usage: §f/music playlist create <name>"); return; }
                sender.sendMessage(BRAND + "§acreated playlist §f" + playlists.create(args[2]) + "§a.");
            }
            case "delete" -> {
                if (args.length < 3) { sender.sendMessage(BRAND + "§7usage: §f/music playlist delete <name>"); return; }
                sender.sendMessage(playlists.delete(args[2]) ? BRAND + "§adeleted §f" + args[2] + "§a." : BRAND + "§cno playlist '§f" + args[2] + "§c'.");
            }
            case "add" -> {
                if (args.length < 4) { sender.sendMessage(BRAND + "§7usage: §f/music playlist add <name> <trackId>"); return; }
                String id = TrackLibrary.sanitize(args[3]);
                if (library.get(id) == null) { sender.sendMessage(BRAND + "§cno track '§f" + args[3] + "§c'."); return; }
                sender.sendMessage(playlists.add(args[2], id)
                        ? BRAND + "§aadded §f" + id + "§a to §f" + PlaylistLibrary.sanitize(args[2])
                        : BRAND + "§7already in the playlist.");
            }
            case "remove" -> {
                if (args.length < 4) { sender.sendMessage(BRAND + "§7usage: §f/music playlist remove <name> <trackId>"); return; }
                sender.sendMessage(playlists.removeTrack(args[2], TrackLibrary.sanitize(args[3]))
                        ? BRAND + "§aremoved from §f" + PlaylistLibrary.sanitize(args[2])
                        : BRAND + "§cnot in that playlist.");
            }
            default -> sender.sendMessage(BRAND + "§7/music playlist §fcreate|delete|add|remove|list|play");
        }
    }

    private static String dur(long ms) {
        return ms > 0 ? " §8(" + (ms / 60000) + ":" + String.format("%02d", (ms / 1000) % 60) + ")" : "";
    }

    private static boolean flag(String[] args, String f) {
        for (String a : args) if (a.equalsIgnoreCase(f)) return true;
        return false;
    }

    private boolean admin(CommandSender sender) {
        if (sender.hasPermission("picore.music.admin") || sender.hasPermission("picore.admin")
                || sender.hasPermission("machineconstruct.music.admin")) {
            return true;
        }
        sender.sendMessage(BRAND + "§cno permission.");
        return false;
    }

    private void usage(CommandSender sender) {
        sender.sendMessage(BRAND + "§7play: §flist§7, §fplay <id|pl:name>§7, §fradio§7, §fpersonal§7, §fpause§7, §fresume§7, §fskip§7, §fstop [radio|all]");
        sender.sendMessage(BRAND + "§7manage: §fdownload <url> [id]§7, §fcancel§7, §fsetup§7, §flogin§7, §fremove <id>§7, §fplaylist …§7, §fscan");
    }

    private static String botHint(String err) {
        if (err == null) return "";
        String l = err.toLowerCase(Locale.ROOT);
        if (l.contains("/music login")) return "";
        return (l.contains("sign in") || l.contains("bot") || l.contains("cookie")) ? " §7— run §f/music login" : "";
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("list", "play", "radio", "personal", "pause", "resume", "skip", "stop", "download", "cancel", "setup", "login", "remove", "playlist", "scan"));
            String p = args[0].toLowerCase(Locale.ROOT);
            subs.removeIf(s -> !s.startsWith(p));
            return subs;
        }
        String s = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            String p = args[1].toLowerCase(Locale.ROOT);
            if (s.equals("play") || s.equals("radio") || s.equals("personal") || s.equals("me")) {
                List<String> out = new ArrayList<>();
                for (TrackLibrary.Track t : library.all()) if (t.id.startsWith(p)) out.add(t.id);
                for (String n : playlists.names()) if (("pl:" + n).startsWith(p)) out.add("pl:" + n);
                return out;
            }
            if (s.equals("remove")) {
                List<String> out = new ArrayList<>();
                for (TrackLibrary.Track t : library.all()) if (t.id.startsWith(p)) out.add(t.id);
                return out;
            }
            if (s.equals("stop")) return List.of("radio", "all");
            if (s.equals("playlist") || s.equals("pl")) return List.of("create", "delete", "add", "remove", "list", "play");
        }
        if (args.length == 3 && (s.equals("playlist") || s.equals("pl"))) {
            String p = args[2].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String n : playlists.names()) if (n.startsWith(p)) out.add(n);
            return out;
        }
        if (args.length == 4 && (s.equals("playlist") || s.equals("pl"))
                && (args[1].equalsIgnoreCase("add") || args[1].equalsIgnoreCase("remove"))) {
            String p = args[3].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (TrackLibrary.Track t : library.all()) if (t.id.startsWith(p)) out.add(t.id);
            return out;
        }
        return List.of();
    }

    public void register(JavaPlugin owner) {
        if (owner.getCommand("music") != null) {
            owner.getCommand("music").setExecutor(this);
            owner.getCommand("music").setTabCompleter(this);
        }
    }
}
