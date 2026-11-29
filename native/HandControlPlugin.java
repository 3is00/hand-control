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

@CapacitorPlugin(
    name = "HandControl",
    permissions = {@Permission(strings = {Manifest.permission.CAMERA}, alias = "camera")}
)
public class HandControlPlugin extends Plugin {

    @PluginMethod
    public void status(PluginCall call) {
        JSObject o = new JSObject();
        o.put("accessibility", GestureAccessibilityService.inst != null);
        o.put("camera", getPermissionState("camera") == PermissionState.GRANTED);
        o.put("running", HandService.running);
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
        if (GestureAccessibilityService.inst == null) {
            call.reject("accessibility_off");
            return;
        }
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
    public void setSensitivity(PluginCall call) {
        Float v = call.getFloat("value", 1f);
        HandService.sens = v == null ? 1f : v;
        call.resolve();
    }
}
