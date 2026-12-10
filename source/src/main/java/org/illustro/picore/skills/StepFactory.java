package org.illustro.picore.skills;

/**
 * Builds a step type a plugin adds to the kit language ({@link PiSkills#registerStep}). Called once per use in a kit,
 * when the kit compiles; the returned {@link Step} runs every time the skill reaches it.
 *
 * <p>Example (PiCore's mob module): {@code anim: {state: fangs_attack, lerp-in: 3}} plays an animation on the
 * caster's body model.
 */
@FunctionalInterface
public interface StepFactory {
    Step create(StepArgs args);
}
