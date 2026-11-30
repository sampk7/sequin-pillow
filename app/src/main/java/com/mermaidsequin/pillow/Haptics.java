package com.mermaidsequin.pillow;

import android.annotation.TargetApi;
import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

/**
 * A different feel for each swipe direction, blended on diagonals:
 *   right  - one crisp click per sequin       (gold -> white)
 *   left   - a soft rolling double tap         (white -> gold)
 *   up     - a gritty double click             (against the grain)
 *   down   - a faint silky tick                (with the grain)
 * Sequins that actually change colour feel stronger than ones that don't.
 */
final class Haptics {

    private static final long MIN_GAP_NS = 22_000_000L;   // ~45 taps per second max

    private final Vibrator vib;
    private final boolean ok;
    private final boolean primitives;
    private final boolean lowTick;
    private final boolean amplitude;
    private long lastNs;

    @SuppressWarnings("deprecation")
    Haptics(Context ctx) {
        Vibrator v = null;
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager vm = (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            if (vm != null) v = vm.getDefaultVibrator();
        } else {
            v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
        }
        vib = v;
        ok = vib != null && vib.hasVibrator();
        boolean prim = false, low = false;
        if (ok && Build.VERSION.SDK_INT >= 30) {
            boolean[] s = vib.arePrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    VibrationEffect.Composition.PRIMITIVE_TICK);
            prim = s[0] && s[1];
            if (prim && Build.VERSION.SDK_INT >= 31) {
                low = vib.arePrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)[0];
            }
        }
        primitives = prim;
        lowTick = low;
        amplitude = ok && vib.hasAmplitudeControl();
    }

    /**
     * @param dx,dy     finger movement in screen pixels (y down)
     * @param crossings how many sequins the fingertip passed over
     * @param flipped   whether any sequin changed colour
     */
    void stroke(float dx, float dy, int crossings, boolean flipped) {
        if (!ok || crossings <= 0) return;
        long now = System.nanoTime();
        if (now - lastNs < MIN_GAP_NS) return;
        lastNs = now;

        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1e-3f) return;
        float h = dx / len;          // + right
        float v = -dy / len;         // + up
        float wh = Math.abs(h), wv = Math.abs(v);
        if (wh < 0.2f) wh = 0f;
        if (wv < 0.2f) wv = 0f;
        float s = flipped ? 1.0f : 0.6f;
        s *= Math.min(1.15f, 0.85f + 0.08f * crossings);

        VibrationEffect e;
        try {
            if (primitives) {
                e = composed(h > 0, v > 0, wh, wv, s);
            } else if (amplitude) {
                e = waveform(h > 0, v > 0, wh, wv, s, true);
            } else {
                e = waveform(h > 0, v > 0, wh, wv, s, false);
            }
            if (e != null) vib.vibrate(e);
        } catch (RuntimeException ignored) {
            // some devices reject unusual effects; never crash over a buzz
        }
    }

    @TargetApi(30)
    private VibrationEffect composed(boolean right, boolean up, float wh, float wv, float s) {
        if (Build.VERSION.SDK_INT < 30) return null;
        VibrationEffect.Composition c = VibrationEffect.startComposition();
        boolean any = false;
        if (wh > 0f) {
            if (right) {
                any |= add(c, VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f * s * wh, 0);
            } else {
                int soft = lowTick ? VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                                   : VibrationEffect.Composition.PRIMITIVE_TICK;
                any |= add(c, soft, 1.0f * s * wh, 0);
                any |= add(c, VibrationEffect.Composition.PRIMITIVE_TICK, 0.55f * s * wh, 10);
            }
        }
        if (wv > 0f) {
            int delay = any ? 4 : 0;
            if (up) {
                any |= add(c, VibrationEffect.Composition.PRIMITIVE_CLICK, 0.45f * s * wv, delay);
                any |= add(c, VibrationEffect.Composition.PRIMITIVE_CLICK, 0.40f * s * wv, 7);
            } else {
                any |= add(c, VibrationEffect.Composition.PRIMITIVE_TICK, 0.35f * s * wv, delay);
            }
        }
        return any ? c.compose() : null;
    }

    @TargetApi(30)
    private static boolean add(VibrationEffect.Composition c, int prim, float scale, int delayMs) {
        if (Build.VERSION.SDK_INT < 30) return false;
        scale = Math.min(1f, scale);
        if (scale < 0.05f) return false;
        c.addPrimitive(prim, scale, delayMs);
        return true;
    }

    /** Fallback for phones without haptic primitives. */
    private VibrationEffect waveform(boolean right, boolean up, float wh, float wv, float s, boolean amp) {
        long[] t = new long[12];
        int[] a = new int[12];
        int n = 0;
        if (wh > 0f) {
            float k = s * wh;
            if (right) {
                t[n] = 13; a[n++] = level(210, k);
            } else {
                t[n] = 8;  a[n++] = level(110, k);
                t[n] = 6;  a[n++] = 0;
                t[n] = 10; a[n++] = level(170, k);
            }
        }
        if (wv > 0f) {
            float k = s * wv;
            if (n > 0) { t[n] = 4; a[n++] = 0; }
            if (up) {
                t[n] = 5; a[n++] = level(255, k);
                t[n] = 6; a[n++] = 0;
                t[n] = 5; a[n++] = level(255, k);
            } else {
                t[n] = amp ? 22 : 5; a[n++] = level(60, k);
            }
        }
        if (n == 0) return null;
        long[] tt = new long[n];
        int[] aa = new int[n];
        System.arraycopy(t, 0, tt, 0, n);
        System.arraycopy(a, 0, aa, 0, n);
        if (amp) return VibrationEffect.createWaveform(tt, aa, -1);
        // no strength control: only on/off timing differs
        long[] onOff = new long[n + 1];
        onOff[0] = 0;
        int m = 1;
        boolean wantOn = true;
        for (int i = 0; i < n; i++) {
            boolean on = aa[i] > 0;
            if (on == wantOn) {
                onOff[m++] = tt[i];
                wantOn = !wantOn;
            } else {
                onOff[m - 1] += tt[i];
            }
        }
        long[] w = new long[m];
        System.arraycopy(onOff, 0, w, 0, m);
        return VibrationEffect.createWaveform(w, -1);
    }

    private static int level(int base, float k) {
        return Math.max(1, Math.min(255, Math.round(base * k)));
    }
}
