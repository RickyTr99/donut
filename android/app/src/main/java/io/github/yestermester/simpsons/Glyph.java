package io.github.yestermester.simpsons;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** The app's icons, drawn on a 24-unit grid so they stay sharp at every size. */
final class Glyph extends View {
    private final String name;
    int color;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF box = new RectF();
    boolean on;

    Glyph(Context context, String name, int color) {
        super(context);
        this.name = name;
        this.color = color;
    }

    @Override protected void onDraw(Canvas c) {
        float size = Math.min(getWidth(), getHeight()) * (getBackground() == null ? 0.6f : 0.62f);
        size = Math.min(size, 22 * getResources().getDisplayMetrics().density);
        c.translate((getWidth() - size) / 2f, (getHeight() - size) / 2f);
        c.scale(size / 24f, size / 24f);
        paint.setColor(on ? Panel.INK : color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.2f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        path.reset();
        switch (name) {
            case "play":
                path.moveTo(7, 4); path.lineTo(20, 12); path.lineTo(7, 20); path.close();
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                break;
            case "sun":
                path.addCircle(12, 12, 4.2f, Path.Direction.CW);
                for (int i = 0; i < 8; i++) {
                    double angle = Math.PI * i / 4;
                    float cos = (float) Math.cos(angle), sin = (float) Math.sin(angle);
                    path.moveTo(12 + 8 * cos, 12 + 8 * sin);
                    path.lineTo(12 + 10.5f * cos, 12 + 10.5f * sin);
                }
                break;
            case "volume":
                path.moveTo(3, 9.5f); path.lineTo(7, 9.5f); path.lineTo(12, 5); path.lineTo(12, 19);
                path.lineTo(7, 14.5f); path.lineTo(3, 14.5f); path.close();
                if (on) {  // muted
                    path.moveTo(16, 9.5f); path.lineTo(21, 14.5f); path.moveTo(21, 9.5f); path.lineTo(16, 14.5f);
                } else {
                    box.set(11, 8, 18, 16);
                    path.arcTo(box, -50, 100, true);
                    box.set(9, 4.5f, 22, 19.5f);
                    path.arcTo(box, -50, 100, true);
                }
                break;
            case "back": path.moveTo(15, 5); path.lineTo(8, 12); path.lineTo(15, 19); break;
            case "next": path.moveTo(9, 5); path.lineTo(16, 12); path.lineTo(9, 19); break;
            case "home":
                path.moveTo(3, 11.5f); path.lineTo(12, 4); path.lineTo(21, 11.5f);
                path.moveTo(6, 10); path.lineTo(6, 20); path.lineTo(18, 20); path.lineTo(18, 10);
                break;
            case "screen":
                box.set(3, 5, 21, 17);
                path.addRoundRect(box, 1.5f, 1.5f, Path.Direction.CW);
                path.moveTo(8, 21); path.lineTo(16, 21);
                break;
            case "pad":
                path.moveTo(7, 7); path.lineTo(17, 7); path.lineTo(20, 9); path.lineTo(22, 17); path.lineTo(19.5f, 19);
                path.lineTo(16, 15); path.lineTo(8, 15); path.lineTo(4.5f, 19); path.lineTo(2, 17); path.lineTo(4, 9);
                path.close();
                path.moveTo(8.5f, 9.5f); path.lineTo(8.5f, 12.5f); path.moveTo(7, 11); path.lineTo(10, 11);
                path.moveTo(15.5f, 11); path.lineTo(15.6f, 11);
                break;
            case "layout":
                box.set(3, 4, 21, 20);
                path.addRoundRect(box, 3, 3, Path.Direction.CW);
                path.addCircle(8.5f, 14, 2, Path.Direction.CW);
                path.moveTo(14, 14); path.lineTo(17, 14); path.moveTo(14, 10); path.lineTo(17, 10);
                break;
            case "disc":
                path.addCircle(12, 12, 9.5f, Path.Direction.CW);
                path.addCircle(12, 12, 2.4f, Path.Direction.CW);
                break;
            case "mods":
                path.moveTo(12, 3); path.lineTo(20.5f, 7.5f); path.lineTo(20.5f, 16.5f); path.lineTo(12, 21);
                path.lineTo(3.5f, 16.5f); path.lineTo(3.5f, 7.5f); path.close();
                path.moveTo(3.5f, 7.5f); path.lineTo(12, 12); path.lineTo(20.5f, 7.5f);
                path.moveTo(12, 12); path.lineTo(12, 21);
                break;
            case "info":
                path.addCircle(12, 12, 9.5f, Path.Direction.CW);
                path.moveTo(12, 11); path.lineTo(12, 16.5f); path.moveTo(12, 7.4f); path.lineTo(12.1f, 7.4f);
                break;
            default:  // power
                box.set(4, 5, 20, 21);
                path.arcTo(box, -50, 280, true);
                path.moveTo(12, 3); path.lineTo(12, 11);
        }
        c.drawPath(path, paint);
    }
}
