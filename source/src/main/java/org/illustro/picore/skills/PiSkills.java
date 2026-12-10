package org.illustro.picore.skills;

import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.Collection;

/**
 * PiSkills - data-driven skill kits (ADR 0121). Obtain with {@code PiCore.getInstance().getSkills()}; the module is
 * built on that first call, never at server start.
 *
 * <p>A kit is a folder ({@code kit.yml}, {@code skills.yml}, {@code hud.yml}) found in {@code plugins/PiCore/skills/}
 * or in a folder a plugin registered with {@link #registerSource}. Kits are parsed when a session first needs them
 * and dropped again after they've been unused for {@code skills.idle-unload-seconds}.
 */
public interface PiSkills {

    /** Adds a folder whose sub-folders are kits (e.g. the kits a plugin ships in its jar). A plugin may add several; re-registering the same folder is a no-op. */
    void registerSource(Plugin owner, File dir);

    /** Every kit id that can be leased (directory names only - nothing is parsed). */
    Collection<String> kitIds();

    /** True when {@code kitId} is currently parsed in memory. */
    boolean isLoaded(String kitId);

    /**
     * Opens a session: a group of casters that share hooks (a match, a dungeon run). The session leases each kit
     * a caster uses; {@link SkillSession#close()} gives them back. The tick task only runs while a session is open.
     */
    SkillSession openSession(Plugin owner, SkillHooks hooks);

    /** Drops a kit's parsed form now (next lease re-reads the YAML). In-use kits are kept. */
    void reload(String kitId);

    /**
     * Adds a step type to the kit language for every kit compiled from now on ({@code - <type>: ...}). Built-in
     * types win; registering the same type again replaces it. PiCore's mob module adds {@code anim}, {@code speed},
     * {@code summon} ... this way.
     */
    default void registerStep(String type, StepFactory factory) { Steps.register(type, factory); }

    /** Short status text for {@code /picore skills}. */
    String describe();
}
