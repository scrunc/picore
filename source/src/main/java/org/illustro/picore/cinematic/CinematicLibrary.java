package org.illustro.picore.cinematic;

import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Saved cinematics for ANY use (not just games): {@code plugins/PiCore/cinematics/<id>.yml}, made with the
 * BuildBridge client's camera-path editor (sent over the {@code picore:cinema} channel) or by hand, played with
 * {@code /picore cinema play <id> [player|all]} (console too - so menus, NPCs, scripts and other plugins can trigger
 * them) or {@link #load} from code. Triggers: the first-join tour ({@code triggers.yml: first-join}).
 *
 * <pre>
 * name: Spawn tour
 * world: world
 * skippable: true          # sneak to leave early
 * body-double: false
 * smooth: true             # one curve through the keys (false = straight lines)
 * start: [x, y, z, yaw, pitch]
 * keys:                    # each: glide there over `ticks`, eased (smooth | linear | in | out)
 *   - [x, y, z, yaw, pitch, ticks, smooth]
 * effects:                 # at = tick on the timeline
 *   - {at: 0, type: title, title: "&amp;6Welcome", subtitle: "&amp;7to the server", fade-in: 10, stay: 60, fade-out: 10}
 *   - {at: 40, type: sound, sound: entity.player.levelup, volume: 1, pitch: 1}
 *   - {at: 60, type: actionbar, text: "&amp;eThe market"}
 *   - {at: 80, type: firework, pos: [x, y, z], colors: ["#FFAA00", "#FFFFFF"]}
 *   - {at: 90, type: particles, particle: END_ROD, pos: [x, y, z], count: 40, spread: 1.0, speed: 0.02}
 *   - {at: 100, type: shake, ticks: 10, strength: 0.15}        # also: lightning (pos), vignette/frost/wobble (ticks), totem
 * </pre>
 */
public final class CinematicLibrary implements Listener, PluginMessageListener {

    public static final String CHANNEL = "picore:cinema";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final JavaPlugin plugin;
    private final PiCinematic engine;
    private final File dir;
    private final NamespacedKey seenKey;

    public CinematicLibrary(JavaPlugin plugin, PiCinematic engine) {
        this.plugin = plugin;
        this.engine = engine;
        this.dir = new File(plugin.getDataFolder(), "cinematics");
        this.seenKey = new NamespacedKey(plugin, "cinematic_seen");
        dir.mkdirs();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, this);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
    }

    public void shutdown() {
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, CHANNEL, this);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, CHANNEL);
    }

    // ============================================================== files

    public List<String> ids() {
        List<String> out = new ArrayList<>();
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".yml") && !n.equals("triggers.yml"));
        if (fs != null) for (File f : fs) out.add(f.getName().substring(0, f.getName().length() - 4));
        out.sort(String::compareTo);
        return out;
    }

    public static String cleanId(String raw) {
        String c = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
        return c.isEmpty() ? null : c;
    }

    public String text(String id) throws IOException { return Files.readString(new File(dir, id + ".yml").toPath(), StandardCharsets.UTF_8); }

    /** The cinematic {@code id}, or null (missing / its world isn't loaded). */
    public Cinematic load(String id) {
        File f = new File(dir, id + ".yml");
        if (!f.isFile()) return null;
        try { return parse(id, YamlConfiguration.loadConfiguration(f)); }
        catch (RuntimeException e) { plugin.getLogger().warning("[PiCinematic] " + id + ".yml: " + e.getMessage()); return null; }
    }

    /** Validates and stores {@code yaml} as {@code id} (old copy to cinematics/.backups/). */
    public void save(String id, String yaml) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        try { y.loadFromString(yaml); } catch (InvalidConfigurationException e) { throw new IOException("not valid YAML: " + e.getMessage()); }
        parse(id, y);                                                        // throws if it can't play
        File f = new File(dir, id + ".yml");
        if (f.isFile()) {
            File b = new File(dir, ".backups");
            b.mkdirs();
            Files.copy(f.toPath(), new File(b, id + "-" + LocalDateTime.now().format(STAMP) + ".yml").toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.writeString(f.toPath(), yaml, StandardCharsets.UTF_8);
    }

    public static Cinematic parse(String id, ConfigurationSection y) {
        World w = Bukkit.getWorld(y.getString("world", "world"));
        if (w == null) throw new IllegalArgumentException("world '" + y.getString("world") + "' isn't loaded");
        boolean script = CinematicScript.isScript(y);
        List<Map<?, ?>> shots = script ? y.getMapList("shots") : List.of();
        Location start;
        if (script) {
            if (shots.isEmpty()) throw new IllegalArgumentException("shots: is empty");
            try { start = CinematicScript.move(w, shots.get(0)).apply(0); }
            catch (RuntimeException ex) { throw new IllegalArgumentException("shot 1: " + ex.getMessage()); }
        } else start = pose(w, y.getList("start"));
        if (start == null) throw new IllegalArgumentException("no start: [x, y, z, yaw, pitch] (or shots:)");
        Cinematic.Builder b = Cinematic.builder(start).name(id)
                .skippable(y.getBoolean("skippable", true))
                .bodyDouble(y.getBoolean("body-double", false))
                .smooth(y.getBoolean("smooth", true))
                .style(CinematicScript.style(y));
        if (script) CinematicScript.shots(b, w, shots);
        for (Object o : script ? List.of() : y.getList("keys", List.of())) {
            if (!(o instanceof List<?> l) || l.size() < 6) continue;
            Location p = pose(w, l);
            int ticks = l.get(5) instanceof Number n ? n.intValue() : 40;
            Cinematic.Ease ease = l.size() > 6 ? Cinematic.Ease.of(String.valueOf(l.get(6))) : Cinematic.Ease.SMOOTH;
            b.to(p, ticks, ease);
        }
        // actors: fake players only the viewers see
        //   - {id: guide, skin: illustro_, name: "&6Guide", hand: DIAMOND_SWORD, helmet: ..., spawn: 0, despawn: -1,
        //      path: [[tick, x, y, z, yaw, pitch, "s"|"w"|"sw"|""], ...], say: [{at: 40, text: "Hi!", ticks: 60, sound: ""}]}
        for (Map<?, ?> m : y.getMapList("actors")) {
            List<CinematicActor.Step> path = new ArrayList<>();
            if (m.get("path") instanceof List<?> pl) for (Object o : pl) {
                if (!(o instanceof List<?> l) || l.size() < 6) continue;
                double[] v = new double[6];
                for (int i = 0; i < 6; i++) v[i] = l.get(i) instanceof Number n ? n.doubleValue() : 0;
                String fl = l.size() > 6 ? String.valueOf(l.get(6)) : "";
                org.bukkit.entity.Pose pose = org.bukkit.entity.Pose.STANDING;
                if (fl.contains("sit")) pose = org.bukkit.entity.Pose.SITTING;
                else if (fl.contains("lay")) pose = org.bukkit.entity.Pose.SLEEPING;
                else if (fl.contains("swim")) pose = org.bukkit.entity.Pose.SWIMMING;
                else if (fl.contains("spin")) pose = org.bukkit.entity.Pose.SPIN_ATTACK;
                else if (fl.contains("s")) pose = org.bukkit.entity.Pose.SNEAKING;
                path.add(new CinematicActor.Step((int) v[0], v[1], v[2], v[3], (float) v[4], (float) v[5], fl.contains("s") || pose == org.bukkit.entity.Pose.SNEAKING, fl.contains("w"), pose));
            }
            List<CinematicActor.Line> lines = new ArrayList<>();
            if (m.get("say") instanceof List<?> sl) for (Object o : sl) if (o instanceof Map<?, ?> lm)
                lines.add(new CinematicActor.Line(num(lm, "at", 0), str(lm, "text", ""), num(lm, "ticks", 60), str(lm, "sound", "")));
            b.actor(new CinematicActor(str(m, "id", "actor"), str(m, "skin", ""), str(m, "name", ""),
                    mat(m, "hand"), mat(m, "helmet"), mat(m, "chest"), mat(m, "legs"), mat(m, "boots"),
                    num(m, "spawn", 0), num(m, "despawn", -1), path, lines));
        }
        for (Map<?, ?> m : y.getMapList("effects")) {
            int at = m.get("at") instanceof Number n ? n.intValue() : 0;
            CinematicEffect fx = effect(w, m);
            if (fx != null) b.at(at, fx);
        }
        return b.build();
    }

    private static Location pose(World w, List<?> l) {
        if (l == null || l.size() < 3) return null;
        double[] v = new double[5];
        for (int i = 0; i < 5 && i < l.size(); i++) v[i] = l.get(i) instanceof Number n ? n.doubleValue() : 0;
        return new Location(w, v[0], v[1], v[2], (float) v[3], (float) v[4]);
    }

    private static String str(Map<?, ?> m, String k, String def) { Object o = m.get(k); return o == null ? def : String.valueOf(o); }
    private static int num(Map<?, ?> m, String k, int def) { return m.get(k) instanceof Number n ? n.intValue() : def; }
    private static double dbl(Map<?, ?> m, String k, double def) { return m.get(k) instanceof Number n ? n.doubleValue() : def; }

    private static org.bukkit.Material mat(Map<?, ?> m, String k) {
        Object o = m.get(k);
        if (o == null || String.valueOf(o).isBlank()) return null;
        return org.bukkit.Material.matchMaterial(String.valueOf(o));
    }

    static CinematicEffect effect(World w, Map<?, ?> m) {
        String type = str(m, "type", "").toLowerCase(Locale.ROOT);
        Location pos = m.get("pos") instanceof List<?> l ? pose(w, l) : null;
        return switch (type) {
            case "title" -> CinematicEffect.title(str(m, "title", ""), str(m, "subtitle", ""), num(m, "fade-in", 10), num(m, "stay", 60), num(m, "fade-out", 10));
            case "actionbar" -> CinematicEffect.actionBar(str(m, "text", ""));
            case "sound" -> {
                String key = str(m, "sound", "ui.button.click").toLowerCase(Locale.ROOT);
                if (pos != null || key.contains(":")) yield CinematicEffect.sound(key, pos, (float) dbl(m, "volume", 1), (float) dbl(m, "pitch", 1));
                Sound s = Registry.SOUNDS.get(NamespacedKey.minecraft(key));
                yield s == null ? CinematicEffect.sound(key, null, (float) dbl(m, "volume", 1), (float) dbl(m, "pitch", 1))
                        : CinematicEffect.sound(s, (float) dbl(m, "volume", 1), (float) dbl(m, "pitch", 1));
            }
            case "fade" -> CinematicEffect.fade(Math.max(0, Math.min(255, num(m, "alpha", 255))),
                    CinematicScript.color(str(m, "color", "#000000")).asRGB(), num(m, "ticks", 20));
            case "flash" -> CinematicEffect.all(CinematicEffect.fade(255, CinematicScript.color(str(m, "color", "#FFFFFF")).asRGB(), 2));
            case "letterbox" -> CinematicEffect.letterbox(!"false".equalsIgnoreCase(str(m, "on", "true")), num(m, "ticks", 24));
            case "caption" -> CinematicEffect.caption(str(m, "speaker", ""), str(m, "text", ""), num(m, "ticks", 80),
                    !"false".equalsIgnoreCase(str(m, "typewriter", "true")));
            case "callout" -> pos == null ? null : CinematicEffect.callout(pos, str(m, "text", ""), str(m, "sub", ""), num(m, "ticks", 80));
            case "highlight" -> pos == null ? null : CinematicEffect.highlight(pos, num(m, "ticks", 60), CinematicScript.color(str(m, "color", "#FFD54A")));
            case "shake" -> CinematicEffect.shake(num(m, "ticks", 10), dbl(m, "strength", 0.15));
            case "vignette" -> CinematicEffect.vignette(num(m, "ticks", 40));
            case "frost" -> CinematicEffect.frost(num(m, "ticks", 40));
            case "wobble" -> CinematicEffect.wobble(num(m, "ticks", 60));
            case "totem" -> CinematicEffect.totem();
            case "lightning" -> pos == null ? null : CinematicEffect.lightning(pos);
            case "particles" -> {
                if (pos == null) yield null;
                Particle p;
                try { p = Particle.valueOf(str(m, "particle", "END_ROD").toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { p = Particle.END_ROD; }
                yield CinematicEffect.particles(p, pos, num(m, "count", 30), dbl(m, "spread", 1), dbl(m, "speed", 0.02));
            }
            case "firework" -> {
                if (pos == null) yield null;
                List<Color> cs = new ArrayList<>();
                if (m.get("colors") instanceof List<?> cl) for (Object c : cl) {
                    try { cs.add(Color.fromRGB(Integer.parseInt(String.valueOf(c).replace("#", ""), 16))); } catch (RuntimeException ignored) { }
                }
                if (cs.isEmpty()) cs.add(Color.ORANGE);
                FireworkEffect.Type t;
                try { t = FireworkEffect.Type.valueOf(str(m, "shape", "BALL_LARGE").toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { t = FireworkEffect.Type.BALL_LARGE; }
                yield CinematicEffect.firework(pos, t, cs.toArray(new Color[0]));
            }
            default -> null;
        };
    }

    // ============================================================== playing

    public String play(String id, List<Player> to) {
        Cinematic c = load(id);
        if (c == null) return "No cinematic '" + id + "' (or its world isn't loaded).";
        if (to.isEmpty()) return "Nobody to show it to.";
        engine.play(plugin, c, to, null);
        return null;
    }

    // ============================================================== first-join tour

    private File triggers() { return new File(dir, "triggers.yml"); }

    public String firstJoin() { return YamlConfiguration.loadConfiguration(triggers()).getString("first-join", ""); }

    public void setFirstJoin(String id) throws IOException {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(triggers());
        y.set("first-join", id == null ? "" : id);
        if (!y.contains("first-join-new-players-only")) y.set("first-join-new-players-only", true);
        if (!y.contains("first-join-delay-ticks")) y.set("first-join-delay-ticks", 60);
        y.save(triggers());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(triggers());
        String id = y.getString("first-join", "");
        if (id == null || id.isBlank()) return;
        if (p.getPersistentDataContainer().has(seenKey, PersistentDataType.STRING)
                && id.equals(p.getPersistentDataContainer().get(seenKey, PersistentDataType.STRING))) return;
        if (y.getBoolean("first-join-new-players-only", true) && p.hasPlayedBefore()) return;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline() || engine.inCinematic(p)) return;
            Cinematic c = load(id);
            if (c == null) return;
            p.getPersistentDataContainer().set(seenKey, PersistentDataType.STRING, id);
            engine.play(plugin, c, List.of(p), null);
        }, Math.max(1, y.getInt("first-join-delay-ticks", 60)));
    }

    // ============================================================== commands (/picore cinema ...)

    public boolean command(CommandSender s, String[] a) {
        String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
        switch (op) {
            case "list" -> {
                List<String> ids = ids();
                s.sendMessage("§bCinematics (" + ids.size() + "): §f" + (ids.isEmpty() ? "none yet - make one with the BuildBridge client's camera editor" : String.join(", ", ids)));
                String fj = firstJoin();
                s.sendMessage("§7First-join tour: §f" + (fj.isBlank() ? "off" : fj));
            }
            case "play" -> {
                if (a.length < 3) { s.sendMessage("§c/picore cinema play <id> [player|all]"); return true; }
                List<Player> to = new ArrayList<>();
                if (a.length > 3 && a[3].equalsIgnoreCase("all")) to.addAll(Bukkit.getOnlinePlayers());
                else if (a.length > 3) { Player t = Bukkit.getPlayerExact(a[3]); if (t != null) to.add(t); }
                else if (s instanceof Player p) to.add(p);
                String err = play(a[2], to);
                s.sendMessage(err == null ? "§aPlaying §f" + a[2] + "§a for " + to.size() + " player(s)." : "§c" + err);
            }
            case "info" -> {
                if (a.length < 3) { s.sendMessage("§c/picore cinema info <id>"); return true; }
                Cinematic c = load(a[2]);
                if (c == null) { s.sendMessage("§cNo cinematic '" + a[2] + "' (or it doesn't parse - see console)."); return true; }
                CinematicStyle st = c.style();
                s.sendMessage("§b" + a[2] + "§7: " + String.format(Locale.ROOT, "%.1f", c.length() / 20.0) + " s, " + c.chapters().size() + " chapter(s)"
                        + (st.letterbox() ? ", letterbox" : "") + (st.changesSky() ? ", sky " + st.timeFrom() + (st.timeTo() >= 0 ? "->" + st.timeTo() : "") : "")
                        + (st.hasMusic() ? ", music " + st.music() : "") + (c.skippable() ? ", skippable" : ""));
                for (Cinematic.Chapter ch : c.chapters())
                    s.sendMessage("§8  " + String.format(Locale.ROOT, "%5.1f s", ch.tick() / 20.0) + " §f" + ch.name());
            }
            case "stop" -> {
                Player t = a.length > 2 ? Bukkit.getPlayerExact(a[2]) : s instanceof Player p ? p : null;
                if (t == null) { s.sendMessage("§c/picore cinema stop [player]"); return true; }
                engine.release(t);
                s.sendMessage("§7Stopped " + t.getName() + "'s cinematic.");
            }
            case "firstjoin" -> {
                if (a.length < 3) { String fj = firstJoin(); s.sendMessage("§7First-join tour: §f" + (fj.isBlank() ? "off" : fj) + " §8(/picore cinema firstjoin <id|off>)"); return true; }
                String id = a[2].equalsIgnoreCase("off") ? null : cleanId(a[2]);
                if (id != null && !ids().contains(id)) { s.sendMessage("§cNo cinematic '" + id + "'."); return true; }
                try { setFirstJoin(id); s.sendMessage(id == null ? "§7First-join tour off." : "§aNew players now watch §f" + id + "§a when they first join."); }
                catch (IOException e) { s.sendMessage("§cCouldn't save: " + e.getMessage()); }
            }
            default -> s.sendMessage("§c/picore cinema list | play <id> [player|all] | info <id> | stop [player] | firstjoin <id|off>");
        }
        return true;
    }

    public List<String> complete(String[] a) {
        if (a.length == 2) return List.of("list", "play", "info", "stop", "firstjoin");
        if (a.length == 3 && (a[1].equalsIgnoreCase("play") || a[1].equalsIgnoreCase("info") || a[1].equalsIgnoreCase("firstjoin"))) {
            List<String> out = new ArrayList<>(ids());
            if (a[1].equalsIgnoreCase("firstjoin")) out.add("off");
            return out;
        }
        if (a.length == 4 && a[1].equalsIgnoreCase("play")) {
            List<String> out = new ArrayList<>(List.of("all"));
            for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
            return out;
        }
        return List.of();
    }

    // ============================================================== the editor channel (BuildBridge client)

    /**
     * {@code picore:cinema}: UTF op, then op data. Client → server: {@code list}, {@code get <id>}, {@code save <id>
     * <yaml>}, {@code preview <yaml>}. Server → client: {@code list <n> <id>...}, {@code yaml <id> <yaml>},
     * {@code result <ok> <message>}. Needs {@code picore.cinema.edit}.
     */
    @Override
    public void onPluginMessageReceived(String channel, Player p, byte[] msg) {
        if (!CHANNEL.equals(channel)) return;
        if (!p.hasPermission("picore.cinema.edit")) { reply(p, "result", false, "You need picore.cinema.edit to edit cinematics here."); return; }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(msg))) {
            String op = in.readUTF();
            switch (op) {
                case "list" -> {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    DataOutputStream out = new DataOutputStream(bo);
                    List<String> ids = ids();
                    out.writeUTF("list");
                    out.writeInt(ids.size());
                    for (String id : ids) out.writeUTF(id);
                    p.sendPluginMessage(plugin, CHANNEL, bo.toByteArray());
                }
                case "get" -> {
                    String id = cleanId(in.readUTF());
                    if (id == null || !ids().contains(id)) { reply(p, "result", false, "No cinematic '" + id + "'."); return; }
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    DataOutputStream out = new DataOutputStream(bo);
                    out.writeUTF("yaml");
                    out.writeUTF(id);
                    writeLong(out, text(id));
                    p.sendPluginMessage(plugin, CHANNEL, bo.toByteArray());
                }
                case "save" -> {
                    String id = cleanId(in.readUTF());
                    String yaml = withWorld(readLong(in), p);
                    if (id == null) { reply(p, "result", false, "Bad id."); return; }
                    save(id, yaml);
                    reply(p, "result", true, "Saved cinematic " + id + " on the server.");
                }
                case "preview" -> {
                    String yaml = withWorld(readLong(in), p);
                    YamlConfiguration y = new YamlConfiguration();
                    y.loadFromString(yaml);
                    engine.play(plugin, parse("preview", y), List.of(p), null);
                    reply(p, "result", true, "Previewing…");
                }
                default -> reply(p, "result", false, "Unknown request " + op);
            }
        } catch (Exception e) {
            reply(p, "result", false, "Cinematic request failed: " + e.getMessage());
        }
    }

    /** The editor doesn't know the server's world names: a cinematic without one is in the editor's world. */
    private static String withWorld(String yaml, Player p) throws InvalidConfigurationException {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(yaml);
        if (y.getString("world", "").isBlank()) { y.set("world", p.getWorld().getName()); return y.saveToString(); }
        return yaml;
    }

    private void reply(Player p, String op, boolean ok, String message) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeUTF(op);
            out.writeBoolean(ok);
            out.writeUTF(message);
            p.sendPluginMessage(plugin, CHANNEL, bo.toByteArray());
        } catch (IOException ignored) { }
    }

    /** UTF-8 with an int length (writeUTF caps at 64 KB). */
    static void writeLong(DataOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }

    static String readLong(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 1_000_000) throw new IOException("too big");
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }
}
