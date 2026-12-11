package com.opieseyes.app;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        // OpiesEyes native phone-tools plugins (USB OTG). These must be
        // registered before super.onCreate so the bridge exposes them to
        // the web layer as Capacitor.Plugins.
        registerPlugin(PhoneToolsPlugin.class);
        registerPlugin(QcomEdlPlugin.class);
        registerPlugin(MtkPlugin.class);
        registerPlugin(SpdPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
