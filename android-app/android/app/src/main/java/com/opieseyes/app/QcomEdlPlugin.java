package com.opieseyes.app;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.util.Base64;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Capacitor plugin: Qualcomm EDL (Emergency Download) mode via the Sahara
 * and Firehose protocols, over USB OTG. This is the low-level flashing
 * path for Qualcomm phones — it is implemented natively in this app using
 * Android's USB Host API. There is no "driver install" on Android; the
 * protocol code itself is the driver.
 *
 * How it works:
 *  1. The phone is put into EDL mode (9008) — usually with a test point,
 *     a key combination, or an EDL cable. The app detects it as a
 *     Qualcomm HS-USB QDLoader 9008 device.
 *  2. The app performs the Sahara handshake and uploads a programmer
 *     (Firehose .mbn/.elf) to the phone. The programmer file is
 *     device-specific and signed — it is NOT bundled with this app and
 *     must be supplied by the user from a legitimate source for the exact
 *     phone model. Without the right programmer, flashing cannot proceed.
 *  3. Once the programmer is running, the app talks Firehose (XML) to
 *     read/write/erase partitions and reboot the phone.
 *
 * Honest limits: this implements the Sahara + Firehose protocols and
 * compiles. It has NOT been tested end-to-end against a real phone in
 * EDL mode (that needs a physical device in 9008 mode and its legitimate
 * programmer file). Flashing the wrong file to the wrong partition can
 * brick a phone — always use firmware for the exact model.
 */
@CapacitorPlugin(name = "QcomEdl")
public class QcomEdlPlugin extends Plugin {

    private static final int VID_QUALCOMM = 0x05c6;
    private static final int PID_EDL_9008 = 0x9008;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private UsbIo.Link link;
    private UsbStream stream;
    private SaharaClient sahara;
    private FirehoseClient firehose;
    private boolean programmerLoaded = false;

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


    private static long optLong(PluginCall call, String name) {
        Double d = call.getDouble(name, 0.0);
        return d == null ? 0L : d.longValue();
    }

    private UsbManager usbManager() {
        return (UsbManager) getContext().getSystemService(Context.USB_SERVICE);
    }

    /** Is a Qualcomm EDL (9008) device attached? */
    @PluginMethod
    public void detectEdl(PluginCall call) {
        runAsync(call, () -> {
            UsbManager mgr = usbManager();
            UsbDevice dev = UsbIo.findDevice(mgr, VID_QUALCOMM, PID_EDL_9008);
            JSObject res = new JSObject();
            res.put("found", dev != null);
            if (dev != null) {
                res.put("vendorId", dev.getVendorId());
                res.put("productId", dev.getProductId());
                res.put("productName", dev.getProductName() == null ? "" : dev.getProductName());
                res.put("hasPermission", mgr.hasPermission(dev));
            }
            call.resolve(res);
        });
    }

    /** Open the USB link to the EDL device and run the Sahara hello handshake. */
    @PluginMethod
    public void connect(PluginCall call) {
        runAsync(call, () -> {
            disconnectQuietly();
            UsbManager mgr = usbManager();
            UsbDevice dev = UsbIo.findDevice(mgr, VID_QUALCOMM, PID_EDL_9008);
            if (dev == null) {
                call.reject("No phone in EDL mode was found. Put the target phone into EDL (9008) mode first — usually with a test point, a key combination, or an EDL cable — then connect it with a USB OTG adapter.");
                return;
            }
            if (!UsbIo.requestPermission(getContext(), mgr, dev, 60000)) {
                call.reject("USB permission was not granted. Allow the USB connection, then try again.");
                return;
            }
            UsbIo.Link l = UsbIo.openLink(mgr, dev, 0);
            if (l == null) {
                call.reject("Could not open the USB connection to the phone in EDL mode. Unplug and reconnect the cable, then try again.");
                return;
            }
            UsbStream s = new UsbStream(l);
            SaharaClient sc = new SaharaClient(s);
            int version = sc.hello();
            link = l;
            stream = s;
            sahara = sc;
            JSObject res = new JSObject();
            res.put("connected", true);
            res.put("saharaVersion", version);
            res.put("message", "Connected to the phone in EDL mode (Sahara version " + version + "). Now load the programmer file for this exact phone model.");
            call.resolve(res);
        });
    }

    /**
     * Upload a programmer file (Firehose .mbn/.elf, base64) via Sahara.
     * The file must be the legitimate programmer for this exact phone model.
     */
    @PluginMethod
    public void loadProgrammer(PluginCall call) {
        runAsync(call, () -> {
            if (sahara == null) { call.reject("Not connected to a phone in EDL mode. Tap Connect first."); return; }
            String b64 = call.getString("programmerBase64", "");
            if (b64 == null || b64.isEmpty()) { call.reject("No programmer file was provided. Choose the programmer (.mbn/.elf) for this exact phone model."); return; }
            byte[] programmer = Base64.decode(b64, Base64.DEFAULT);
            if (programmer.length < 1024) { call.reject("The programmer file looks too small (" + programmer.length + " bytes). Choose the correct programmer file for this phone model."); return; }
            boolean ok = sahara.uploadProgrammer(programmer);
            if (!ok) { call.reject("The programmer upload did not complete."); return; }
            firehose = new FirehoseClient(stream);
            programmerLoaded = true;
            JSObject res = new JSObject();
            res.put("loaded", true);
            res.put("programmerBytes", programmer.length);
            res.put("message", "Programmer loaded. The phone is now speaking Firehose — you can configure storage, read device info, and flash partitions.");
            call.resolve(res);
        });
    }

    /** Configure the programmer for storage access (after the programmer is loaded). */
    @PluginMethod
    public void configure(PluginCall call) {
        runAsync(call, () -> {
            if (!programmerLoaded || firehose == null) { call.reject("Load the programmer first."); return; }
            String resp = firehose.configure();
            JSObject res = new JSObject();
            res.put("done", true);
            res.put("response", resp);
            call.resolve(res);
        });
    }

    /** Ask the programmer for storage info. Returns the raw response XML. */
    @PluginMethod
    public void getStorageInfo(PluginCall call) {
        runAsync(call, () -> {
            if (!programmerLoaded || firehose == null) { call.reject("Load the programmer first."); return; }
            String resp = firehose.getStorageInfo();
            JSObject res = new JSObject();
            res.put("response", resp);
            call.resolve(res);
        });
    }

    /**
     * Write a partition image (base64) to the phone. label/startSector/
     * numSectors describe the destination; the data must be exactly
     * numSectors * 512 bytes. WARNING: flashing the wrong file to the
     * wrong partition can brick the phone.
     */
    @PluginMethod
    public void program(PluginCall call) {
        runAsync(call, () -> {
            if (!programmerLoaded || firehose == null) { call.reject("Load the programmer first."); return; }
            String label = call.getString("label", "");
            long startSector = optLong(call, "startSector");
            long numSectors = optLong(call, "numSectors");
            String b64 = call.getString("dataBase64", "");
            if (label.isEmpty() || numSectors <= 0 || b64 == null || b64.isEmpty()) {
                call.reject("Missing partition details or image data. Fill in the partition label, start sector, sector count, and choose the image file.");
                return;
            }
            byte[] data = Base64.decode(b64, Base64.DEFAULT);
            if (data.length != numSectors * 512L) {
                call.reject("The image file is " + data.length + " bytes but the partition size is " + (numSectors * 512L) + " bytes (" + numSectors + " sectors). The image must match the partition size exactly.");
                return;
            }
            String resp = firehose.program(label, startSector, numSectors, data);
            JSObject res = new JSObject();
            res.put("done", true);
            res.put("label", label);
            res.put("response", resp);
            call.resolve(res);
        });
    }

    /** Dump a partition to base64. numSectors * 512 bytes are returned. */
    @PluginMethod
    public void readPartition(PluginCall call) {
        runAsync(call, () -> {
            if (!programmerLoaded || firehose == null) { call.reject("Load the programmer first."); return; }
            String label = call.getString("label", "");
            long startSector = optLong(call, "startSector");
            long numSectors = optLong(call, "numSectors");
            if (label.isEmpty() || numSectors <= 0) {
                call.reject("Missing partition details. Fill in the partition label, start sector, and sector count.");
                return;
            }
            if (numSectors * 512L > 64L * 1024 * 1024) {
                call.reject("That partition is too large to dump through the app (" + (numSectors * 512L / 1024 / 1024) + " MB). Dump smaller partitions (boot, recovery, modem) instead.");
                return;
            }
            byte[] data = firehose.read(label, startSector, numSectors);
            JSObject res = new JSObject();
            res.put("done", true);
            res.put("label", label);
            res.put("bytes", data.length);
            res.put("dataBase64", Base64.encodeToString(data, Base64.NO_WRAP));
            call.resolve(res);
        });
    }

    /** Erase a partition range. */
    @PluginMethod
    public void erase(PluginCall call) {
        runAsync(call, () -> {
            if (!programmerLoaded || firehose == null) { call.reject("Load the programmer first."); return; }
            String label = call.getString("label", "");
            long startSector = optLong(call, "startSector");
            long numSectors = optLong(call, "numSectors");
            if (label.isEmpty() || numSectors <= 0) {
                call.reject("Missing partition details. Fill in the partition label, start sector, and sector count.");
                return;
            }
            String resp = firehose.erase(label, startSector, numSectors);
            JSObject res = new JSObject();
            res.put("done", true);
            res.put("label", label);
            res.put("response", resp);
            call.resolve(res);
        });
    }

    /** Reboot the phone out of EDL mode. */
    @PluginMethod
    public void reset(PluginCall call) {
        runAsync(call, () -> {
            if (firehose == null) { call.reject("Load the programmer first."); return; }
            firehose.reset();
            disconnectQuietly();
            JSObject res = new JSObject();
            res.put("done", true);
            res.put("message", "Reset command sent. The phone should reboot.");
            call.resolve(res);
        });
    }

    /** Close the EDL connection. */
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
        firehose = null;
        sahara = null;
        stream = null;
        programmerLoaded = false;
        if (link != null) { try { link.close(); } catch (Exception ignored) {} link = null; }
    }
}
