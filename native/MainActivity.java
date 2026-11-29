package com.myself.handcontrol;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(HandControlPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
