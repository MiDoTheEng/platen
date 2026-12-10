package com.platen.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.view.Surface;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

/** Turns an {@link EnvelopeAnim} into an animated GIF or an MP4 video. No libraries. */
final class AnimWriter {

    private AnimWriter() {
    }

    // ================================================================== MP4

    /**
     * Encodes the animation as H.264 MP4 in full HD (1080x1920), falling back to 720x1280 on
     * encoders that refuse it. Each frame is drawn into a bitmap, uploaded through OpenGL to the
     * encoder's surface and stamped with its exact time, so playback is smooth however long a
     * frame took to draw.
     */
    static void writeVideo(EnvelopeAnim anim, File out) throws IOException {
        int[][] sizes = {{1080, 1920, 16_000_000}, {720, 1280, 9_000_000}};
        Exception last = null;
        for (int[] sz : sizes) {
            try {
                encode(anim, out, sz[0], sz[1], sz[2]);
                return;
            } catch (Exception e) {
                last = e;
                //noinspection ResultOfMethodCallIgnored
                out.delete();
            }
        }
        throw new IOException(last);
    }

    private static void encode(EnvelopeAnim anim, File out, int w, int h, int bitrate) throws IOException {
        MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

        MediaCodec enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        MediaMuxer mux = null;
        Surface in = null;
        GlFrame gl = null;
        Bitmap frame = null;
        try {
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            in = enc.createInputSurface();
            enc.start();
            gl = new GlFrame(in, w, h);
            mux = new MediaMuxer(out.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            Drain d = new Drain(enc, mux);

            frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(frame);
            c.scale(w / (float) EnvelopeAnim.W, h / (float) EnvelopeAnim.H);
            int fps = 30;
            int frames = (int) Math.ceil(anim.duration * fps) + 1;
            for (int i = 0; i < frames; i++) {
                anim.draw(c, Math.min(anim.duration, i / (float) fps));
                gl.draw(frame, i == 0);
                gl.present(i * 1_000_000_000L / fps);
                d.drain(false);
            }
            enc.signalEndOfInputStream();
            d.drain(true);
            if (!d.started) throw new IOException("encoder produced nothing");
        } finally {
            if (gl != null) gl.release();
            try {
                enc.stop();
            } catch (Exception ignored) {
            }
            enc.release();
            if (in != null) in.release();
            if (mux != null) {
                try {
                    mux.stop();
                } catch (Exception ignored) {
                }
                mux.release();
            }
            if (frame != null) frame.recycle();
        }
    }

    /** A minimal EGL/GLES2 bridge: shows a bitmap on the encoder surface with a timestamp. */
    private static final class GlFrame {
        private final EGLDisplay dpy;
        private final EGLContext ctx;
        private final EGLSurface surf;
        private final int prog, tex, aPos, aTex, w, h;
        private final FloatBuffer quad;

        GlFrame(Surface s, int w, int h) {
            this.w = w;
            this.h = h;
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) throw new RuntimeException("egl init");
            int[] attr = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142 /* EGL_RECORDABLE_ANDROID */, 1, EGL14.EGL_NONE};
            EGLConfig[] cfg = new EGLConfig[1];
            int[] num = new int[1];
            if (!EGL14.eglChooseConfig(dpy, attr, 0, cfg, 0, 1, num, 0) || num[0] == 0)
                throw new RuntimeException("egl config");
            ctx = EGL14.eglCreateContext(dpy, cfg[0], EGL14.EGL_NO_CONTEXT,
                    new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surf = EGL14.eglCreateWindowSurface(dpy, cfg[0], s, new int[]{EGL14.EGL_NONE}, 0);
            if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) throw new RuntimeException("egl current");

            String vs = "attribute vec4 aPos; attribute vec2 aTex; varying vec2 vTex;"
                    + "void main(){ gl_Position = aPos; vTex = aTex; }";
            String fs = "precision mediump float; varying vec2 vTex; uniform sampler2D uTex;"
                    + "void main(){ gl_FragColor = texture2D(uTex, vTex); }";
            prog = GLES20.glCreateProgram();
            GLES20.glAttachShader(prog, shader(GLES20.GL_VERTEX_SHADER, vs));
            GLES20.glAttachShader(prog, shader(GLES20.GL_FRAGMENT_SHADER, fs));
            GLES20.glLinkProgram(prog);
            aPos = GLES20.glGetAttribLocation(prog, "aPos");
            aTex = GLES20.glGetAttribLocation(prog, "aTex");
            int[] t = new int[1];
            GLES20.glGenTextures(1, t, 0);
            tex = t[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            float[] v = {-1, -1, 0, 1, 1, -1, 1, 1, -1, 1, 0, 0, 1, 1, 1, 0};
            quad = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
            quad.put(v).position(0);
        }

        private static int shader(int type, String code) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, code);
            GLES20.glCompileShader(s);
            return s;
        }

        void draw(Bitmap b, boolean first) {
            GLES20.glViewport(0, 0, w, h);
            GLES20.glUseProgram(prog);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex);
            if (first) GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0);
            else GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, b);
            quad.position(0);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad);
            GLES20.glEnableVertexAttribArray(aPos);
            quad.position(2);
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad);
            GLES20.glEnableVertexAttribArray(aTex);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }

        void present(long nanos) {
            EGLExt.eglPresentationTimeANDROID(dpy, surf, nanos);
            EGL14.eglSwapBuffers(dpy, surf);
        }

        void release() {
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(dpy, surf);
            EGL14.eglDestroyContext(dpy, ctx);
            EGL14.eglReleaseThread();
            EGL14.eglTerminate(dpy);
        }
    }

    private static final class Drain {
        final MediaCodec enc;
        final MediaMuxer mux;
        final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int track = -1;
        boolean started;

        Drain(MediaCodec enc, MediaMuxer mux) {
            this.enc = enc;
            this.mux = mux;
        }

        void drain(boolean end) {
            int idle = 0;
            while (true) {
                int idx = enc.dequeueOutputBuffer(info, end ? 10_000 : 0);
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!end || ++idle > 300) return;
                } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!started) {
                        track = mux.addTrack(enc.getOutputFormat());
                        mux.start();
                        started = true;
                    }
                } else if (idx >= 0) {
                    ByteBuffer b = enc.getOutputBuffer(idx);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0;
                    if (b != null && info.size > 0 && started) {
                        b.position(info.offset);
                        b.limit(info.offset + info.size);
                        mux.writeSampleData(track, b, info);
                    }
                    enc.releaseOutputBuffer(idx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
                }
            }
        }
    }

    // ================================================================== GIF

    private static final int GW = 432, GH = 768;
    private static final int[] BAYER = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};

    /** Writes a looping GIF (432x768, ~14 fps), holding the opened letter at the end. */
    static void writeGif(EnvelopeAnim anim, File out) throws IOException {
        Bitmap frame = Bitmap.createBitmap(GW, GH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(frame);
        c.scale(GW / (float) EnvelopeAnim.W, GH / (float) EnvelopeAnim.H);
        int[] px = new int[GW * GH];

        // one shared palette, built from a few telling moments of the animation
        int[] hist = new int[32768];
        for (float t : new float[]{1.1f, 2.9f, 4.0f, anim.holdStart(), anim.duration}) {
            anim.draw(c, Math.min(anim.duration, t));
            frame.getPixels(px, 0, GW, 0, 0, GW, GH);
            for (int v : px) hist[((v >> 9) & 0x7C00) | ((v >> 6) & 0x03E0) | ((v >> 3) & 0x001F)]++;
        }
        int[] pal = medianCut(hist, 256);
        byte[] lut = buildLut(pal);

        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
            writeHeader(os, pal);
            byte[] idx = new byte[GW * GH];
            float step = 0.07f;
            float hold = anim.holdStart();
            for (float t = 0; t < hold; t += step) { // includes the slow pan down a long page
                anim.draw(c, t);
                index(frame, px, idx, lut);
                writeFrame(os, idx, 7);
            }
            anim.draw(c, anim.duration);
            index(frame, px, idx, lut);
            writeFrame(os, idx, 260); // hold the open letter before looping
            os.write(0x3B);
        } finally {
            frame.recycle();
        }
    }

    private static void index(Bitmap frame, int[] px, byte[] idx, byte[] lut) {
        frame.getPixels(px, 0, GW, 0, 0, GW, GH);
        for (int y = 0, i = 0; y < GH; y++) {
            for (int x = 0; x < GW; x++, i++) {
                int v = px[i];
                int off = (BAYER[((y & 3) << 2) | (x & 3)] >> 1) - 4; // -4..3, softens banding
                int r = clamp8(((v >> 16) & 255) + off);
                int g = clamp8(((v >> 8) & 255) + off);
                int b = clamp8((v & 255) + off);
                idx[i] = lut[((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3)];
            }
        }
    }

    private static int clamp8(int v) {
        return v < 0 ? 0 : v > 255 ? 255 : v;
    }

    /** Median-cut palette from a 15-bit colour histogram; returns 0xRRGGBB entries. */
    private static int[] medianCut(int[] hist, int max) {
        int count = 0;
        for (int h : hist) if (h > 0) count++;
        int[] colors = new int[Math.max(1, count)];
        int ci = 0;
        for (int c = 0; c < hist.length; c++) if (hist[c] > 0) colors[ci++] = c;
        if (count == 0) colors[0] = 0;

        int[] bs = new int[max], be = new int[max];
        int boxes = 1;
        bs[0] = 0;
        be[0] = colors.length;
        while (boxes < max) {
            int best = -1, bestRange = 0, bestCh = 0;
            for (int b = 0; b < boxes; b++) {
                if (be[b] - bs[b] < 2) continue;
                for (int ch = 0; ch < 3; ch++) {
                    int lo = 31, hi = 0;
                    for (int i = bs[b]; i < be[b]; i++) {
                        int v = (colors[i] >> (10 - ch * 5)) & 31;
                        if (v < lo) lo = v;
                        if (v > hi) hi = v;
                    }
                    if (hi - lo > bestRange) {
                        bestRange = hi - lo;
                        best = b;
                        bestCh = ch;
                    }
                }
            }
            if (best < 0) break;
            final int shift = 10 - bestCh * 5;
            int s = bs[best], e = be[best];
            long[] keys = new long[e - s];
            for (int i = s; i < e; i++) keys[i - s] = ((long) ((colors[i] >> shift) & 31) << 16) | colors[i];
            Arrays.sort(keys);
            long total = 0;
            for (int i = s; i < e; i++) colors[i] = (int) (keys[i - s] & 0xFFFF);
            for (int i = s; i < e; i++) total += hist[colors[i]];
            long acc = 0;
            int cut = s + 1;
            for (int i = s; i < e - 1; i++) {
                acc += hist[colors[i]];
                if (acc * 2 >= total) {
                    cut = i + 1;
                    break;
                }
                cut = i + 2;
            }
            if (cut >= e) cut = e - 1;
            bs[boxes] = cut;
            be[boxes] = e;
            be[best] = cut;
            boxes++;
        }
        int[] pal = new int[max];
        for (int b = 0; b < boxes; b++) {
            long r = 0, g = 0, bl = 0, w = 0;
            for (int i = bs[b]; i < be[b]; i++) {
                int c = colors[i];
                long h = Math.max(1, hist[c]);
                r += ((c >> 10) & 31) * h;
                g += ((c >> 5) & 31) * h;
                bl += (c & 31) * h;
                w += h;
            }
            int rr = (int) (r * 255 / (31 * w)), gg = (int) (g * 255 / (31 * w)), bb = (int) (bl * 255 / (31 * w));
            pal[b] = (rr << 16) | (gg << 8) | bb;
        }
        for (int b = boxes; b < max; b++) pal[b] = pal[0];
        return pal;
    }

    private static byte[] buildLut(int[] pal) {
        byte[] lut = new byte[32768];
        for (int c = 0; c < 32768; c++) {
            int r = ((c >> 10) & 31) * 255 / 31, g = ((c >> 5) & 31) * 255 / 31, b = (c & 31) * 255 / 31;
            int best = 0, bd = Integer.MAX_VALUE;
            for (int i = 0; i < pal.length; i++) {
                int dr = r - ((pal[i] >> 16) & 255), dg = g - ((pal[i] >> 8) & 255), db = b - (pal[i] & 255);
                int d = dr * dr * 3 + dg * dg * 4 + db * db * 2;
                if (d < bd) {
                    bd = d;
                    best = i;
                }
            }
            lut[c] = (byte) best;
        }
        return lut;
    }

    private static void writeHeader(OutputStream os, int[] pal) throws IOException {
        os.write(new byte[]{'G', 'I', 'F', '8', '9', 'a'});
        short16(os, GW);
        short16(os, GH);
        os.write(0xF7); // global colour table, 256 entries
        os.write(0);
        os.write(0);
        for (int c : pal) {
            os.write((c >> 16) & 255);
            os.write((c >> 8) & 255);
            os.write(c & 255);
        }
        // loop forever
        os.write(new byte[]{0x21, (byte) 0xFF, 0x0B, 'N', 'E', 'T', 'S', 'C', 'A', 'P', 'E', '2', '.', '0', 0x03, 0x01, 0x00, 0x00, 0x00});
    }

    private static void writeFrame(OutputStream os, byte[] idx, int delayCs) throws IOException {
        os.write(new byte[]{0x21, (byte) 0xF9, 0x04, 0x04});
        short16(os, delayCs);
        os.write(0);
        os.write(0);
        os.write(0x2C);
        short16(os, 0);
        short16(os, 0);
        short16(os, GW);
        short16(os, GH);
        os.write(0);
        lzw(os, idx);
    }

    private static void short16(OutputStream os, int v) throws IOException {
        os.write(v & 255);
        os.write((v >> 8) & 255);
    }

    // GIF LZW, 8-bit codes, variable code size up to 12 bits
    private static final int[] TAB = new int[1 << 20];
    private static final int[] GEN = new int[1 << 20];
    private static int gen = 1;

    private static synchronized void lzw(OutputStream os, byte[] data) throws IOException {
        os.write(8);
        Bits bits = new Bits(os);
        final int clear = 256, eoi = 257;
        int next = 258, size = 9;
        gen++;
        bits.put(clear, size);
        int prefix = data[0] & 255;
        for (int i = 1; i < data.length; i++) {
            int k = data[i] & 255;
            int key = (prefix << 8) | k;
            if (GEN[key] == gen) {
                prefix = TAB[key];
                continue;
            }
            bits.put(prefix, size);
            if (next < 4096) {
                TAB[key] = next;
                GEN[key] = gen;
                next++;
                if (next > (1 << size) && size < 12) size++;
            } else {
                bits.put(clear, size);
                gen++;
                next = 258;
                size = 9;
            }
            prefix = k;
        }
        bits.put(prefix, size);
        bits.put(eoi, size);
        bits.flush();
        os.write(0);
    }

    private static final class Bits {
        final OutputStream os;
        final byte[] block = new byte[255];
        int len, acc, n;

        Bits(OutputStream os) {
            this.os = os;
        }

        void put(int code, int size) throws IOException {
            acc |= code << n;
            n += size;
            while (n >= 8) {
                byteOut(acc & 255);
                acc >>>= 8;
                n -= 8;
            }
        }

        void byteOut(int b) throws IOException {
            block[len++] = (byte) b;
            if (len == 255) {
                os.write(255);
                os.write(block, 0, 255);
                len = 0;
            }
        }

        void flush() throws IOException {
            if (n > 0) byteOut(acc & 255);
            acc = 0;
            n = 0;
            if (len > 0) {
                os.write(len);
                os.write(block, 0, len);
                len = 0;
            }
        }
    }
}
