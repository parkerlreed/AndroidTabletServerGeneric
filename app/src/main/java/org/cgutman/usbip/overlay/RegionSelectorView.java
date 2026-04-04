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
 *   selecting — dim background + centered list with aspect ratio and barrel button sections
 *   indicator — just the active region's border, non-interactive
 */
public class RegionSelectorView extends View {

    /** The active mapping region in screen pixels. null = full screen. */
    public static volatile RectF selectedRegion = null;

    /** 0 = BTN_STYLUS (right click), 1 = BTN_STYLUS2 (middle click) */
    public static volatile int selectedButtonMapping = 0;

    public interface OnRegionSelectedListener {
        void onRegionSelected();
    }

    public interface OnButtonMappingChangedListener {
        void onButtonMappingChanged();
    }

    private OnRegionSelectedListener     regionListener;
    private OnButtonMappingChangedListener buttonListener;

    /** true = selection list visible; false = just the active border */
    private boolean selecting = true;

    // -------------------------------------------------------------------------
    // Data model
    // -------------------------------------------------------------------------

    private static final int TYPE_HEADER = 0;
    private static final int TYPE_REGION = 1;
    private static final int TYPE_BUTTON = 2;

    private static final class Item {
        final int    type;
        final String label;
        final float  aspectW, aspectH; // only for TYPE_REGION; 0/0 = full screen
        final RectF  regionRect;       // screen-pixel bounds, set in layoutRegions
        final RectF  rowRect;          // list row bounds, set in layoutRows

        // Header
        Item(String label) {
            this.type = TYPE_HEADER; this.label = label;
            this.aspectW = 0; this.aspectH = 0;
            this.regionRect = null; this.rowRect = new RectF();
        }
        // Region
        Item(String label, float aspectW, float aspectH) {
            this.type = TYPE_REGION; this.label = label;
            this.aspectW = aspectW; this.aspectH = aspectH;
            this.regionRect = new RectF(); this.rowRect = new RectF();
        }
        // Button option
        Item(String label, boolean isButton) {
            this.type = TYPE_BUTTON; this.label = label;
            this.aspectW = 0; this.aspectH = 0;
            this.regionRect = null; this.rowRect = new RectF();
        }
    }

    private final List<Item> items = new ArrayList<>();
    private int selectedRegionIdx = 1; // index within items of the active region
    private int selectedButtonIdx = 0; // index within items of the active button option

    // -------------------------------------------------------------------------
    // Paint
    // -------------------------------------------------------------------------

    private final Paint dimPaint    = new Paint();
    private final Paint panelPaint  = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rowPaint    = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint   = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint headerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint   = new Paint(Paint.ANTI_ALIAS_FLAG);

    // -------------------------------------------------------------------------
    // Constructor
    // -------------------------------------------------------------------------

    public RegionSelectorView(Context context) {
        super(context);

        items.add(new Item("Aspect Ratio"));
        items.add(new Item("Full",    0,   0));
        items.add(new Item("16 : 10", 16, 10));
        items.add(new Item("16 : 9",  16,  9));
        items.add(new Item("4 : 3",    4,  3));
        items.add(new Item("3 : 2",    3,  2));
        items.add(new Item("1 : 1",    1,  1));
        items.add(new Item("Barrel Button"));
        items.add(new Item("Middle Click", true));
        items.add(new Item("Right Click", true));

        dimPaint.setColor(0xCC000000);

        panelPaint.setStyle(Paint.Style.FILL);
        panelPaint.setColor(0xDD1A1A2E);

        rowPaint.setStyle(Paint.Style.FILL);

        borderPaint.setStyle(Paint.Style.STROKE);

        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextAlign(Paint.Align.CENTER);

        headerPaint.setColor(0x99AAAACC);
        headerPaint.setTextAlign(Paint.Align.CENTER);

        hintPaint.setColor(0x99FFFFFF);
        hintPaint.setTextAlign(Paint.Align.CENTER);
    }

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    public void setOnRegionSelectedListener(OnRegionSelectedListener l) {
        this.regionListener = l;
    }

    public void setOnButtonMappingChangedListener(OnButtonMappingChangedListener l) {
        this.buttonListener = l;
    }

    public void setSelecting(boolean s) {
        selecting = s;
        invalidate();
    }

    public boolean isSelecting() {
        return selecting;
    }

    public void setButtonMapping(int mapping) {
        selectedButtonMapping = mapping;
        syncButtonIdx();
        invalidate();
    }

    // -------------------------------------------------------------------------
    // Layout
    // -------------------------------------------------------------------------

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        layoutRegionRects(w, h);
        layoutRows(w, h);
        syncRegionIdx();
        syncButtonIdx();

        float base = Math.min(w, h) * 0.042f;
        textPaint.setTextSize(base);
        headerPaint.setTextSize(base * 0.72f);
        hintPaint.setTextSize(base * 0.62f);
    }

    private void layoutRegionRects(int screenW, int screenH) {
        for (Item item : items) {
            if (item.type != TYPE_REGION) continue;
            if (item.aspectW == 0) {
                item.regionRect.set(0, 0, screenW, screenH);
            } else {
                float rW, rH;
                if (screenW / item.aspectW <= screenH / item.aspectH) {
                    rW = screenW;
                    rH = screenW * item.aspectH / item.aspectW;
                } else {
                    rH = screenH;
                    rW = screenH * item.aspectW / item.aspectH;
                }
                float left = (screenW - rW) / 2f;
                float top  = (screenH - rH) / 2f;
                item.regionRect.set(left, top, left + rW, top + rH);
            }
        }
    }

    private void layoutRows(int screenW, int screenH) {
        float min      = Math.min(screenW, screenH);
        float rowH     = min * 0.078f;
        float headerH  = min * 0.055f;
        float panelW   = Math.min(screenW * 0.55f, screenH * 0.45f);

        float totalH = 0;
        for (Item item : items) {
            totalH += (item.type == TYPE_HEADER) ? headerH : rowH;
        }

        float left = (screenW - panelW) / 2f;
        float y    = (screenH - totalH) / 2f;

        for (Item item : items) {
            float h = (item.type == TYPE_HEADER) ? headerH : rowH;
            item.rowRect.set(left, y, left + panelW, y + h);
            y += h;
        }
    }

    private void syncRegionIdx() {
        RectF cur = selectedRegion;
        int firstRegion = -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).type != TYPE_REGION) continue;
            if (firstRegion < 0) firstRegion = i;
            if (cur == null && items.get(i).aspectW == 0) { selectedRegionIdx = i; return; }
            if (cur != null && items.get(i).regionRect != null && items.get(i).regionRect.equals(cur)) {
                selectedRegionIdx = i; return;
            }
        }
        if (firstRegion >= 0) selectedRegionIdx = firstRegion;
    }

    private void syncButtonIdx() {
        int firstButton = -1;
        int targetOrdinal = 0;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).type != TYPE_BUTTON) continue;
            if (firstButton < 0) firstButton = i;
            if (targetOrdinal == selectedButtonMapping) { selectedButtonIdx = i; return; }
            targetOrdinal++;
        }
        if (firstButton >= 0) selectedButtonIdx = firstButton;
    }

    // -------------------------------------------------------------------------
    // Drawing
    // -------------------------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        if (selecting) {
            drawList(canvas);
        } else {
            drawIndicator(canvas);
        }
    }

    private void drawList(Canvas canvas) {
        canvas.drawPaint(dimPaint);

        // Panel background
        Item first = items.get(0);
        Item last  = items.get(items.size() - 1);
        RectF panel = new RectF(first.rowRect.left, first.rowRect.top,
                last.rowRect.right, last.rowRect.bottom);
        canvas.drawRoundRect(panel, 16f, 16f, panelPaint);

        for (int i = 0; i < items.size(); i++) {
            Item   item   = items.get(i);
            RectF  row    = item.rowRect;
            boolean active = (item.type == TYPE_REGION && i == selectedRegionIdx)
                          || (item.type == TYPE_BUTTON && i == selectedButtonIdx);

            if (item.type == TYPE_HEADER) {
                // Section header
                canvas.drawText(item.label, row.centerX(),
                        row.centerY() + headerPaint.getTextSize() * 0.38f, headerPaint);
            } else {
                // Selectable row
                if (active) {
                    rowPaint.setColor(0x5500AAFF);
                    canvas.drawRect(row, rowPaint);
                }
                textPaint.setColor(active ? 0xFF66CCFF : 0xFFFFFFFF);
                canvas.drawText(item.label, row.centerX(),
                        row.centerY() + textPaint.getTextSize() * 0.38f, textPaint);

                // Row separator (skip last item)
                if (i < items.size() - 1 && items.get(i + 1).type != TYPE_HEADER) {
                    borderPaint.setColor(0x33FFFFFF);
                    borderPaint.setStrokeWidth(1f);
                    canvas.drawLine(row.left + 16f, row.bottom,
                            row.right - 16f, row.bottom, borderPaint);
                }
            }
        }

        // Panel border
        borderPaint.setColor(0x6600AAFF);
        borderPaint.setStrokeWidth(2f);
        canvas.drawRoundRect(panel, 16f, 16f, borderPaint);

        // Hint
        canvas.drawText("3-finger hold to change region",
                getWidth() / 2f, panel.bottom + hintPaint.getTextSize() * 1.5f, hintPaint);
    }

    private void drawIndicator(Canvas canvas) {
        Item active = items.get(selectedRegionIdx);
        if (active.regionRect == null) return;
        borderPaint.setColor(0xAA00AAFF);
        borderPaint.setStrokeWidth(4f);
        canvas.drawRect(active.regionRect, borderPaint);
        borderPaint.setStrokeWidth(3f);
    }

    // -------------------------------------------------------------------------
    // Touch
    // -------------------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!selecting) return false;

        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            float tx = event.getX();
            float ty = event.getY();
            for (int i = 0; i < items.size(); i++) {
                Item item = items.get(i);
                if (item.type == TYPE_HEADER) continue;
                if (!item.rowRect.contains(tx, ty)) continue;

                if (item.type == TYPE_REGION) {
                    selectedRegionIdx = i;
                    selectedRegion    = (item.aspectW == 0) ? null : new RectF(item.regionRect);
                    selecting = false;
                    invalidate();
                    if (regionListener != null) regionListener.onRegionSelected();
                } else { // TYPE_BUTTON — highlight only, menu stays open
                    int ordinal = 0;
                    for (int j = 0; j < i; j++) {
                        if (items.get(j).type == TYPE_BUTTON) ordinal++;
                    }
                    selectedButtonIdx     = i;
                    selectedButtonMapping = ordinal;
                    invalidate();
                    if (buttonListener != null) buttonListener.onButtonMappingChanged();
                }
                return true;
            }
        }
        return true;
    }
}
