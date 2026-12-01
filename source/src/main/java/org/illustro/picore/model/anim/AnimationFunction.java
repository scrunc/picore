package org.illustro.picore.model.anim;

import org.illustro.picore.model.MTransform;

import java.util.ArrayList;
import java.util.List;

/** Per-frame animation function returning an {@link MTransform} delta in node local space. */
@FunctionalInterface
public interface AnimationFunction {

    MTransform apply(DriverContext ctx);

    default int recommendedIntervalTicks() { return 2; }

    static MTransform combine(List<AnimationFunction> fns, DriverContext ctx) {
        if (fns.isEmpty()) return MTransform.identity();
        List<MTransform> deltas = new ArrayList<>(fns.size());
        for (AnimationFunction fn : fns) deltas.add(fn.apply(ctx));
        return MTransform.blend(deltas);
    }

    static void combineInto(List<AnimationFunction> fns, DriverContext ctx, MTransform.Mutable out) {
        out.reset();
        for (int i = 0, n = fns.size(); i < n; i++) out.blendIn(fns.get(i).apply(ctx));
    }
}
