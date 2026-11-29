package com.myself.handcontrol;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Build;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleService;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class HandService extends LifecycleService {

    public static volatile boolean running = false;
    public static volatile float sens = 1f;

    private HandLandmarker hl;
    private ExecutorService ex;
    private ProcessCameraProvider provider;
    private String gcand = "none";
    private String gs = "none";
    private int gc = 0;
    private long lastAct = 0;
    private final ArrayList<float[]> hist = new ArrayList<>();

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
                    .setRunningMode(RunningMode.IMAGE)
                    .setNumHands(1)
                    .build();
            hl = HandLandmarker.createFromOptions(this, o);
        } catch (Exception e) {
            stopSelf();
            return;
        }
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
            HandLandmarkerResult r = hl.detect(new BitmapImageBuilder(rb).build());
            if (r.landmarks().isEmpty()) {
                reset();
            } else {
                handle(r.landmarks().get(0));
            }
        } catch (Exception e) {
            // ignore a bad frame
        } finally {
            ip.close();
        }
    }

    private void reset() {
        gcand = "none";
        gs = "none";
        gc = 0;
        hist.clear();
    }

    private double d(NormalizedLandmark a, NormalizedLandmark b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }

    private boolean ext(List<NormalizedLandmark> l, int tip, int mcp) {
        return d(l.get(tip), l.get(0)) > d(l.get(mcp), l.get(0)) * 1.35;
    }

    private String classify(List<NormalizedLandmark> l) {
        boolean i = ext(l, 8, 5);
        boolean m = ext(l, 12, 9);
        boolean r = ext(l, 16, 13);
        boolean p = ext(l, 20, 17);
        int n = (i ? 1 : 0) + (m ? 1 : 0) + (r ? 1 : 0) + (p ? 1 : 0);
        if (n == 4) return "open";
        if (n == 0) return "fist";
        if (i && m && !r && !p) return "victory";
        return "other";
    }

    private void handle(List<NormalizedLandmark> l) {
        String g = classify(l);
        if (g.equals(gcand)) {
            gc++;
        } else {
            gcand = g;
            gc = 1;
        }
        String prev = gs;
        if (gc >= 3) {
            gs = g;
        }
        GestureAccessibilityService s = GestureAccessibilityService.inst;
        if (s == null) return;
        long now = System.currentTimeMillis();
        NormalizedLandmark p = l.get(9);
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = getResources().getDisplayMetrics().heightPixels;

        if (gs.equals("open")) {
            hist.add(new float[]{now % 100000000L, p.x(), p.y()});
            while (!hist.isEmpty() && (now % 100000000L) - hist.get(0)[0] > 350) {
                hist.remove(0);
            }
            if (now - lastAct > 800 && hist.size() > 3) {
                float[] a = hist.get(0);
                float[] b = hist.get(hist.size() - 1);
                float dx = b[1] - a[1];
                float dy = b[2] - a[2];
                float t = 0.12f / sens;
                if (Math.abs(dy) >= Math.abs(dx) && Math.abs(dy) > t) {
                    if (dy < 0) {
                        s.swipe(w / 2f, h * 0.7f, w / 2f, h * 0.3f, 250);
                    } else {
                        s.swipe(w / 2f, h * 0.3f, w / 2f, h * 0.7f, 250);
                    }
                    lastAct = now;
                    hist.clear();
                } else if (Math.abs(dx) > t) {
                    if (dx > 0) {
                        s.swipe(w * 0.25f, h / 2f, w * 0.75f, h / 2f, 250);
                    } else {
                        s.swipe(w * 0.75f, h / 2f, w * 0.25f, h / 2f, 250);
                    }
                    lastAct = now;
                    hist.clear();
                }
            }
        } else {
            hist.clear();
        }

        if (!gs.equals(prev) && now - lastAct > 700) {
            if (gs.equals("fist")) {
                s.tap(w / 2f, h / 2f);
                lastAct = now;
            } else if (gs.equals("victory")) {
                s.back();
                lastAct = now;
            }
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
        super.onDestroy();
    }
}
