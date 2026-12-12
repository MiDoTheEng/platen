package com.platen.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/**
 * A preview of the A4 letter with a picture on it: drag the picture to move it, pinch to make it
 * bigger or smaller. {@link #position()} gives where it sits as fractions of the sheet.
 */
@SuppressLint("ViewConstructor")
public class LetterLayoutView extends View {

    private final Bitmap sheet, photo;
    private final float dp;
    // left, top, width — fractions of the sheet
    private float px, py, pw;
    private final RectF sheetRect = new RectF();
    private final Paint bmp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ScaleGestureDetector pinch;
    private float lastX, lastY;
    private boolean dragging;

    public LetterLayoutView(Context c, Bitmap sheet, Bitmap photo, float[] start) {
        super(c);
        this.sheet = sheet;
        this.photo = photo;
        dp = getResources().getDisplayMetrics().density;
        if (start != null) {
            px = start[0];
            py = start[1];
            pw = start[2];
        } else { // centred across, in the lower half, half the page wide
            pw = 0.5f;
            px = (1 - pw) / 2f;
            py = 0.5f;
        }
        clampInside();
        hint.setColor(0xFFD8CFD3);
        hint.setTextAlign(Paint.Align.CENTER);
        hint.setTextSize(13 * dp);
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float cx = px + pw / 2f, cy = py + photoH() / 2f;
                pw = Math.max(0.12f, Math.min(0.92f, pw * d.getScaleFactor()));
                px = cx - pw / 2f;
                py = cy - photoH() / 2f;
                clampInside();
                invalidate();
                return true;
            }
        });
    }

    /** {left, top, width} as fractions of the sheet. */
    float[] position() {
        return new float[]{px, py, pw};
    }

    /** The picture's height as a fraction of the sheet's height. */
    private float photoH() {
        float sheetAspect = sheet.getHeight() / (float) sheet.getWidth();
        return pw * (photo.getHeight() / (float) photo.getWidth()) / sheetAspect;
    }

    private void clampInside() {
        float ph = photoH();
        if (ph > 0.95f) { // a very tall picture: narrow it until it fits
            pw *= 0.95f / ph;
            ph = photoH();
        }
        px = Math.max(0.02f, Math.min(0.98f - pw, px));
        py = Math.max(0.02f, Math.min(0.98f - ph, py));
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = Math.round(w * 1.25f);
        int maxH = MeasureSpec.getSize(hSpec);
        if (MeasureSpec.getMode(hSpec) != MeasureSpec.UNSPECIFIED && maxH > 0) h = Math.min(h, maxH);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(0xFF2A2023);
        float hintH = 28 * dp;
        float availW = getWidth() - 24 * dp, availH = getHeight() - hintH - 16 * dp;
        float s = Math.min(availW / sheet.getWidth(), availH / sheet.getHeight());
        float w = sheet.getWidth() * s, h = sheet.getHeight() * s;
        float left = (getWidth() - w) / 2f, top = 8 * dp;
        sheetRect.set(left, top, left + w, top + h);
        c.drawBitmap(sheet, null, sheetRect, bmp);
        c.save();
        c.translate(left, top);
        EnvelopeAnim.drawPhoto(c, photo, new float[]{px, py, pw}, w, h);
        c.restore();
        c.drawText("Drag to move · pinch to resize", getWidth() / 2f, sheetRect.bottom + 20 * dp, hint);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        pinch.onTouchEvent(e);
        if (pinch.isInProgress()) {
            dragging = false;
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX();
                lastY = e.getY();
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging && e.getPointerCount() == 1 && sheetRect.width() > 0) {
                    px += (e.getX() - lastX) / sheetRect.width();
                    py += (e.getY() - lastY) / sheetRect.height();
                    lastX = e.getX();
                    lastY = e.getY();
                    clampInside();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                dragging = false;
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
        }
        return true;
    }
}
