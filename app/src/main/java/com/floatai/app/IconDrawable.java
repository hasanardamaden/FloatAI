package com.floatai.app;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

/** Crisp black line icons drawn in code (24x24 grid), good for e-ink. */
public class IconDrawable extends Drawable {

    // built-in
    public static final String SHOT = "shot", CROP = "crop", GALLERY = "gallery", NEW = "new",
            SIZE = "size", FULL = "full", MIN = "min", CLOSE = "close", SETTINGS = "settings",
            FLOAT = "float", GRIP = "grip", DOC = "doc", BACK = "back", FOLDER = "folder";
    // choosable for custom prompts
    public static final String[] CUSTOM = {"star", "bolt", "book", "question", "bulb", "pencil",
            "list", "globe", "check", "sigma"};

    private final String name;
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

    public IconDrawable(String name) {
        this.name = name == null ? "star" : name;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(Color.BLACK);
        stroke.setStrokeWidth(2.2f);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(Color.BLACK);
    }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        c.save();
        c.translate(b.left, b.top);
        c.scale(b.width() / 24f, b.height() / 24f);
        Path p = new Path();
        switch (name) {
            case SHOT:
                c.drawRoundRect(new RectF(2.5f, 7, 21.5f, 19.5f), 2.5f, 2.5f, stroke);
                p.moveTo(8, 7); p.lineTo(9.5f, 4.5f); p.lineTo(14.5f, 4.5f); p.lineTo(16, 7);
                c.drawPath(p, stroke);
                c.drawCircle(12, 13.2f, 3.6f, stroke);
                break;
            case CROP:
                p.moveTo(6, 2); p.lineTo(6, 18); p.lineTo(22, 18);
                p.moveTo(2, 6); p.lineTo(18, 6); p.lineTo(18, 22);
                c.drawPath(p, stroke);
                break;
            case GALLERY:
                c.drawRoundRect(new RectF(3, 4, 21, 20), 2, 2, stroke);
                p.moveTo(3.5f, 17); p.lineTo(9, 11.5f); p.lineTo(13.5f, 16); p.lineTo(16.5f, 13); p.lineTo(20.5f, 17);
                c.drawPath(p, stroke);
                c.drawCircle(16, 8.5f, 1.6f, fill);
                break;
            case NEW:
                c.drawRoundRect(new RectF(3, 3, 21, 21), 4, 4, stroke);
                p.moveTo(12, 7.5f); p.lineTo(12, 16.5f); p.moveTo(7.5f, 12); p.lineTo(16.5f, 12);
                c.drawPath(p, stroke);
                break;
            case SIZE:
                p.moveTo(14, 3.5f); p.lineTo(20.5f, 3.5f); p.lineTo(20.5f, 10);
                p.moveTo(20.5f, 3.5f); p.lineTo(13.5f, 10.5f);
                p.moveTo(10, 20.5f); p.lineTo(3.5f, 20.5f); p.lineTo(3.5f, 14);
                p.moveTo(3.5f, 20.5f); p.lineTo(10.5f, 13.5f);
                c.drawPath(p, stroke);
                break;
            case FULL:
                p.moveTo(3, 9); p.lineTo(3, 3); p.lineTo(9, 3);
                p.moveTo(15, 3); p.lineTo(21, 3); p.lineTo(21, 9);
                p.moveTo(21, 15); p.lineTo(21, 21); p.lineTo(15, 21);
                p.moveTo(9, 21); p.lineTo(3, 21); p.lineTo(3, 15);
                c.drawPath(p, stroke);
                break;
            case MIN:
                p.moveTo(5, 18); p.lineTo(19, 18);
                c.drawPath(p, stroke);
                break;
            case CLOSE:
                p.moveTo(6, 6); p.lineTo(18, 18); p.moveTo(18, 6); p.lineTo(6, 18);
                c.drawPath(p, stroke);
                break;
            case SETTINGS:
                c.drawCircle(12, 12, 3.2f, stroke);
                c.drawCircle(12, 12, 7, stroke);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    c.drawLine(12 + (float) Math.cos(a) * 7, 12 + (float) Math.sin(a) * 7,
                            12 + (float) Math.cos(a) * 10, 12 + (float) Math.sin(a) * 10, stroke);
                }
                break;
            case FLOAT:
                c.drawRoundRect(new RectF(2.5f, 4, 21.5f, 20), 2, 2, stroke);
                c.drawRoundRect(new RectF(11.5f, 11, 18.5f, 17), 1, 1, fill);
                break;
            case GRIP:
                p.moveTo(5, 7); p.lineTo(19, 7); p.moveTo(5, 12); p.lineTo(19, 12); p.moveTo(5, 17); p.lineTo(19, 17);
                c.drawPath(p, stroke);
                break;
            case DOC:
                p.moveTo(6, 2.5f); p.lineTo(14, 2.5f); p.lineTo(19, 7.5f); p.lineTo(19, 21.5f); p.lineTo(6, 21.5f); p.close();
                p.moveTo(14, 2.5f); p.lineTo(14, 7.5f); p.lineTo(19, 7.5f);
                p.moveTo(9, 12); p.lineTo(16, 12); p.moveTo(9, 15.5f); p.lineTo(16, 15.5f); p.moveTo(9, 19); p.lineTo(13, 19);
                c.drawPath(p, stroke);
                break;
            case FOLDER:
                p.moveTo(3, 6.5f); p.lineTo(9.5f, 6.5f); p.lineTo(11.5f, 8.5f); p.lineTo(21, 8.5f);
                p.lineTo(21, 19); p.lineTo(3, 19); p.close();
                c.drawPath(p, stroke);
                break;
            case BACK:
                p.moveTo(20, 12); p.lineTo(5, 12); p.moveTo(11, 6); p.lineTo(5, 12); p.lineTo(11, 18);
                c.drawPath(p, stroke);
                break;
            // ---- custom prompt icons ----
            case "bolt":
                p.moveTo(13.5f, 2.5f); p.lineTo(4.5f, 14); p.lineTo(11, 14); p.lineTo(10, 21.5f);
                p.lineTo(19.5f, 9.5f); p.lineTo(13, 9.5f); p.close();
                c.drawPath(p, stroke);
                break;
            case "book":
                p.moveTo(12, 6); p.cubicTo(10, 4.5f, 6, 4.5f, 3, 5.5f); p.lineTo(3, 19);
                p.cubicTo(6, 18, 10, 18, 12, 19.5f); p.cubicTo(14, 18, 18, 18, 21, 19);
                p.lineTo(21, 5.5f); p.cubicTo(18, 4.5f, 14, 4.5f, 12, 6); p.close();
                p.moveTo(12, 6); p.lineTo(12, 19.5f);
                c.drawPath(p, stroke);
                break;
            case "question":
                drawText(c, "?");
                break;
            case "bulb":
                c.drawArc(new RectF(6, 3, 18, 15), 135, 270, false, stroke);
                p.moveTo(7.8f, 13.2f); p.lineTo(9.5f, 16.5f); p.lineTo(14.5f, 16.5f); p.lineTo(16.2f, 13.2f);
                p.moveTo(10, 20); p.lineTo(14, 20);
                c.drawPath(p, stroke);
                break;
            case "pencil":
                p.moveTo(4, 20); p.lineTo(5, 15); p.lineTo(16, 4); p.lineTo(20, 8); p.lineTo(9, 19); p.close();
                p.moveTo(13.5f, 6.5f); p.lineTo(17.5f, 10.5f);
                c.drawPath(p, stroke);
                break;
            case "list":
                p.moveTo(9, 6); p.lineTo(20, 6); p.moveTo(9, 12); p.lineTo(20, 12); p.moveTo(9, 18); p.lineTo(20, 18);
                c.drawPath(p, stroke);
                c.drawCircle(4.5f, 6, 1.4f, fill);
                c.drawCircle(4.5f, 12, 1.4f, fill);
                c.drawCircle(4.5f, 18, 1.4f, fill);
                break;
            case "globe":
                c.drawCircle(12, 12, 9, stroke);
                c.drawOval(new RectF(8, 3, 16, 21), stroke);
                c.drawLine(3, 12, 21, 12, stroke);
                break;
            case "check":
                p.moveTo(4.5f, 12.5f); p.lineTo(9.5f, 17.5f); p.lineTo(19.5f, 6.5f);
                c.drawPath(p, stroke);
                break;
            case "sigma":
                p.moveTo(18, 4.5f); p.lineTo(6, 4.5f); p.lineTo(12.5f, 12); p.lineTo(6, 19.5f); p.lineTo(18, 19.5f);
                c.drawPath(p, stroke);
                break;
            case "star":
            default:
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2 + Math.PI / 5 * i;
                    float r = (i % 2 == 0) ? 9.5f : 4f;
                    float x = 12 + (float) Math.cos(a) * r, y = 12.8f + (float) Math.sin(a) * r;
                    if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
                }
                p.close();
                c.drawPath(p, stroke);
                break;
        }
        c.restore();
    }

    private void drawText(Canvas c, String t) {
        Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(Color.BLACK);
        tp.setTextSize(19);
        tp.setTypeface(Typeface.DEFAULT_BOLD);
        tp.setTextAlign(Paint.Align.CENTER);
        c.drawText(t, 12, 19, tp);
    }

    @Override public void setAlpha(int a) { stroke.setAlpha(a); fill.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter cf) { stroke.setColorFilter(cf); fill.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
