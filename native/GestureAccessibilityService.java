package com.myself.handcontrol;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

public class GestureAccessibilityService extends AccessibilityService {

    public static volatile GestureAccessibilityService inst;
    public static volatile boolean pipWanted = true;
    private static final int SZ = 72;

    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;

    // pointer cursor
    private View cursor;
    private GradientDrawable gd;
    private WindowManager.LayoutParams cp;
    private volatile boolean shown = false;

    // small floating preview window
    private LinearLayout pip;
    private ImageView pipImg;
    private TextView pipTxt;
    private WindowManager.LayoutParams pp;
    private GestureDetector det;
    private volatile boolean pipShown = false;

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
        hidePip();
        inst = null;
        return super.onUnbind(intent);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private WindowManager wmgr() {
        if (wm == null) {
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        }
        return wm;
    }

    // ---------- gestures and global actions ----------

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

    public void doubleTap(final float x, final float y) {
        main.post(() -> {
            try {
                Path p1 = new Path();
                p1.moveTo(x, y);
                Path p2 = new Path();
                p2.moveTo(x, y);
                GestureDescription g = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(p1, 0, 50))
                        .addStroke(new GestureDescription.StrokeDescription(p2, 130, 50))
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

    public void notifications() {
        main.post(() -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS));
    }

    public void quickSettings() {
        main.post(() -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS));
    }

    public void lock() {
        if (Build.VERSION.SDK_INT >= 28) {
            main.post(() -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN));
        }
    }

    public void screenshot() {
        if (Build.VERSION.SDK_INT >= 28) {
            main.post(() -> performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT));
        }
    }

    // ---------- pointer cursor overlay ----------

    public void showCursor(final float x, final float y, final boolean pressed) {
        main.post(() -> {
            try {
                if (cursor == null) {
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
                    wmgr().addView(cursor, cp);
                    shown = true;
                } else {
                    wmgr().updateViewLayout(cursor, cp);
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
                if (shown && cursor != null) {
                    wmgr().removeView(cursor);
                }
            } catch (Exception e) {
                // ignore
            }
            shown = false;
        });
    }

    // ---------- small floating preview window (draggable, double tap hides) ----------

    private void buildPip() {
        pip = new LinearLayout(this);
        pip.setOrientation(LinearLayout.VERTICAL);
        pip.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xDD0A1A33);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x66FFFFFF);
        pip.setBackground(bg);

        pipImg = new ImageView(this);
        pipImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pip.addView(pipImg, new LinearLayout.LayoutParams(dp(110), dp(146)));

        pipTxt = new TextView(this);
        pipTxt.setTextColor(0xFFFFFFFF);
        pipTxt.setTextSize(11);
        pipTxt.setGravity(Gravity.CENTER);
        pipTxt.setMaxLines(2);
        pip.addView(pipTxt, new LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.WRAP_CONTENT));

        pp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        pp.gravity = Gravity.TOP | Gravity.START;
        pp.x = dp(8);
        pp.y = dp(120);

        det = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                pipWanted = false;
                removePipNow();
                return true;
            }
        });

        pip.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private int startX;
            private int startY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                det.onTouchEvent(e);
                int a = e.getAction();
                if (a == MotionEvent.ACTION_DOWN) {
                    startX = pp.x;
                    startY = pp.y;
                    downX = e.getRawX();
                    downY = e.getRawY();
                } else if (a == MotionEvent.ACTION_MOVE) {
                    pp.x = startX + (int) (e.getRawX() - downX);
                    pp.y = startY + (int) (e.getRawY() - downY);
                    try {
                        wmgr().updateViewLayout(pip, pp);
                    } catch (Exception ex) {
                        // ignore
                    }
                }
                return true;
            }
        });
    }

    private void removePipNow() {
        try {
            if (pipShown && pip != null) {
                wmgr().removeView(pip);
            }
        } catch (Exception e) {
            // ignore
        }
        pipShown = false;
    }

    public void updatePip(final Bitmap bmp, final String text) {
        main.post(() -> {
            try {
                if (!pipWanted) {
                    removePipNow();
                    return;
                }
                if (pip == null) {
                    buildPip();
                }
                pipImg.setImageBitmap(bmp);
                pipTxt.setText(text);
                if (!pipShown) {
                    wmgr().addView(pip, pp);
                    pipShown = true;
                }
            } catch (Exception e) {
                // ignore
            }
        });
    }

    public void hidePip() {
        main.post(this::removePipNow);
    }
}
