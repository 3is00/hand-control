package com.myself.handcontrol;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;
import android.util.DisplayMetrics;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleService;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class HandService extends LifecycleService {

    public static volatile boolean running = false;
    public static volatile float sens = 1f;
    public static volatile float pspeed = 1f;
    public static volatile boolean control = true;
    public static volatile boolean preview = true;

    private HandLandmarker hl;
    private ExecutorService ex;
    private ProcessCameraProvider provider;

    private final boolean[] fs = new boolean[5];
    private String gcand = "none";
    private String gs = "none";
    private int gc = 0;
    private long gsSince = 0;
    private boolean fired = false;
    private boolean clickReady = false;
    private long lastSwipe = 0;
    private long lastAct = 0;
    private long lastSent = 0;
    private long actAt = 0;
    private long lastPointT = 0;
    private long t0 = 0;
    private long fpsT = 0;
    private int fpsN = 0;
    private int fps = 0;
    private float holdRatio = 0f;
    private String actText = "";
    private float sx = -1f;
    private float sy = -1f;
    private float cxp = -1f;
    private float cyp = -1f;
    private final ArrayList<float[]> hist = new ArrayList<>();
    private final ArrayList<float[]> ptHist = new ArrayList<>();

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        startFg();
        if (!running) {
            begin();
        }
        return START_NOT_STICKY;
    }

    private void startFg() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("hand", "Hand control", NotificationManager.IMPORTANCE_LOW));
        }
        Notification n = new NotificationCompat.Builder(this, "hand")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Hand control")
                .setContentText("Gesture control is running")
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        } else {
            startForeground(1, n);
        }
    }

    private void begin() {
        try {
            BaseOptions bo = BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build();
            HandLandmarker.HandLandmarkerOptions o = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(bo)
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(1)
                    .build();
            hl = HandLandmarker.createFromOptions(this, o);
        } catch (Exception e) {
            stopSelf();
            return;
        }
        t0 = SystemClock.uptimeMillis();
        ex = Executors.newSingleThreadExecutor();
        running = true;
        final ListenableFuture<ProcessCameraProvider> f = ProcessCameraProvider.getInstance(this);
        f.addListener(() -> {
            try {
                provider = f.get();
                ImageAnalysis ia = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build();
                ia.setAnalyzer(ex, this::analyze);
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, ia);
            } catch (Exception e) {
                stopSelf();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void analyze(ImageProxy ip) {
        try {
            Bitmap bmp = Bitmap.createBitmap(ip.getWidth(), ip.getHeight(), Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(ip.getPlanes()[0].getBuffer());
            Matrix m = new Matrix();
            m.postRotate(ip.getImageInfo().getRotationDegrees());
            m.postScale(-1f, 1f, ip.getWidth() / 2f, ip.getHeight() / 2f);
            Bitmap rb = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            long ts = SystemClock.uptimeMillis();
            HandLandmarkerResult r = hl.detectForVideo(new BitmapImageBuilder(rb).build(), ts);
            List<NormalizedLandmark> l = r.landmarks().isEmpty() ? null : r.landmarks().get(0);
            if (l == null) {
                reset(ts);
            } else {
                handle(l, ts);
            }
            emitFrame(rb, l, ts);
        } catch (Exception e) {
            // skip a bad frame
        } finally {
            ip.close();
        }
    }

    private void reset(long now) {
        gcand = "none";
        gs = "none";
        gc = 0;
        fired = false;
        clickReady = false;
        holdRatio = 0f;
        for (int i = 0; i < 5; i++) {
            fs[i] = false;
        }
        hist.clear();
        sx = -1f;
        sy = -1f;
        GestureAccessibilityService s = GestureAccessibilityService.inst;
        if (s != null && now - lastPointT > 700) {
            s.hideCursor();
            cxp = -1f;
        }
    }

    private double dist(List<NormalizedLandmark> l, int a, int b) {
        return Math.max(1e-4, Math.hypot(l.get(a).x() - l.get(b).x(), l.get(a).y() - l.get(b).y()));
    }

    private boolean state(boolean prev, double ratio, double hi, double lo) {
        if (ratio > hi) return true;
        if (ratio < lo) return false;
        return prev;
    }

    private String classify(List<NormalizedLandmark> l) {
        boolean t = fs[0];
        boolean i = fs[1];
        boolean m = fs[2];
        boolean r = fs[3];
        boolean p = fs[4];
        double palm = dist(l, 0, 9);
        double pinchD = dist(l, 4, 8) / palm;
        double idxRatio = dist(l, 8, 0) / dist(l, 5, 0);
        if (!m && !r && !p && idxRatio > 1.25 && pinchD < 0.32) return "pinch";
        if (i && m && r && p) return "open";
        if (i && !m && !r && !p) return "point";
        if (i && m && !r && !p) return "victory";
        if (i && m && r && !p) return "three";
        if (t && p && !i && !m && !r) return "call";
        if (i && p && !m && !r) return "rock";
        if (!t && !i && !m && !r && !p) return "fist";
        return "other";
    }

    private void handle(List<NormalizedLandmark> l, long now) {
        fs[0] = state(fs[0], dist(l, 4, 17) / dist(l, 2, 17), 1.35, 1.15);
        fs[1] = state(fs[1], dist(l, 8, 0) / dist(l, 5, 0), 1.42, 1.22);
        fs[2] = state(fs[2], dist(l, 12, 0) / dist(l, 9, 0), 1.42, 1.22);
        fs[3] = state(fs[3], dist(l, 16, 0) / dist(l, 13, 0), 1.42, 1.22);
        fs[4] = state(fs[4], dist(l, 20, 0) / dist(l, 17, 0), 1.42, 1.22);

        String g = classify(l);
        if (g.equals(gcand)) {
            gc++;
        } else {
            gcand = g;
            gc = 1;
        }
        int need = (g.equals("point") || g.equals("pinch")) ? 2 : 3;
        String prev = gs;
        if (gc >= need) {
            gs = g;
        }
        if (!gs.equals(prev)) {
            gsSince = now;
            fired = false;
            clickReady = gs.equals("pinch") && prev.equals("point");
        }

        NormalizedLandmark pc = l.get(9);
        if (sx < 0) {
            sx = pc.x();
            sy = pc.y();
        } else {
            sx += (pc.x() - sx) * 0.5f;
            sy += (pc.y() - sy) * 0.5f;
        }

        GestureAccessibilityService s = GestureAccessibilityService.inst;
        float tt = (float) (now - t0);

        // scroll / swipe with an open palm
        if (gs.equals("open")) {
            hist.add(new float[]{tt, sx, sy});
            while (!hist.isEmpty() && tt - hist.get(0)[0] > 350) {
                hist.remove(0);
            }
            if (now - lastSwipe > 600 && hist.size() > 3) {
                float[] a = hist.get(0);
                float[] b = hist.get(hist.size() - 1);
                float dx = b[1] - a[1];
                float dy = b[2] - a[2];
                float th = 0.10f / sens;
                String code = null;
                if (Math.abs(dy) >= Math.abs(dx) && Math.abs(dy) > th) {
                    code = dy < 0 ? "swipe_up" : "swipe_down";
                } else if (Math.abs(dx) > th) {
                    code = dx > 0 ? "swipe_right" : "swipe_left";
                }
                if (code != null) {
                    lastSwipe = now;
                    hist.clear();
                    act(code, 0f, 0f, now);
                }
            }
        } else {
            hist.clear();
        }

        // pointer: index finger only; pinch = click
        boolean pointing = gs.equals("point") || gs.equals("pinch");
        if (pointing) {
            lastPointT = now;
            if (gs.equals("point")) {
                DisplayMetrics dm = getResources().getDisplayMetrics();
                float range = Math.max(0.3f, Math.min(1f, 0.7f / pspeed));
                NormalizedLandmark tip = l.get(8);
                float nx = Math.min(1f, Math.max(0f, (tip.x() - 0.5f) / range + 0.5f));
                float ny = Math.min(1f, Math.max(0f, (tip.y() - 0.45f) / range + 0.5f));
                float txp = nx * dm.widthPixels;
                float typ = ny * dm.heightPixels;
                if (cxp < 0) {
                    cxp = txp;
                    cyp = typ;
                } else {
                    cxp += (txp - cxp) * 0.4f;
                    cyp += (typ - cyp) * 0.4f;
                }
                ptHist.add(new float[]{tt, cxp, cyp});
                while (!ptHist.isEmpty() && tt - ptHist.get(0)[0] > 700) {
                    ptHist.remove(0);
                }
            }
            if (control && s != null && cxp >= 0) {
                s.showCursor(cxp, cyp, gs.equals("pinch"));
            }
            if (gs.equals("pinch") && clickReady && !fired && cxp >= 0) {
                fired = true;
                float px = cxp;
                float py = cyp;
                for (float[] e : ptHist) {
                    if (tt - e[0] >= 200) {
                        px = e[1];
                        py = e[2];
                    }
                }
                act("click", px, py, now);
            }
        } else if (s != null && now - lastPointT > 700) {
            s.hideCursor();
            cxp = -1f;
        }

        // one-shot gestures that need a short hold
        long held = now - gsSince;
        holdRatio = gs.equals("call") ? Math.min(1f, held / 1000f) : 0f;
        if (!fired && now - lastAct > 600) {
            String code = null;
            switch (gs) {
                case "fist":
                    if (held >= 300) code = "tap";
                    break;
                case "victory":
                    if (held >= 450) code = "back";
                    break;
                case "three":
                    if (held >= 450) code = "home";
                    break;
                case "rock":
                    if (held >= 450) code = "recents";
                    break;
                case "call":
                    if (held >= 1000) code = "lock";
                    break;
                default:
                    break;
            }
            if (code != null) {
                fired = true;
                act(code, 0f, 0f, now);
            }
        }
    }

    private void act(String code, float x, float y, long now) {
        lastAct = now;
        actText = code;
        actAt = now;
        GestureAccessibilityService s = GestureAccessibilityService.inst;
        if (!control || s == null) return;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float w = dm.widthPixels;
        float h = dm.heightPixels;
        switch (code) {
            case "swipe_up":
                s.swipe(w / 2f, h * 0.7f, w / 2f, h * 0.3f, 250);
                break;
            case "swipe_down":
                s.swipe(w / 2f, h * 0.3f, w / 2f, h * 0.7f, 250);
                break;
            case "swipe_left":
                s.swipe(w * 0.75f, h / 2f, w * 0.25f, h / 2f, 250);
                break;
            case "swipe_right":
                s.swipe(w * 0.25f, h / 2f, w * 0.75f, h / 2f, 250);
                break;
            case "tap":
                s.tap(w / 2f, h / 2f);
                break;
            case "click":
                s.tap(x, y);
                break;
            case "back":
                s.back();
                break;
            case "home":
                s.home();
                break;
            case "recents":
                s.recents();
                break;
            case "lock":
                s.lock();
                break;
            default:
                break;
        }
    }

    private void emitFrame(Bitmap rb, List<NormalizedLandmark> l, long now) {
        fpsN++;
        if (now - fpsT >= 1000) {
            fps = fpsN;
            fpsN = 0;
            fpsT = now;
        }
        if (!preview || now - lastSent < 90) return;
        lastSent = now;
        try {
            int w = 240;
            int h = Math.max(1, rb.getHeight() * w / rb.getWidth());
            Bitmap sm = Bitmap.createScaledBitmap(rb, w, h, true);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            sm.compress(Bitmap.CompressFormat.JPEG, 55, bos);
            JSObject o = new JSObject();
            o.put("img", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP));
            JSArray lm = new JSArray();
            JSArray f = new JSArray();
            int n = 0;
            if (l != null) {
                for (NormalizedLandmark p : l) {
                    JSArray a = new JSArray();
                    a.put((double) p.x());
                    a.put((double) p.y());
                    lm.put(a);
                }
                for (boolean b : fs) {
                    f.put(b);
                    if (b) n++;
                }
            }
            o.put("lm", lm);
            o.put("f", f);
            o.put("n", n);
            o.put("g", l == null ? "none" : gs);
            o.put("fps", fps);
            o.put("act", now - actAt < 1500 ? actText : "");
            o.put("hold", (double) holdRatio);
            o.put("ctl", control && GestureAccessibilityService.inst != null);
            HandControlPlugin.emit(o);
        } catch (Exception e) {
            // ignore
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        try {
            if (provider != null) provider.unbindAll();
        } catch (Exception e) {
            // ignore
        }
        if (ex != null) ex.shutdownNow();
        try {
            if (hl != null) hl.close();
        } catch (Exception e) {
            // ignore
        }
        GestureAccessibilityService s = GestureAccessibilityService.inst;
        if (s != null) s.hideCursor();
        super.onDestroy();
    }
}
