package com.opieseyes.app;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // OpiesEyes native phone-tools plugins (USB OTG).
        registerPlugin(PhoneToolsPlugin.class);
        registerPlugin(QcomEdlPlugin.class);
        registerPlugin(MtkPlugin.class);
        registerPlugin(SpdPlugin.class);
    }
}
