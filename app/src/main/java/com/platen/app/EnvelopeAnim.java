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
import android.graphics.Typeface;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;

/**
 * "Letter in an airmail envelope" animation for GIF and video sharing (1080x1920 space).
 * The envelope lands face up (stripes, stamp, postmark), flips over, the flap opens and an
 * A4 letter folded twice slides out; the envelope slides away, the letter turns upright and
 * unfolds: first the side fold, then the middle fold, ending as a full A4 sheet.
 */
final class EnvelopeAnim {

    static final int W = 1080, H = 1920;
    private static final float CAM = 3600f;
    private static final float PI = (float) Math.PI;

    // timeline (seconds)
    private static final float T_LAND = 0.85f, T_FLIP0 = 1.7f, T_FLIP1 = 2.5f, T_FLAP0 = 2.7f,
            T_FLAP1 = 3.4f, T_RISE1 = 4.6f, T_AWAY1 = 5.6f, T_SIDE1 = 6.45f, T_MID0 = 6.6f, T_MID1 = 7.6f;
    private static final float T_HOLD = 2.4f;
    final float duration;
    private final float t0; // where the shared clip starts (later when the intro is skipped)

    // sizes
    private final float sw, sh; // the A4 sheet
    private final float qw, qh; // folded twice: a quarter
    private final float ew = 820, eh = 580, flapH = 300;
    private final float ecx = W / 2f, ecy = H * 0.52f;
    private final boolean lamp;
    private final int side;
    private boolean photosOnly;
    private final java.util.List<Rect> lineRects; // each typed line in the page bitmap
    private final Bitmap photo;      // an optional picture on the letter
    private final float[] photoPos;  // its left, top, width as fractions of the sheet
    private final android.graphics.Movie gif; // when the picture is an animated GIF
    private final Paint gifPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

    /** One page of a photos-only letter: a picture, where it sits ({left, top, width} fractions), maybe a GIF. */
    static final class Page {
        final Bitmap photo;
        final float[] pos;
        final android.graphics.Movie gif;

        Page(Bitmap photo, float[] pos, android.graphics.Movie gif) {
            this.photo = photo;
            this.pos = pos;
            this.gif = gif != null && gif.duration() > 0 ? gif : null;
        }
    }

    private static final float T_TURN = 0.9f; // one page sliding away to show the next
    private final java.util.List<Page> pages = new java.util.ArrayList<>();
    private final java.util.List<Bitmap> sheets = new java.util.ArrayList<>();
    private float[] holds;

    /** True when the open letter keeps changing: a GIF plays, or more pages follow. */
    boolean hasMovingPicture() {
        return gif != null || pages.size() > 1 || (pages.size() == 1 && pages.get(0).gif != null);
    }

    private final Bitmap bg, sheet, sheetBack, envFront, envBack, envInside, flapOut, flapIn, packet;

    private final Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint shp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix m = new Matrix();
    private final float[] src = new float[8], dst = new float[8];
    private final Rect sr = new Rect();
    private final RectF rf = new RectF();
    private final LightingColorFilter envDim;

    /** side: 0 left, 1 centre, 2 right — how each line of writing sits on the A4 page. */
    EnvelopeAnim(Bitmap page, java.util.List<Rect> lines, boolean lamp, int side, boolean shortIntro,
                 Bitmap photo, float[] photoPos, android.graphics.Movie gif) {
        this(page, lines, lamp, side, shortIntro, photo, photoPos, gif, null);
    }

    /**
     * photoPages: a photos-only letter, one picture per page (no writing). The envelope opens once,
     * the first page unfolds, then each page slides away to show the next.
     */
    EnvelopeAnim(Bitmap page, java.util.List<Rect> lines, boolean lamp, int side, boolean shortIntro,
                 Bitmap photo, float[] photoPos, android.graphics.Movie gif, java.util.List<Page> photoPages) {
        this.lamp = lamp;
        this.photo = photo;
        this.photoPos = photoPos;
        this.gif = gif != null && gif.duration() > 0 && photo != null && photoPos != null ? gif : null;
        this.lineRects = lines;
        this.side = side;
        t0 = shortIntro ? T_FLIP1 - 0.5f : 0;
        photosOnly = photoPages != null && !photoPages.isEmpty();
        if (photosOnly) pages.addAll(photoPages);
        else pages.add(new Page(photo, photoPos, this.gif));
        // how long each open page stays: a GIF long enough to loop (up to 8 s), the last page longest
        int np = pages.size();
        holds = new float[np];
        float total = 0;
        for (int k = 0; k < np; k++) {
            android.graphics.Movie g = pages.get(k).gif;
            float base = k == np - 1 ? T_HOLD : 2.2f;
            holds[k] = g == null ? base : Math.max(base, Math.min(8f, g.duration() / 1000f * 2f));
            total += holds[k] + (k < np - 1 ? T_TURN : 0);
        }
        duration = T_MID1 + total - t0;
        sw = W * 0.9f;
        sh = sw * 1.4142f;
        qw = sw / 2f;
        qh = sh / 2f;
        envDim = lamp ? new LightingColorFilter(0x8C8085, 0) : null;

        Bitmap grain = makeGrain();
        int paper = page.getPixel(2, page.getHeight() - 3); // the empty paper below the writing
        bg = makeBackground();
        for (Page pg : pages) sheets.add(makeSheet(page, paper, grain, pg));
        sheet = sheets.get(0);
        sheetBack = makeSheetBack(paper, grain);
        envFront = makeEnvFront(grain);
        envBack = makeEnvBack(grain);
        envInside = makeEnvInside(grain);
        flapOut = makeFlap(grain, false);
        flapIn = makeFlap(grain, true);
        // the face of the folded letter is the same quarter that shows when the side fold opens
        packet = Bitmap.createBitmap(sheetBack, 0, Math.round(qh), Math.round(qw), Math.round(qh));
        grain.recycle();
    }

    float holdStart() {
        return T_MID1 + 0.1f - t0;
    }

    // ================================================================= frame

    void draw(Canvas c, float t) {
        // the short version holds the closed envelope for half a second, then carries on
        t = t0 > 0 ? Math.max(T_FLIP1, t + t0) : t;
        fp.setColorFilter(null);
        rf.set(0, 0, W, H);
        c.drawBitmap(bg, null, rf, fp);

        if (t < T_FLIP1) { // land face up, then flip over around the vertical axis
            float dy = 0, rot = 0;
            if (t < T_LAND) {
                float k = t / T_LAND;
                dy = -(1 - easeOutBack(k)) * H * 0.8f;
                rot = 10 * (1 - easeOut(k));
            }
            float a = t < T_FLIP0 ? 0 : PI * easeInOut((t - T_FLIP0) / (T_FLIP1 - T_FLIP0));
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            c.save();
            c.translate(0, dy);
            c.rotate(rot, ecx, ecy);
            float hw = ew / 2f, top = ecy - eh / 2f, bot = ecy + eh / 2f;
            shadow(c, ecx - hw * Math.abs(cos), top, ew * Math.abs(cos), eh, 1f);
            if (Math.abs(cos) > 0.02f) {
                if (cos > 0) {
                    proj(ecx - hw * cos, top, -hw * sin, 0);
                    proj(ecx + hw * cos, top, hw * sin, 2);
                    proj(ecx + hw * cos, bot, hw * sin, 4);
                    proj(ecx - hw * cos, bot, -hw * sin, 6);
                    quad(c, envFront, null, 0.7f + 0.3f * cos, true);
                } else { // the back, whose left edge is the one that started on the right
                    proj(ecx + hw * cos, top, hw * sin, 0);
                    proj(ecx - hw * cos, top, -hw * sin, 2);
                    proj(ecx - hw * cos, bot, -hw * sin, 4);
                    proj(ecx + hw * cos, bot, hw * sin, 6);
                    quad(c, envInside, null, 0.7f - 0.3f * cos, true);
                    quad(c, envBack, null, 0.7f - 0.3f * cos, true);
                    float fh = flapOut.getHeight();
                    proj(ecx + hw * cos, top, hw * sin, 0);
                    proj(ecx - hw * cos, top, -hw * sin, 2);
                    proj(ecx - hw * cos, top + fh, -hw * sin, 4);
                    proj(ecx + hw * cos, top + fh, hw * sin, 6);
                    quad(c, flapOut, null, 0.7f - 0.3f * cos, true);
                }
            }
            c.restore();
            return;
        }

        float left = ecx - ew / 2f, top = ecy - eh / 2f;
        if (t < T_AWAY1) {
            float edy = 0, erot = 0;
            if (t > T_RISE1) {
                float k = easeIn(clamp((t - T_RISE1) / (T_AWAY1 - T_RISE1)));
                edy = k * H * 0.75f;
                erot = -5 * k;
            }
            float theta = t < T_FLAP0 ? 0 : PI * 0.94f * easeInOut(clamp((t - T_FLAP0) / (T_FLAP1 - T_FLAP0)));
            c.save();
            c.translate(0, edy);
            c.rotate(erot, ecx, ecy);
            shadow(c, left, top, ew, eh, 1f);
            fp.setColorFilter(envDim);
            c.drawBitmap(envInside, left, top, fp); // the inside of the envelope, seen through the V
            fp.setColorFilter(null);
            if (theta > PI / 2) flap(c, left, top, theta);
            // the letter rising out of the opening, lying sideways
            float lift = clamp((t - T_RISE1) / (T_AWAY1 - T_RISE1));
            if (t > T_FLAP1 - 0.1f && (t < T_RISE1 || lift < 0.2f)) {
                float k = easeInOut(clamp((t - (T_FLAP1 - 0.1f)) / (T_RISE1 - T_FLAP1 + 0.1f)));
                float pTop = lerp(top + 40, top - qw + 70, k) - 90 * easeOut(clamp(lift / 0.2f));
                packetSideways(c, ecx, pTop + qw / 2f, 0, 1f); // seen through the opening
            }
            fp.setColorFilter(envDim);
            c.drawBitmap(envBack, left, top, fp);
            fp.setColorFilter(null);
            if (theta <= PI / 2) flap(c, left, top, theta);
            c.restore();

            if (lift >= 0.2f) { // clear of the envelope, turning upright on its way to the middle
                float k = easeInOut((lift - 0.2f) / 0.8f);
                float startCy = top - qw + 70 - 90 + qw / 2f;
                packetSideways(c, ecx, lerp(startCy, H / 2f, k), 90 * k, 1f);
            }
            return;
        }

        float cx = W / 2f, cy = H / 2f;
        if (t < T_MID0) { // unfold the side fold: the right quarter swings open
            float psi = PI * (1 - easeInOut(clamp((t - T_AWAY1) / (T_SIDE1 - T_AWAY1))));
            float cos = (float) Math.cos(psi), sin = (float) Math.sin(psi);
            float visW = qw + qw * Math.max(0, cos);
            float x0 = cx - visW / 2f, top0 = cy - qh / 2f;
            shadow(c, x0, top0, visW, qh, 0.9f);
            // the fixed left quarter (blank side of the folded sheet)
            sr.set(0, Math.round(qh), Math.round(qw), Math.round(sh));
            rf.set(x0, top0, x0 + qw, top0 + qh);
            fp.setColorFilter(null);
            c.drawBitmap(sheetBack, sr, rf, fp);
            if (Math.abs(cos) > 0.02f) {
                float hinge = x0 + qw;
                proj(hinge, top0, 0, 0);
                proj(hinge + qw * cos, top0, qw * sin, 2);
                proj(hinge + qw * cos, top0 + qh, qw * sin, 4);
                proj(hinge, top0 + qh, 0, 6);
                sr.set(Math.round(qw), Math.round(qh), Math.round(sw), Math.round(sh));
                quad(c, sheetBack, sr, 1 - 0.4f * sin, false);
            }
            return;
        }

        if (t >= T_MID1) { // fully open: one whole sheet, no seam where the halves met
            float u = t - T_MID1;
            int np = pages.size();
            for (int k = 0; k < np; k++) {
                if (u < holds[k] || k == np - 1) {
                    flatPage(c, k, u, 0, 0, 0);
                    return;
                }
                u -= holds[k];
                if (u < T_TURN) { // this page slides off to the left, the next one lies underneath
                    float e = easeInOut(u / T_TURN);
                    flatPage(c, k + 1, -1, 0, 0, 0);
                    flatPage(c, k, holds[k], -e * W * 1.2f, -60 * (float) Math.sin(PI * e), -12 * e);
                    return;
                }
                u -= T_TURN;
            }
            return;
        }

        // unfold the middle fold: the bottom half swings down, revealing the letter
        float psi = PI * (1 - easeInOut(clamp((t - T_MID0) / (T_MID1 - T_MID0))));
        float cos = (float) Math.cos(psi), sin = (float) Math.sin(psi);
        float visH = qh + qh * Math.max(0, cos);
        float x0 = cx - sw / 2f, top0 = cy - visH / 2f, hinge = top0 + qh;
        shadow(c, x0, top0, sw, visH, 1f);
        sr.set(0, 0, Math.round(sw), Math.round(qh));
        rf.set(x0, top0, x0 + sw, hinge);
        c.drawBitmap(sheet, sr, rf, fp);
        if (Math.abs(cos) > 0.02f) {
            proj(x0, hinge, 0, 0);
            proj(x0 + sw, hinge, 0, 2);
            proj(x0 + sw, hinge + qh * cos, qh * sin, 4);
            proj(x0, hinge + qh * cos, qh * sin, 6);
            sr.set(0, Math.round(qh), Math.round(sw), Math.round(sh));
            // still folded up over the letter its blank back faces us; laid down, its writing
            quad(c, cos < 0 ? sheetBack : sheet, sr, 1 - 0.35f * sin, false);
        }
    }

    // ================================================================= pieces

    /** Page k lying open (moved by dx, dy and turned by deg); its GIF plays at local time u (u < 0: first frame). */
    private void flatPage(Canvas c, int k, float u, float dx, float dy, float deg) {
        float x0 = cx() - sw / 2f, top0 = H / 2f - sh / 2f;
        c.save();
        c.translate(dx, dy);
        if (deg != 0) c.rotate(deg, W / 2f, H / 2f);
        shadow(c, x0, top0, sw, sh, 1f);
        rf.set(x0, top0, x0 + sw, top0 + sh);
        c.drawBitmap(sheets.get(k), null, rf, fp);
        Page pg = pages.get(k);
        if (pg.gif != null && u >= 0 && pg.pos != null) { // the GIF plays in its place
            android.graphics.Movie g = pg.gif;
            float pw = pg.pos[2] * sw, ph = pw * g.height() / (float) Math.max(1, g.width());
            float gx = x0 + pg.pos[0] * sw, gy = top0 + pg.pos[1] * sh;
            g.setTime((int) (u * 1000) % Math.max(1, g.duration()));
            if (lamp) gifPaint.setColorFilter(new LightingColorFilter(0xC8B4AC, 0));
            c.save();
            c.clipRect(gx, gy, gx + pw, gy + ph);
            c.translate(gx, gy);
            c.scale(pw / Math.max(1, g.width()), ph / Math.max(1, g.height()));
            g.draw(c, 0, 0, gifPaint);
            c.restore();
        }
        c.restore();
    }

    private static float cx() {
        return W / 2f;
    }

    /** A blank A4 sheet in the letter's paper colour, as a preview for placing a photo on a page. */
    static Bitmap blankPreview(int paper) {
        int w = Math.round(W * 0.9f), h = Math.round(w * 1.4142f);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(paper);
        return b;
    }

    private void flap(Canvas c, float left, float top, float theta) {
        float cos = (float) Math.cos(theta), sin = (float) Math.sin(theta);
        if (Math.abs(cos) < 0.02f) return;
        boolean outside = theta <= PI / 2;
        Bitmap b = outside ? flapOut : flapIn;
        float fh = b.getHeight();
        proj(left, top, 0, 0);
        proj(left + ew, top, 0, 2);
        proj(left + ew, top + fh * cos, fh * sin, 4);
        proj(left, top + fh * cos, fh * sin, 6);
        float mul = outside ? 1 - 0.3f * (theta / (PI / 2)) : 0.55f + 0.42f * ((theta - PI / 2) / (PI / 2));
        if (outside) fp.setShadowLayer(14, 0, 8 * cos, Color.argb((int) (80 * cos), 0, 0, 0));
        quad(c, b, null, mul, true);
        fp.clearShadowLayer();
    }

    /** The folded letter (a quarter of the sheet), rotated by deg from lying sideways (0) to upright (90). */
    private void packetSideways(Canvas c, float cx, float cy, float deg, float scale) {
        c.save();
        c.translate(cx, cy);
        c.rotate(-90 + deg);
        c.scale(scale, scale);
        shp.setColor(0xFF1A1513);
        shp.setShadowLayer(26, 0, 14, 0x88000000);
        c.drawRect(-qw / 2f + 6, -qh / 2f + 6, qw / 2f - 6, qh / 2f, shp);
        shp.clearShadowLayer();
        rf.set(-qw / 2f, -qh / 2f, qw / 2f, qh / 2f);
        c.drawBitmap(packet, null, rf, fp);
        c.restore();
    }

    private void shadow(Canvas c, float x, float y, float w, float h, float k) {
        if (w < 2 || h < 2) return;
        shp.setColor(0xFF1A1513);
        shp.setShadowLayer(36, 0, 22, Color.argb((int) (150 * k), 0, 0, 0));
        c.drawRect(x + 8, y + 8, x + w - 8, y + h, shp);
        shp.clearShadowLayer();
    }

    private void proj(float x, float y, float z, int i) {
        float s = CAM / (CAM - z);
        dst[i] = W / 2f + (x - W / 2f) * s;
        dst[i + 1] = H / 2f + (y - H / 2f) * s;
    }

    private void quad(Canvas c, Bitmap b, Rect part, float mul, boolean env) {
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
        if (!m.setPolyToPoly(src, 0, dst, 0, 4)) return;
        c.save();
        c.concat(m);
        float k = Math.max(0f, Math.min(1f, mul));
        int g = Math.round(255 * k);
        int mr = g, mg = g, mb = g;
        if (env && lamp) {
            mr = mr * 0x8C / 255;
            mg = mg * 0x80 / 255;
            mb = mb * 0x85 / 255;
        }
        fp.setColorFilter(mr == 255 && mg == 255 && mb == 255 ? null : new LightingColorFilter(Color.rgb(mr, mg, mb), 0));
        if (part == null) c.drawBitmap(b, 0, 0, fp);
        else {
            rf.set(part);
            c.drawBitmap(b, part, rf, fp);
        }
        fp.setColorFilter(null);
        c.restore();
    }

    // ================================================================= surfaces (drawn once)

    private static Bitmap makeGrain() {
        int s = 256;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        int[] px = new int[s * s];
        Random r = new Random(7);
        for (int i = 0; i < px.length; i++) {
            float v = r.nextFloat();
            int a = v < 0.008f ? 25 + r.nextInt(30) : r.nextInt(12);
            px[i] = r.nextBoolean() ? Color.argb(a, 0, 0, 0) : Color.argb(a / 2, 255, 255, 255);
        }
        b.setPixels(px, 0, s, 0, 0, s, s);
        return b;
    }

    private static Paint grainPaint(Bitmap grain) {
        Paint p = new Paint();
        p.setShader(new BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        return p;
    }

    /** A walnut desk: planks with wavy grain, lit by a soft pool of light, darker at the edges. */
    private Bitmap makeBackground() {
        int w = W / 2, h = H / 2;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int[] px = new int[w * h];
        float plank = 118;
        Random rnd = new Random(5);
        float[] tone = new float[12], phase = new float[12];
        for (int i = 0; i < tone.length; i++) {
            tone[i] = 0.82f + rnd.nextFloat() * 0.3f;
            phase[i] = rnd.nextFloat() * 100;
        }
        int dark = 0x2E1A0F, light = 0x7C4F2C;
        float lcx = w * 0.5f, lcy = h * 0.42f, lr = h * 0.75f;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int pi = Math.min(tone.length - 1, (int) (x / plank));
                float lx = x - pi * plank;
                float warp = fbm(x * 0.012f + phase[pi], y * 0.0035f) * 34;
                float ring = (float) Math.sin((lx + warp) * 0.21f + phase[pi]);
                float g = (float) Math.pow(ring * 0.5f + 0.5f, 2.2f);
                float fine = fbm(x * 0.15f, y * 0.012f + phase[pi]);
                float k = (0.30f + 0.38f * g + 0.32f * fine) * tone[pi];
                if (lx < 1.5f) k *= 0.35f;        // seam between planks
                else if (lx < 3f) k *= 1.12f;     // its lit edge
                float r = mix((dark >> 16) & 255, (light >> 16) & 255, k);
                float gg = mix((dark >> 8) & 255, (light >> 8) & 255, k);
                float bb = mix(dark & 255, light & 255, k);
                float dx = (x - lcx) / lr, dy = (y - lcy) / lr; // a warm pool of light
                float lit = Math.max(0.18f, 1.05f - (dx * dx + dy * dy) * 1.1f);
                if (lamp) lit *= 0.45f;
                px[y * w + x] = Color.rgb(cl((int) (r * lit * 1.05f)), cl((int) (gg * lit)), cl((int) (bb * lit * 0.92f)));
            }
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
        Canvas c = new Canvas(b); // a soft sheen on the varnish
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(w * 0.42f, h * 0.3f, w * 0.7f, lamp ? 0x22FFB070 : 0x26FFE2C0, 0x00FFE2C0,
                Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        return b;
    }

    private static float mix(float a, float b, float k) {
        return a + (b - a) * Math.max(0f, Math.min(1.2f, k));
    }

    private static int cl(int v) {
        return v < 0 ? 0 : v > 255 ? 255 : v;
    }

    private static float hash(int x, int y) {
        int n = x * 374761393 + y * 668265263;
        n = (n ^ (n >>> 13)) * 1274126177;
        return ((n ^ (n >>> 16)) & 0xFFFF) / 65535f;
    }

    private static float noise(float x, float y) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        float fx = x - xi, fy = y - yi;
        float u = fx * fx * (3 - 2 * fx), v = fy * fy * (3 - 2 * fy);
        float a = hash(xi, yi), b = hash(xi + 1, yi), c = hash(xi, yi + 1), d = hash(xi + 1, yi + 1);
        return a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v;
    }

    private static float fbm(float x, float y) {
        return noise(x, y) * 0.55f + noise(x * 2.1f, y * 2.1f) * 0.3f + noise(x * 4.3f, y * 4.3f) * 0.15f;
    }

    /** The A4 sheet: writing, the picture (if any), lamp light, paper grain. */
    private Bitmap makeSheet(Bitmap page, int paper, Bitmap grain, Page pg) {
        int w = Math.round(sw), h = Math.round(sh);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(paper);
        if (!photosOnly) drawWriting(c, page, lineRects, side, w, h, paper);
        if (pg.photo != null && pg.pos != null) drawPhoto(c, pg.photo, pg.pos, w, h);
        if (lamp) { // lamp mode: warm light falling on the sheet, dimmer toward the edges
            Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
            lp.setShader(new RadialGradient(w * 0.5f, h * 0.28f, h * 0.8f,
                    new int[]{0x10FFB060, 0x30201018, 0x8A140C12}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, lp);
        }
        c.drawRect(0, 0, w, h, grainPaint(grain));
        return b;
    }

    /** The plain A4 sheet with just the writing, as a preview for placing a picture. */
    static Bitmap sheetPreview(Bitmap page, java.util.List<Rect> lineRects, int side) {
        int w = Math.round(W * 0.9f), h = Math.round(w * 1.4142f);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int paper = page.getPixel(2, page.getHeight() - 3);
        c.drawColor(paper);
        drawWriting(c, page, lineRects, side, w, h, paper);
        return b;
    }

    /**
     * The writing, starting at the top. Each line's band comes from the layout; its width from the
     * letters actually drawn in it; then it is lined up left, centre or right. It shrinks only if
     * its widest line or its height would not fit.
     */
    static void drawWriting(Canvas c, Bitmap page, java.util.List<Rect> lineRects, int side, int w, int h, int paper) {
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        java.util.List<Rect> lines = lineRects != null && !lineRects.isEmpty() ? trimToInk(page, paper, lineRects) : inkLines(page, paper);
        if (lines == null || lines.isEmpty()) return; // nothing typed
        int top = lines.get(0).top, bottom = lines.get(lines.size() - 1).bottom, widest = 0;
        for (Rect r : lines) widest = Math.max(widest, r.width());
        float mx = w * 0.08f, my = h * 0.07f;
        float s = Math.min(1f, Math.min((w - 2 * mx) / widest, (h - 2 * my) / (float) (bottom - top)));
        for (Rect r : lines) {
            float dw = r.width() * s, dh = r.height() * s;
            float x = side == 0 ? mx : side == 2 ? w - mx - dw : (w - dw) / 2f;
            float y = my + (r.top - top) * s;
            c.drawBitmap(page, r, new RectF(x, y, x + dw, y + dh), p);
        }
    }

    /**
     * A picture stuck on the letter: pos = {left, top, width} as fractions of the sheet. Drawn as a
     * print with a thin white border and a soft shadow.
     */
    static void drawPhoto(Canvas c, Bitmap photo, float[] pos, float w, float h) {
        float pw = pos[2] * w;
        float ph = pw * photo.getHeight() / (float) photo.getWidth();
        float x = pos[0] * w, y = pos[1] * h;
        float border = Math.max(2, pw * 0.035f);
        Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
        sp.setColor(0xFFFFFFFF);
        sp.setShadowLayer(Math.max(3, pw * 0.03f), 0, Math.max(2, pw * 0.015f), 0x55000000);
        c.drawRect(x - border, y - border, x + pw + border, y + ph + border, sp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(photo, null, new RectF(x, y, x + pw, y + ph), p);
    }

    /**
     * Narrows each line band to the letters actually drawn in it: the first and last columns
     * holding real ink (clearly darker than the paper, in at least two pixels of the column),
     * so spaces and paper grain never shift a line.
     */
    static java.util.List<Rect> trimToInk(Bitmap page, int paper, java.util.List<Rect> bands) {
        int w = page.getWidth(), h = page.getHeight();
        int l0 = (Color.red(paper) * 3 + Color.green(paper) * 6 + Color.blue(paper)) / 10;
        java.util.List<Rect> out = new java.util.ArrayList<>();
        int[] row = new int[w];
        for (Rect band : bands) {
            int top = Math.max(0, band.top), bot = Math.min(h, band.bottom);
            if (bot <= top) continue;
            int[] count = new int[w];
            for (int y = top; y < bot; y++) {
                page.getPixels(row, 0, w, 0, y, w, 1);
                for (int x = 0; x < w; x++) {
                    int v = row[x];
                    int l = (Color.red(v) * 3 + Color.green(v) * 6 + Color.blue(v)) / 10;
                    if (l < l0 - 90) count[x]++;
                }
            }
            int x0 = -1, x1 = -1;
            for (int x = 0; x < w; x++) if (count[x] >= 2) {
                if (x0 < 0) x0 = x;
                x1 = x;
            }
            if (x0 < 0) continue; // nothing written on this line
            int pad = 4;
            out.add(new Rect(Math.max(0, x0 - pad), top, Math.min(w, x1 + pad + 1), bot));
        }
        return out;
    }

    /** Bands of rows that hold ink (anything clearly darker than the paper), each with its own width. */
    private static java.util.List<Rect> inkLines(Bitmap page, int paper) {
        int w = page.getWidth(), h = page.getHeight();
        int l0 = (Color.red(paper) * 3 + Color.green(paper) * 6 + Color.blue(paper)) / 10;
        int[] row = new int[w];
        int[] minX = new int[h], maxX = new int[h];
        for (int y = 0; y < h; y++) {
            page.getPixels(row, 0, w, 0, y, w, 1);
            minX[y] = w;
            maxX[y] = -1;
            for (int x = 0; x < w; x++) {
                int v = row[x];
                int l = (Color.red(v) * 3 + Color.green(v) * 6 + Color.blue(v)) / 10;
                if (l < l0 - 55) {
                    if (x < minX[y]) minX[y] = x;
                    maxX[y] = x;
                }
            }
        }
        java.util.List<Rect> out = new java.util.ArrayList<>();
        int gapJoin = 7, pad = 6;
        int y = 0;
        while (y < h) {
            if (maxX[y] < 0) {
                y++;
                continue;
            }
            int y0 = y, y1 = y, x0 = minX[y], x1 = maxX[y];
            int gap = 0;
            for (y = y + 1; y < h; y++) {
                if (maxX[y] < 0) {
                    if (++gap > gapJoin) break;
                } else {
                    gap = 0;
                    y1 = y;
                    x0 = Math.min(x0, minX[y]);
                    x1 = Math.max(x1, maxX[y]);
                }
            }
            out.add(new Rect(x0, y0, x1 + 1, y1 + 1));
        }
        // dots and marks that sit apart from their letters (Arabic) join the nearest real line
        if (out.size() > 1) {
            int[] hs = new int[out.size()];
            for (int i = 0; i < hs.length; i++) hs[i] = out.get(i).height();
            int[] sorted = hs.clone();
            java.util.Arrays.sort(sorted);
            int median = sorted[sorted.length / 2];
            for (int i = 0; i < out.size() && out.size() > 1; ) {
                Rect r = out.get(i);
                if (r.height() >= median * 0.45f) {
                    i++;
                    continue;
                }
                int gUp = i > 0 ? r.top - out.get(i - 1).bottom : Integer.MAX_VALUE;
                int gDown = i < out.size() - 1 ? out.get(i + 1).top - r.bottom : Integer.MAX_VALUE;
                int j = gUp <= gDown ? i - 1 : i + 1;
                out.get(j).union(r);
                out.remove(i);
                if (j < i) i = Math.max(0, i - 1);
            }
        }
        for (Rect r : out) r.set(Math.max(0, r.left - pad), Math.max(0, r.top - pad), Math.min(w, r.right + pad), Math.min(h, r.bottom + pad));
        return out;
    }

    /** The other side of the sheet: blank, with the writing faintly showing through. */
    private Bitmap makeSheetBack(int paper, Bitmap grain) {
        int w = Math.round(sw), h = Math.round(sh);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(shade(paper, 0.96f));
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setAlpha(14);
        c.save();
        c.scale(-1, 1, w / 2f, 0);
        c.drawBitmap(sheet, 0, 0, p);
        c.restore();
        c.drawRect(0, 0, w, h, grainPaint(grain));
        return b;
    }

    /** Red-white-blue diagonal airmail stripes, painted into the given region. */
    private static void stripes(Canvas c, Path region, float w, float h) {
        stripes(c, region, w, h, -45);
    }

    private static void stripes(Canvas c, Path region, float w, float h, float deg) {
        c.save();
        c.clipPath(region);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float band = 30, period = band * 4;
        c.rotate(deg, w / 2f, h / 2f);
        float span = (w + h) * 1.5f;
        for (float x = -span; x < span; x += period) {
            p.setColor(0xFFD7322E);
            c.drawRect(x, -span, x + band, span, p);
            p.setColor(0xFF1E4C9E);
            c.drawRect(x + band * 2, -span, x + band * 3, span, p);
        }
        c.restore();
    }

    private static Path borderRegion(float w, float h, float b) {
        Path outer = new Path();
        outer.addRect(0, 0, w, h, Path.Direction.CW);
        Path inner = new Path();
        inner.addRect(b, b, w - b, h - b, Path.Direction.CW);
        outer.op(inner, Path.Op.DIFFERENCE);
        return outer;
    }

    private Bitmap makeEnvFront(Bitmap grain) {
        int w = Math.round(ew), h = Math.round(eh);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, w, h, 0xFFFBF7F0, 0xFFF1EADF, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        stripes(c, borderRegion(w, h, 30), w, h);
        c.drawRect(0, 0, w, h, grainPaint(grain));
        float sx = w - 64 - 150, sy = 62;
        stamp(c, sx, sy, 150, 176);          // the stamp, top right
        postmark(c, sx - 10, sy + 110);      // the postmark over its left edge
        p.setColor(0x16000000);              // faint address lines
        p.setStrokeWidth(2);
        for (int i = 0; i < 3; i++) c.drawLine(w * 0.42f, h * 0.58f + i * 50, w - 90, h * 0.58f + i * 50, p);
        edge(c, w, h);
        return b;
    }

    private static void stamp(Canvas c, float x, float y, float w, float h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShadowLayer(3, 0, 2, 0x40000000);
        p.setColor(0xFFFFFFFF);
        c.drawRect(x, y, x + w, y + h, p);
        p.clearShadowLayer();
        p.setColor(0xFFF6F1E8); // perforated edge
        float step = 14;
        for (float i = x + step / 2; i < x + w; i += step) {
            c.drawCircle(i, y, 4.5f, p);
            c.drawCircle(i, y + h, 4.5f, p);
        }
        for (float j = y + step / 2; j < y + h; j += step) {
            c.drawCircle(x, j, 4.5f, p);
            c.drawCircle(x + w, j, 4.5f, p);
        }
        float in = 12;
        p.setShader(new LinearGradient(x, y, x, y + h, 0xFF2C7FD0, 0xFF1A5BA6, Shader.TileMode.CLAMP));
        c.drawRect(x + in, y + in, x + w - in, y + h - in, p);
        p.setShader(null);
        p.setColor(0xFFFFFFFF);
        p.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        p.setTextSize(19);
        p.setTextAlign(Paint.Align.CENTER);
        p.setLetterSpacing(0.12f);
        c.drawText("AIR MAIL", x + w / 2f, y + in + 30, p);
        c.save(); // a little aeroplane
        c.translate(x + w / 2f, y + h / 2f + 20);
        c.rotate(-35);
        Path pl = new Path();
        pl.moveTo(0, -44);
        pl.cubicTo(6, -40, 7, -30, 7, -20);
        pl.lineTo(7, -8);
        pl.lineTo(44, 10);
        pl.lineTo(44, 18);
        pl.lineTo(7, 8);
        pl.lineTo(6, 30);
        pl.lineTo(18, 38);
        pl.lineTo(18, 44);
        pl.lineTo(0, 39);
        pl.lineTo(-18, 44);
        pl.lineTo(-18, 38);
        pl.lineTo(-6, 30);
        pl.lineTo(-7, 8);
        pl.lineTo(-44, 18);
        pl.lineTo(-44, 10);
        pl.lineTo(-7, -8);
        pl.lineTo(-7, -20);
        pl.cubicTo(-7, -30, -6, -40, 0, -44);
        pl.close();
        c.drawPath(pl, p);
        c.restore();
    }

    private static void postmark(Canvas c, float cx, float cy) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(0xB8C8323A);
        p.setStrokeWidth(5);
        c.drawCircle(cx, cy, 70, p);
        p.setStrokeWidth(2.5f);
        c.drawCircle(cx, cy, 52, p);
        p.setStrokeWidth(4); // wavy cancellation lines
        for (int i = 0; i < 4; i++) {
            Path wv = new Path();
            float y = cy - 42 + i * 28;
            wv.moveTo(cx - 300, y);
            for (float x = cx - 300; x <= cx - 64; x += 4) wv.lineTo(x, y + (float) Math.sin((x - cx) / 14f) * 6);
            c.drawPath(wv, p);
        }
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
        t.setColor(0xB8C8323A);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setTextAlign(Paint.Align.CENTER);
        t.setTextSize(17);
        String date = new SimpleDateFormat("dd MMM yyyy", Locale.US).format(new Date()).toUpperCase(Locale.US);
        c.drawText(date, cx, cy + 6, t);
        t.setTextSize(15);
        t.setLetterSpacing(0.25f);
        Path ring = new Path();
        ring.addArc(new RectF(cx - 61, cy - 61, cx + 61, cy + 61), 200, 140);
        c.drawTextOnPath("PLATEN", ring, 0, 0, t);
        Path ring2 = new Path();
        ring2.addArc(new RectF(cx - 61, cy - 61, cx + 61, cy + 61), 160, -140);
        c.drawTextOnPath("AIR MAIL", ring2, 0, 14, t);
    }

    private static void edge(Canvas c, float w, float h) {
        Paint e = new Paint(Paint.ANTI_ALIAS_FLAG);
        e.setStyle(Paint.Style.STROKE);
        e.setStrokeWidth(2);
        e.setColor(0x26000000);
        c.drawRect(1, 1, w - 1, h - 1, e);
    }

    /** The back: striped border, and the seams of the side and bottom flaps. */
    private Bitmap makeEnvBack(Bitmap grain) {
        int w = Math.round(ew), h = Math.round(eh);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFF6F1E8);
        c.drawRect(0, 0, w, h, p);
        // stripes round the edge, but not on the part the flap covers (plain once it opens)
        Path border = borderRegion(w, h, 30);
        border.op(flapShape(w, flapH + 8), Path.Op.DIFFERENCE);
        stripes(c, border, w, h);
        Paint p2 = p; // side flaps are left plain so nothing outlines the opening
        p2.setShader(null);
        Path bot = new Path(); // the bottom flap over them
        bot.moveTo(0, h);
        bot.lineTo(w / 2f - 50, h * 0.5f);
        bot.quadTo(w / 2f, h * 0.45f, w / 2f + 50, h * 0.5f);
        bot.lineTo(w, h);
        bot.close();
        c.save();
        c.clipPath(bot);
        p.setColor(0xFFF8F4EC);
        c.drawRect(0, 0, w, h, p);
        stripes(c, borderRegion(w, h, 30), w, h);
        c.restore();
        Paint s = new Paint(Paint.ANTI_ALIAS_FLAG);
        s.setStyle(Paint.Style.STROKE);
        s.setStrokeWidth(3);
        s.setShadowLayer(6, 0, -3, 0x33000000);
        s.setColor(0x22000000);
        c.drawPath(bot, s);
        s.clearShadowLayer();
        c.drawRect(0, 0, w, h, grainPaint(grain));
        // the V-shaped opening of the pocket, cut out so the inside shows through
        Path v = pocketOpening(w, h);
        Paint cut = new Paint(Paint.ANTI_ALIAS_FLAG);
        cut.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
        edge(c, w, h);       // outline first, so the cut also removes it across the opening
        c.drawPath(v, cut);
        return b;
    }

    private static Path pocketOpening(float w, float h) {
        Path v = new Path();
        v.moveTo(-2, -2);
        v.lineTo(w * 0.47f, h * 0.41f);
        v.quadTo(w / 2f, h * 0.445f, w * 0.53f, h * 0.41f);
        v.lineTo(w + 2, -2);
        v.close();
        return v;
    }

    /**
     * The inside of the envelope (the other panel, seen from within): the same light paper,
     * with only a soft shadow just under the edge of the opening.
     */
    private Bitmap makeEnvInside(Bitmap grain) {
        int w = Math.round(ew), h = Math.round(eh);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFFF6F1E8); // same paper as the back, so the opening has no visible edge
        c.drawRect(0, 0, w, h, grainPaint(grain));
        return b;
    }

    private Bitmap makeFlap(Bitmap grain, boolean inside) {
        int w = Math.round(ew), h = Math.round(flapH);
        Bitmap b = Bitmap.createBitmap(w, h + 6, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Path f = flapShape(w, h);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(inside ? 0xFFEDE6DA : 0xFFF9F5EE);
        if (!inside) p.setShadowLayer(4, 0, 2, 0x30000000);
        c.drawPath(f, p);
        p.clearShadowLayer();
        if (!inside) { // stripes along the flap's slanted edges
            float tipX = w / 2f - 60, tipY = h - 24;
            float len = (float) Math.hypot(tipX, tipY), bw = 30;
            float nx = tipY / len * bw, ny = -tipX / len * bw; // inward normal of the left edge
            Path lb = new Path();
            lb.moveTo(0, 0);
            lb.lineTo(tipX + 40, tipY + 40 * tipY / tipX);
            lb.lineTo(tipX + 40 + nx, tipY + 40 * tipY / tipX + ny);
            lb.lineTo(nx, ny);
            lb.close();
            Path half = new Path();
            half.addRect(0, 0, w / 2f, h + 10, Path.Direction.CW);
            lb.op(half, Path.Op.INTERSECT);
            lb.op(f, Path.Op.INTERSECT);
            float angle = (float) Math.toDegrees(Math.atan2(tipY, tipX));
            stripes(c, lb, w, h, angle + 45 - 90);
            Path rb = new Path(lb); // the right edge is its mirror image
            Matrix mirror = new Matrix();
            mirror.setScale(-1, 1, w / 2f, 0);
            rb.transform(mirror);
            c.save();
            c.scale(-1, 1, w / 2f, 0);
            stripes(c, lb, w, h, angle + 45 - 90);
            c.restore();
        } else { // a hint of glue along the edge
            Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
            g.setStyle(Paint.Style.STROKE);
            g.setStrokeWidth(18);
            g.setColor(0x14806A3A);
            Matrix mm = new Matrix();
            mm.setScale((w - 30f) / w, (h - 18f) / h, w / 2f, 0);
            Path gp = new Path(f);
            gp.transform(mm);
            c.save();
            c.clipPath(f);
            c.drawPath(gp, g);
            c.restore();
        }
        c.save();
        c.clipPath(f);
        c.drawRect(0, 0, w, h, grainPaint(grain));
        c.restore();
        Paint e = new Paint(Paint.ANTI_ALIAS_FLAG);
        e.setStyle(Paint.Style.STROKE);
        e.setStrokeWidth(2);
        e.setColor(0x2A000000);
        c.drawPath(f, e);
        return b;
    }

    private static Path flapShape(float w, float h) {
        Path f = new Path();
        f.moveTo(0, 0);
        f.lineTo(w, 0);
        f.lineTo(w / 2f + 60, h - 24);
        f.quadTo(w / 2f, h + 4, w / 2f - 60, h - 24);
        f.close();
        return f;
    }

    // ================================================================= helpers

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
        float c1 = 1.1f, c3 = c1 + 1;
        float u = k - 1;
        return 1 + c3 * u * u * u + c1 * u * u;
    }
}
