package org.illustro.picore.mob;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.illustro.picore.skills.SkillSession;

import java.io.File;
import java.util.Collection;

/**
 * PiMobs - modelled mobs (PiCore 1.11, ADR 0140): a hidden vanilla body that moves and gets hit, wearing a Blockbench
 * model from a pack (packet displays, layered ModelEngine-style animation), fighting with a PiSkills kit.
 * Obtain with {@code PiCore.getInstance().getMobs()}; built on first call.
 *
 * <p>Definitions are YAML files in folders a plugin registers ({@link #registerSource}): each top-level key is one
 * mob ({@code bl_earth_spider: {type: SPIDER, model: ..., kit: ..., brain: ...}}), several per file. The format is in
 * {@code plugins/PiCore/mobs/README.md}.
 */
public interface PiMobs {

    /** Adds (or replaces) a folder of mob YAMLs under {@code namespace}; ids become {@code namespace:id}. */
    void registerSource(Plugin owner, String namespace, File dir);

    /**
     * Uses this compiled bbmodel zip for {@code namespace}'s models (a story's client pack carries
     * {@code bb_manifest.json}, so the same zip serves both). Loaded on the first spawn, unloaded when the last of
     * the namespace's mobs is gone. Without it, {@code <dir>/models.zip} of the source is used.
     */
    void registerModels(String namespace, File zip);

    /** Forgets a namespace's definitions (live mobs keep running). */
    void unregisterSource(String namespace);

    /** Re-reads every registered folder. */
    void reload();

    /** A definition by {@code ns:id}, or by bare id when only one namespace has it. Null when unknown. */
    MobDef definition(String id);

    Collection<String> ids();

    /**
     * Spawns a modelled mob. {@code session} is the PiSkills session its kit runs in - its hooks decide whom it may
     * hit and how much damage lands (a dungeon run passes its own). Null = PiCore's default session for
     * {@code owner}: hits players in survival/adventure. Returns null for an unknown id or a failed spawn.
     */
    ModeledMob spawn(Plugin owner, String id, Location at, SkillSession session);

    /** The modelled mob whose body is {@code e}, or null. */
    ModeledMob get(Entity e);

    Collection<ModeledMob> alive();

    /** Removes every mob {@code owner} spawned (instantly, no death animation). */
    void despawnAll(Plugin owner);

    /** Short status for {@code /picore mobs}. */
    String describe();
}
