package org.illustro.picore.replay;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A recording opened for review — either a session folder ({@code index.json}) or a clip folder
 * ({@code clip.json} + {@code session-index.json}). Exposes the playable range, the segment list, the
 * block palette (with {@code minecraft:air} guaranteed present), the timeline markers and the actors.
 * Load it off the main thread.
 */
public final class SessionData {

    public record Seg(File file, int index, long t0, long t1) { }
    public record Marker(long t, long wall, String kind, String text, String by) { }

    public final File dir;
    public final boolean clip;
    public final String player;
    public final UUID uuid;
    public final long startWall;
    public final long from, to;            // playable range in session ms
    public final boolean live;
    public final List<Seg> segments;
    public final List<String> palette;
    public final int airIdx;
    public final List<Marker> markers;
    public final Map<Integer, String> actors;
    public final JsonObject client;
    public final String clipNote, clipBy, title;
    public final boolean match;
    public final int views;
    public final List<String> spectators;

    private SessionData(File dir, boolean clip, String player, UUID uuid, long startWall, long from, long to, boolean live,
                        List<Seg> segments, List<String> palette, int airIdx, List<Marker> markers,
                        Map<Integer, String> actors, JsonObject client, String clipNote, String clipBy, String title,
                        boolean match, int views, List<String> spectators) {
        this.dir = dir; this.clip = clip; this.player = player; this.uuid = uuid; this.startWall = startWall;
        this.from = from; this.to = to; this.live = live; this.segments = segments; this.palette = palette;
        this.airIdx = airIdx; this.markers = markers; this.actors = actors; this.client = client;
        this.clipNote = clipNote; this.clipBy = clipBy; this.title = title; this.match = match;
        this.views = views; this.spectators = spectators;
    }

    /**
     * @param liveDurationMs the live session's current length when this folder is still being recorded
     *                       (the on-disk index lags up to one segment), or {@code -1}
     */
    public static SessionData load(File dir, long liveDurationMs) throws IOException {
        File clipJson = new File(dir, "clip.json");
        boolean isClip = clipJson.isFile();
        JsonObject idx = json(new File(dir, isClip ? "session-index.json" : "index.json"));
        JsonObject cj = isClip ? json(clipJson) : null;

        String player = idx.get("player").getAsString();
        UUID uuid = UUID.fromString(idx.get("uuid").getAsString());
        long startWall = idx.get("startWall").getAsLong();

        List<Seg> segs = new ArrayList<>();
        for (JsonElement e : idx.getAsJsonArray("segments")) {
            JsonObject s = e.getAsJsonObject();
            File f = new File(dir, s.get("file").getAsString());
            if (!f.isFile()) continue;   // clips only carry the overlapping segments
            segs.add(new Seg(f, s.get("index").getAsInt(), s.get("t0").getAsLong(), s.has("t1") ? s.get("t1").getAsLong() : Long.MAX_VALUE));
        }
        // a segment rolled after the index was last written (live sessions): pick up any seg file not listed
        File[] onDisk = dir.listFiles((d, n) -> n.startsWith("seg-") && n.endsWith(".spy"));
        if (onDisk != null && !isClip) {
            java.util.Arrays.sort(onDisk);
            for (File f : onDisk) {
                boolean known = false;
                for (Seg s : segs) if (s.file.equals(f)) { known = true; break; }
                if (!known) {
                    long t0 = segs.isEmpty() ? 0 : (segs.get(segs.size() - 1).t1 == Long.MAX_VALUE ? segs.get(segs.size() - 1).t0 : segs.get(segs.size() - 1).t1);
                    int index = Integer.parseInt(f.getName().substring(4, 9));
                    if (!segs.isEmpty() && segs.get(segs.size() - 1).t1 == Long.MAX_VALUE) {
                        Seg last = segs.remove(segs.size() - 1);
                        segs.add(new Seg(last.file, last.index, last.t0, t0 + 1));
                    }
                    segs.add(new Seg(f, index, t0, Long.MAX_VALUE));
                }
            }
        }
        segs.sort((a, b) -> Long.compare(a.t0, b.t0));

        boolean live = liveDurationMs >= 0;
        long dur = live ? liveDurationMs : idx.get("durationMs").getAsLong();
        long from = 0, to = dur;
        String note = null, by = null;
        if (cj != null) {
            from = cj.get("from").getAsLong();
            to = cj.get("to").getAsLong();
            note = cj.has("note") ? cj.get("note").getAsString() : null;
            by = cj.has("by") ? cj.get("by").getAsString() : null;
            live = false;
        }

        List<String> palette = new ArrayList<>();
        File pf = new File(dir, "palette.txt");
        if (pf.isFile()) for (String line : Files.readAllLines(pf.toPath(), StandardCharsets.UTF_8)) if (!line.isEmpty()) palette.add(line);
        int air = palette.indexOf("minecraft:air");
        if (air < 0) { palette.add("minecraft:air"); air = palette.size() - 1; }

        List<Marker> markers = new ArrayList<>();
        if (idx.has("markers")) for (JsonElement e : idx.getAsJsonArray("markers")) {
            JsonObject m = e.getAsJsonObject();
            long t = m.get("t").getAsLong();
            if (t < from || t > to) continue;
            markers.add(new Marker(t, m.get("wall").getAsLong(), m.get("kind").getAsString(),
                    m.has("text") ? m.get("text").getAsString() : null, m.has("by") ? m.get("by").getAsString() : null));
        }
        markers.sort((a, b) -> Long.compare(a.t, b.t));

        Map<Integer, String> actors = new HashMap<>();
        if (idx.has("actors")) for (JsonElement e : idx.getAsJsonArray("actors")) {
            JsonObject a = e.getAsJsonObject();
            actors.put(a.get("idx").getAsInt(), a.get("name").getAsString());
        }
        JsonObject client = idx.has("client") && idx.get("client").isJsonObject() ? idx.getAsJsonObject("client") : new JsonObject();
        boolean match = client.has("kind") && "match".equals(client.get("kind").getAsString());
        int views = idx.has("views") && idx.get("views").isJsonPrimitive() ? idx.get("views").getAsInt() : 0;
        List<String> spectators = new ArrayList<>();
        if (client.has("spectators") && client.get("spectators").isJsonArray()) {
            for (JsonElement e : client.getAsJsonArray("spectators")) {
                if (e.isJsonPrimitive()) spectators.add(e.getAsString());
            }
        }
        String displayTitle = client.has("title") ? client.get("title").getAsString() : player;
        String title = isClip ? "clip " + dir.getName() : displayTitle + " " + new java.text.SimpleDateFormat("MMM d HH:mm").format(new java.util.Date(startWall));
        return new SessionData(dir, isClip, player, uuid, startWall, from, to, live, Collections.unmodifiableList(segs),
                palette, air, markers, actors, client, note, by, title, match, views, Collections.unmodifiableList(spectators));
    }

    /** The segment holding session time {@code t} (the last one starting at or before it), or -1. */
    public int segmentAt(long t) {
        int found = -1;
        for (int i = 0; i < segments.size(); i++) if (segments.get(i).t0 <= t) found = i;
        return found < 0 && !segments.isEmpty() ? 0 : found;
    }

    private static JsonObject json(File f) throws IOException {
        if (!f.isFile()) throw new IOException("missing " + f.getName() + " in " + f.getParentFile());
        return JsonParser.parseString(Files.readString(f.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
    }
}
