package io.github.yestermester.simpsons;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;

/** The shapes of the game's menus: rounded plates with a cartoon outline, on the blue screen of the purple TV set. */
final class Panel extends Drawable {
    static final int TEXT = 0xffffffff, QUIET = 0xffbfd2ff, YELLOW = 0xffffe11a, INK = 0xff12103a, LEAVE = 0xffffa08f;
    static final int WALL = 0xff915996, BEZEL = 0xff632d63, KNOB = 0xff2b77b5, SCREEN = 0xff3f60cb, GLOW = 0xff8fc0f5;

    static Panel window(float dp) { return new Panel(dp, 18, 0xf84a70dc, 0xf83350b8, GLOW, 2, false); }
    static Panel row(float dp) { return new Panel(dp, 11, 0x70182a86, 0x70182a86, 0, 0, false); }
    static Panel lit(float dp) { return new Panel(dp, 11, YELLOW, 0xffffc814, INK, 2, false); }
    static Panel card(float dp) { return new Panel(dp, 13, 0xd8294196, 0xd81e3080, INK, 2, false); }
    static Panel knob(float dp) { return new Panel(dp, 100, 0xff3a8cca, KNOB, INK, 2, false); }
    static Panel litKnob(float dp) { return new Panel(dp, 100, YELLOW, 0xffffc814, INK, 2, false); }
    static Panel tab(float dp) { return new Panel(dp, 14, BEZEL, BEZEL, INK, 1.5f, false); }

    /** Nothing but the ring of the cursor, for a picture. */
    static Panel hollow(float dp, float radius) { return new Panel(dp, radius, 0, 0, 0, 0, false); }

    /** A plate and the same plate under the cursor or the finger. {@code shown}: also drawn while nothing happens. */
    static StateListDrawable states(Panel plate, boolean shown) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_focused}, plate.focused());
        states.addState(new int[] {android.R.attr.state_pressed}, plate.focused());
        if (shown) states.addState(new int[0], plate);
        return states;
    }

    private final float dp, radius, edgeWidth;
    private final int top, bottom, edge;
    private final boolean focused;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private int alpha = 255;

    private Panel(float dp, float radius, int top, int bottom, int edge, float edgeWidth, boolean focused) {
        this.dp = dp;
        this.radius = radius * dp;
        this.top = top;
        this.bottom = bottom;
        this.edge = edge;
        this.edgeWidth = edgeWidth * dp;
        this.focused = focused;
        stroke.setStyle(Paint.Style.STROKE);
    }

    /** The same plate under the cursor: a white ring that no other state has. */
    Panel focused() { return top == 0 ? new Panel(dp, radius / dp, 0, 0, TEXT, 3, true)
            : new Panel(dp, radius / dp, top | 0xe0000000, bottom | 0xe0000000, TEXT, 3, true); }

    @Override protected void onBoundsChange(Rect b) {
        fill.setShader(new LinearGradient(0, b.top, 0, b.bottom, top, bottom, Shader.TileMode.CLAMP));
    }

    private void outline(Canvas c, float in, Paint paint) {
        Rect b = getBounds();
        box.set(b.left + in, b.top + in, b.right - in, b.bottom - in);
        float corner = Math.max(0, Math.min(radius, Math.min(b.width(), b.height()) / 2f) - in);
        c.drawRoundRect(box, corner, corner, paint);
    }

    @Override public void draw(Canvas c) {
        if (alpha == 0) return;
        fill.setAlpha(alpha);
        if (top != 0) outline(c, 0, fill);
        if (focused) {  // a dark line inside the ring, or it would melt into the lighter plates
            stroke.setColor(INK);
            stroke.setAlpha(alpha);
            stroke.setStrokeWidth(1.5f * dp);
            outline(c, edgeWidth + 0.75f * dp, stroke);
        }
        if (edgeWidth == 0) return;
        stroke.setColor(edge);
        stroke.setAlpha((edge >>> 24) * alpha / 255);
        stroke.setStrokeWidth(edgeWidth);
        outline(c, edgeWidth / 2, stroke);
    }

    @Override public void setAlpha(int value) {
        alpha = value;
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) { fill.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    /** The TV set around the page. The screen is drawn apart, below the page, and its glass above it. */
    static final class Television extends Drawable {
        static final int MARGIN = 7, BORDER = 13, CORNER = 34;
        private final float dp;
        private final int rail;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        Television(float dp, int rail) {
            this.dp = dp;
            this.rail = rail;
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float line = 2 * dp, margin = MARGIN * dp, border = BORDER * dp;
            c.drawColor(WALL);
            box.set(b.left + rail, b.top + margin, b.right - margin, b.bottom - margin);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(BEZEL);
            c.drawRoundRect(box, 5 * dp, 5 * dp, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(line);
            paint.setColor(INK);
            c.drawRoundRect(box, 5 * dp, 5 * dp, paint);
            float in = border + CORNER * 0.3f * dp;  // the corner seams run into the rounded screen
            c.drawLine(box.left, box.top, box.left + in, box.top + in, paint);
            c.drawLine(box.right, box.top, box.right - in, box.top + in, paint);
            c.drawLine(box.left, box.bottom, box.left + in, box.bottom - in, paint);
            c.drawLine(box.right, box.bottom, box.right - in, box.bottom - in, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** The blue picture of the menus, or the glass over another picture: glowing edges and scan lines. */
    static final class Screen extends Drawable {
        private final float dp;
        private final boolean glass;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        private final float corner;

        Screen(float dp, boolean glass) { this(dp, glass, Television.CORNER); }
        Screen(float dp, boolean glass, float corner) {
            this.dp = dp;
            this.corner = corner * dp;
            this.glass = glass;
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            box.set(b);
            if (!glass) {
                c.save();
                c.translate(b.exactCenterX(), b.exactCenterY());
                c.scale(b.width() / 2f, b.height() / 2f);
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(new RadialGradient(0, 0, 1.3f, new int[] {SCREEN, SCREEN, 0xff4b83e3, GLOW},
                        new float[] {0, 0.5f, 0.74f, 1}, Shader.TileMode.CLAMP));
                c.drawRect(-1, -1, 1, 1, paint);
                paint.setShader(null);
                c.restore();
                return;
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0x12000030);
            paint.setStrokeWidth(1.4f * dp);
            for (float y = b.top + 2 * dp; y < b.bottom; y += 4 * dp) c.drawLine(b.left, y, b.right, y, paint);
            for (int i = 0; i < 5; i++) {  // the glow fades inwards
                paint.setColor(GLOW & 0xffffff | (0x58 - i * 0x11) << 24);
                paint.setStrokeWidth(2 * dp);
                float in = (1 + 2 * i) * dp;
                box.set(b.left + in, b.top + in, b.right - in, b.bottom - in);
                c.drawRoundRect(box, corner - in, corner - in, paint);
            }
            paint.setColor(INK);
            paint.setStrokeWidth(3 * dp);
            box.set(b);
            c.drawRoundRect(box, corner, corner, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter filter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
