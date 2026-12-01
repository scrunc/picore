package org.illustro.picore.model;

import org.bukkit.Location;

/** Named, reusable 3D model definition (transform tree + optional low-poly LOD tree). */
public final class Model {

    private final String id;
    private final ModelNode root;
    private final ModelNode lodRoot;
    private final double defaultLodDistance;

    public Model(String id, ModelNode root) {
        this(id, root, null, 16.0);
    }

    public Model(String id, ModelNode root, ModelNode lodRoot, double defaultLodDistance) {
        this.id = id;
        this.root = root;
        this.lodRoot = lodRoot;
        this.defaultLodDistance = defaultLodDistance;
    }

    public String id() { return id; }
    public Model withId(String newId) { return new Model(newId, root, lodRoot, defaultLodDistance); }
    public boolean hasLod() { return lodRoot != null; }
    public ModelNode lodRoot() { return lodRoot; }
    public double defaultLodDistance() { return defaultLodDistance; }

    public RenderedModel render(Location origin) {
        return new RenderedModel(root, origin, 0);
    }

    public RenderedModel render(Location origin, float yawDeg) {
        return new RenderedModel(root, origin, yawDeg);
    }

    public RenderedModel renderLod(Location origin, float yawDeg) {
        return lodRoot != null ? new RenderedModel(lodRoot, origin, yawDeg) : null;
    }
}
