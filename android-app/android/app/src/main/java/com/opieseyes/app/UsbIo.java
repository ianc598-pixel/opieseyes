package com.opieseyes.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Shared USB Host (OTG) helper for the OpiesEyes phone-tools plugins.
 * Finds USB devices, requests the Android USB permission, and opens a bulk
 * in/out link to a device interface.
 */
public class UsbIo {

    public static final String ACTION_USB_PERMISSION = "com.opieseyes.app.USB_PERMISSION";

    /** A claimed USB interface with its bulk endpoints. */
    public static class Link implements Closeable {
        public final UsbDevice device;
        public final UsbDeviceConnection conn;
        public final UsbEndpoint epIn;
        public final UsbEndpoint epOut;
        public final int maxPacketSize;

        public Link(UsbDevice device, UsbDeviceConnection conn, UsbEndpoint epIn, UsbEndpoint epOut) {
            this.device = device;
            this.conn = conn;
            this.epIn = epIn;
            this.epOut = epOut;
            this.maxPacketSize = Math.max(epIn.getMaxPacketSize(), epOut.getMaxPacketSize());
        }

        /** Write all bytes to the bulk OUT endpoint. Returns bytes written or negative on error. */
        public int write(byte[] data, int timeoutMs) {
            return conn.bulkTransfer(epOut, data, data.length, timeoutMs);
        }

        /** Write a slice of bytes to the bulk OUT endpoint. */
        public int write(byte[] data, int off, int len, int timeoutMs) {
            byte[] chunk = new byte[len];
            System.arraycopy(data, off, chunk, 0, len);
            return conn.bulkTransfer(epOut, chunk, len, timeoutMs);
        }

        /** Read up to buf.length bytes from the bulk IN endpoint. Returns bytes read or negative on error/timeout. */
        public int read(byte[] buf, int timeoutMs) {
            return conn.bulkTransfer(epIn, buf, buf.length, timeoutMs);
        }

        /** Read exactly len bytes (looping until filled, timeout, or error). Returns bytes read or negative on error. */
        public int readExact(byte[] buf, int off, int len, int timeoutMs) {
            int total = 0;
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (total < len) {
                int remain = (int) (deadline - System.currentTimeMillis());
                if (remain <= 0) return total == 0 ? -1 : total;
                byte[] tmp = new byte[len - total];
                int n = conn.bulkTransfer(epIn, tmp, tmp.length, remain);
                if (n < 0) return total == 0 ? -1 : total;
                System.arraycopy(tmp, 0, buf, off + total, n);
                total += n;
            }
            return total;
        }

        @Override
        public void close() {
            try { conn.close(); } catch (Exception ignored) {}
        }
    }

    /** Find a USB device by vendor/product id. Returns null if not attached. */
    public static UsbDevice findDevice(UsbManager mgr, int vendorId, int productId) {
        HashMap<String, UsbDevice> map = mgr.getDeviceList();
        for (UsbDevice d : map.values()) {
            if (d.getVendorId() == vendorId && d.getProductId() == productId) return d;
        }
        return null;
    }

    /** List all attached USB devices (for the device picker). */
    public static List<UsbDevice> listAllDevices(UsbManager mgr) {
        return new ArrayList<>(mgr.getDeviceList().values());
    }

    /** Does this device expose an ADB interface (class 0xFF, subclass 0x42, protocol 0x01)? */
    public static boolean hasAdbInterface(UsbDevice dev) {
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface itf = dev.getInterface(i);
            if (itf.getInterfaceClass() == 0xFF && itf.getInterfaceSubclass() == 0x42 && itf.getInterfaceProtocol() == 0x01) {
                return true;
            }
        }
        return false;
    }

    /** Find the ADB interface index, or -1. */
    public static int findAdbInterface(UsbDevice dev) {
        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface itf = dev.getInterface(i);
            if (itf.getInterfaceClass() == 0xFF && itf.getInterfaceSubclass() == 0x42 && itf.getInterfaceProtocol() == 0x01) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Request USB permission for a device. Blocks (off the UI thread) until the user
     * answers the system dialog or the timeout elapses. Returns true if granted.
     */
    public static boolean requestPermission(final Context ctx, UsbManager mgr, UsbDevice dev, int timeoutMs) {
        if (mgr.hasPermission(dev)) return true;
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] granted = new boolean[]{false};
        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (ACTION_USB_PERMISSION.equals(intent.getAction())) {
                    synchronized (intent) {
                        granted[0] = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                    }
                    latch.countDown();
                }
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            ctx.registerReceiver(receiver, filter);
        }
        try {
            Intent intent = new Intent(ACTION_USB_PERMISSION);
            intent.setPackage(ctx.getPackageName());
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, intent, PendingIntent.FLAG_MUTABLE);
            mgr.requestPermission(dev, pi);
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        } finally {
            try { ctx.unregisterReceiver(receiver); } catch (Exception ignored) {}
        }
        return granted[0];
    }

    /**
     * Open a bulk link to the given interface index of a device (after permission).
     * Returns null if the interface or its bulk endpoints cannot be claimed.
     */
    public static Link openLink(UsbManager mgr, UsbDevice dev, int interfaceIndex) {
        if (interfaceIndex < 0 || interfaceIndex >= dev.getInterfaceCount()) return null;
        UsbInterface itf = dev.getInterface(interfaceIndex);
        UsbEndpoint epIn = null, epOut = null;
        for (int i = 0; i < itf.getEndpointCount(); i++) {
            UsbEndpoint ep = itf.getEndpoint(i);
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) epIn = ep;
                else epOut = ep;
            }
        }
        if (epIn == null || epOut == null) return null;
        UsbDeviceConnection conn = mgr.openDevice(dev);
        if (conn == null) return null;
        if (!conn.claimInterface(itf, true)) {
            conn.close();
            return null;
        }
        return new Link(dev, conn, epIn, epOut);
    }
}
