package org.illustro.picore.model;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reusable packet batcher that flushes queued packets inside {@link WrapperPlayServerBundle}
 * delimiters with batched entity destruction and per-player backpressure protection.
 */
public final class PacketBatch {

    private static final int MAX_BUNDLE_SIZE = 256;
    private static final WrapperPlayServerBundle DELIMITER = new WrapperPlayServerBundle();
    private static volatile int maxUpdatesPerPlayerPerTick = 320;
    private static volatile boolean bundleEnabled = true;
    private static final Map<UUID, RateState> RATE_LIMITS = new ConcurrentHashMap<>();

    private static final class RateState {
        int tick;
        int sent;
    }

    private final List<PacketWrapper<?>> queue = new ArrayList<>(64);
    private final IntArrayList pendingDespawns = new IntArrayList(32);

    public static void setMaxUpdatesPerPlayerPerTick(int limit) {
        maxUpdatesPerPlayerPerTick = Math.max(32, limit);
    }

    public static int maxUpdatesPerPlayerPerTick() {
        return maxUpdatesPerPlayerPerTick;
    }

    public static void setBundleEnabled(boolean enabled) {
        bundleEnabled = enabled;
    }

    public static boolean bundleEnabled() {
        return bundleEnabled;
    }

    public static void clearPlayer(UUID uuid) {
        if (uuid != null) RATE_LIMITS.remove(uuid);
    }

    public static void clearAllRateLimits() {
        RATE_LIMITS.clear();
    }

    public static User activeUser(Player player) {
        if (player == null || !player.isOnline()) return null;
        try {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user == null || user.getConnectionState() != ConnectionState.PLAY) return null;
            return user;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean tryAcquireBudget(Player player, int cost) {
        int tick = Bukkit.getCurrentTick();
        RateState state = RATE_LIMITS.computeIfAbsent(player.getUniqueId(), k -> new RateState());
        if (state.tick != tick) {
            state.tick = tick;
            state.sent = 0;
        }
        if (state.sent + cost > maxUpdatesPerPlayerPerTick) {
            return false;
        }
        state.sent += cost;
        return true;
    }

    public void add(PacketWrapper<?> packet) {
        if (packet != null) queue.add(packet);
    }

    public void addDespawn(int entityId) {
        pendingDespawns.add(entityId);
    }

    public boolean isEmpty() {
        return queue.isEmpty() && pendingDespawns.isEmpty();
    }

    public void clear() {
        queue.clear();
        pendingDespawns.clear();
    }

    public void flush(Player player, boolean critical) {
        tryFlush(player, critical);
    }

    /** Sends and empties the batch. False only when the player's per-tick budget refused it (nothing was sent). */
    boolean tryFlush(Player player, boolean critical) {
        try {
            if (isEmpty()) return true;
            User user = activeUser(player);
            if (user == null) return true;

            if (!pendingDespawns.isEmpty()) {
                queue.add(new WrapperPlayServerDestroyEntities(pendingDespawns.toIntArray()));
            }

            int total = queue.size();
            if (!critical && !tryAcquireBudget(player, total)) {
                return false;
            }

            if (total == 1 || !bundleEnabled) {
                for (int i = 0; i < total; i++) {
                    user.sendPacket(queue.get(i));
                }
                return true;
            }

            int offset = 0;
            while (offset < total) {
                int end = Math.min(total, offset + MAX_BUNDLE_SIZE);
                int count = end - offset;
                if (count == 1) {
                    user.sendPacket(queue.get(offset));
                } else {
                    user.sendPacket(DELIMITER);
                    boolean closed = false;
                    try {
                        for (int i = offset; i < end; i++) {
                            user.sendPacket(queue.get(i));
                        }
                        user.sendPacket(DELIMITER);
                        closed = true;
                    } finally {
                        if (!closed) {
                            try { user.sendPacket(DELIMITER); } catch (Throwable ignored) {}
                        }
                    }
                }
                offset = end;
            }
        } catch (Throwable ignored) {
        } finally {
            queue.clear();
            pendingDespawns.clear();
        }
        return true;
    }
}
