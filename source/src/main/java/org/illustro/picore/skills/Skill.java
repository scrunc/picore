package org.illustro.picore.skills;

/** One compiled skill: immutable, shared by every caster of the kit. */
public final class Skill {

    final String id;
    final int index;
    final String name;
    final Expr cooldown;
    final Expr requires;          // silent gate (fire rate, ground check ...); null = always
    final boolean ignoreLock;     // may cast while the caster is locked (channelling)
    final Template castFeed;      // null = keep the feed line
    final Step[] steps;

    Skill(String id, int index, String name, Expr cooldown, Expr requires, boolean ignoreLock, Template castFeed, Step[] steps) {
        this.id = id;
        this.index = index;
        this.name = name;
        this.cooldown = cooldown;
        this.requires = requires;
        this.ignoreLock = ignoreLock;
        this.castFeed = castFeed;
        this.steps = steps;
    }

    public String id() { return id; }
    public String name() { return name; }
}
