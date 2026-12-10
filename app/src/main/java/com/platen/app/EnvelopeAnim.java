package com.platen.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * The "letter in an envelope" animation used for GIF and video sharing.
 * A sealed envelope drops in, the flap opens and the seal breaks, the folded letter slides
 * out, the envelope falls away, then the letter turns over and unfolds panel by panel.
 * Drawn in a fixed 720x1280 space; callers scale the canvas for other sizes.
 */
final class EnvelopeAnim {

    static final int W = 720, H = 1280;

    private static final float T_IN = 0.7f, T_FLAP0 = 1.0f, T_FLAP1 = 1.7f, T_RISE1 = 2.9f,
            T_AWAY1 = 3.6f, T_TURN1 = 4.0f, T_PANEL = 0.5f, T_HOLD = 2.2f;

    private final Bitmap page;
    private final boolean lamp;
    private final float lw, lh, ph, ew = 640, eh = 410;
    private final int n;
    final float duration;

    private final int bgIn, bgOut, back, body, interior, flapOut, flapIn, seal, sealDark;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF r = new RectF();
    private final Rect src = new Rect();

    EnvelopeAnim(Bitmap page, int paper, boolean lamp) {
        this.page = page;
        this.lamp = lamp;
        float w0 = 560f;
        float h0 = page.getHeight() * (w0 / page.getWidth());
        float s = Math.min(1f, (H * 0.84f) / h0);
        lw = w0 * s;
        lh = h0 * s;
        n = Math.max(2, (int) Math.ceil(lh / (eh * 0.8f)));
        ph = lh / n;
        duration = T_TURN1 + (n - 1) * T_PANEL + T_HOLD;

        float lit = lamp ? 0.45f : 1f;
        bgIn = lamp ? 0xFF241B22 : 0xFF2B2529;
        bgOut = 0xFF0F0E11;
        int dim = blend(paper, 0xFF1C1219, 200f / 255f);
        back = lamp ? dim : shade(paper, 0.93f);
        body = shade(0xFFE8D6BF, lit);
        interior = shade(0xFFC2AA8F, lit);
        flapOut = shade(0xFFEEDDC8, lit);
        flapIn = shade(0xFFD3BEA4, lit);
        seal = lamp ? 0xFF6E1E1E : 0xFF962626;
        sealDark = lamp ? 0xFF4A1212 : 0xFF6A1717;

        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(2f);
    }

    /** When the letter is fully open (for a GIF, the frame that is held). */
    float holdStart() {
        return duration - T_HOLD;
    }

    void draw(Canvas c, float t) {
        // background: a soft pool of light on a dark desk
        p.setShader(new RadialGradient(W / 2f, H * 0.48f, H * 0.78f, bgIn, bgOut, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, p);
        p.setShader(null);

        float cx = W / 2f, cy = H * 0.55f;
        float t0 = cy - eh / 2f; // envelope top at rest

        if (t < T_RISE1) {
            float dy = 0, alpha = 1, rot = 0;
            if (t < T_IN) {
                float k = t / T_IN;
                dy = (1 - easeOut(k)) * 520;
                alpha = clamp(k * 2.2f);
                rot = -7 * (1 - easeOut(k));
            }
            float f = flap(t);
            float ecy = cy + dy;
            c.save();
            c.rotate(rot, cx, ecy);
            int layer = alpha < 1 ? c.saveLayerAlpha(0, 0, W, H, (int) (255 * alpha)) : -1;
            float top = ecy - eh / 2f;
            envShadow(c, cx, top);
            envBack(c, cx, top);
            if (f < 0) envFlap(c, cx, top, f);
            if (t > T_FLAP1 - 0.05f) {
                float k = easeInOut(clamp((t - T_FLAP1) / (T_RISE1 - T_FLAP1)));
                float lt = lerp(top + eh * 0.14f, top + eh * 0.34f - ph, k);
                folded(c, cx - lw / 2f, lt, 1f, true);
            }
            envFront(c, cx, top);
            if (f >= 0) {
                envFlap(c, cx, top, f);
                envSeal(c, cx, top + eh * 0.56f * f - 4, clamp((f - 0.35f) / 0.65f));
            }
            if (layer >= 0) c.restoreToCount(layer);
            c.restore();
            return;
        }

        if (t < T_AWAY1) {
            float k = clamp((t - T_RISE1) / (T_AWAY1 - T_RISE1));
            float top = t0 + easeIn(k) * 780;
            int layer = c.saveLayerAlpha(0, 0, W, H, (int) (255 * (1 - k)));
            envShadow(c, cx, top);
            envBack(c, cx, top);
            envFlap(c, cx, top, -1);
            envFront(c, cx, top);
            c.restoreToCount(layer);
            float lt = lerp(t0 + eh * 0.34f - ph, H / 2f - ph / 2f, easeInOut(k));
            folded(c, cx - lw / 2f, lt, 1f, true);
            return;
        }

        float x0 = cx - lw / 2f;
        if (t < T_TURN1) {
            // turn the folded note over
            float k = easeInOut(clamp((t - T_AWAY1) / (T_TURN1 - T_AWAY1)));
            float s = (float) Math.cos(Math.PI * k); // 1 = back up, -1 = face up
            float hgt = ph * Math.max(0.02f, Math.abs(s));
            float top = H / 2f - hgt / 2f;
            dropShadow(c, x0, top, lw, hgt);
            if (s > 0) folded(c, x0, top, hgt / ph, false);
            else panel(c, 0, x0, top, hgt);
            dim(c, x0, top, lw, hgt, (1 - Math.abs(s)) * 0.4f);
            return;
        }

        // unfold the remaining panels one after another
        float el = t - T_TURN1;
        float[] s = new float[n];
        s[0] = 1;
        float visible = ph;
        for (int k = 1; k < n; k++) {
            float local = (el - (k - 1) * T_PANEL) / T_PANEL;
            s[k] = easeOut(clamp(local));
            visible += ph * s[k];
        }
        float top = H / 2f - visible / 2f;
        dropShadow(c, x0, top, lw, visible);
        float y = top;
        for (int k = 0; k < n; k++) {
            if (s[k] <= 0.001f) break;
            float hgt = ph * s[k];
            panel(c, k, x0, y, hgt);
            dim(c, x0, y, lw, hgt, (1 - s[k]) * 0.5f);
            if (k > 0) { // the crease
                line.setColor(0x24000000);
                c.drawLine(x0, y, x0 + lw, y, line);
                line.setColor(0x30FFFFFF);
                c.drawLine(x0, y + 2, x0 + lw, y + 2, line);
            }
            y += hgt;
        }
    }

    // ------------------------------------------------------------------ pieces

    private float flap(float t) {
        if (t < T_FLAP0) return 1;
        if (t > T_FLAP1) return -1;
        return 1 - 2 * easeInOut((t - T_FLAP0) / (T_FLAP1 - T_FLAP0));
    }

    private void envShadow(Canvas c, float cx, float top) {
        shadow.setColor(0xFF000000);
        shadow.setShadowLayer(26, 0, 14, 0x88000000);
        r.set(cx - ew / 2f + 6, top + 6, cx + ew / 2f - 6, top + eh);
        c.drawRoundRect(r, 10, 10, shadow);
        shadow.clearShadowLayer();
    }

    private void envBack(Canvas c, float cx, float top) {
        p.setColor(interior);
        r.set(cx - ew / 2f, top, cx + ew / 2f, top + eh);
        c.drawRoundRect(r, 10, 10, p);
        // inner shadow at the top of the pocket
        p.setShader(new LinearGradient(0, top, 0, top + eh * 0.5f, 0x33000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(cx - ew / 2f, top, cx + ew / 2f, top + eh * 0.5f, p);
        p.setShader(null);
    }

    private void envFront(Canvas c, float cx, float top) {
        float l = cx - ew / 2f, rr = cx + ew / 2f, b = top + eh;
        path.reset();
        path.moveTo(l, top + eh * 0.38f);
        path.lineTo(cx, top + eh * 0.64f);
        path.lineTo(rr, top + eh * 0.38f);
        path.lineTo(rr, b - 10);
        path.quadTo(rr, b, rr - 10, b);
        path.lineTo(l + 10, b);
        path.quadTo(l, b, l, b - 10);
        path.close();
        p.setColor(body);
        c.drawPath(path, p);
        // seams of the side and bottom flaps
        line.setColor(0x1E000000);
        c.drawLine(l + 4, b - 4, cx, top + eh * 0.66f, line);
        c.drawLine(rr - 4, b - 4, cx, top + eh * 0.66f, line);
        line.setColor(0x26000000);
        c.drawLine(l, top + eh * 0.38f, cx, top + eh * 0.64f, line);
        c.drawLine(rr, top + eh * 0.38f, cx, top + eh * 0.64f, line);
    }

    private void envFlap(Canvas c, float cx, float top, float f) {
        float l = cx - ew / 2f, rr = cx + ew / 2f;
        float tipY = top + eh * 0.56f * f;
        path.reset();
        path.moveTo(l, top);
        path.lineTo(rr, top);
        path.lineTo(cx + 26, tipY - 8 * Math.signum(f));
        path.quadTo(cx, tipY + 4 * Math.signum(f), cx - 26, tipY - 8 * Math.signum(f));
        path.close();
        if (f >= 0) {
            shadow.setColor(flapOut);
            shadow.setShadowLayer(8, 0, 4 * f, 0x55000000);
            c.drawPath(path, shadow);
            shadow.clearShadowLayer();
        } else {
            p.setColor(flapIn);
            c.drawPath(path, p);
        }
        line.setColor(0x22000000);
        c.drawPath(path, line);
    }

    private void envSeal(Canvas c, float x, float y, float a) {
        if (a <= 0.01f) return;
        int al = (int) (255 * a);
        p.setColor(seal);
        p.setAlpha(al);
        // a slightly uneven blob of wax
        path.reset();
        for (int i = 0; i <= 12; i++) {
            double ang = i * Math.PI * 2 / 12;
            float rad = 31 + ((i * 7) % 5) - 2;
            float px = x + (float) Math.cos(ang) * rad, py = y + (float) Math.sin(ang) * rad;
            if (i == 0) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        path.close();
        c.drawPath(path, p);
        p.setColor(sealDark);
        p.setAlpha(al);
        line.setColor(sealDark);
        line.setAlpha(al);
        c.drawCircle(x, y, 20, line);
        // a pressed star in the middle
        path.reset();
        for (int i = 0; i < 10; i++) {
            double ang = -Math.PI / 2 + i * Math.PI / 5;
            float rad = i % 2 == 0 ? 11 : 4.5f;
            float px = x + (float) Math.cos(ang) * rad, py = y + (float) Math.sin(ang) * rad;
            if (i == 0) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        path.close();
        c.drawPath(path, p);
        p.setColor(0x55FFFFFF);
        p.setAlpha((int) (0x55 * a));
        c.drawCircle(x - 11, y - 12, 5, p);
        p.setAlpha(255);
        line.setAlpha(255);
    }

    /** The folded letter seen from the back (blank paper). */
    private void folded(Canvas c, float x, float top, float squash, boolean withShadow) {
        float hgt = ph * squash;
        if (withShadow) dropShadow(c, x, top, lw, hgt);
        p.setColor(back);
        c.drawRect(x, top, x + lw, top + hgt, p);
        p.setShader(new LinearGradient(0, top, 0, top + hgt, 0x14FFFFFF, 0x14000000, Shader.TileMode.CLAMP));
        c.drawRect(x, top, x + lw, top + hgt, p);
        p.setShader(null);
        line.setColor(0x1A000000);
        c.drawLine(x, top + hgt - 1, x + lw, top + hgt - 1, line);
    }

    /** One panel of the typed page, squeezed to the given height. */
    private void panel(Canvas c, int k, float x, float top, float hgt) {
        int bh = page.getHeight();
        src.set(0, Math.round(bh * (float) k / n), page.getWidth(), Math.round(bh * (float) (k + 1) / n));
        r.set(x, top, x + lw, top + hgt);
        p.setColor(0xFFFFFFFF);
        c.drawBitmap(page, src, r, p);
    }

    private void dropShadow(Canvas c, float x, float top, float w, float hgt) {
        shadow.setColor(back);
        shadow.setShadowLayer(22, 0, 10, 0x77000000);
        c.drawRect(x, top, x + w, top + hgt, shadow);
        shadow.clearShadowLayer();
    }

    private void dim(Canvas c, float x, float top, float w, float hgt, float a) {
        if (a <= 0.01f) return;
        p.setColor(Color.argb((int) (255 * Math.min(1f, a)), 0, 0, 0));
        c.drawRect(x, top, x + w, top + hgt, p);
    }

    // ------------------------------------------------------------------ helpers

    private static float clamp(float v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    private static float lerp(float a, float b, float k) {
        return a + (b - a) * k;
    }

    private static float easeOut(float k) {
        float u = 1 - k;
        return 1 - u * u * u;
    }

    private static float easeIn(float k) {
        return k * k * k;
    }

    private static float easeInOut(float k) {
        return k < 0.5f ? 4 * k * k * k : 1 - (float) Math.pow(-2 * k + 2, 3) / 2;
    }

    private static int shade(int c, float f) {
        return Color.rgb(Math.round(Color.red(c) * f), Math.round(Color.green(c) * f), Math.round(Color.blue(c) * f));
    }

    private static int blend(int a, int b, float k) {
        return Color.rgb(
                Math.round(Color.red(a) * (1 - k) + Color.red(b) * k),
                Math.round(Color.green(a) * (1 - k) + Color.green(b) * k),
                Math.round(Color.blue(a) * (1 - k) + Color.blue(b) * k));
    }
}
