package com.mermaidsequin.pillow;

import java.nio.ByteBuffer;

/**
 * The grid of sequins and their motion.
 *
 * Each sequin has a flip angle (0 = gold facing you, PI = white facing you)
 * that springs toward its target, and a lift angle (bottom edge raised when
 * brushed upward against the grain) that springs back to flat.
 *
 * Layout must match sequins.frag: centre of (c, j) is
 *   x = c * sx + (j odd ? sx / 2 : 0) - ox,   y = j * rh - oy
 */
final class SequinField {

    static final float PI = (float) Math.PI;
    private static final float ANG_MIN = -0.24f * PI, ANG_MAX = 1.24f * PI;
    private static final float LIFT_MIN = -0.28f, LIFT_MAX = 0.85f;

    // flip spring (fast, a little overshoot) and lift spring (wobbly)
    private static final float FLIP_K = 1000f, FLIP_C = 2f * 0.55f * 31.6f;
    private static final float LIFT_K = 420f, LIFT_C = 2f * 0.32f * 20.5f;

    final int width, height, cols, rows;
    final float diam, sx, rh, ox, oy;

    private final float[] ang, angVel, target, lift, liftVel;
    private boolean active = true;

    SequinField(int width, int height, float diamPx) {
        this.width = width;
        this.height = height;
        this.diam = diamPx;
        this.sx = diamPx * 0.97f;
        this.rh = diamPx * 0.46f;
        this.ox = 0.5f * sx;
        this.oy = rh;
        this.cols = (int) Math.ceil((width + ox + diamPx) / sx) + 1;
        this.rows = (int) Math.ceil((height + oy + diamPx) / rh) + 1;
        int n = cols * rows;
        ang = new float[n];
        angVel = new float[n];
        target = new float[n];
        lift = new float[n];
        liftVel = new float[n];
    }

    float centerX(int c, int j) {
        return c * sx + (((j & 1) == 1) ? 0.5f * sx : 0f) - ox;
    }

    float centerY(int j) {
        return j * rh - oy;
    }

    /** Index of the sequin whose centre is nearest to (x, y). */
    int nearest(float x, float y) {
        int j0 = Math.round((y + oy) / rh);
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int j = j0 - 1; j <= j0 + 1; j++) {
            if (j < 0 || j >= rows) continue;
            float o = ((j & 1) == 1) ? 0.5f * sx : 0f;
            int c = Math.round((x + ox - o) / sx);
            if (c < 0 || c >= cols) continue;
            float dx = centerX(c, j) - x, dy = centerY(j) - y;
            float d = dx * dx + dy * dy;
            if (d < bestD) {
                bestD = d;
                best = j * cols + c;
            }
        }
        return best;
    }

    /**
     * Brush a finger from (x0,y0) to (x1,y1).
     * Mostly-horizontal strokes flip sequins: to the right shows white,
     * to the left shows gold. Vertical strokes only ruffle / lift them.
     * Returns how many sequins changed colour.
     */
    int brush(float x0, float y0, float x1, float y1, float radius) {
        float dx = x1 - x0, dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 0.5f) return 0;
        float hx = dx / len, hy = dy / len;
        boolean flips = Math.abs(hx) > 0.38f;
        float goal = hx > 0 ? PI : 0f;
        float push = Math.signum(hx);
        float liftKick = -hy * (hy < 0 ? 7.5f : 3.0f);   // up = against the grain

        int jMin = Math.max(0, (int) Math.floor((Math.min(y0, y1) - radius + oy) / rh) - 1);
        int jMax = Math.min(rows - 1, (int) Math.ceil((Math.max(y0, y1) + radius + oy) / rh) + 1);
        int cMin = Math.max(0, (int) Math.floor((Math.min(x0, x1) - radius + ox) / sx) - 1);
        int cMax = Math.min(cols - 1, (int) Math.ceil((Math.max(x0, x1) + radius + ox) / sx) + 1);
        float r2 = radius * radius;
        int flipped = 0;

        for (int j = jMin; j <= jMax; j++) {
            float cy = centerY(j);
            for (int c = cMin; c <= cMax; c++) {
                float cx = centerX(c, j);
                // distance from sequin centre to the finger's path
                float t = ((cx - x0) * dx + (cy - y0) * dy) / (len * len);
                t = Math.max(0f, Math.min(1f, t));
                float px = x0 + dx * t - cx, py = y0 + dy * t - cy;
                float d2 = px * px + py * py;
                if (d2 > r2) continue;
                float near = 1f - (float) Math.sqrt(d2) / radius;   // 1 under the finger
                int i = j * cols + c;
                if (flips) {
                    if (target[i] != goal) {
                        target[i] = goal;
                        angVel[i] += push * 4f;
                        flipped++;
                    } else {
                        angVel[i] += push * 2.2f * Math.abs(hx) * near;   // wobble
                    }
                }
                liftVel[i] += liftKick * Math.abs(hy) * (0.4f + 0.6f * near);
                active = true;
            }
        }
        return flipped;
    }

    /** Advance the motion. Returns true while anything is still moving. */
    boolean step(float dt) {
        if (!active) return false;
        boolean moving = false;
        int n = ang.length;
        float h = 1f / 240f;
        int steps = Math.max(1, Math.min(12, (int) Math.ceil(dt / h)));
        h = dt / steps;
        for (int s = 0; s < steps; s++) {
            for (int i = 0; i < n; i++) {
                float a = ang[i], v = angVel[i];
                v += (FLIP_K * (target[i] - a) - FLIP_C * v) * h;
                a += v * h;
                if (a < ANG_MIN) { a = ANG_MIN; v = 0; }
                if (a > ANG_MAX) { a = ANG_MAX; v = 0; }
                ang[i] = a;
                angVel[i] = v;

                float l = lift[i], lv = liftVel[i];
                lv += (-LIFT_K * l - LIFT_C * lv) * h;
                l += lv * h;
                if (l < LIFT_MIN) { l = LIFT_MIN; lv = 0; }
                if (l > LIFT_MAX) { l = LIFT_MAX; lv = 0; }
                lift[i] = l;
                liftVel[i] = lv;
            }
        }
        for (int i = 0; i < n; i++) {
            if (Math.abs(angVel[i]) > 0.02f || Math.abs(target[i] - ang[i]) > 0.003f
                    || Math.abs(liftVel[i]) > 0.02f || Math.abs(lift[i]) > 0.003f) {
                moving = true;
                break;
            }
        }
        if (!moving) {
            for (int i = 0; i < n; i++) {
                ang[i] = target[i];
                angVel[i] = 0;
                lift[i] = 0;
                liftVel[i] = 0;
            }
        }
        active = moving;
        return moving;
    }

    /** Write the state as 2 bytes per sequin (matches the shader decode). */
    void fill(ByteBuffer out) {
        out.clear();
        int n = ang.length;
        for (int i = 0; i < n; i++) {
            int r = Math.round(((ang[i] / PI) + 0.25f) / 1.5f * 255f);
            int g = Math.round((lift[i] + 0.3f) / 1.2f * 255f);
            out.put((byte) Math.max(0, Math.min(255, r)));
            out.put((byte) Math.max(0, Math.min(255, g)));
        }
        out.flip();
    }
}
