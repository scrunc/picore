package org.illustro.picore.model;

import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3f;

import java.util.List;

/**
 * Immutable TRS transform (translation, scale, rotation quaternion) with zero-allocation
 * composition math and mutable scratch support for hot-path animation trees.
 */
public final class MTransform {

    public static final MTransform IDENTITY = new MTransform(0, 0, 0, 1, 1, 1, 0, 0, 0, 1);

    public final float tx, ty, tz;
    public final float sx, sy, sz;
    public final float qx, qy, qz, qw;

    public MTransform(float tx, float ty, float tz,
                      float sx, float sy, float sz,
                      float qx, float qy, float qz, float qw) {
        this.tx = tx; this.ty = ty; this.tz = tz;
        this.sx = sx; this.sy = sy; this.sz = sz;
        this.qx = qx; this.qy = qy; this.qz = qz; this.qw = qw;
    }

    public static MTransform identity() { return IDENTITY; }

    public static MTransform of(double[] offset, double[] scale, double[] eulerDeg) {
        return of(
                (float) offset[0], (float) offset[1], (float) offset[2],
                (float) scale[0], (float) scale[1], (float) scale[2],
                (float) eulerDeg[0], (float) eulerDeg[1], (float) eulerDeg[2]);
    }

    public static MTransform of(float tx, float ty, float tz,
                                float sx, float sy, float sz,
                                float yawDeg, float pitchDeg, float rollDeg) {
        float hy = (float) Math.toRadians(yawDeg) * 0.5f;
        float hx = (float) Math.toRadians(pitchDeg) * 0.5f;
        float hz = (float) Math.toRadians(rollDeg) * 0.5f;
        float cy = (float) Math.cos(hy), syq = (float) Math.sin(hy);
        float cx = (float) Math.cos(hx), sxq = (float) Math.sin(hx);
        float cz = (float) Math.cos(hz), szq = (float) Math.sin(hz);

        float txq = cy * sxq;
        float tyq = syq * cx;
        float tzq = -syq * sxq;
        float twq = cy * cx;

        float qx = txq * cz + tyq * szq;
        float qy = tyq * cz - txq * szq;
        float qz = twq * szq + tzq * cz;
        float qw = twq * cz - tzq * szq;
        return new MTransform(tx, ty, tz, sx, sy, sz, qx, qy, qz, qw);
    }

    /** Blockbench intrinsic XYZ rotation order (q = qz * qy * qx) in degrees. */
    public static MTransform ofEulerXYZ(float tx, float ty, float tz,
                                        float sx, float sy, float sz,
                                        float rxDeg, float ryDeg, float rzDeg) {
        float hx = (float) Math.toRadians(rxDeg) * 0.5f;
        float hy = (float) Math.toRadians(ryDeg) * 0.5f;
        float hz = (float) Math.toRadians(rzDeg) * 0.5f;
        float cx = (float) Math.cos(hx), sxq = (float) Math.sin(hx);
        float cy = (float) Math.cos(hy), syq = (float) Math.sin(hy);
        float cz = (float) Math.cos(hz), szq = (float) Math.sin(hz);
        // qy * qx
        float yx_x = cy * sxq, yx_y = syq * cx, yx_z = -syq * sxq, yx_w = cy * cx;
        // qz * (qy * qx)
        float qx = cz * yx_x - szq * yx_y;
        float qy = cz * yx_y + szq * yx_x;
        float qz = cz * yx_z + szq * yx_w;
        float qw = cz * yx_w - szq * yx_z;
        return new MTransform(tx, ty, tz, sx, sy, sz, qx, qy, qz, qw);
    }

    public MTransform compose(MTransform local) {
        float wsx = sx * local.sx, wsy = sy * local.sy, wsz = sz * local.sz;
        float lx = sx * local.tx, ly = sy * local.ty, lz = sz * local.tz;

        float rtx = 2f * (qy * lz - qz * ly);
        float rty = 2f * (qz * lx - qx * lz);
        float rtz = 2f * (qx * ly - qy * lx);
        float wtx = tx + lx + qw * rtx + (qy * rtz - qz * rty);
        float wty = ty + ly + qw * rty + (qz * rtx - qx * rtz);
        float wtz = tz + lz + qw * rtz + (qx * rty - qy * rtx);

        float wqx = qw * local.qx + qx * local.qw + qy * local.qz - qz * local.qy;
        float wqy = qw * local.qy - qx * local.qz + qy * local.qw + qz * local.qx;
        float wqz = qw * local.qz + qx * local.qy - qy * local.qx + qz * local.qw;
        float wqw = qw * local.qw - qx * local.qx - qy * local.qy - qz * local.qz;
        return new MTransform(wtx, wty, wtz, wsx, wsy, wsz, wqx, wqy, wqz, wqw);
    }

    public MTransform composeNoScale(MTransform local) {
        float lx = local.tx, ly = local.ty, lz = local.tz;
        float rtx = 2f * (qy * lz - qz * ly);
        float rty = 2f * (qz * lx - qx * lz);
        float rtz = 2f * (qx * ly - qy * lx);
        float wtx = tx + lx + qw * rtx + (qy * rtz - qz * rty);
        float wty = ty + ly + qw * rty + (qz * rtx - qx * rtz);
        float wtz = tz + lz + qw * rtz + (qx * rty - qy * rtx);

        float wqx = qw * local.qx + qx * local.qw + qy * local.qz - qz * local.qy;
        float wqy = qw * local.qy - qx * local.qz + qy * local.qw + qz * local.qx;
        float wqz = qw * local.qz + qx * local.qy - qy * local.qx + qz * local.qw;
        float wqw = qw * local.qw - qx * local.qx - qy * local.qy - qz * local.qz;
        return new MTransform(wtx, wty, wtz, local.sx, local.sy, local.sz, wqx, wqy, wqz, wqw);
    }

    public MTransform at(float x, float y, float z) { return new MTransform(x, y, z, sx, sy, sz, qx, qy, qz, qw); }
    public MTransform scaled(float x, float y, float z) { return new MTransform(tx, ty, tz, x, y, z, qx, qy, qz, qw); }

    public MTransform rotatedLocal(char axis, double deg) {
        float h = (float) Math.toRadians(deg) * 0.5f;
        float sn = (float) Math.sin(h), cs = (float) Math.cos(h);
        float ax = axis == 'x' ? sn : 0f, ay = axis == 'y' ? sn : 0f, az = axis == 'z' ? sn : 0f;
        float wqx = qw * ax + qx * cs + qy * az - qz * ay;
        float wqy = qw * ay - qx * az + qy * cs + qz * ax;
        float wqz = qw * az + qx * ay - qy * ax + qz * cs;
        float wqw = qw * cs - qx * ax - qy * ay - qz * az;
        return new MTransform(tx, ty, tz, sx, sy, sz, wqx, wqy, wqz, wqw);
    }

    public MTransform rotatedAbout(float ax, float ay, float az, double deg, float px, float py, float pz) {
        float len = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        if (len < 1e-6f) return this;
        float h = (float) Math.toRadians(deg) * 0.5f;
        float sn = (float) Math.sin(h) / len, cs = (float) Math.cos(h);
        float rx = ax * sn, ry = ay * sn, rz = az * sn;

        float vx = tx - px, vy = ty - py, vz = tz - pz;
        float rtx = 2f * (ry * vz - rz * vy);
        float rty = 2f * (rz * vx - rx * vz);
        float rtz = 2f * (rx * vy - ry * vx);
        float dx = vx + cs * rtx + (ry * rtz - rz * rty);
        float dy = vy + cs * rty + (rz * rtx - rx * rtz);
        float dz = vz + cs * rtz + (rx * rty - ry * rtx);

        float wqx = cs * qx + rx * qw + ry * qz - rz * qy;
        float wqy = cs * qy - rx * qz + ry * qw + rz * qx;
        float wqz = cs * qz + rx * qy - ry * qx + rz * qw;
        float wqw = cs * qw - rx * qx - ry * qy - rz * qz;
        return new MTransform(px + dx, py + dy, pz + dz, sx, sy, sz, wqx, wqy, wqz, wqw);
    }

    public MTransform translated(float dx, float dy, float dz) {
        return new MTransform(tx + dx, ty + dy, tz + dz, sx, sy, sz, qx, qy, qz, qw);
    }

    public float[] unrotateVec(float vx, float vy, float vz) {
        float[] out = new float[3];
        rotateInto(-qx, -qy, -qz, qw, vx, vy, vz, out);
        return out;
    }

    public float[] rotateVec(float vx, float vy, float vz) {
        float[] out = new float[3];
        rotateInto(qx, qy, qz, qw, vx, vy, vz, out);
        return out;
    }

    public float[] apply(float vx, float vy, float vz) {
        float[] out = new float[3];
        rotateInto(qx, qy, qz, qw, vx, vy, vz, out);
        out[0] += tx; out[1] += ty; out[2] += tz;
        return out;
    }

    public Vector3f translation() { return new Vector3f(tx, ty, tz); }
    public Vector3f scaleVec()    { return new Vector3f(sx, sy, sz); }
    public Quaternion4f leftRotation() { return new Quaternion4f(qx, qy, qz, qw); }

    public boolean same(MTransform o) {
        return o != null && tx == o.tx && ty == o.ty && tz == o.tz
                && sx == o.sx && sy == o.sy && sz == o.sz
                && qx == o.qx && qy == o.qy && qz == o.qz && qw == o.qw;
    }

    public boolean nearSame(MTransform o, float eps) {
        return o != null
                && Math.abs(tx - o.tx) <= eps && Math.abs(ty - o.ty) <= eps && Math.abs(tz - o.tz) <= eps
                && Math.abs(sx - o.sx) <= eps && Math.abs(sy - o.sy) <= eps && Math.abs(sz - o.sz) <= eps
                && Math.abs(qx - o.qx) <= eps && Math.abs(qy - o.qy) <= eps
                && Math.abs(qz - o.qz) <= eps && Math.abs(qw - o.qw) <= eps;
    }

    public static MTransform blend(List<MTransform> deltas) {
        if (deltas.isEmpty()) return IDENTITY;
        if (deltas.size() == 1) return deltas.get(0);
        float tx = 0, ty = 0, tz = 0, sx = 1, sy = 1, sz = 1, qx = 0, qy = 0, qz = 0, qw = 1;
        for (int i = 0, n = deltas.size(); i < n; i++) {
            MTransform d = deltas.get(i);
            tx += d.tx; ty += d.ty; tz += d.tz;
            sx *= d.sx; sy *= d.sy; sz *= d.sz;
            float nqx = qw * d.qx + qx * d.qw + qy * d.qz - qz * d.qy;
            float nqy = qw * d.qy - qx * d.qz + qy * d.qw + qz * d.qx;
            float nqz = qw * d.qz + qx * d.qy - qy * d.qx + qz * d.qw;
            float nqw = qw * d.qw - qx * d.qx - qy * d.qy - qz * d.qz;
            qx = nqx; qy = nqy; qz = nqz; qw = nqw;
        }
        return new MTransform(tx, ty, tz, sx, sy, sz, qx, qy, qz, qw);
    }

    public MTransform applyAnimAndPivot(MTransform anim, double px, double py, double pz) {
        float rqx = qw * anim.qx + qx * anim.qw + qy * anim.qz - qz * anim.qy;
        float rqy = qw * anim.qy - qx * anim.qz + qy * anim.qw + qz * anim.qx;
        float rqz = qw * anim.qz + qx * anim.qy - qy * anim.qx + qz * anim.qw;
        float rqw = qw * anim.qw - qx * anim.qx - qy * anim.qy - qz * anim.qz;

        float Sx = sx * anim.sx, Sy = sy * anim.sy, Sz = sz * anim.sz;
        float ox = tx + anim.tx, oy = ty + anim.ty, oz = tz + anim.tz;
        if (px == 0.0 && py == 0.0 && pz == 0.0) {
            return new MTransform(ox, oy, oz, Sx, Sy, Sz, rqx, rqy, rqz, rqw);
        }
        float spx = (float) (Sx * px), spy = (float) (Sy * py), spz = (float) (Sz * pz);
        float rtx = 2f * (rqy * spz - rqz * spy);
        float rty = 2f * (rqz * spx - rqx * spz);
        float rtz = 2f * (rqx * spy - rqy * spx);
        float rx = spx + rqw * rtx + (rqy * rtz - rqz * rty);
        float ry = spy + rqw * rty + (rqz * rtx - rqx * rtz);
        float rz = spz + rqw * rtz + (rqx * rty - rqy * rtx);
        return new MTransform(ox + spx - rx, oy + spy - ry, oz + spz - rz, Sx, Sy, Sz, rqx, rqy, rqz, rqw);
    }

    private static void rotateInto(float qx, float qy, float qz, float qw,
                                   float vx, float vy, float vz, float[] out) {
        float tx = 2f * (qy * vz - qz * vy);
        float ty = 2f * (qz * vx - qx * vz);
        float tz = 2f * (qx * vy - qy * vx);
        out[0] = vx + qw * tx + (qy * tz - qz * ty);
        out[1] = vy + qw * ty + (qz * tx - qx * tz);
        out[2] = vz + qw * tz + (qx * ty - qy * tx);
    }

    public static final class Mutable {
        public float tx, ty, tz;
        public float sx = 1f, sy = 1f, sz = 1f;
        public float qx, qy, qz, qw = 1f;

        public void reset() {
            tx = ty = tz = 0f;
            sx = sy = sz = 1f;
            qx = qy = qz = 0f;
            qw = 1f;
        }

        public void blendIn(MTransform d) {
            if (d == IDENTITY || d == null) return;
            tx += d.tx; ty += d.ty; tz += d.tz;
            sx *= d.sx; sy *= d.sy; sz *= d.sz;
            float nqx = qw * d.qx + qx * d.qw + qy * d.qz - qz * d.qy;
            float nqy = qw * d.qy - qx * d.qz + qy * d.qw + qz * d.qx;
            float nqz = qw * d.qz + qx * d.qy - qy * d.qx + qz * d.qw;
            float nqw = qw * d.qw - qx * d.qx - qy * d.qy - qz * d.qz;
            qx = nqx; qy = nqy; qz = nqz; qw = nqw;
        }

        /** Adds {@code w} of {@code d} (w = 1: same as {@link #blendIn}). Used for lerp-in/out of additive layers. */
        public void blendWeighted(MTransform d, float w) {
            if (d == IDENTITY || d == null || w <= 0f) return;
            if (w >= 0.999f) { blendIn(d); return; }
            float[] q = nlerp(0f, 0f, 0f, 1f, d.qx, d.qy, d.qz, d.qw, w);
            blendIn(new MTransform(d.tx * w, d.ty * w, d.tz * w,
                    1f + (d.sx - 1f) * w, 1f + (d.sy - 1f) * w, 1f + (d.sz - 1f) * w, q[0], q[1], q[2], q[3]));
        }

        /** Moves the accumulated delta {@code w} of the way to {@code d} (override layers fading in/out). */
        public void lerpToward(MTransform d, float w) {
            if (d == null) d = IDENTITY;
            if (w >= 0.999f) {
                tx = d.tx; ty = d.ty; tz = d.tz;
                sx = d.sx; sy = d.sy; sz = d.sz;
                qx = d.qx; qy = d.qy; qz = d.qz; qw = d.qw;
                return;
            }
            if (w <= 0f) return;
            tx += (d.tx - tx) * w; ty += (d.ty - ty) * w; tz += (d.tz - tz) * w;
            sx += (d.sx - sx) * w; sy += (d.sy - sy) * w; sz += (d.sz - sz) * w;
            float[] q = nlerp(qx, qy, qz, qw, d.qx, d.qy, d.qz, d.qw, w);
            qx = q[0]; qy = q[1]; qz = q[2]; qw = q[3];
        }

        /** Appends a rotation (yaw about +Y, then pitch about +X, degrees) - head look. */
        public void rotateYawPitch(float yawDeg, float pitchDeg) {
            if (yawDeg == 0f && pitchDeg == 0f) return;
            blendIn(MTransform.of(0f, 0f, 0f, 1f, 1f, 1f, yawDeg, pitchDeg, 0f));
        }

        private static float[] nlerp(float ax, float ay, float az, float aw,
                                     float bx, float by, float bz, float bw, float t) {
            if (ax * bx + ay * by + az * bz + aw * bw < 0f) { bx = -bx; by = -by; bz = -bz; bw = -bw; }
            float x = ax + (bx - ax) * t, y = ay + (by - ay) * t, z = az + (bz - az) * t, w = aw + (bw - aw) * t;
            float n = (float) Math.sqrt(x * x + y * y + z * z + w * w);
            if (n < 1e-6f) return new float[]{0f, 0f, 0f, 1f};
            return new float[]{x / n, y / n, z / n, w / n};
        }

        public MTransform applyTo(MTransform base, double px, double py, double pz) {
            float rqx = base.qw * qx + base.qx * qw + base.qy * qz - base.qz * qy;
            float rqy = base.qw * qy - base.qx * qz + base.qy * qw + base.qz * qx;
            float rqz = base.qw * qz + base.qx * qy - base.qy * qx + base.qz * qw;
            float rqw = base.qw * qw - base.qx * qx - base.qy * qy - base.qz * qz;

            float Sx = base.sx * sx, Sy = base.sy * sy, Sz = base.sz * sz;
            float ox = base.tx + tx, oy = base.ty + ty, oz = base.tz + tz;
            if (px == 0.0 && py == 0.0 && pz == 0.0) {
                return new MTransform(ox, oy, oz, Sx, Sy, Sz, rqx, rqy, rqz, rqw);
            }
            float spx = (float) (Sx * px), spy = (float) (Sy * py), spz = (float) (Sz * pz);
            float rtx = 2f * (rqy * spz - rqz * spy);
            float rty = 2f * (rqz * spx - rqx * spz);
            float rtz = 2f * (rqx * spy - rqy * spx);
            float rx = spx + rqw * rtx + (rqy * rtz - rqz * rty);
            float ry = spy + rqw * rty + (rqz * rtx - rqx * rtz);
            float rz = spz + rqw * rtz + (rqx * rty - rqy * rtx);
            return new MTransform(ox + spx - rx, oy + spy - ry, oz + spz - rz, Sx, Sy, Sz, rqx, rqy, rqz, rqw);
        }
    }
}
