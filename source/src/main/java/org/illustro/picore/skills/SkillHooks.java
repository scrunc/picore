package org.illustro.picore.skills;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * What the consuming plugin decides for a {@link SkillSession}: who may be hit, how damage is dealt, who can see
 * the kit's models. PiSkills itself knows nothing about matches, teams or dungeons.
 */
public interface SkillHooks {

    /** Whether {@code caster} may still act (alive, in the game). Pending steps of an inactive caster are dropped. */
    default boolean active(LivingEntity caster) { return caster.isValid() && !caster.isDead(); }

    /** Whether {@code caster}'s skills may hit {@code victim}. */
    boolean canHit(LivingEntity caster, LivingEntity victim);

    /** Deals skill damage. Default: a normal hit from the caster. */
    default void damage(LivingEntity caster, LivingEntity victim, double amount) { victim.damage(amount, caster); }

    /** Whether {@code viewer} has the kit's resource pack (sees models, hears custom sounds, gets the HUD). */
    default boolean hasPack(Player viewer, Kit kit) { return true; }

    /** Last touch on every kit item before it goes into an inventory (e.g. a match's anti-dupe tag). */
    default ItemStack tagItem(ItemStack item) { return item; }

    /** Last touch on a rendered HUD title (e.g. pin the panels to the screen edges). */
    default Component decorateHud(Player viewer, Component title) { return title; }

    /** Panel distance from the screen centre in gui px for this viewer (see {@code hud.yml edge}). */
    default int hudEdge(Player viewer, Kit kit) { return kit.hud() == null ? 236 : kit.hud().edge; }

    /** Whether the HUD may show right now (e.g. false once the match is ending). */
    default boolean hudVisible(Player viewer) { return true; }

    /** Text for {@code {$hook.<key>}} in HUD lines (round, mode ...); null = empty. */
    default String text(LivingEntity caster, String key) { return null; }
}
