package org.illustro.picore.pack;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * PiPacks - small extra resource packs pushed ON TOP of the server's main pack (ItemsAdder, Nexo,
 * server.properties ...) and taken off again, per player. Published as a Bukkit service by PiCore
 * (module {@code modules.packs}): {@code getServicesManager().load(PiPacks.class)}.
 *
 * <p>Minecraft 1.20.3+ clients hold several server packs at once, each under its own UUID. A pack registered
 * here gets a stable UUID from its owner + id, so pushing it never touches anybody else's pack, and the
 * client's download cache (keyed by SHA-1) means it is only downloaded once per version.
 *
 * <p>Every push or pop makes the client reload its resources (a loading screen of a few seconds), so push
 * during a natural pause - a queue, a countdown, an intro - and prefer keeping a pack for the session over
 * popping it again (see {@link #load(Player, Plugin, String, boolean)}).
 *
 * <p>Hosting: {@link #register(Plugin, String, File)} serves the zip from PiCore's built-in HTTP server
 * ({@code packs.http} in PiCore's config); {@link #registerUrl} uses a pack hosted somewhere else.
 */
public interface PiPacks {

    /**
     * Registers (or updates) pack {@code id} of {@code owner} from a zip file, served by PiCore's HTTP host.
     * Re-registering with changed bytes changes the hash: players who had the old version get the new one
     * the next time it is loaded for them.
     *
     * @return the pack, or null when the file can't be read or PiCore's HTTP host is off and has no public URL
     */
    Pack register(Plugin owner, String id, File zip);

    /** Registers a pack hosted elsewhere. {@code sha1Hex} is the 40-char SHA-1 of the zip (lets clients cache it). */
    Pack registerUrl(Plugin owner, String id, String url, String sha1Hex);

    /** Forgets the pack (players who have it keep it until they leave or it is unloaded). */
    void unregister(Plugin owner, String id);

    /** A registered pack, or null. */
    Pack get(Plugin owner, String id);

    Collection<Pack> packs();

    /**
     * Pushes the pack to the player on top of whatever they already have. Completes on the main thread with
     * the final status: LOADED, DECLINED, FAILED, TIMEOUT or UNSUPPORTED. Already loaded (same version) =
     * completes at once with LOADED and nothing is sent.
     *
     * @param keep true = it stays until the player leaves (no second reload later); false = remembered as
     *             temporary, so {@link #unloadTemporary(Player)} takes it off again
     */
    CompletableFuture<PackStatus> load(Player player, Plugin owner, String id, boolean keep);

    /** Takes the pack off this player (one client reload). No-op when they don't have it. */
    void unload(Player player, Plugin owner, String id);

    /** Takes every pack loaded with {@code keep = false} off this player. */
    void unloadTemporary(Player player);

    PackStatus status(Player player, Plugin owner, String id);

    default boolean isLoaded(Player player, Plugin owner, String id) { return status(player, owner, id) == PackStatus.LOADED; }

    /** False for Bedrock players and Java clients older than 1.20.3 (no multi-pack support). */
    boolean supports(Player player);

    /** True when PiCore's built-in HTTP pack server is active and serving registered zip files. */
    default boolean isHttpRunning() { return false; }

    /** Resolves a YAML-registered glyph id (from plugins/PiCore/glyphs/*.yml) to its Unicode char, or "". */
    default String glyph(String id) { return ""; }

    /** Composes a pixel-exact positive/negative horizontal advance (-511..+511 px) in minecraft:default. */
    default String space(int px) { return ""; }

    /** One registered pack. */
    interface Pack {
        String owner();
        String id();
        /** owner:id */
        default String key() { return owner() + ":" + id(); }
        java.util.UUID uuid();
        String url();
        String sha1();
        long size();
    }
}
