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

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Capacitor plugin: USB OTG + ADB servicing of another Android phone.
 * Lets Ian connect a target phone to this phone with a USB OTG adapter and:
 * read the target's device info, reboot it (normal / recovery / bootloader),
 * and check its setup/FRP state. Factory reset is done by rebooting the
 * target into recovery and wiping from the recovery menu (the app guides
 * the user); it is NOT an automated wipe.
 *
 * No firmware flashing is done by this plugin — see QcomEdlPlugin for the
 * Qualcomm EDL protocol module.
 */
@CapacitorPlugin(name = "PhoneTools")
public class PhoneToolsPlugin extends Plugin {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private AdbClient adb;
    private UsbIo.Link link;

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

    private static JSObject deviceToJson(UsbDevice d, boolean hasAdb, boolean hasPermission) {
        JSObject o = new JSObject();
        o.put("vendorId", d.getVendorId());
        o.put("productId", d.getProductId());
        o.put("deviceName", d.getDeviceName());
        o.put("productName", d.getProductName() == null ? "" : d.getProductName());
        o.put("manufacturerName", d.getManufacturerName() == null ? "" : d.getManufacturerName());
        o.put("hasAdbInterface", hasAdb);
        o.put("hasPermission", hasPermission);
        return o;
    }

    /** List every USB device currently attached (OTG). */
    @PluginMethod
    public void listUsbDevices(PluginCall call) {
        runAsync(call, () -> {
            UsbManager mgr = usbManager();
            JSArray arr = new JSArray();
            for (UsbDevice d : UsbIo.listAllDevices(mgr)) {
                arr.put(deviceToJson(d, UsbIo.hasAdbInterface(d), mgr.hasPermission(d)));
            }
            JSObject res = new JSObject();
            res.put("devices", arr);
            call.resolve(res);
        });
    }

    /** Ask Android for USB permission for one attached device. Shows the system dialog. */
    @PluginMethod
    public void requestUsbPermission(PluginCall call) {
        runAsync(call, () -> {
            int vendorId = call.getInt("vendorId", -1);
            int productId = call.getInt("productId", -1);
            UsbManager mgr = usbManager();
            UsbDevice dev = UsbIo.findDevice(mgr, vendorId, productId);
            if (dev == null) {
                call.reject("That USB device is not attached. Check the OTG cable and try again.");
                return;
            }
            boolean granted = UsbIo.requestPermission(getContext(), mgr, dev, 60000);
            JSObject res = new JSObject();
            res.put("granted", granted);
            call.resolve(res);
        });
    }

    /**
     * Connect to the attached phone over ADB (USB OTG). Finds a device with an
     * ADB interface, requests USB permission if needed, and performs the ADB
     * connect/auth handshake. The target phone must have USB debugging on, and
     * the user must tap "Allow USB debugging" on the target's screen the first
     * time this phone connects to it.
     */
    @PluginMethod
    public void connect(PluginCall call) {
        runAsync(call, () -> {
            disconnectQuietly();
            UsbManager mgr = usbManager();
            UsbDevice target = null;
            for (UsbDevice d : UsbIo.listAllDevices(mgr)) {
                if (UsbIo.hasAdbInterface(d)) { target = d; break; }
            }
            if (target == null) {
                call.reject("No phone with ADB was found. Connect the target phone with a USB OTG adapter and turn on USB debugging on the target (Settings > Developer options > USB debugging).");
                return;
            }
            if (!UsbIo.requestPermission(getContext(), mgr, target, 60000)) {
                call.reject("USB permission was not granted. Tap the device in the list and allow the USB connection, then try again.");
                return;
            }
            int itf = UsbIo.findAdbInterface(target);
            UsbIo.Link l = UsbIo.openLink(mgr, target, itf);
            if (l == null) {
                call.reject("Could not open the USB connection to the phone. Unplug and reconnect the cable, then try again.");
                return;
            }
            AdbClient client = new AdbClient(getContext(), l);
            String banner;
            try {
                banner = client.connect();
            } catch (Exception e) {
                try { l.close(); } catch (Exception ignored) {}
                call.reject(e.getMessage());
                return;
            }
            link = l;
            adb = client;
            JSObject res = new JSObject();
            res.put("connected", true);
            res.put("banner", banner);
            res.put("productName", target.getProductName() == null ? "" : target.getProductName());
            res.put("manufacturerName", target.getManufacturerName() == null ? "" : target.getManufacturerName());
            call.resolve(res);
        });
    }

    /** Read the connected phone's properties (model, Android version, serial, etc.). */
    @PluginMethod
    public void getDeviceInfo(PluginCall call) {
        runAsync(call, () -> {
            if (adb == null) { call.reject("Not connected. Tap Connect first."); return; }
            Map<String, String> p = adb.getProperties();
            JSObject res = new JSObject();
            res.put("model", p.getOrDefault("ro.product.model", ""));
            res.put("manufacturer", p.getOrDefault("ro.product.manufacturer", ""));
            res.put("brand", p.getOrDefault("ro.product.brand", ""));
            res.put("device", p.getOrDefault("ro.product.device", ""));
            res.put("androidVersion", p.getOrDefault("ro.build.version.release", ""));
            res.put("sdkVersion", p.getOrDefault("ro.build.version.sdk", ""));
            res.put("serial", p.getOrDefault("ro.serialno", ""));
            res.put("hardware", p.getOrDefault("ro.hardware", ""));
            res.put("buildId", p.getOrDefault("ro.build.id", ""));
            res.put("connected", true);
            call.resolve(res);
        });
    }

    /** Reboot the connected phone normally. */
    @PluginMethod
    public void reboot(PluginCall call) {
        runAsync(call, () -> {
            if (adb == null) { call.reject("Not connected. Tap Connect first."); return; }
            adb.execReboot("reboot");
            disconnectQuietly();
            JSObject res = new JSObject();
            res.put("done", true);
            res.put("message", "Reboot command sent. The phone will restart.");
            call.resolve(res);
        });
    }

    /** Reboot the connected phone into recovery mode (for factory reset from the recovery menu). */
    @PluginMethod
    public void rebootRecovery(PluginCall call) {
        runAsync(call, () -> {
            if (adb == null) { call.reject("Not connected. Tap Connect first."); return; }
            adb.execReboot("reboot recovery");
            disconnectQuietly();
            JSObject res = new JSObject();
            res.put("done", true);
            res.put("message", "The phone is rebooting into recovery. Use the volume keys to choose 'Wipe data/factory reset', then confirm with the power button.");
            call.resolve(res);
        });
    }

    /** Reboot the connected phone into bootloader / fastboot mode. */
    @PluginMethod
    public void rebootBootloader(PluginCall call) {
        runAsync(call, () -> {
            if (adb == null) { call.reject("Not connected. Tap Connect first."); return; }
            adb.execReboot("reboot bootloader");
            disconnectQuietly();
            JSObject res = new JSObject();
            res.put("done", true);
            res.put("message", "The phone is rebooting into bootloader / fastboot mode.");
            call.resolve(res);
        });
    }

    /**
     * Check whether the connected phone is stuck in setup (FRP). Reads the
     * setup-wizard / provisioning state. Returns the raw values plus a
     * plain-words reading. This only reports the state — it does not bypass
     * anything by itself.
     */
    @PluginMethod
    public void getFrpStatus(PluginCall call) {
        runAsync(call, () -> {
            if (adb == null) { call.reject("Not connected. Tap Connect first."); return; }
            String setupComplete = adb.execShell("settings get secure user_setup_complete", 10000).trim();
            String provisioned = adb.execShell("settings get global device_provisioned", 10000).trim();
            String wizardMode = adb.execShell("getprop ro.setupwizard.mode", 10000).trim();
            JSObject res = new JSObject();
            res.put("userSetupComplete", setupComplete);
            res.put("deviceProvisioned", provisioned);
            res.put("setupWizardMode", wizardMode);
            boolean inSetup = "0".equals(setupComplete) || "0".equals(provisioned);
            res.put("inSetupWizard", inSetup);
            res.put("message", inSetup
                    ? "This phone is still in its first-time setup (the setup wizard is running). That is the usual sign the phone is asking for the previous Google account (FRP). Finish the setup with the owner's account, or follow the FRP guidance for this model."
                    : "Setup is complete on this phone, so it is not currently stuck in the setup wizard.");
            call.resolve(res);
        });
    }

    /** Close the ADB connection. */
    @PluginMethod
    public void disconnect(PluginCall call) {
        runAsync(call, () -> {
            disconnectQuietly();
            JSObject res = new JSObject();
            res.put("connected", false);
            call.resolve(res);
        });
    }

    private void disconnectQuietly() {
        if (adb != null) { try { adb.close(); } catch (Exception ignored) {} adb = null; }
        if (link != null) { try { link.close(); } catch (Exception ignored) {} link = null; }
    }
}
