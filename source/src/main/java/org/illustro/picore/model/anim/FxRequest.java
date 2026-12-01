package org.illustro.picore.model.anim;

import org.illustro.picore.model.MTransform;

/** One FX emission firing this frame with the node's world transform. */
public final class FxRequest {

    public final MTransform world;
    public final FxEmitter emitter;

    public FxRequest(MTransform world, FxEmitter emitter) {
        this.world = world;
        this.emitter = emitter;
    }
}
