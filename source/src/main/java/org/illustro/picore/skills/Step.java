package org.illustro.picore.skills;

/**
 * One compiled skill step. Returns {@link #NEXT}, {@link #STOP}, a positive number of ticks to wait, or
 * {@link #PARKED} when a nested branch it ran is waiting (the caller's remaining steps resume after that branch).
 */
@FunctionalInterface
public interface Step {
    int NEXT = 0;
    int STOP = -1;
    int PARKED = -2;

    int run(Ctx c, SkillSession s);
}
