package org.cgutman.usbip.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen overlay with two modes:
 *   selecting — dim background + centered list of aspect-ratio options
 *   indicator — just the active region's border, non-interactive
 */
public class RegionSelectorView extends View {

    /** The active mapping region in screen pixels. null = full screen. */
    public static volatile RectF selectedRegion = null;

    public interface OnRegionSelectedListener {
        void onRegionSelected();
    }

    private OnRegionSelectedListener listener;

    /** true = selection list visible; false = just the active border */
    private boolean selecting = true;

    private static final class Region {
        final String label;
        final RectF  rect;       // screen-pixel bounds of this aspect ratio, set in onSizeChanged
        final float  aspectW, aspectH; // 0/0 = full screen

        Region(String label, float aspectW, float aspectH) {
            this.label   = label;
            this.aspectW = aspectW;
            this.aspectH = aspectH;
            this.rect    = new RectF();
        }
    }

    private final List<Region> regions     = new ArrayList<>();
    private final RectF[]      rowRects;   // hit-test rects for the list rows
    private int selectedIndex = 0;

    private final Paint dimPaint    = new Paint();
    private final Paint panelPaint  = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rowPaint    = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint   = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint   = new Paint(Paint.ANTI_ALIAS_FLAG);

    public RegionSelectorView(Context context) {
        super(context);

        regions.add(new Region("Full",    0,   0));
        regions.add(new Region("16 : 10", 16, 10));
        regions.add(new Region("16 : 9",  16,  9));
        regions.add(new Region("4 : 3",    4,  3));
        regions.add(new Region("3 : 2",    3,  2));
        regions.add(new Region("1 : 1",    1,  1));

        rowRects = new RectF[regions.size()];
        for (int i = 0; i < rowRects.length; i++) rowRects[i] = new RectF();

        dimPaint.setColor(0xCC000000);

        panelPaint.setStyle(Paint.Style.FILL);
        panelPaint.setColor(0xDD1A1A2E);

        rowPaint.setStyle(Paint.Style.FILL);

        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(3f);

        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextAlign(Paint.Align.CENTER);

        hintPaint.setColor(0x99FFFFFF);
        hintPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setOnRegionSelectedListener(OnRegionSelectedListener l) {
        this.listener = l;
    }

    public void setSelecting(boolean s) {
        selecting = s;
        invalidate();
    }

    public boolean isSelecting() {
        return selecting;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        layoutRegions(w, h);
        layoutRows(w, h);
        syncSelectedIndex();

        float base = Math.min(w, h) * 0.045f;
        textPaint.setTextSize(base);
        hintPaint.setTextSize(base * 0.65f);
    }

    /** Compute each aspect ratio's screen-space RectF (used for indicator border and selectedRegion). */
    private void layoutRegions(int screenW, int screenH) {
        for (Region r : regions) {
            if (r.aspectW == 0) {
                r.rect.set(0, 0, screenW, screenH);
            } else {
                float rW, rH;
                if (screenW / r.aspectW <= screenH / r.aspectH) {
                    rW = screenW;
                    rH = screenW * r.aspectH / r.aspectW;
                } else {
                    rH = screenH;
                    rW = screenH * r.aspectW / r.aspectH;
                }
                float left = (screenW - rW) / 2f;
                float top  = (screenH - rH) / 2f;
                r.rect.set(left, top, left + rW, top + rH);
            }
        }
    }

    /** Compute list row rects for hit-testing. */
    private void layoutRows(int screenW, int screenH) {
        float rowH    = Math.min(screenW, screenH) * 0.11f;
        float panelW  = Math.min(screenW * 0.55f, screenH * 0.45f);
        float totalH  = rowH * regions.size();
        float left    = (screenW - panelW) / 2f;
        float top     = (screenH - totalH) / 2f;
        for (int i = 0; i < regions.size(); i++) {
            rowRects[i].set(left, top + i * rowH, left + panelW, top + (i + 1) * rowH);
        }
    }

    private void syncSelectedIndex() {
        RectF cur = selectedRegion;
        if (cur == null) { selectedIndex = 0; return; }
        for (int i = 0; i < regions.size(); i++) {
            if (regions.get(i).rect.equals(cur)) { selectedIndex = i; return; }
        }
        selectedIndex = 0;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (selecting) {
            drawList(canvas);
        } else {
            drawIndicator(canvas);
        }
    }

    private void drawList(Canvas canvas) {
        int w = getWidth(), h = getHeight();

        canvas.drawPaint(dimPaint);

        // Panel background
        RectF panel = new RectF(rowRects[0].left, rowRects[0].top,
                rowRects[rowRects.length - 1].right, rowRects[rowRects.length - 1].bottom);
        canvas.drawRoundRect(panel, 16f, 16f, panelPaint);

        // Divider and row highlights
        for (int i = 0; i < regions.size(); i++) {
            RectF row = rowRects[i];
            boolean active = (i == selectedIndex);

            rowPaint.setColor(active ? 0x5500AAFF : 0x00000000);
            canvas.drawRect(row, rowPaint);

            textPaint.setColor(active ? 0xFF66CCFF : 0xFFFFFFFF);
            float textY = row.centerY() + textPaint.getTextSize() * 0.38f;
            canvas.drawText(regions.get(i).label, row.centerX(), textY, textPaint);

            // Row separator (skip last)
            if (i < regions.size() - 1) {
                float sepY = row.bottom;
                borderPaint.setColor(0x33FFFFFF);
                borderPaint.setStrokeWidth(1f);
                canvas.drawLine(row.left + 16f, sepY, row.right - 16f, sepY, borderPaint);
            }
        }

        // Panel border
        borderPaint.setColor(0x6600AAFF);
        borderPaint.setStrokeWidth(2f);
        canvas.drawRoundRect(panel, 16f, 16f, borderPaint);

        // Hint
        canvas.drawText("3-finger hold to change region",
                w / 2f, panel.bottom + hintPaint.getTextSize() * 1.5f, hintPaint);
    }

    private void drawIndicator(Canvas canvas) {
        Region r = regions.get(selectedIndex);
        borderPaint.setColor(0xAA00AAFF);
        borderPaint.setStrokeWidth(4f);
        canvas.drawRect(r.rect, borderPaint);
        borderPaint.setStrokeWidth(3f);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!selecting) return false;

        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            float tx = event.getX();
            float ty = event.getY();
            for (int i = 0; i < rowRects.length; i++) {
                if (rowRects[i].contains(tx, ty)) {
                    selectedIndex  = i;
                    selectedRegion = (i == 0) ? null : new RectF(regions.get(i).rect);
                    selecting = false;
                    invalidate();
                    if (listener != null) listener.onRegionSelected();
                    return true;
                }
            }
        }
        return true;
    }
}
