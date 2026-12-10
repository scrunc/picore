package org.illustro.picore.skills;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.illustro.picore.model.bb.BbPackBundle;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * PiSkills implementation (ADR 0121). Built lazily by {@code PiCore.getSkills()}.
 *
 * <p>Memory: at rest it holds the source folder list and nothing else. A kit is parsed on its first lease and
 * dropped {@code idle-unload-seconds} after its last lease ends (a one-shot sweep task, no timer while idle).
 * The tick task exists only while at least one session is open.
 */
public final class PiSkillsService implements PiSkills {

    private static final class Held {
        final Kit kit;
        final BbPackBundle bundle;
        int leases;
        long releasedAt;

        Held(Kit kit, BbPackBundle bundle) {
            this.kit = kit;
            this.bundle = bundle;
        }
    }

    private final Plugin core;
    private final long idleMillis;
    private final Map<String, File> sources = new LinkedHashMap<>();   // owner name -> folder of kit folders
    private final Map<String, Held> loaded = new LinkedHashMap<>();
    private final List<SkillSession> sessions = new ArrayList<>();
    private BukkitTask task, sweep;
    private org.bukkit.event.Listener guard;   // registered only while a session is open

    public PiSkillsService(Plugin core) {
        this.core = core;
        this.idleMillis = Math.max(0, core.getConfig().getLong("skills.idle-unload-seconds", 120)) * 1000L;
        File own = new File(core.getDataFolder(), "skills");
        if (!own.isDirectory()) own.mkdirs();
        if (!new File(own, "README.md").isFile() && core.getResource("skills/README.md") != null) {
            core.saveResource("skills/README.md", false);   // the kit format reference
        }
        sources.put(core.getName(), own);
    }

    @Override
    public synchronized void registerSource(Plugin owner, File dir) {
        if (owner == null || dir == null) return;
        // keyed by plugin + folder: one plugin may register several (a story dungeon: one kits folder per story)
        sources.put(owner.getName() + "|" + dir.getAbsolutePath(), dir);
    }

    @Override
    public synchronized Collection<String> kitIds() {
        TreeSet<String> ids = new TreeSet<>();
        for (File src : sources.values()) {
            File[] dirs = src.listFiles(f -> f.isDirectory() && new File(f, "kit.yml").isFile());
            if (dirs != null) for (File d : dirs) ids.add(d.getName());
        }
        return ids;
    }

    /** Plugin sources win over PiCore's own folder (later registration = higher priority). */
    private File dirOf(String id) {
        List<File> order = new ArrayList<>(sources.values());
        for (int i = order.size() - 1; i >= 0; i--) {
            File d = new File(order.get(i), id);
            if (new File(d, "kit.yml").isFile()) return d;
        }
        return null;
    }

    @Override
    public synchronized boolean isLoaded(String kitId) { return loaded.containsKey(kitId); }

    synchronized Kit lease(String id) {
        Held h = loaded.get(id);
        if (h == null) {
            File dir = dirOf(id);
            if (dir == null) {
                core.getLogger().warning("[PiSkills] No kit '" + id + "' in " + sources.values());
                return null;
            }
            Kit kit;
            try {
                kit = Kit.load(id, dir);
            } catch (RuntimeException e) {
                core.getLogger().warning("[PiSkills] Kit '" + id + "' failed to load: " + e);
                return null;
            }
            for (String w : kit.warnings) core.getLogger().warning("[PiSkills] " + id + " " + w);
            BbPackBundle bundle = null;
            if (kit.modelsZip != null && kit.modelsZip.isFile()) {
                bundle = new BbPackBundle(core, kit.modelPrefix, kit.modelsZip.toPath());
                bundle.acquire(this);
            }
            h = new Held(kit, bundle);
            loaded.put(id, h);
            core.getLogger().info("[PiSkills] Loaded kit '" + id + "' (" + kit.skills.length + " skills"
                    + (kit.warnings.isEmpty() ? "" : ", " + kit.warnings.size() + " warnings") + ").");
        }
        h.leases++;
        return h.kit;
    }

    synchronized void release(String id) {
        Held h = loaded.get(id);
        if (h == null) return;
        h.leases = Math.max(0, h.leases - 1);
        if (h.leases == 0) {
            h.releasedAt = System.currentTimeMillis();
            scheduleSweep();
        }
    }

    private void scheduleSweep() {
        if (sweep != null || !core.isEnabled()) return;
        long ticks = Math.max(20L, idleMillis / 50L + 20L);
        sweep = Bukkit.getScheduler().runTaskLater(core, () -> {
            sweep = null;
            sweepIdle();
        }, ticks);
    }

    private synchronized void sweepIdle() {
        long now = System.currentTimeMillis();
        boolean waiting = false;
        var it = loaded.entrySet().iterator();
        while (it.hasNext()) {
            Held h = it.next().getValue();
            if (h.leases > 0) continue;
            if (now - h.releasedAt >= idleMillis) {
                if (h.bundle != null) h.bundle.release(this);
                it.remove();
                core.getLogger().info("[PiSkills] Unloaded idle kit '" + h.kit.id + "'.");
            } else {
                waiting = true;
            }
        }
        if (waiting) scheduleSweep();
    }

    @Override
    public synchronized SkillSession openSession(Plugin owner, SkillHooks hooks) {
        SkillSession s = new SkillSession(this, owner, hooks);
        sessions.add(s);
        if (task == null) task = Bukkit.getScheduler().runTaskTimer(core, this::tickAll, 1L, 1L);
        if (guard == null) {
            guard = new org.bukkit.event.Listener() { };
            Bukkit.getPluginManager().registerEvent(org.bukkit.event.entity.EntityDamageEvent.class, guard,
                    org.bukkit.event.EventPriority.LOW, (l, ev) -> {
                        if (ev instanceof org.bukkit.event.entity.EntityDamageEvent d && !d.isCancelled() && shielded(d)) d.setCancelled(true);
                    }, core, false);
        }
        return s;
    }

    synchronized void closed(SkillSession s) {
        sessions.remove(s);
        if (sessions.isEmpty() && task != null) {
            task.cancel();
            task = null;
        }
        if (sessions.isEmpty() && guard != null) {
            org.bukkit.event.HandlerList.unregisterAll(guard);
            guard = null;
        }
    }

    private boolean shielded(org.bukkit.event.entity.EntityDamageEvent d) {
        for (SkillSession s : sessions) if (s.shielded(d.getEntity(), d.getCause())) return true;
        return false;
    }

    private void tickAll() {
        SkillSession[] snap;
        synchronized (this) { snap = sessions.toArray(new SkillSession[0]); }
        for (SkillSession s : snap) {
            try {
                s.tick();
            } catch (RuntimeException e) {
                core.getLogger().warning("[PiSkills] Session tick failed: " + e);
            }
        }
    }

    @Override
    public synchronized void reload(String kitId) {
        Held h = loaded.get(kitId);
        if (h == null || h.leases > 0) return;
        if (h.bundle != null) h.bundle.release(this);
        loaded.remove(kitId);
    }

    @Override
    public synchronized String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append("PiSkills: ").append(kitIds().size()).append(" kit(s) available, ").append(loaded.size()).append(" loaded, ")
                .append(sessions.size()).append(" session(s), tick task ").append(task == null ? "off" : "on").append('.');
        for (Held h : loaded.values()) {
            sb.append("\n - ").append(h.kit.id).append(": ").append(h.leases).append(" lease(s), ")
                    .append(h.kit.skills.length).append(" skills")
                    .append(h.kit.warnings.isEmpty() ? "" : ", " + h.kit.warnings.size() + " warnings");
        }
        for (SkillSession s : sessions) {
            sb.append("\n - session of ").append(s.owner.getName()).append(": ").append(s.casterCount()).append(" caster(s), ")
                    .append(s.liveEffects()).append(" live effect(s)");
        }
        return sb.toString();
    }

    /** Kit warnings for {@code /picore skills check <kit>} (parses without leasing). */
    public List<String> check(String kitId) {
        File dir = dirOf(kitId);
        if (dir == null) return List.of("no such kit");
        try {
            Kit k = Kit.load(kitId, dir);
            return k.warnings.isEmpty() ? List.of("OK - " + k.skills.length + " skills, " + k.items.length + " items") : k.warnings;
        } catch (RuntimeException e) {
            return List.of("failed: " + e);
        }
    }

    public synchronized void shutdown() {
        for (SkillSession s : new ArrayList<>(sessions)) s.close();
        for (Held h : loaded.values()) if (h.bundle != null) h.bundle.shutdown();
        loaded.clear();
        if (task != null) { task.cancel(); task = null; }
        if (sweep != null) { sweep.cancel(); sweep = null; }
        if (guard != null) { org.bukkit.event.HandlerList.unregisterAll(guard); guard = null; }
    }
}
