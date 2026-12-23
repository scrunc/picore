package org.illustro.picore.entrance;

import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Plays reusable display scenes in the world driven by {@code plugins/PiCore/entrances/*.yml}. */
public final class PiEntrances implements Listener {
    /** A null skin plays the scenery around a real player or location without spawning a double. */
    public record Scene(EntranceStyle style, Location spawn, PlayerProfile skin, ItemStack prop, String award) { }

    public record Status(boolean running, boolean failed, Location avatar, int visibleProps) { }

    public interface Playback extends AutoCloseable {
        Status status();
        @Override void close();
    }

    private final Plugin plugin;
    private final Set<Stage> running = new HashSet<>();

    public PiEntrances(Plugin plugin) {
        this.plugin = plugin;
        EntranceRegistry.get().init(plugin);
        plugin.getLogger().info("[PiEntrances] Loaded " + EntranceStyle.values().length + " entrance styles.");
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getServicesManager().register(PiEntrances.class, this, plugin, ServicePriority.Normal);
    }

    public static PiEntrances service() { return Bukkit.getServicesManager().load(PiEntrances.class); }

    /** Reload all entrance definitions from {@code plugins/PiCore/entrances/}. */
    public int reload() {
        int count = EntranceRegistry.get().reload();
        plugin.getLogger().info("[PiEntrances] Reloaded " + count + " entrance styles.");
        return count;
    }

    public List<EntranceStyle> styles() { return List.of(EntranceStyle.values()); }

    public EntranceStyle style(String id) { return EntranceStyle.byId(id); }

    /** Render the full-duration scene at a landing point while the real player remains in control. */
    public Playback playArrival(Plugin owner, EntranceStyle style, Location at, Supplier<Collection<Player>> audience, Runnable onClose) {
        return play(owner, new Scene(style, at, null, null, null), audience, style.duration(), 0, onClose);
    }

    /** Play for the supplied audience. Linger for the given ticks, or use -1 to hold until close. */
    public Playback play(Plugin owner, Scene scene, Supplier<Collection<Player>> audience, int duration, int lingerTicks, Runnable onClose) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Play entrances on the server thread");
        if (scene.spawn().getWorld() == null) throw new IllegalArgumentException("An entrance needs a world");
        Stage stage = new Stage(owner, scene, audience, Math.max(1, duration), lingerTicks, onClose);
        stage.run();
        return stage;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        for (Stage stage : running) stage.setVisibility(event.getPlayer(), false);
    }

    @EventHandler
    public void onOwnerDisable(PluginDisableEvent event) {
        for (Stage stage : List.copyOf(running)) if (stage.owner == event.getPlugin()) stage.close();
    }

    public void shutdown() {
        for (Stage stage : List.copyOf(running)) stage.close();
        Bukkit.getServicesManager().unregister(PiEntrances.class, this);
    }

    public boolean supportsAvatar(Player player) {
        var via = Bukkit.getPluginManager().getPlugin("ViaVersion");
        if (via == null) return true;
        try {
            Class<?> access = Class.forName("com.viaversion.viaversion.api.Via", true, via.getClass().getClassLoader());
            Object api = access.getMethod("getAPI").invoke(null);
            Class<?> apiType = Class.forName("com.viaversion.viaversion.api.ViaAPI", true, via.getClass().getClassLoader());
            Method version = apiType.getMethod("getPlayerVersion", UUID.class);
            Object value = version.invoke(api, player.getUniqueId());
            return !(value instanceof Integer protocol) || protocol < 0 || protocol >= 773;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    final class Stage implements Playback {
        private final Plugin owner;
        private final Scene actor;
        private final Supplier<Collection<Player>> audience;
        private final int duration;
        private final int lingerTicks;
        final Location center;
        private final Vector front, right;
        private final List<Entity> props = new ArrayList<>();
        final List<Mannequin> echoes = new ArrayList<>();
        private final Set<UUID> shown = new HashSet<>();
        private List<Player> viewers = List.of();
        Mannequin body;
        private final EntrancePlayer player;
        private BukkitRunnable task;
        private final Runnable onClose;
        private boolean closed, finished, failed;
        private int ticks;

        Stage(Plugin owner, Scene actor, Supplier<Collection<Player>> audience, int duration, int lingerTicks, Runnable onClose) {
            this.owner = owner;
            this.actor = actor;
            this.audience = audience;
            this.duration = duration;
            this.lingerTicks = lingerTicks;
            this.onClose = onClose;
            this.player = new EntrancePlayer(this, actor.style().definition(), actor.award());
            center = actor.spawn().clone();
            front = center.getDirection().setY(0);
            if (front.lengthSquared() < 0.01) front.setZ(1);
            front.normalize();
            right = new Vector(front.getZ(), 0, -front.getX());
        }

        void run() {
            running.add(this);
            task = new BukkitRunnable() {
                @Override public void run() {
                    try { tick(); }
                    catch (RuntimeException | LinkageError e) {
                        if (failed) { close(); return; }
                        failed = true;
                        plugin.getLogger().warning("Entrance " + owner.getName() + "/" + actor.style().id() + " failed: " + e);
                    }
                }
            };
            task.runTaskTimer(plugin, 0L, 1L);
        }

        private void tick() {
            refreshAudience();
            if (failed || ticks >= duration) {
                finishScene();
            } else {
                player.tick(ticks, duration);
            }
            if (lingerTicks >= 0 && ticks >= duration + lingerTicks) close();
            ticks++;
        }

        private void finishScene() {
            if (!finished) {
                clearProps();
                if (body != null && body.isValid()) {
                    body.teleport(center);
                    body.setPose(Pose.STANDING, true);
                }
                finished = true;
            }
            // Keep the fighter visible through the camera handoff even if a decoration or its movement failed.
            if (hasAvatar() && (body == null || !body.isValid())) {
                if (body != null) body.remove();
                body = stand(center, false);
            }
        }

        private void refreshAudience() {
            Set<UUID> current = new HashSet<>();
            var dp = org.illustro.picore.PiCore.getInstance() != null ? org.illustro.picore.PiCore.getInstance().getDevicePrompt() : null;
            viewers = audience.get().stream()
                    .filter(viewer -> viewer.isOnline() && viewer.getWorld().equals(center.getWorld())
                            && (dp == null || !dp.isLowSpec(viewer.getUniqueId())))
                    .toList();
            for (Player viewer : viewers) {
                current.add(viewer.getUniqueId());
                if (shown.add(viewer.getUniqueId())) setVisibility(viewer, true);
            }
            for (UUID id : shown) {
                if (current.contains(id)) continue;
                Player player = Bukkit.getPlayer(id);
                if (player != null) setVisibility(player, false);
            }
            shown.retainAll(current);
        }

        private void setVisibility(Player viewer, boolean visible) {
            boolean bodyVisible = visible && hasAvatar() && supportsAvatar(viewer);
            if (body != null) setVisibility(viewer, body, bodyVisible);
            for (Mannequin echo : echoes) setVisibility(viewer, echo, bodyVisible);
            for (Entity prop : props) setVisibility(viewer, prop, visible);
        }

        private void setVisibility(Player viewer, Entity entity, boolean visible) {
            if (visible) viewer.showEntity(plugin, entity);
            else viewer.hideEntity(plugin, entity);
        }

        private void hideFromOthers(Entity entity) {
            // Match PiCore's visible-by-default actors. Some clients never receive a reveal of a private default.
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!shown.contains(player.getUniqueId()) || (entity instanceof Mannequin && !supportsAvatar(player))) {
                    player.hideEntity(plugin, entity);
                }
            }
        }

        Location at(double x, double y, double z) {
            return center.clone().add(right.clone().multiply(x)).add(0, y, 0).add(front.clone().multiply(z));
        }

        Location startAt(double x, double y, double z) {
            Location target = at(x, y, z);
            return target.getBlock().isPassable() && target.clone().add(0, 1, 0).getBlock().isPassable() ? target : center.clone();
        }

        boolean hasAvatar() { return actor.skin() != null; }

        Mannequin stand(Location location, boolean reflection) {
            if (!hasAvatar()) return null;
            Mannequin mannequin = center.getWorld().spawn(location, Mannequin.class, entity -> {
                entity.setPersistent(false);
                entity.setRemoveWhenFarAway(false);
                entity.setInvulnerable(true);
                entity.setGravity(false);
                entity.setCollidable(false);
                entity.setAI(false);
                entity.setSilent(true);
                entity.setImmovable(true);
                entity.setProfile(ResolvableProfile.resolvableProfile(actor.skin()));
                entity.setDescription(net.kyori.adventure.text.Component.empty());
                entity.setCustomNameVisible(false);
                entity.setBodyYaw(center.getYaw());
                entity.setRotation(center.getYaw(), 0);
                if (actor.prop() != null) entity.getEquipment().setItemInMainHand(actor.prop().clone());
                for (EquipmentSlot slot : EquipmentSlot.values()) {
                    try { entity.getEquipment().setDropChance(slot, 0); } catch (IllegalArgumentException ignored) { }
                }
                if (reflection) entity.setGlowing(true);
            });
            hideFromOthers(mannequin);
            return mannequin;
        }

        BlockDisplay block(Material material, double x, double y, double z, float width, float height, float depth) {
            BlockDisplay display = center.getWorld().spawn(at(x, y, z), BlockDisplay.class, entity -> {
                entity.setPersistent(false);
                entity.setBlock(material.createBlockData());
                entity.setBrightness(new Display.Brightness(15, 15));
                entity.setTransformation(pose(width, height, depth, 0, 0, 0, 0));
            });
            prop(display);
            return display;
        }

        void prop(Display display) {
            props.add(display);
            hideFromOthers(display);
        }

        TextDisplay labelDisplay(String text, double x, double y, double z) {
            TextDisplay display = center.getWorld().spawn(at(x, y, z), TextDisplay.class, entity -> {
                entity.setPersistent(false);
                entity.setBillboard(Display.Billboard.CENTER);
                entity.text(LegacyComponentSerializer.legacyAmpersand().deserialize(text));
            });
            prop(display);
            return display;
        }

        void shatter(Material material) {
            for (int i = 0; i < 12; i++) {
                double angle = i * Math.PI / 6;
                double dx = Math.cos(angle), dz = Math.sin(angle);
                BlockDisplay fragment = block(material, 0, 0.78, 0.18, 0.18f, 0.18f, 0.18f);
                tween(fragment, pose(0.07f, 0.07f, 0.07f, dx * 2.25, (i % 4) * 0.29 - 0.22, dz * 2.25, i));
            }
            burst(Particle.DUST, at(0, 1, 0), 36);
        }

        private void tween(BlockDisplay entity, Transformation transform) {
            entity.setInterpolationDelay(0);
            entity.setInterpolationDuration(Math.max(3, duration / 3));
            entity.setTransformation(transform);
        }

        void burst(Particle particle, Location where, int count) {
            Object data = particleData(particle, 1.2f);
            for (Player player : viewers) {
                if (particle == Particle.DUST) {
                    player.spawnParticle(particle, where, count, 0.55, 0.48, 0.55, 0, data);
                } else player.spawnParticle(particle, where, count, 0.48, 0.33, 0.48, 0.10, data);
            }
        }

        void point(Particle particle, Location where) {
            Object data = particleData(particle, 1.35f);
            for (Player player : viewers) player.spawnParticle(particle, where, 1, 0, 0, 0, 0, data);
        }

        private Object particleData(Particle particle, float dustSize) {
            Object data = switch (particle) {
                case DUST -> new Particle.DustOptions(actor.style().color(), dustSize);
                case DRAGON_BREATH -> 0.8f;
                case FLASH -> actor.style().color();
                default -> null;
            };
            if (particle.getDataType() != Void.class && !particle.getDataType().isInstance(data)) {
                throw new IllegalArgumentException("No display data for " + particle);
            }
            return data;
        }

        void sound(Sound sound, float volume, float pitch) {
            for (Player player : viewers) player.playSound(center, sound, volume, pitch);
        }

        void clearEchoes() { echoes.forEach(Entity::remove); echoes.clear(); }

        void clearProps() {
            props.forEach(Entity::remove);
            props.clear();
            clearEchoes();
        }

        @Override
        public Status status() {
            int count = (int) props.stream().filter(Entity::isValid).count() + (int) echoes.stream().filter(Entity::isValid).count();
            return new Status(!closed, failed, body != null && body.isValid() ? body.getLocation() : null, count);
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            running.remove(this);
            if (task != null) task.cancel();
            clearProps();
            if (body != null) body.remove();
            if (onClose != null) {
                try { onClose.run(); }
                catch (RuntimeException e) { plugin.getLogger().warning("Entrance cleanup for " + owner.getName() + " failed: " + e); }
            }
        }
    }

    static Transformation pose(float width, float height, float depth, double dx, double dy, double dz, float turn) {
        return new Transformation(new Vector3f((float) dx - width / 2, (float) dy, (float) dz - depth / 2),
                new AxisAngle4f(turn, 0, 1, 0), new Vector3f(width, height, depth), new AxisAngle4f());
    }
}
