package com.myself.handcontrol;

import android.Manifest;
import android.content.Intent;
import android.provider.Settings;
import androidx.core.content.ContextCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.HashMap;
import java.util.Iterator;

@CapacitorPlugin(
    name = "HandControl",
    permissions = {@Permission(strings = {Manifest.permission.CAMERA}, alias = "camera")}
)
public class HandControlPlugin extends Plugin {

    private static HandControlPlugin instance;

    @Override
    public void load() {
        instance = this;
    }

    public static void emit(JSObject data) {
        HandControlPlugin p = instance;
        if (p != null) {
            p.notifyListeners("frame", data);
        }
    }

    @PluginMethod
    public void status(PluginCall call) {
        JSObject o = new JSObject();
        o.put("accessibility", GestureAccessibilityService.inst != null);
        o.put("camera", getPermissionState("camera") == PermissionState.GRANTED);
        o.put("running", HandService.running);
        o.put("control", HandService.control);
        o.put("pip", GestureAccessibilityService.pipWanted);
        call.resolve(o);
    }

    @PluginMethod
    public void openAccessibility(PluginCall call) {
        Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i);
        call.resolve();
    }

    @PluginMethod
    public void start(PluginCall call) {
        if (getPermissionState("camera") != PermissionState.GRANTED) {
            requestPermissionForAlias("camera", call, "permCb");
            return;
        }
        doStart(call);
    }

    @PermissionCallback
    private void permCb(PluginCall call) {
        if (getPermissionState("camera") == PermissionState.GRANTED) {
            doStart(call);
        } else {
            call.reject("camera_denied");
        }
    }

    private void doStart(PluginCall call) {
        Intent i = new Intent(getContext(), HandService.class);
        ContextCompat.startForegroundService(getContext(), i);
        call.resolve();
    }

    @PluginMethod
    public void stop(PluginCall call) {
        getContext().stopService(new Intent(getContext(), HandService.class));
        call.resolve();
    }

    @PluginMethod
    public void setConfig(PluginCall call) {
        if (call.hasOption("swipe")) {
            HandService.sens = call.getFloat("swipe", 1f);
        }
        if (call.hasOption("pointer")) {
            HandService.pspeed = call.getFloat("pointer", 1f);
        }
        if (call.hasOption("speed")) {
            HandService.speed = call.getInt("speed", 2);
        }
        if (call.hasOption("autostop")) {
            HandService.autoStop = call.getInt("autostop", 0);
        }
        if (call.hasOption("control")) {
            HandService.control = call.getBoolean("control", true);
        }
        if (call.hasOption("preview")) {
            HandService.preview = call.getBoolean("preview", true);
        }
        if (call.hasOption("pip")) {
            boolean on = call.getBoolean("pip", true);
            GestureAccessibilityService.pipWanted = on;
            GestureAccessibilityService s = GestureAccessibilityService.inst;
            if (!on && s != null) {
                s.hidePip();
            }
        }
        call.resolve();
    }

    @PluginMethod
    public void setMap(PluginCall call) {
        JSObject m = call.getObject("map");
        if (m != null) {
            HashMap<String, String> h = new HashMap<>();
            Iterator<String> it = m.keys();
            while (it.hasNext()) {
                String k = it.next();
                h.put(k, m.optString(k, "none"));
            }
            HandService.map = h;
        }
        call.resolve();
    }

    @PluginMethod
    public void setLabels(PluginCall call) {
        JSObject m = call.getObject("labels");
        if (m != null) {
            HashMap<String, String> h = new HashMap<>();
            Iterator<String> it = m.keys();
            while (it.hasNext()) {
                String k = it.next();
                h.put(k, m.optString(k, k));
            }
            HandService.labels = h;
        }
        call.resolve();
    }
}
