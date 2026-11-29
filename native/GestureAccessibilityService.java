package com.myself.handcontrol;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

public class GestureAccessibilityService extends AccessibilityService {

    public static volatile GestureAccessibilityService inst;
    private static final int SZ = 72;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View cursor;
    private GradientDrawable gd;
    private WindowManager.LayoutParams cp;
    private volatile boolean shown = false;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        inst = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        hideCursor();
        inst = null;
        return super.onUnbind(intent);
    }

    public void swipe(final float x1, final float y1, final float x2, final float y2, final long durationMs) {
        main.post(() -> {
            try {
                Path p = new Path();
                p.moveTo(x1, y1);
                p.lineTo(x2, y2);
                GestureDescription g = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(p, 0, durationMs))
                        .build();
                dispatchGesture(g, null, null);
            } catch (Exception e) {
                // ignore
            }
        });
    }

    public void tap(final float x, final float y) {
        main.post(() -> {
            try {
                Path p = new Path();
                p.moveTo(x, y);
                GestureDescription g = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(p, 0, 60))
                        .build();
                dispatchGesture(g, null, null);
            } catch (Exception e) {
                // ignore
            }
        });
    }

    public void back() {
        main.post(() -> performGlobalAction(GLOBAL_ACTION_BACK));
    }

    public void home() {
        main.post(() -> performGlobalAction(GLOBAL_ACTION_HOME));
    }

    public void recents() {
        main.post(() -> performGlobalAction(GLOBAL_ACTION_RECENTS));
    }

    public void lock() {
        if (Build.VERSION.SDK_INT >= 28) {
            main.post(() -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN));
        }
    }

    public void showCursor(final float x, final float y, final boolean pressed) {
        main.post(() -> {
            try {
                if (cursor == null) {
                    wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                    gd = new GradientDrawable();
                    gd.setShape(GradientDrawable.OVAL);
                    cursor = new View(this);
                    cursor.setBackground(gd);
                    cp = new WindowManager.LayoutParams(
                            SZ, SZ,
                            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                            PixelFormat.TRANSLUCENT);
                    cp.gravity = Gravity.TOP | Gravity.START;
                }
                gd.setColor(pressed ? 0xAAFF7A7A : 0x557DF5FF);
                gd.setStroke(6, pressed ? 0xFFFF7A7A : 0xFF7DF5FF);
                cp.x = (int) (x - SZ / 2f);
                cp.y = (int) (y - SZ / 2f);
                if (!shown) {
                    wm.addView(cursor, cp);
                    shown = true;
                } else {
                    wm.updateViewLayout(cursor, cp);
                }
            } catch (Exception e) {
                // ignore
            }
        });
    }

    public void hideCursor() {
        if (!shown) return;
        main.post(() -> {
            try {
                if (shown && wm != null && cursor != null) {
                    wm.removeView(cursor);
                }
            } catch (Exception e) {
                // ignore
            }
            shown = false;
        });
    }
}
