package com.opieseyes.app;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Capacitor plugin: MediaTek Preloader / Brom mode detection.
 *
 * Honest scope: this plugin DETECTS a MediaTek phone in Preloader or Brom
 * (download) mode over USB OTG and reports which mode it is in. It does
 * NOT flash MediaTek phones, and it does not implement the DA (Download
 * Agent) protocol. Here is why, in plain words:
 *
 * A MediaTek phone in Brom mode will only accept a DA file — a small
 * program, signed by MediaTek / the phone maker, made for that exact
 * phone model. The DA is what actually talks to the phone's storage and
 * does the flashing. The DA file is device-specific and must come from a
 * legitimate source for that model; it cannot be bundled or invented.
 * Implementing the full DA protocol (the handshake that delivers the DA,
 * then the DA command set for reading/writing/formatting) is a large
 * piece of work that also cannot be tested without a real MediaTek phone
 * in Brom mode and its correct signed DA. So this version detects the
 * phone and tells you what is needed, but does not flash it.
 */
@CapacitorPlugin(name = "MtkFlash")
public class MtkPlugin extends Plugin {

    private static final int VID_MEDIATEK = 0x0e8d;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private void runAsync(PluginCall call, AsyncTask task) {
        executor.execute(() -> {
            try {
                task.run();
            } catch (Exception e) {
                call.reject(e.getMessage() == null ? "Operation failed" : e.getMessage());
            }
        });
    }

    private interface AsyncTask {
        void run() throws Exception;
    }

    private UsbManager usbManager() {
        return (UsbManager) getContext().getSystemService(Context.USB_SERVICE);
    }

    private static String modeForPid(int pid) {
        switch (pid) {
            case 0x0003: return "Preloader";
            case 0x2000: return "Brom (download mode)";
            case 0x2001: return "Brom (download mode)";
            case 0x2004: return "Preloader";
            default: return "MediaTek USB device";
        }
    }

    /** Find attached MediaTek phones in Preloader / Brom mode. */
    @PluginMethod
    public void detectMtk(PluginCall call) {
        runAsync(call, () -> {
            UsbManager mgr = usbManager();
            JSArray arr = new JSArray();
            for (UsbDevice d : UsbIo.listAllDevices(mgr)) {
                if (d.getVendorId() == VID_MEDIATEK) {
                    JSObject o = new JSObject();
                    o.put("vendorId", d.getVendorId());
                    o.put("productId", d.getProductId());
                    o.put("mode", modeForPid(d.getProductId()));
                    o.put("productName", d.getProductName() == null ? "" : d.getProductName());
                    o.put("manufacturerName", d.getManufacturerName() == null ? "" : d.getManufacturerName());
                    o.put("hasPermission", mgr.hasPermission(d));
                    arr.put(o);
                }
            }
            JSObject res = new JSObject();
            res.put("found", arr.length() > 0);
            res.put("devices", arr);
            res.put("flashingSupported", false);
            res.put("message", arr.length() > 0
                    ? "MediaTek phone detected. Flashing is not available in this version: it needs the signed DA file for this exact phone model plus the full DA protocol, which is not implemented yet."
                    : "No MediaTek phone in Preloader/Brom mode was found. Put the target phone into Brom mode (usually power off, then hold a key while plugging in the cable) and connect it with a USB OTG adapter.");
            call.resolve(res);
        });
    }

    /** Plain-words status: what MediaTek flashing needs and why it is not in this version. */
    @PluginMethod
    public void getStatus(PluginCall call) {
        runAsync(call, () -> {
            JSObject res = new JSObject();
            res.put("detectionSupported", true);
            res.put("flashingSupported", false);
            res.put("message", "MediaTek detection works. Flashing needs a signed DA (Download Agent) file made for the exact phone model, from a legitimate source, plus the full DA protocol. Neither the DA file nor the protocol is in this version of the app, so MediaTek flashing is not available yet.");
            call.resolve(res);
        });
    }
}
