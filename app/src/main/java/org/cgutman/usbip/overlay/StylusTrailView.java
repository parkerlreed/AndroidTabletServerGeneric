package org.cgutman.usbip.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Draws a decaying trail of stylus input points on top of the tablet surface.
 * Points fade out over DECAY_MS milliseconds.
 */
public class StylusTrailView extends View {

    private static final long  DECAY_MS    = 3000;
    private static final float STROKE_WIDTH = 3f;

    private static final class TrailPoint {
        final float   x, y;
        final long    time;
        final boolean isBreak; // true = stroke boundary, do not draw a segment across this

        TrailPoint(float x, float y, long time, boolean isBreak) {
            this.x = x; this.y = y; this.time = time; this.isBreak = isBreak;
        }
    }

    private final Deque<TrailPoint> points = new ArrayDeque<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public StylusTrailView(Context context) {
        super(context);
        setClickable(false);
        setFocusable(false);
        paint.setStrokeWidth(STROKE_WIDTH);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    public void addPoint(float x, float y) {
        synchronized (points) {
            points.addLast(new TrailPoint(x, y, System.currentTimeMillis(), false));
        }
        postInvalidateOnAnimation();
    }

    public void breakTrail() {
        synchronized (points) {
            if (!points.isEmpty()) {
                points.addLast(new TrailPoint(0, 0, System.currentTimeMillis(), true));
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        long now = System.currentTimeMillis();
        boolean hasLivePoints = false;

        synchronized (points) {
            // Prune fully expired points from the front
            while (!points.isEmpty() && now - points.peekFirst().time > DECAY_MS) {
                points.removeFirst();
            }

            TrailPoint prev = null;
            for (TrailPoint p : points) {
                hasLivePoints = true;
                if (p.isBreak) {
                    prev = null; // gap between strokes — don't connect across it
                    continue;
                }
                if (prev != null) {
                    long age   = now - prev.time;
                    float frac = 1f - (float) age / DECAY_MS;
                    int alpha  = (int)(frac * frac * 220);
                    paint.setARGB(alpha, 0, 180, 255);
                    canvas.drawLine(prev.x, prev.y, p.x, p.y, paint);
                }
                prev = p;
            }
        }

        if (hasLivePoints) {
            postInvalidateOnAnimation();
        }
    }
}
