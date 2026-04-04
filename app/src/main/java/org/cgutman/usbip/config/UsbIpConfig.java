package org.cgutman.usbip.config;

import org.cgutman.usbip.overlay.RegionSelectorView;
import org.cgutman.usbip.overlay.StylusTrailView;
import org.cgutman.usbip.service.TabletData;
import org.cgutman.usbip.service.UsbIpService;
import org.cgutman.usbip.usb.GenericDeviceConnection;
import org.cgutman.usbipserverforandroid.generic.R;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Point;
import android.graphics.RectF;
import android.util.DisplayMetrics;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.FrameLayout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;

public class UsbIpConfig extends ComponentActivity {

    private StylusTrailView    trailView;
    private RegionSelectorView regionView;

    private final Handler  gestureHandler  = new Handler(Looper.getMainLooper());
    private final Runnable showRegionMenu  = () -> regionView.setSelecting(true);

    private static final long MIN_SAMPLE_INTERVAL_MS = 1000 / 240;
    private long lastSampleTimeMs = 0;

    private final ActivityResultLauncher<String> requestPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted ->
                    startService(new Intent(UsbIpConfig.this, UsbIpService.class)));

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Capture screen dimensions before the service starts so it can build
        // the HID descriptor with the correct logical extents.
        Point size = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(size);
        UsbIpService.screenWidth  = size.x;
        UsbIpService.screenHeight = size.y;

        DisplayMetrics metrics = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getMetrics(metrics);
        UsbIpService.screenXdpi = metrics.xdpi;
        UsbIpService.screenYdpi = metrics.ydpi;

        // Build UI: full-screen frame with trail on bottom, region selector on top
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        trailView = new StylusTrailView(this);
        root.addView(trailView, matchParent());

        regionView = new RegionSelectorView(this);
        regionView.setButtonMapping(UsbIpService.barrelMapping);
        regionView.setOnRegionSelectedListener(() -> {
            UsbIpService.activeRegion = RegionSelectorView.selectedRegion;
            stopService(new Intent(UsbIpConfig.this, UsbIpService.class));
            startService(new Intent(UsbIpConfig.this, UsbIpService.class));
        });
        regionView.setOnButtonMappingChangedListener(() -> {
            int mapping = RegionSelectorView.selectedButtonMapping;
            UsbIpService.barrelMapping = mapping;
            GenericDeviceConnection dev = UsbIpService.activeDevice;
            if (dev != null) dev.barrelMapping = mapping;
        });
        root.addView(regionView, matchParent());

        setContentView(root);

        // Start service (request notification permission on Android 13+)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) {
            startService(new Intent(this, UsbIpService.class));
        } else {
            requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    @Override
    protected void onDestroy() {
        stopService(new Intent(this, UsbIpService.class));
        super.onDestroy();
    }

    // -------------------------------------------------------------------------
    // Stylus input
    // -------------------------------------------------------------------------

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
            if (event.getAction() == MotionEvent.ACTION_HOVER_MOVE)
                handlePenEvent(event);
            if (event.getAction() == MotionEvent.ACTION_HOVER_EXIT)
                handlePenOutOfRange();
            return true;
        }
        return super.onGenericMotionEvent(event);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
            int action = event.getAction();
            if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_DOWN)
                handlePenEvent(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                handlePenOutOfRange();
            return true;
        }

        // 3-finger hold → show/hide region selector
        int pointers = event.getPointerCount();
        int masked   = event.getActionMasked();
        if (masked == MotionEvent.ACTION_POINTER_DOWN && pointers == 3) {
            gestureHandler.postDelayed(showRegionMenu, 400);
        } else if (pointers < 3 || masked == MotionEvent.ACTION_UP
                || masked == MotionEvent.ACTION_CANCEL) {
            gestureHandler.removeCallbacks(showRegionMenu);
        }

        return super.onTouchEvent(event);
    }

    private void handlePenEvent(MotionEvent event) {
        if (regionView.isSelecting()) return;

        GenericDeviceConnection dev = UsbIpService.activeDevice;
        boolean buttonPrimary   = event.isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY);
        boolean buttonSecondary = event.isButtonPressed(MotionEvent.BUTTON_STYLUS_SECONDARY);

        // Historical samples (high-frequency batching)
        for (int i = 0; i < event.getHistorySize(); i++) {
            long t = event.getHistoricalEventTime(i);
            if (t - lastSampleTimeMs < MIN_SAMPLE_INTERVAL_MS) continue;
            lastSampleTimeMs = t;
            float rawX = event.getHistoricalX(0, i);
            float rawY = event.getHistoricalY(0, i);
            int   p    = Math.round(event.getHistoricalPressure(0, i) * 4095);
            if (p > 0) trailView.addPoint(rawX, rawY);
            if (dev != null) enqueue(dev, true, mapX(rawX), mapY(rawY), p, buttonPrimary, buttonSecondary);
        }

        // Current sample
        long t = event.getEventTime();
        if (t - lastSampleTimeMs >= MIN_SAMPLE_INTERVAL_MS) {
            lastSampleTimeMs = t;
            float rawX = event.getRawX();
            float rawY = event.getRawY();
            int   p    = Math.round(event.getPressure() * 4095);
            if (p > 0) trailView.addPoint(rawX, rawY);
            if (dev != null) enqueue(dev, true, mapX(rawX), mapY(rawY), p, buttonPrimary, buttonSecondary);
        }
    }

    private void handlePenOutOfRange() {
        trailView.breakTrail();
        sendBroadcast(new Intent("penOutOfRange"));
    }

    // -------------------------------------------------------------------------
    // Coordinate mapping: screen pixels → [0 .. logicalMax] via selectedRegion
    // -------------------------------------------------------------------------

    private int mapX(float rawX) {
        GenericDeviceConnection dev = UsbIpService.activeDevice;
        if (dev == null) return (int) rawX;

        RectF region = RegionSelectorView.selectedRegion;
        if (region == null) {
            // Full screen: direct pixel mapping
            return Math.round(rawX * dev.logicalMaxX / (float) UsbIpService.screenWidth);
        }
        float nx = (rawX - region.left) / region.width();
        nx = Math.max(0f, Math.min(1f, nx));
        return Math.round(nx * dev.logicalMaxX);
    }

    private int mapY(float rawY) {
        GenericDeviceConnection dev = UsbIpService.activeDevice;
        if (dev == null) return (int) rawY;

        RectF region = RegionSelectorView.selectedRegion;
        if (region == null) {
            return Math.round(rawY * dev.logicalMaxY / (float) UsbIpService.screenHeight);
        }
        float ny = (rawY - region.top) / region.height();
        ny = Math.max(0f, Math.min(1f, ny));
        return Math.round(ny * dev.logicalMaxY);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private void enqueue(GenericDeviceConnection dev, boolean inRange,
                         int x, int y, int pressure,
                         boolean btn1, boolean btn2) {
        TabletData data = new TabletData();
        data.penInRange             = inRange;
        data.x                      = x;
        data.y                      = y;
        data.pressure               = pressure;
        data.buttonPrimaryPressed   = btn1;
        data.buttonSecondaryPressed = btn2;
        dev.pendingData.offer(data);
    }

    private static ViewGroup.LayoutParams matchParent() {
        return new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
    }
}
