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
 * Capacitor plugin: SPD / Unisoc (Spreadtrum) download-mode detection.
 *
 * Honest scope: this plugin DETECTS an SPD/Unisoc phone in download mode
 * over USB OTG. It does NOT flash SPD phones. Here is why, in plain words:
 *
 * SPD/Unisoc flashing uses the maker's own download protocol, which is
 * not openly documented, and it needs loader files made for the exact
 * phone model. There is no reliable open reference to implement the
 * protocol from, and no way to test it without a real SPD phone and its
 * correct loader. So this version detects the phone and tells you what
 * is needed, but does not flash it. SPD flashing still needs the
 * official SPD tool on a Windows PC.
 */
@CapacitorPlugin(name = "SpdFlash")
public class SpdPlugin extends Plugin {

    private static final int VID_SPD = 0x1782;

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

    /** Find attached SPD/Unisoc phones in download mode. */
    @PluginMethod
    public void detectSpd(PluginCall call) {
        runAsync(call, () -> {
            UsbManager mgr = usbManager();
            JSArray arr = new JSArray();
            for (UsbDevice d : UsbIo.listAllDevices(mgr)) {
                if (d.getVendorId() == VID_SPD) {
                    JSObject o = new JSObject();
                    o.put("vendorId", d.getVendorId());
                    o.put("productId", d.getProductId());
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
                    ? "SPD/Unisoc phone detected. Flashing is not available in this version: the SPD download protocol is not openly documented and needs the maker's loader for this exact phone model."
                    : "No SPD/Unisoc phone in download mode was found. Put the target phone into download mode and connect it with a USB OTG adapter.");
            call.resolve(res);
        });
    }

    /** Plain-words status: why SPD flashing is not in this version. */
    @PluginMethod
    public void getStatus(PluginCall call) {
        runAsync(call, () -> {
            JSObject res = new JSObject();
            res.put("detectionSupported", true);
            res.put("flashingSupported", false);
            res.put("message", "SPD/Unisoc detection works. Flashing is not available: the SPD download protocol is not openly documented and needs the maker's loader for the exact phone model. SPD flashing still needs the official SPD tool on a Windows PC.");
            call.resolve(res);
        });
    }
}
