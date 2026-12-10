package com.platen.app;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LightingColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.Random;

/**
 * "Letter in an envelope" animation for GIF and video sharing, drawn in a 1080x1920 space.
 * A sealed envelope settles on a desk, the flap swings open in perspective (taking the wax
 * seal with it), the folded letter slides out, the envelope slides away, then the letter turns
 * over and unfolds panel by panel at its full width. Long pages are panned, never shrunk.
 * Every surface is drawn once into a bitmap; each frame only places them.
 */
final class EnvelopeAnim {

    static final int W = 1080, H = 1920;
    private static final float CAM = 3400f; // perspective distance
    private static final float PI = (float) Math.PI;

    private static final float T_IN = 0.9f, T_FLAP0 = 1.25f, T_FLAP1 = 2.15f, T_RISE1 = 3.45f,
            T_OUT1 = 4.45f, T_TURN1 = 5.2f, T_PANEL = 0.65f;

    final float duration;
    private final float tUnfolded, tPan;

    private final Bitmap page, bg, envBack, envFront, flapOut, flapIn, seal, foldBack;
    private final int n;
    private final float lw, lh, ph, ew, eh, flapH, ecx, ecy;
    private final boolean longPage, lamp;
    private final int envMul; // lamp dims the envelope

    private final Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ln = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private final float[] src = new float[8], dst = new float[8];
    private final Rect sr = new Rect();
    private final RectF rf = new RectF();

    EnvelopeAnim(Bitmap page, boolean lamp) {
        this.page = page;
        this.lamp = lamp;
        lw = page.getWidth();
        lh = page.getHeight();
        n = Math.max(2, (int) Math.ceil(lh / (W * 0.6f)));
        ph = lh / n;
        ew = Math.min(W - 36, lw + 72);
        eh = Math.max(ph + 90, ew / 2.05f);
        flapH = eh * 0.6f;
        ecx = W / 2f;
        ecy = H * 0.55f;
        envMul = lamp ? 0x8E8286 : 0xFFFFFF;

        tUnfolded = T_TURN1 + (n - 1) * T_PANEL;
        longPage = lh > H * 0.9f;
        tPan = longPage ? Math.max(1.6f, Math.min(5f, (lh - H * 0.9f) / 520f)) : 0;
        duration = longPage ? tUnfolded + 0.7f + tPan + 1.4f : tUnfolded + 2.6f;

        int paper = page.getPixel(2, 2);
        Bitmap grain = makeGrain();
        bg = makeBackground();
        envBack = makeEnvBack();
        envFront = makeEnvFront(grain);
        flapOut = makeFlap(grain, false);
        flapIn = makeFlap(grain, true);
        seal = makeSeal();
        foldBack = makeFoldBack(grain, paper);
        grain.recycle();

        ln.setStyle(Paint.Style.STROKE);
    }

    float holdStart() {
        return longPage ? duration - 1.4f : tUnfolded + 0.1f;
    }

    // ================================================================= frame

    void draw(Canvas c, float t) {
        fp.setColorFilter(null);
        fp.setAlpha(255);
        rf.set(0, 0, W, H);
        c.drawBitmap(bg, null, rf, fp);

        if (t < T_OUT1) {
            float dy = 0, rot = 0;
            if (t < T_IN) {
                float k = t / T_IN;
                dy = -(1 - easeOutBack(k)) * H * 0.75f;
                rot = -9 * (1 - easeOut(k));
            }
            float lift = 0; // the letter clearing the pocket before the envelope leaves
            if (t >= T_RISE1) {
                float k = clamp((t - T_RISE1) / (T_OUT1 - T_RISE1));
                float k2 = clamp((k - 0.18f) / 0.82f);
                dy = easeIn(k2) * H * 0.85f;
                rot = 6 * easeIn(k2);
                lift = k;
            }
            float theta = flapAngle(t);
            float top = ecy - eh / 2f;
            float left = ecx - ew / 2f;

            c.save();
            c.translate(0, dy);
            c.rotate(rot, ecx, ecy);
            envShadow(c, left, top);
            envBitmap(c, envBack, left, top);
            if (theta > PI / 2) drawFlap(c, left, top, theta);
            float restTop = top + eh * 0.40f + 26 - ph;
            if (t > T_FLAP1 - 0.1f && t < T_RISE1) {
                float k = easeInOut(clamp((t - (T_FLAP1 - 0.1f)) / (T_RISE1 - T_FLAP1 + 0.1f)));
                packet(c, ecx - lw / 2f, lerp(top + eh * 0.10f, restTop, k), false);
            } else if (t >= T_RISE1 && lift < 0.18f) { // last bit out of the pocket
                packet(c, ecx - lw / 2f, restTop - 60 * easeOut(lift / 0.18f), false);
            }
            envBitmap(c, envFront, left, top);
            if (theta > 0.25f) { // a trace of wax left on the pocket
                float sx = ecx, sy = top + flapH - 46;
                rf.set(sx - 34, sy - 14, sx + 34, sy + 14);
                sh.setColor(lamp ? 0xFF4A1414 : 0xFF7A1C20);
                sh.setAlpha((int) (60 * clamp((theta - 0.25f) * 2)));
                c.drawOval(rf, sh);
                sh.setAlpha(255);
            }
            if (theta <= PI / 2) drawFlap(c, left, top, theta);
            c.restore();

            if (t >= T_RISE1 && lift >= 0.18f) { // out of the envelope, moving to the middle
                float outTop = ecy - eh / 2f + eh * 0.40f + 26 - ph - 60;
                float k = easeInOut((lift - 0.18f) / 0.82f);
                packet(c, ecx - lw / 2f, lerp(outTop, H / 2f - ph / 2f, k), true);
            }
            return;
        }

        float x0 = W / 2f - lw / 2f;
        if (t < T_TURN1) { // turn the folded letter over, top edge toward us
            float th = PI * easeInOut(clamp((t - T_OUT1) / (T_TURN1 - T_OUT1)));
            float cy = H / 2f, cos = (float) Math.cos(th), sin = (float) Math.sin(th);
            float hh = ph / 2f;
            shadowRect(c, x0, cy - hh * Math.abs(cos), lw, ph * Math.abs(cos), 0.7f);
            float mul = 0.62f + 0.38f * Math.abs(cos);
            if (Math.abs(cos) < 0.02f) return; // edge-on
            if (cos > 0) {
                proj(x0, cy - hh * cos, hh * sin, 0);          // top edge
                proj(x0 + lw, cy - hh * cos, hh * sin, 2);
                proj(x0 + lw, cy + hh * cos, -hh * sin, 4);    // bottom edge
                proj(x0, cy + hh * cos, -hh * sin, 6);
                quad(c, foldBack, null, mul);
            } else {
                // the face side: its top is the edge that started at the bottom
                proj(x0, cy + hh * cos, -hh * sin, 0);
                proj(x0 + lw, cy + hh * cos, -hh * sin, 2);
                proj(x0 + lw, cy - hh * cos, hh * sin, 4);
                proj(x0, cy - hh * cos, hh * sin, 6);
                panelSrc(0);
                quad(c, page, sr, mul);
            }
            return;
        }

        // unfold the rest, one panel at a time, swinging down toward the viewer
        float el = t - T_TURN1;
        int cur = Math.min(n - 1, 1 + (int) (el / T_PANEL));
        float phi = (PI / 2) * (1 - easeOut(clamp((el - (cur - 1) * T_PANEL) / T_PANEL)));
        if (el >= (n - 1) * T_PANEL) phi = 0;
        float visible = cur * ph + ph * (float) Math.cos(phi);
        float y0;
        if (!longPage) {
            y0 = H / 2f - visible / 2f;
        } else {
            y0 = Math.max(H * 0.05f, H / 2f - visible / 2f);
            float tp = t - (tUnfolded + 0.7f);
            if (tp > 0) y0 = lerp(H * 0.05f, H * 0.95f - lh, easeInOut(clamp(tp / tPan)));
        }
        shadowRect(c, x0, y0, lw, visible, 1f);
        for (int k = 0; k < cur; k++) {
            panelSrc(k);
            rf.set(x0, y0 + k * ph, x0 + lw, y0 + (k + 1) * ph);
            fp.setColorFilter(k % 2 == 1 ? mulFilter(0.965f) : null);
            c.drawBitmap(page, sr, rf, fp);
            fp.setColorFilter(null);
            if (k > 0) crease(c, x0, y0 + k * ph);
        }
        if (phi < PI / 2 - 0.01f) {
            float hinge = y0 + cur * ph;
            float cos = (float) Math.cos(phi), sin = (float) Math.sin(phi);
            proj(x0, hinge, 0, 0);
            proj(x0 + lw, hinge, 0, 2);
            proj(x0 + lw, hinge + ph * cos, ph * sin, 4);
            proj(x0, hinge + ph * cos, ph * sin, 6);
            panelSrc(cur);
            quad(c, page, sr, (cur % 2 == 1 ? 0.965f : 1f) * (1 - 0.45f * sin));
            crease(c, x0, hinge);
        }
    }

    // ================================================================= pieces

    private float flapAngle(float t) {
        if (t < T_FLAP0) return 0;
        float open = PI * 0.93f;
        if (t > T_FLAP1) return open;
        return open * easeInOut((t - T_FLAP0) / (T_FLAP1 - T_FLAP0));
    }

    private void drawFlap(Canvas c, float left, float top, float theta) {
        float cos = (float) Math.cos(theta), sin = (float) Math.sin(theta);
        if (Math.abs(cos) < 0.02f) return; // edge-on: nothing to see
        boolean outside = theta <= PI / 2;
        float fh = (outside ? flapOut : flapIn).getHeight();
        proj(left, top, 0, 0);
        proj(left + ew, top, 0, 2);
        proj(left + ew, top + fh * cos, fh * sin, 4);
        proj(left, top + fh * cos, fh * sin, 6);
        float mul = outside ? 1 - 0.32f * (theta / (PI / 2)) : 0.5f + 0.45f * ((theta - PI / 2) / (PI / 2));
        Bitmap b = outside ? flapOut : flapIn;
        setQuad(b, null);
        c.save();
        c.concat(m);
        if (outside) { // the flap's soft shadow on the pocket
            fp.setShadowLayer(16, 0, 10 * cos, Color.argb((int) (90 * cos), 0, 0, 0));
        }
        fp.setColorFilter(envFilter(mul));
        c.drawBitmap(b, 0, 0, fp);
        fp.clearShadowLayer();
        if (outside) {
            fp.setColorFilter(mulFilter(mul * (lamp ? 0.7f : 1f)));
            float sx = ew / 2f, sy = flapH - 46, r = seal.getWidth() / 2f;
            rf.set(sx - r, sy - r, sx + r, sy + r);
            c.drawBitmap(seal, null, rf, fp);
        }
        fp.setColorFilter(null);
        c.restore();
    }

    private void packet(Canvas c, float x, float y, boolean shadow) {
        if (shadow) shadowRect(c, x, y, lw, ph, 0.8f);
        fp.setColorFilter(null);
        c.drawBitmap(foldBack, x, y, fp);
    }

    private void envShadow(Canvas c, float left, float top) {
        sh.setColor(0xFF201A18);
        sh.setShadowLayer(40, 0, 26, 0x99000000);
        rf.set(left + 10, top + 14, left + ew - 10, top + eh);
        c.drawRoundRect(rf, 16, 16, sh);
        sh.clearShadowLayer();
    }

    private void envBitmap(Canvas c, Bitmap b, float left, float top) {
        fp.setColorFilter(envFilter(1f));
        c.drawBitmap(b, left, top, fp);
        fp.setColorFilter(null);
    }

    private void shadowRect(Canvas c, float x, float y, float w, float h, float strength) {
        if (h < 1) return;
        sh.setColor(0xFF1A1513);
        sh.setShadowLayer(34, 0, 20, Color.argb((int) (140 * strength), 0, 0, 0));
        c.drawRect(x + 6, y + 6, x + w - 6, y + h, sh);
        sh.clearShadowLayer();
    }

    private void crease(Canvas c, float x, float y) {
        sh.setShader(new LinearGradient(0, y - 7, 0, y + 7,
                new int[]{0x00000000, 0x1C000000, 0x22FFFFFF, 0x00FFFFFF}, new float[]{0f, 0.45f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
        c.drawRect(x, y - 7, x + lw, y + 7, sh);
        sh.setShader(null);
    }

    private void panelSrc(int k) {
        int bh = page.getHeight();
        sr.set(0, Math.round(bh * (float) k / n), page.getWidth(), Math.round(bh * (float) (k + 1) / n));
    }

    /** Projects a 3D point (z toward the viewer) into dst[i], dst[i+1]. */
    private void proj(float x, float y, float z, int i) {
        float s = CAM / (CAM - z);
        dst[i] = W / 2f + (x - W / 2f) * s;
        dst[i + 1] = H / 2f + (y - H / 2f) * s;
    }

    private void setQuad(Bitmap b, Rect part) {
        float l = part == null ? 0 : part.left, t = part == null ? 0 : part.top;
        float r = part == null ? b.getWidth() : part.right, bt = part == null ? b.getHeight() : part.bottom;
        src[0] = l;
        src[1] = t;
        src[2] = r;
        src[3] = t;
        src[4] = r;
        src[5] = bt;
        src[6] = l;
        src[7] = bt;
        m.setPolyToPoly(src, 0, dst, 0, 4);
    }

    private void quad(Canvas c, Bitmap b, Rect part, float mul) {
        setQuad(b, part);
        c.save();
        c.concat(m);
        fp.setColorFilter(mul < 0.999f ? mulFilter(mul) : null);
        if (part == null) c.drawBitmap(b, 0, 0, fp);
        else {
            rf.set(part);
            c.drawBitmap(b, part, rf, fp);
        }
        fp.setColorFilter(null);
        c.restore();
    }

    private LightingColorFilter mulFilter(float k) {
        int g = Math.max(0, Math.min(255, Math.round(255 * k)));
        return new LightingColorFilter(Color.rgb(g, g, g), 0);
    }

    private LightingColorFilter envFilter(float k) {
        int r = Math.round(((envMul >> 16) & 255) * k), g = Math.round(((envMul >> 8) & 255) * k),
                b = Math.round((envMul & 255) * k);
        return new LightingColorFilter(Color.rgb(Math.min(255, r), Math.min(255, g), Math.min(255, b)), 0);
    }

    // ================================================================= surfaces (drawn once)

    private Bitmap makeGrain() {
        int s = 256;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        int[] px = new int[s * s];
        Random r = new Random(7);
        for (int i = 0; i < px.length; i++) {
            float v = r.nextFloat();
            int a = v < 0.01f ? 30 + r.nextInt(35) : r.nextInt(14);
            px[i] = r.nextBoolean() ? Color.argb(a, 0, 0, 0) : Color.argb(a / 2, 255, 255, 255);
        }
        b.setPixels(px, 0, s, 0, 0, s, s);
        return b;
    }

    private Paint grainPaint(Bitmap grain) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        return p;
    }

    private Bitmap makeBackground() {
        int w = W / 2, h = H / 2;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int in = lamp ? 0xFF3B2A2C : 0xFF4E4239, out = lamp ? 0xFF0E0A0C : 0xFF17120F;
        p.setShader(new RadialGradient(w * 0.5f, h * 0.36f, h * 0.72f, in, out, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        // faint wood-like streaks of a desk
        Random r = new Random(3);
        p.setShader(null);
        for (int i = 0; i < 70; i++) {
            float y = r.nextFloat() * h;
            p.setColor(Color.argb(6 + r.nextInt(8), r.nextBoolean() ? 255 : 0, 220, 180));
            p.setStrokeWidth(1 + r.nextFloat() * 3);
            c.drawLine(0, y, w, y + (r.nextFloat() - 0.5f) * 30, p);
        }
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < px.length; i++) {
            int d = r.nextInt(7) - 3;
            int v = px[i];
            px[i] = Color.rgb(cl(Color.red(v) + d), cl(Color.green(v) + d), cl(Color.blue(v) + d));
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
        return b;
    }

    private void liner(Canvas c, float w, float h) {
        c.drawColor(0xFF4F1A26);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x40D9B66A);
        float step = 26;
        for (float y = 0; y < h + step; y += step) {
            for (float x = ((int) (y / step) % 2) * step / 2; x < w + step; x += step) {
                Path d = new Path();
                d.moveTo(x, y - 5);
                d.lineTo(x + 4, y);
                d.lineTo(x, y + 5);
                d.lineTo(x - 4, y);
                d.close();
                c.drawPath(d, p);
            }
        }
    }

    private Bitmap makeEnvBack() {
        int w = Math.round(ew), h = Math.round(eh);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Path clip = new Path();
        clip.addRoundRect(new RectF(0, 0, w, h), 16, 16, Path.Direction.CW);
        c.clipPath(clip);
        liner(c, w, h);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h * 0.55f, 0x99000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.55f, p);
        return b;
    }

    private Bitmap makeEnvFront(Bitmap grain) {
        int w = Math.round(ew), h = Math.round(eh);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        float topY = h * 0.40f, vY = h * 0.66f;
        Path pocket = new Path();
        pocket.moveTo(0, topY);
        pocket.lineTo(w / 2f, vY);
        pocket.lineTo(w, topY);
        pocket.lineTo(w, h - 16);
        pocket.quadTo(w, h, w - 16, h);
        pocket.lineTo(16, h);
        pocket.quadTo(0, h, 0, h - 16);
        pocket.close();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        c.save();
        c.clipPath(pocket);
        p.setColor(0xFFEDE2CF);
        c.drawRect(0, 0, w, h, p);
        // side flaps, slightly shaded toward the middle
        p.setShader(new LinearGradient(0, 0, w / 2f, 0, 0xFFF1E7D6, 0xFFE4D7C1, Shader.TileMode.CLAMP));
        Path ls = new Path();
        ls.moveTo(0, topY - 2);
        ls.lineTo(w * 0.47f, h * 0.70f);
        ls.lineTo(0, h);
        ls.close();
        c.drawPath(ls, p);
        p.setShader(new LinearGradient(w, 0, w / 2f, 0, 0xFFF1E7D6, 0xFFE4D7C1, Shader.TileMode.CLAMP));
        Path rs = new Path();
        rs.moveTo(w, topY - 2);
        rs.lineTo(w * 0.53f, h * 0.70f);
        rs.lineTo(w, h);
        rs.close();
        c.drawPath(rs, p);
        p.setShader(null);
        // the bottom flap on top, with a soft shadow along its edges
        Path bot = new Path();
        bot.moveTo(-4, h + 4);
        bot.lineTo(w / 2f - 40, h * 0.58f);
        bot.quadTo(w / 2f, h * 0.53f, w / 2f + 40, h * 0.58f);
        bot.lineTo(w + 4, h + 4);
        bot.close();
        p.setColor(0xFFF2E9DA);
        p.setShadowLayer(10, 0, -4, 0x40000000);
        c.drawPath(bot, p);
        p.clearShadowLayer();
        p.setShader(new LinearGradient(0, h * 0.55f, 0, h, 0x00000000, 0x14000000, Shader.TileMode.CLAMP));
        c.drawPath(bot, p);
        p.setShader(null);
        c.drawRect(0, 0, w, h, grainPaint(grain));
        c.restore();
        // the pocket's top edge: a thin highlight on a crisp shadow line
        Paint e = new Paint(Paint.ANTI_ALIAS_FLAG);
        e.setStyle(Paint.Style.STROKE);
        e.setStrokeWidth(3);
        e.setColor(0x33000000);
        Path edge = new Path();
        edge.moveTo(0, topY);
        edge.lineTo(w / 2f, vY);
        edge.lineTo(w, topY);
        c.drawPath(edge, e);
        e.setStrokeWidth(1.5f);
        e.setColor(0x66FFFFFF);
        c.save();
        c.translate(0, 2);
        c.drawPath(edge, e);
        c.restore();
        e.setColor(0x22000000);
        e.setStrokeWidth(2);
        c.drawPath(pocket, e);
        return b;
    }

    private Path flapPath(float w, float h) {
        Path f = new Path();
        f.moveTo(0, 0);
        f.lineTo(w, 0);
        f.lineTo(w / 2f + 70, h - 30);
        f.quadTo(w / 2f, h + 6, w / 2f - 70, h - 30);
        f.close();
        return f;
    }

    private Bitmap makeFlap(Bitmap grain, boolean inside) {
        int w = Math.round(ew), h = Math.round(flapH);
        Bitmap b = Bitmap.createBitmap(w, h + 8, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Path f = flapPath(w, h);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h, inside ? 0xFFE4D7C1 : 0xFFF3EADC,
                inside ? 0xFFEDE2CF : 0xFFE9DDC9, Shader.TileMode.CLAMP));
        c.drawPath(f, p);
        p.setShader(null);
        if (inside) { // the patterned liner, inset from the edge
            c.save();
            Matrix mm = new Matrix();
            mm.setScale((w - 34f) / w, (h - 26f) / h, w / 2f, 0);
            Path in = new Path(f);
            in.transform(mm);
            c.clipPath(in);
            liner(c, w, h);
            c.restore();
        }
        c.save();
        c.clipPath(f);
        c.drawRect(0, 0, w, h, grainPaint(grain));
        c.restore();
        Paint e = new Paint(Paint.ANTI_ALIAS_FLAG);
        e.setStyle(Paint.Style.STROKE);
        e.setStrokeWidth(2);
        e.setColor(0x2E000000);
        c.drawPath(f, e);
        return b;
    }

    private Bitmap makeSeal() {
        int s = 170;
        float cx = s / 2f, cy = s / 2f;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // an uneven pool of wax
        Path blob = new Path();
        Random r = new Random(11);
        int pts = 22;
        for (int i = 0; i <= pts; i++) {
            double a = i * 2 * Math.PI / pts;
            float rad = 66 + (i == pts ? 0 : r.nextFloat() * 10 - 5);
            float x = cx + (float) Math.cos(a) * rad, y = cy + (float) Math.sin(a) * rad;
            if (i == 0) blob.moveTo(x, y);
            else blob.lineTo(x, y);
        }
        blob.close();
        p.setShadowLayer(5, 0, 3, 0x66000000);
        p.setShader(new RadialGradient(cx - 18, cy - 22, 90, 0xFFC23A3F, 0xFF6A1216, Shader.TileMode.CLAMP));
        c.drawPath(blob, p);
        p.clearShadowLayer();
        // the pressed ring
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5);
        p.setColor(0x66000000);
        c.drawCircle(cx + 1, cy + 2, 44, p);
        p.setColor(0x40FFFFFF);
        p.setStrokeWidth(3);
        c.drawCircle(cx - 1, cy - 1, 44, p);
        // an embossed star
        p.setStyle(Paint.Style.FILL);
        Path star = new Path();
        for (int i = 0; i < 10; i++) {
            double a = -Math.PI / 2 + i * Math.PI / 5;
            float rad = i % 2 == 0 ? 28 : 11;
            float x = cx + (float) Math.cos(a) * rad, y = cy + (float) Math.sin(a) * rad;
            if (i == 0) star.moveTo(x, y);
            else star.lineTo(x, y);
        }
        star.close();
        c.save();
        c.translate(1.5f, 2);
        p.setColor(0x80000000);
        c.drawPath(star, p);
        c.restore();
        c.save();
        c.translate(-1, -1);
        p.setColor(0x55FFC9C0);
        c.drawPath(star, p);
        c.restore();
        p.setColor(0xFF8E1E23);
        c.drawPath(star, p);
        // a glossy highlight
        p.setShader(new RadialGradient(cx - 26, cy - 30, 26, 0x70FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawCircle(cx - 26, cy - 30, 26, p);
        return b;
    }

    private Bitmap makeFoldBack(Bitmap grain, int paper) {
        int w = Math.round(lw), h = Math.max(2, Math.round(ph));
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(shade(paper, 0.95f));
        // the writing faintly showing through the paper, mirrored
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setAlpha(16);
        c.save();
        c.scale(-1, 1, w / 2f, 0);
        int bh = page.getHeight();
        c.drawBitmap(page, new Rect(0, 0, page.getWidth(), Math.round(bh / (float) n)), new RectF(0, 0, w, h), p);
        c.restore();
        Paint g = new Paint();
        g.setShader(new LinearGradient(0, 0, 0, h, 0x18FFFFFF, 0x1E000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, g);
        c.drawRect(0, 0, w, h, grainPaint(grain));
        // folded edge at the bottom: a little paper thickness
        g.setShader(null);
        g.setColor(0x30000000);
        c.drawRect(0, h - 4, w, h, g);
        g.setColor(0x26FFFFFF);
        c.drawRect(0, h - 6, w, h - 4, g);
        g.setColor(0x1A000000);
        c.drawRect(0, 0, w, 2, g);
        return b;
    }

    // ================================================================= helpers

    private static int cl(int v) {
        return v < 0 ? 0 : v > 255 ? 255 : v;
    }

    private static int shade(int c, float f) {
        return Color.rgb(Math.round(Color.red(c) * f), Math.round(Color.green(c) * f), Math.round(Color.blue(c) * f));
    }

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

    private static float easeOutBack(float k) {
        float c1 = 1.2f, c3 = c1 + 1;
        float u = k - 1;
        return 1 + c3 * u * u * u + c1 * u * u;
    }
}
