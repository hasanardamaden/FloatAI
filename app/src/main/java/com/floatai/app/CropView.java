package com.floatai.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Shows the screenshot; drag to draw a box, drag inside it to move, drag a corner to resize. */
public class CropView extends View {

    private final Bitmap bmp;
    private final RectF imgRect = new RectF();   // where the bitmap is drawn
    private final RectF sel = new RectF();        // selection, view coords
    private boolean hasSel = false;

    private final Paint dim = new Paint();
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint inner = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handle = new Paint();
    private final Paint hint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintBg = new Paint();
    private final float d;

    private static final int NONE = 0, NEW = 1, MOVE = 2, TL = 3, TR = 4, BL = 5, BR = 6;
    private int mode = NONE;
    private float lastX, lastY, startX, startY;

    public CropView(Context c, Bitmap bmp) {
        super(c);
        this.bmp = bmp;
        d = c.getResources().getDisplayMetrics().density;
        dim.setColor(Color.argb(120, 0, 0, 0));
        border.setStyle(Paint.Style.STROKE);
        border.setColor(Color.BLACK);
        border.setStrokeWidth(4 * d);
        inner.setStyle(Paint.Style.STROKE);
        inner.setColor(Color.WHITE);
        inner.setStrokeWidth(1.5f * d);
        handle.setColor(Color.BLACK);
        hint.setColor(Color.BLACK);
        hint.setTextSize(20 * d);
        hint.setTextAlign(Paint.Align.CENTER);
        hint.setFakeBoldText(true);
        hintBg.setColor(Color.WHITE);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float s = Math.min((float) w / bmp.getWidth(), (float) h / bmp.getHeight());
        float bw = bmp.getWidth() * s, bh = bmp.getHeight() * s;
        imgRect.set((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(Color.WHITE);
        c.drawBitmap(bmp, null, imgRect, null);
        if (!hasSel) {
            String t = "Drag over the part you want to send";
            float y = getHeight() * 0.12f;
            float tw = hint.measureText(t);
            c.drawRect(getWidth() / 2f - tw / 2 - 16 * d, y - 30 * d, getWidth() / 2f + tw / 2 + 16 * d, y + 14 * d, hintBg);
            c.drawRect(getWidth() / 2f - tw / 2 - 16 * d, y - 30 * d, getWidth() / 2f + tw / 2 + 16 * d, y + 14 * d, border);
            c.drawText(t, getWidth() / 2f, y, hint);
            return;
        }
        // dim outside the selection
        c.drawRect(0, 0, getWidth(), sel.top, dim);
        c.drawRect(0, sel.bottom, getWidth(), getHeight(), dim);
        c.drawRect(0, sel.top, sel.left, sel.bottom, dim);
        c.drawRect(sel.right, sel.top, getWidth(), sel.bottom, dim);
        c.drawRect(sel, border);
        c.drawRect(sel, inner);
        float h = 9 * d;
        c.drawRect(sel.left - h, sel.top - h, sel.left + h, sel.top + h, handle);
        c.drawRect(sel.right - h, sel.top - h, sel.right + h, sel.top + h, handle);
        c.drawRect(sel.left - h, sel.bottom - h, sel.left + h, sel.bottom + h, handle);
        c.drawRect(sel.right - h, sel.bottom - h, sel.right + h, sel.bottom + h, handle);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = clampX(e.getX()), y = clampY(e.getY());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                startX = x; startY = y; lastX = x; lastY = y;
                mode = hasSel ? hitTest(x, y) : NEW;
                if (mode == NONE) mode = NEW;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = x - lastX, dy = y - lastY;
                lastX = x; lastY = y;
                switch (mode) {
                    case NEW:
                        if (Math.abs(x - startX) > 8 * d || Math.abs(y - startY) > 8 * d) {
                            sel.set(Math.min(startX, x), Math.min(startY, y), Math.max(startX, x), Math.max(startY, y));
                            hasSel = true;
                        }
                        break;
                    case MOVE:
                        dx = Math.max(imgRect.left - sel.left, Math.min(imgRect.right - sel.right, dx));
                        dy = Math.max(imgRect.top - sel.top, Math.min(imgRect.bottom - sel.bottom, dy));
                        sel.offset(dx, dy);
                        break;
                    case TL: sel.left = Math.min(x, sel.right - 30 * d); sel.top = Math.min(y, sel.bottom - 30 * d); break;
                    case TR: sel.right = Math.max(x, sel.left + 30 * d); sel.top = Math.min(y, sel.bottom - 30 * d); break;
                    case BL: sel.left = Math.min(x, sel.right - 30 * d); sel.bottom = Math.max(y, sel.top + 30 * d); break;
                    case BR: sel.right = Math.max(x, sel.left + 30 * d); sel.bottom = Math.max(y, sel.top + 30 * d); break;
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mode = NONE;
                invalidate();
                return true;
        }
        return false;
    }

    private int hitTest(float x, float y) {
        float r = 32 * d;
        if (near(x, y, sel.left, sel.top, r)) return TL;
        if (near(x, y, sel.right, sel.top, r)) return TR;
        if (near(x, y, sel.left, sel.bottom, r)) return BL;
        if (near(x, y, sel.right, sel.bottom, r)) return BR;
        if (sel.contains(x, y)) return MOVE;
        return NEW;
    }

    private static boolean near(float x, float y, float px, float py, float r) {
        return Math.abs(x - px) < r && Math.abs(y - py) < r;
    }

    private float clampX(float x) { return Math.max(imgRect.left, Math.min(imgRect.right, x)); }
    private float clampY(float y) { return Math.max(imgRect.top, Math.min(imgRect.bottom, y)); }

    /** The chosen part of the screenshot, or null if nothing is selected. */
    public Bitmap cropped() {
        if (!hasSel || imgRect.width() <= 0) return null;
        float s = bmp.getWidth() / imgRect.width();
        Rect r = new Rect(
                Math.max(0, Math.round((sel.left - imgRect.left) * s)),
                Math.max(0, Math.round((sel.top - imgRect.top) * s)),
                Math.min(bmp.getWidth(), Math.round((sel.right - imgRect.left) * s)),
                Math.min(bmp.getHeight(), Math.round((sel.bottom - imgRect.top) * s)));
        if (r.width() < 4 || r.height() < 4) return null;
        return Bitmap.createBitmap(bmp, r.left, r.top, r.width(), r.height());
    }
}
