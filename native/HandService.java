package com.myself.handcontrol;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.AudioManager;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Size;
import android.view.KeyEvent;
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
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class HandService extends LifecycleService {

    public static volatile boolean running = false;
    public static volatile float sens = 1f;
    public static volatile float pspeed = 1f;
    public static volatile boolean control = true;
    public static volatile boolean preview = true;
    public static volatile int speed = 2;
    public static volatile int autoStop = 0;
    public static volatile HashMap<String, String> map = defaultMap();
    public static volatile HashMap<String, String> labels = new HashMap<>();

    // response profiles: 1 = fast, 2 = balanced, 3 = stable
    private static final int[] WN = {3, 5, 6};
    private static final int[] NEED = {2, 3, 4};
    private static final float[] MULT = {0.6f, 1.0f, 1.4f};
    private static final float[] SWIN = {200f, 300f, 400f};
    private static final float[] THF = {0.075f, 0.10f, 0.125f};
    private static final float[] LAL = {0.8f, 0.65f, 0.5f};

    private static final int[][] CON = {
            {0, 1}, {1, 2}, {2, 3}, {3, 4}, {0, 5}, {5, 6}, {6, 7}, {7, 8}, {5, 9}, {9, 10}, {10, 11},
            {11, 12}, {9, 13}, {13, 14}, {14, 15}, {15, 16}, {13, 17}, {17, 18}, {18, 19}, {19, 20}, {0, 17}
    };

    private HandLandmarker hl;
    private ExecutorService ex;
    private ExecutorService px;
    private ProcessCameraProvider provider;
    private volatile boolean destroyed = false;
    private volatile boolean previewBusy = false;

    // reusable frame buffers (avoid per-frame allocation)
    private Bitmap buf;
    private Bitmap rbuf;
    private Canvas rcanvas;
    private final Matrix mtx = new Matrix();
    private long lastTs = 0;
    private long procMs = 0;

    // idle mode: when no hand is visible, detect on every 3rd frame only
    private long noHandSince = 0;
    private boolean idle = false;
    private int frameN = 0;

    // smoothed landmarks (x, y, z per point) and frame size
    private final float[] sm = new float[63];
    private boolean smInit = false;
    private int W = 1;
    private int H = 1;

    private final boolean[] fs = new boolean[5];
    private boolean pinchOn = false;
    private final String[] win = {"none", "none", "none", "none", "none", "none"};
    private int wi = 0;
    private String gs = "none";
    private long gsSince = 0;
    private boolean fired = false;
    private long nextRepeat = 0;

    private long lastSwipe = 0;
    private long lastAct = 0;
    private long lastSent = 0;
    private long actAt = 0;
    private int actSeq = 0;
    private long lastPointT = 0;
    private long t0 = 0;
    private long fpsT = 0;
    private int fpsN = 0;
    private int fps = 0;
    private double lastPalm = 0;
    private float holdRatio = 0f;
    private String actText = "";
    private float cxp = -1f;
    private float cyp = -1f;
    private final ArrayList<float[]> hist = new ArrayList<>();
    private final ArrayList<float[]> wh = new ArrayList<>();
    private final ArrayList<float[]> ptHist = new ArrayList<>();

    private static HashMap<String, String> defaultMap() {
        HashMap<String, String> h = new HashMap<>();
        h.put("move_up", "swipe_up");
        h.put("move_down", "swipe_down");
        h.put("move_left", "swipe_left");
        h.put("move_right", "swipe_right");
        h.put("wave", "none");
        h.put("point_up", "pointer");
        h.put("point_down", "pointer");
        h.put("point_left", "pointer");
        h.put("point_right", "pointer");
        h.put("pinch", "click");
        h.put("fist", "tap_center");
        h.put("victory", "back");
        h.put("three", "home");
        h.put("rock", "recents");
        h.put("call", "lock");
        h.put("thumb_up", "volume_up");
        h.put("thumb_down", "volume_down");
        h.put("ok", "play_pause");
        h.put("vulcan", "notifications");
        return h;
    }

    private int sp() {
        return Math.max(1, Math.min(3, speed)) - 1;
    }

    private String actOf(String g) {
        HashMap<String, String> m = map;
        String a = m.get(g);
        return a == null ? "none" : a;
    }

    private String lab(String k) {
        HashMap<String, String> m = labels;
        String v = m.get(k);
        return v == null ? k : v;
    }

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
        destroyed = false;
        running = true;
        t0 = SystemClock.uptimeMillis();
        noHandSince = 0;
        idle = false;
        // detection thread runs at high priority for lower latency
        ex = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
            r.run();
        }, "hand-detect"));
        px = Executors.newSingleThreadExecutor();
        // load the model off the main thread so the app stays responsive
        ex.execute(() -> {
            try {
                BaseOptions bo = BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build();
                HandLandmarker.HandLandmarkerOptions o = HandLandmarker.HandLandmarkerOptions.builder()
                        .setBaseOptions(bo)
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumHands(1)
                        .setMinHandDetectionConfidence(0.4f)
                        .setMinHandPresenceConfidence(0.4f)
                        .setMinTrackingConfidence(0.4f)
                        .build();
                hl = HandLandmarker.createFromOptions(this, o);
            } catch (Exception e) {
                stopSelf();
                return;
            }
            if (destroyed) {
                try {
                    hl.close();
                } catch (Exception e) {
                    // ignore
                }
                return;
            }
            ContextCompat.getMainExecutor(this).execute(this::bindCamera);
        });
    }

    private void bindCamera() {
        if (destroyed) return;
        final ListenableFuture<ProcessCameraProvider> f = ProcessCameraProvider.getInstance(this);
        f.addListener(() -> {
            try {
                if (destroyed) return;
                provider = f.get();
                ImageAnalysis ia = new ImageAnalysis.Builder()
                        .setTargetResolution(new Size(480, 640))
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

    private long previewGap() {
        return Math.max(90L, procMs * 2L);
    }

    private void analyze(ImageProxy ip) {
        long st = SystemClock.uptimeMillis();
        try {
            if (hl == null || destroyed) return;
            frameN++;
            boolean runDetect = !idle || frameN % 3 == 0;
            GestureAccessibilityService svc = GestureAccessibilityService.inst;
            boolean pipOn = svc != null && GestureAccessibilityService.pipWanted;
            boolean wantPreview = (preview || pipOn) && !previewBusy && px != null && st - lastSent >= previewGap();
            if (!runDetect && !wantPreview) return;

            int iw = ip.getWidth();
            int ih = ip.getHeight();
            int rot = ip.getImageInfo().getRotationDegrees();
            boolean swap = rot == 90 || rot == 270;
            int ow = swap ? ih : iw;
            int oh = swap ? iw : ih;
            if (buf == null || buf.getWidth() != iw || buf.getHeight() != ih) {
                buf = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888);
            }
            if (rbuf == null || rbuf.getWidth() != ow || rbuf.getHeight() != oh) {
                rbuf = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
                rcanvas = new Canvas(rbuf);
            }
            ByteBuffer bb = ip.getPlanes()[0].getBuffer();
            bb.rewind();
            buf.copyPixelsFromBuffer(bb);
            mtx.reset();
            mtx.postTranslate(-iw / 2f, -ih / 2f);
            mtx.postRotate(rot);
            mtx.postScale(-1f, 1f);
            mtx.postTranslate(ow / 2f, oh / 2f);
            rcanvas.drawBitmap(buf, mtx, null);

            long ts = SystemClock.uptimeMillis();
            List<NormalizedLandmark> l = null;
            if (runDetect) {
                if (ts <= lastTs) ts = lastTs + 1;
                lastTs = ts;
                HandLandmarkerResult r = hl.detectForVideo(new BitmapImageBuilder(rbuf).build(), ts);
                l = r.landmarks().isEmpty() ? null : r.landmarks().get(0);
                if (l == null) {
                    reset(ts);
                    if (noHandSince == 0) noHandSince = ts;
                    if (!idle && ts - noHandSince > 3000) idle = true;
                } else {
                    noHandSince = 0;
                    idle = false;
                    handle(l, ts, ow, oh);
                }
                procMs = SystemClock.uptimeMillis() - st;
                fpsN++;
                if (ts - fpsT >= 1000) {
                    fps = fpsN;
                    fpsN = 0;
                    fpsT = ts;
                }
                int am = autoStop;
                if (am > 0 && l == null && noHandSince > 0 && ts - noHandSince > am * 60000L) {
                    stopSelf();
                    return;
                }
            }
            if (wantPreview) {
                lastSent = ts;
                emitFrame(rbuf, l, ts);
            }
        } catch (Exception e) {
            // skip a bad frame
        } finally {
            ip.close();
        }
    }

    private void reset(long now) {
        smInit = false;
        gs = "none";
        gsSince = now;
        fired = false;
        holdRatio = 0f;
        lastPalm = 0;
        pinchOn = false;
        for (int i = 0; i < 5; i++) {
            fs[i] = false;
        }
        for (int i = 0; i < 6; i++) {
            win[i] = "none";
        }
        hist.clear();
        wh.clear();
        GestureAccessibilityService s = GestureAccessibilityService.inst;
        if (s != null && cxp >= 0 && now - lastPointT > 1500) {
            s.hideCursor();
            cxp = -1f;
        }
    }

    // ---------- geometry (pixel space, with depth) ----------

    private void smooth(List<NormalizedLandmark> l) {
        float al = LAL[sp()];
        for (int i = 0; i < 21; i++) {
            NormalizedLandmark p = l.get(i);
            int o = i * 3;
            if (!smInit) {
                sm[o] = p.x();
                sm[o + 1] = p.y();
                sm[o + 2] = p.z();
            } else {
                sm[o] += (p.x() - sm[o]) * al;
                sm[o + 1] += (p.y() - sm[o + 1]) * al;
                sm[o + 2] += (p.z() - sm[o + 2]) * al;
            }
        }
        smInit = true;
    }

    private double d(int a, int b) {
        double dx = (sm[a * 3] - sm[b * 3]) * W;
        double dy = (sm[a * 3 + 1] - sm[b * 3 + 1]) * H;
        double dz = (sm[a * 3 + 2] - sm[b * 3 + 2]) * W;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private double straight(int mcp, int pip, int dip, int tip) {
        double total = d(mcp, pip) + d(pip, dip) + d(dip, tip);
        return d(mcp, tip) / Math.max(1e-6, total);
    }

    private boolean state(boolean prev, double v, double hi, double lo) {
        if (v > hi) return true;
        if (v < lo) return false;
        return prev;
    }

    private String classify(double palm) {
        boolean t = fs[0];
        boolean i = fs[1];
        boolean m = fs[2];
        boolean r = fs[3];
        boolean p = fs[4];
        if (pinchOn) {
            if (m && r && p) return "ok";
            if (!m && !r && !p) return "pinch";
        }
        int n4 = (i ? 1 : 0) + (m ? 1 : 0) + (r ? 1 : 0) + (p ? 1 : 0);
        if (n4 == 4) {
            double gapMid = d(12, 16);
            double gapSide = (d(8, 12) + d(16, 20)) / 2.0;
            if (gapMid > 2.2 * Math.max(gapSide, 0.15 * palm)) return "vulcan";
            if (d(8, 20) / Math.max(1e-6, d(5, 17)) > 1.6) return "splay";
            return "open";
        }
        if (n4 == 0) {
            if (t) {
                double ty = (sm[4 * 3 + 1] - sm[2 * 3 + 1]) * H;
                if (ty < -0.45 * palm) return "thumb_up";
                if (ty > 0.45 * palm) return "thumb_down";
            }
            return "fist";
        }
        if (i && !m && !r && !p) {
            double dx = (sm[8 * 3] - sm[5 * 3]) * W;
            double dy = (sm[8 * 3 + 1] - sm[5 * 3 + 1]) * H;
            if (Math.abs(dy) >= Math.abs(dx)) {
                return dy < 0 ? "point_up" : "point_down";
            }
            return dx < 0 ? "point_left" : "point_right";
        }
        if (m && !i && !r && !p) return "middle";
        if (i && m && !r && !p) return "victory";
        if (i && m && r && !p) return "three";
        if (t && i && p && !m && !r) return "love";
        if (i && p && !m && !r) return "rock";
        if (t && p && !i && !m && !r) return "call";
        return "other";
    }

    private void vote(String raw, long now) {
        win[wi] = raw;
        wi = (wi + 1) % 6;
        int s = sp();
        int wn = WN[s];
        String best = gs;
        int bc = 0;
        for (int a = 0; a < wn; a++) {
            String ca = win[(wi - 1 - a + 12) % 6];
            int n = 0;
            for (int b = 0; b < wn; b++) {
                if (ca.equals(win[(wi - 1 - b + 12) % 6])) n++;
            }
            if (n > bc) {
                bc = n;
                best = ca;
            }
        }
        int need = NEED[s];
        if (best.equals("pinch") || best.startsWith("point")) {
            need = Math.max(2, need - 1);
        }
        if (bc >= need && !best.equals(gs)) {
            gs = best;
            gsSince = now;
            fired = false;
            nextRepeat = 0;
        }
    }

    private boolean wave() {
        if (wh.size() < 8) return false;
        int rev = 0;
        int dir = 0;
        float ext = wh.get(0)[1];
        for (int k = 1; k < wh.size(); k++) {
            float x = wh.get(k)[1];
            float dx = x - ext;
            if (dir >= 0 && dx < -0.05f) {
                if (dir == 1) rev++;
                dir = -1;
                ext = x;
            } else if (dir <= 0 && dx > 0.05f) {
                if (dir == -1) rev++;
                dir = 1;
                ext = x;
            } else if ((dir == 1 && x > ext) || (dir == -1 && x < ext)) {
                ext = x;
            }
        }
        return rev >= 3;
    }

    private long holdFor(String a, long now) {
        float m = MULT[sp()];
        if (a.equals("click")) return (cxp >= 0 && now - lastPointT < 1500) ? 0 : (long) (250 * m);
        if (a.equals("lock")) return (long) (1000 * Math.max(1f, m));
        if (a.equals("volume_up") || a.equals("volume_down")) return (long) (300 * m);
        return (long) (450 * m);
    }

    private boolean isRepeat(String a) {
        return a.equals("volume_up") || a.equals("volume_down");
    }

    // ---------- main per-frame logic ----------

    private void handle(List<NormalizedLandmark> l, long now, int w, int h) {
        W = w;
        H = h;
        smooth(l);
        double palm = Math.max(1e-6, d(0, 9));
        lastPalm = palm;
        fs[0] = state(fs[0], d(4, 5) / palm, 0.80, 0.55);
        fs[1] = state(fs[1], straight(5, 6, 7, 8), 0.88, 0.72);
        fs[2] = state(fs[2], straight(9, 10, 11, 12), 0.88, 0.72);
        fs[3] = state(fs[3], straight(13, 14, 15, 16), 0.88, 0.72);
        fs[4] = state(fs[4], straight(17, 18, 19, 20), 0.88, 0.72);
        pinchOn = d(4, 8) / palm < (pinchOn ? 0.42 : 0.28);
        vote(classify(palm), now);

        GestureAccessibilityService s = GestureAccessibilityService.inst;
        float tt = (float) (now - t0);
        String a = actOf(gs);

        // motion gestures with an open palm: swipes and wave
        if (gs.equals("open") || gs.equals("splay")) {
            float swin = SWIN[sp()];
            hist.add(new float[]{tt, sm[27], sm[28]});
            while (!hist.isEmpty() && tt - hist.get(0)[0] > swin) {
                hist.remove(0);
            }
            wh.add(new float[]{tt, sm[27]});
            while (!wh.isEmpty() && tt - wh.get(0)[0] > 1000) {
                wh.remove(0);
            }
            if (now - lastSwipe > 550) {
                String key = null;
                if (wave()) {
                    key = "wave";
                } else if (hist.size() > 2) {
                    float[] f0 = hist.get(0);
                    float[] f1 = hist.get(hist.size() - 1);
                    float dx = f1[1] - f0[1];
                    float dy = f1[2] - f0[2];
                    float th = THF[sp()] / sens;
                    if (Math.abs(dy) >= Math.abs(dx) && Math.abs(dy) > th) {
                        key = dy < 0 ? "move_up" : "move_down";
                    } else if (Math.abs(dx) > th) {
                        key = dx > 0 ? "move_right" : "move_left";
                    }
                }
                if (key != null) {
                    lastSwipe = now;
                    hist.clear();
                    wh.clear();
                    String ma = actOf(key);
                    if (!ma.equals("none") && !ma.equals("pointer")) {
                        fire(ma, now);
                    }
                }
            }
        } else {
            hist.clear();
            wh.clear();
        }

        // pointer (adaptive smoothing: steady when still, quick when moving)
        if (a.equals("pointer")) {
            lastPointT = now;
            int pi = fs[1] ? 8 : 9;
            DisplayMetrics dm = getResources().getDisplayMetrics();
            float range = Math.max(0.3f, Math.min(1f, 0.7f / pspeed));
            float nx = Math.min(1f, Math.max(0f, (sm[pi * 3] - 0.5f) / range + 0.5f));
            float ny = Math.min(1f, Math.max(0f, (sm[pi * 3 + 1] - 0.45f) / range + 0.5f));
            float txp = nx * dm.widthPixels;
            float typ = ny * dm.heightPixels;
            if (cxp < 0) {
                cxp = txp;
                cyp = typ;
            } else {
                float dist = (float) Math.hypot(txp - cxp, typ - cyp);
                float alpha = Math.min(0.9f, 0.2f + dist / (0.06f * dm.widthPixels));
                cxp += (txp - cxp) * alpha;
                cyp += (typ - cyp) * alpha;
            }
            ptHist.add(new float[]{tt, cxp, cyp});
            while (!ptHist.isEmpty() && tt - ptHist.get(0)[0] > 700) {
                ptHist.remove(0);
            }
            if (control && s != null) {
                s.showCursor(cxp, cyp, false);
            }
        } else if (a.equals("click") && cxp >= 0 && now - lastPointT < 1500) {
            if (control && s != null) {
                s.showCursor(cxp, cyp, true);
            }
        } else if (cxp >= 0 && now - lastPointT >= 1500) {
            if (s != null) {
                s.hideCursor();
            }
            cxp = -1f;
        }

        // one-shot / repeating gestures
        long held = now - gsSince;
        holdRatio = a.equals("lock") ? Math.min(1f, held / (float) holdFor("lock", now)) : 0f;
        if (!a.equals("none") && !a.equals("pointer")) {
            if (!fired) {
                if (held >= holdFor(a, now) && now - lastAct > 400) {
                    fired = true;
                    fire(a, now);
                    nextRepeat = now + 700;
                }
            } else if (isRepeat(a) && now >= nextRepeat) {
                fire(a, now);
                nextRepeat = now + 700;
            }
        }
    }

    private void fire(String a, long now) {
        lastAct = now;
        actText = a;
        actAt = now;
        actSeq++;
        if (!control) return;
        GestureAccessibilityService s = GestureAccessibilityService.inst;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float w = dm.widthPixels;
        float h = dm.heightPixels;
        switch (a) {
            case "volume_up":
                vol(AudioManager.ADJUST_RAISE);
                return;
            case "volume_down":
                vol(AudioManager.ADJUST_LOWER);
                return;
            case "play_pause":
                media();
                return;
            default:
                break;
        }
        if (s == null) return;
        switch (a) {
            case "swipe_up":
                s.swipe(w / 2f, h * 0.7f, w / 2f, h * 0.3f, 180);
                break;
            case "swipe_down":
                s.swipe(w / 2f, h * 0.3f, w / 2f, h * 0.7f, 180);
                break;
            case "swipe_left":
                s.swipe(w * 0.75f, h / 2f, w * 0.25f, h / 2f, 180);
                break;
            case "swipe_right":
                s.swipe(w * 0.25f, h / 2f, w * 0.75f, h / 2f, 180);
                break;
            case "tap_center":
                s.tap(w / 2f, h / 2f);
                break;
            case "double_tap_center":
                s.doubleTap(w / 2f, h / 2f);
                break;
            case "click": {
                float px = w / 2f;
                float py = h / 2f;
                if (cxp >= 0 && now - lastPointT < 1500) {
                    px = cxp;
                    py = cyp;
                    float tt = (float) (now - t0);
                    for (float[] e : ptHist) {
                        if (tt - e[0] >= 200) {
                            px = e[1];
                            py = e[2];
                        }
                    }
                }
                s.tap(px, py);
                break;
            }
            case "back":
                s.back();
                break;
            case "home":
                s.home();
                break;
            case "recents":
                s.recents();
                break;
            case "notifications":
                s.notifications();
                break;
            case "quick_settings":
                s.quickSettings();
                break;
            case "screenshot":
                s.screenshot();
                break;
            case "lock":
                s.lock();
                break;
            default:
                break;
        }
    }

    private void vol(int dir) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI);
        } catch (Exception e) {
            // ignore
        }
    }

    private void media() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            long t = SystemClock.uptimeMillis();
            am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0));
            am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0));
        } catch (Exception e) {
            // ignore
        }
    }

    // ---------- preview + floating window (encoded on a separate thread) ----------

    private static void drawSkeleton(Bitmap b, List<NormalizedLandmark> l) {
        if (l == null) return;
        Canvas c = new Canvas(b);
        float bw = b.getWidth();
        float bh = b.getHeight();
        Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
        lp.setColor(0xFF34D399);
        lp.setStrokeWidth(3f);
        for (int[] e : CON) {
            c.drawLine(l.get(e[0]).x() * bw, l.get(e[0]).y() * bh, l.get(e[1]).x() * bw, l.get(e[1]).y() * bh, lp);
        }
        Paint pt = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int i = 0; i < 21; i++) {
            boolean tip = i == 4 || i == 8 || i == 12 || i == 16 || i == 20;
            pt.setColor(tip ? 0xFF7DF5FF : 0xFFFFFFFF);
            c.drawCircle(l.get(i).x() * bw, l.get(i).y() * bh, tip ? 5f : 3f, pt);
        }
    }

    private void emitFrame(Bitmap rb, List<NormalizedLandmark> l, long now) {
        final GestureAccessibilityService s = GestureAccessibilityService.inst;
        final boolean pipOn = s != null && GestureAccessibilityService.pipWanted;
        final boolean prev = preview;
        if (!(prev || pipOn) || previewBusy || px == null) return;

        final int w = 240;
        final int h = Math.max(1, rb.getHeight() * w / rb.getWidth());
        final Bitmap sm2 = Bitmap.createScaledBitmap(rb, w, h, true);
        final String g = l == null ? "none" : gs;
        final String a = actOf(g);
        final boolean[] f = fs.clone();
        final String act = now - actAt < 1500 ? actText : "";
        final int seq = actSeq;
        final double size = l == null ? 0.0 : lastPalm / Math.max(1, rb.getHeight());
        final double hold = holdRatio;
        final int fp = fps;
        final long pm = procMs;
        final boolean ctl = control && s != null;
        final boolean idl = idle;
        final List<NormalizedLandmark> lm = l;
        previewBusy = true;
        try {
            px.execute(() -> {
                try {
                    if (pipOn) {
                        Bitmap pb = sm2.copy(Bitmap.Config.ARGB_8888, true);
                        drawSkeleton(pb, lm);
                        String txt = lab(g);
                        if (!a.equals("none")) {
                            txt = txt + "  >  " + lab(a);
                        }
                        s.updatePip(pb, txt);
                    }
                    if (prev) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        sm2.compress(Bitmap.CompressFormat.JPEG, 55, bos);
                        JSObject o = new JSObject();
                        o.put("img", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP));
                        JSArray lmArr = new JSArray();
                        JSArray fArr = new JSArray();
                        int n = 0;
                        if (lm != null) {
                            for (NormalizedLandmark p : lm) {
                                JSArray pa = new JSArray();
                                pa.put((double) p.x());
                                pa.put((double) p.y());
                                lmArr.put(pa);
                            }
                            for (boolean b : f) {
                                fArr.put(b);
                                if (b) n++;
                            }
                        }
                        o.put("lm", lmArr);
                        o.put("f", fArr);
                        o.put("n", n);
                        o.put("g", g);
                        o.put("fps", fp);
                        o.put("ms", pm);
                        o.put("size", size);
                        o.put("act", act);
                        o.put("seq", seq);
                        o.put("hold", hold);
                        o.put("ctl", ctl);
                        o.put("idle", idl);
                        HandControlPlugin.emit(o);
                    }
                } catch (Exception e) {
                    // ignore
                } finally {
                    previewBusy = false;
                }
            });
        } catch (Exception e) {
            previewBusy = false;
        }
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        running = false;
        try {
            if (provider != null) provider.unbindAll();
        } catch (Exception e) {
            // ignore
        }
        if (ex != null) {
            final HandLandmarker h = hl;
            ex.execute(() -> {
                try {
                    if (h != null) h.close();
                } catch (Exception e) {
                    // ignore
                }
            });
            ex.shutdown();
        }
        if (px != null) px.shutdownNow();
        GestureAccessibilityService s = GestureAccessibilityService.inst;
        if (s != null) {
            s.hideCursor();
            s.hidePip();
        }
        super.onDestroy();
    }
}
