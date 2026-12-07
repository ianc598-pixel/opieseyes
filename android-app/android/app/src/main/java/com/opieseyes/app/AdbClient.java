package com.opieseyes.app;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.HashMap;
import java.util.Map;

/**
 * Minimal ADB protocol client over a USB Host bulk link.
 * Implements: CNXN handshake, RSA AUTH (token signing + public-key exchange),
 * OPEN/WRTE/OKAY/CLSE shell streams. Used to run shell commands on a target
 * Android phone connected by USB OTG.
 *
 * Protocol reference: the public ADB wire protocol (docs in the Android
 * Open Source Project, system/core/adb). No code was copied from any
 * third-party ADB implementation; this is a clean-room implementation of
 * the documented message framing.
 */
public class AdbClient {

    // ADB command words (little-endian ASCII).
    private static final int CMD_CNXN = 0x4e584e43; // "CNXN"
    private static final int CMD_AUTH = 0x48545541; // "AUTH"
    private static final int CMD_OPEN = 0x4e45504f; // "OPEN"
    private static final int CMD_OKAY = 0x59414b4f; // "OKAY"
    private static final int CMD_CLSE = 0x45534c43; // "CLSE"
    private static final int CMD_WRTE = 0x45545257; // "WRTE"

    private static final int ADB_VERSION = 0x01000000;
    private static final int MAX_DATA = 4096;
    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_RSA_PUBLIC_KEY = 3;

    private final UsbIo.Link link;
    private final Context ctx;
    private int nextLocalId = 1;
    private String deviceBanner = "";

    public AdbClient(Context ctx, UsbIo.Link link) {
        this.ctx = ctx;
        this.link = link;
    }

    public String getDeviceBanner() { return deviceBanner; }

    // ---------- low-level message framing ----------

    private static int leInt(byte[] b, int off) {
        return ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    private static void putLeInt(byte[] b, int off, int v) {
        ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(v);
    }

    private static int checksum(byte[] data) {
        long sum = 0;
        for (byte b : data) sum += (b & 0xFF);
        return (int) (sum & 0xFFFFFFFFL);
    }

    private void sendMessage(int cmd, int arg0, int arg1, byte[] data) throws Exception {
        byte[] header = new byte[24];
        putLeInt(header, 0, cmd);
        putLeInt(header, 4, arg0);
        putLeInt(header, 8, arg1);
        putLeInt(header, 12, data == null ? 0 : data.length);
        putLeInt(header, 16, data == null ? 0 : checksum(data));
        putLeInt(header, 20, cmd ^ 0xFFFFFFFF);
        if (link.write(header, 5000) < 0) throw new Exception("USB write failed (header)");
        if (data != null && data.length > 0) {
            if (link.write(data, 5000) < 0) throw new Exception("USB write failed (data)");
        }
    }

    private static class Msg {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private Msg readMessage(int timeoutMs) throws Exception {
        byte[] header = new byte[24];
        int n = link.readExact(header, 0, 24, timeoutMs);
        if (n < 24) throw new Exception("USB read timeout waiting for ADB message");
        Msg m = new Msg();
        m.cmd = leInt(header, 0);
        m.arg0 = leInt(header, 4);
        m.arg1 = leInt(header, 8);
        int len = leInt(header, 12);
        if (len < 0 || len > 1024 * 1024) throw new Exception("Bad ADB message length: " + len);
        m.data = new byte[len];
        if (len > 0) {
            int r = link.readExact(m.data, 0, len, timeoutMs);
            if (r < len) throw new Exception("USB read timeout waiting for ADB message data");
        }
        return m;
    }

    // ---------- RSA key for ADB authorisation ----------

    private static class AdbKey {
        PrivateKey priv;
        String pubString; // base64 ssh blob + " unknown@host"
    }

    private AdbKey loadOrCreateKey() throws Exception {
        File privFile = new File(ctx.getFilesDir(), "adbkey");
        File pubFile = new File(ctx.getFilesDir(), "adbkey.pub");
        if (privFile.exists() && pubFile.exists()) {
            try {
                byte[] privBytes = readAll(privFile);
                byte[] pubBytes = readAll(pubFile);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(privBytes));
                // Validate the public key parses as X.509.
                kf.generatePublic(new X509EncodedKeySpec(pubBytes));
                AdbKey k = new AdbKey();
                k.priv = priv;
                k.pubString = buildAdbPublicKeyString(kf.generatePublic(new X509EncodedKeySpec(pubBytes)));
                return k;
            } catch (Exception e) {
                privFile.delete();
                pubFile.delete();
            }
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        try (FileOutputStream out = new FileOutputStream(privFile)) {
            out.write(kp.getPrivate().getEncoded());
        }
        try (FileOutputStream out = new FileOutputStream(pubFile)) {
            out.write(kp.getPublic().getEncoded());
        }
        AdbKey k = new AdbKey();
        k.priv = kp.getPrivate();
        k.pubString = buildAdbPublicKeyString(kp.getPublic());
        return k;
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toByteArray();
    }

    /** Build the ADB public-key string: base64(ssh-rsa blob) + " unknown@host". */
    private static String buildAdbPublicKeyString(PublicKey pub) throws Exception {
        RSAPublicKey rsa = (RSAPublicKey) pub;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeSshString(out, "ssh-rsa".getBytes("UTF-8"));
        writeSshMpint(out, rsa.getPublicExponent());
        writeSshMpint(out, rsa.getModulus());
        String b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        return b64 + " unknown@host";
    }

    private static void writeSshString(ByteArrayOutputStream out, byte[] s) throws Exception {
        out.write(new byte[]{(byte) (s.length >>> 24), (byte) (s.length >>> 16), (byte) (s.length >>> 8), (byte) s.length});
        out.write(s);
    }

    private static void writeSshMpint(ByteArrayOutputStream out, BigInteger v) throws Exception {
        byte[] b = v.toByteArray();
        writeSshString(out, b);
    }

    // ---------- connect / auth ----------

    /** Perform the CNXN handshake (with RSA AUTH if the device asks). Returns the device banner. */
    public String connect() throws Exception {
        byte[] hello = "host::\0".getBytes("UTF-8");
        sendMessage(CMD_CNXN, ADB_VERSION, MAX_DATA, hello);
        AdbKey key = null;
        long deadline = System.currentTimeMillis() + 30000;
        while (System.currentTimeMillis() < deadline) {
            Msg m = readMessage(10000);
            if (m.cmd == CMD_CNXN) {
                deviceBanner = m.data == null ? "" : new String(m.data, "UTF-8");
                return deviceBanner;
            } else if (m.cmd == CMD_AUTH) {
                if (key == null) key = loadOrCreateKey();
                if (m.arg0 == AUTH_TOKEN) {
                    Signature sig = Signature.getInstance("SHA1withRSA");
                    sig.initSign(key.priv);
                    sig.update(m.data);
                    byte[] signature = sig.sign();
                    sendMessage(CMD_AUTH, AUTH_SIGNATURE, 0, signature);
                } else if (m.arg0 == AUTH_RSA_PUBLIC_KEY) {
                    byte[] pub = (key.pubString + "\0").getBytes("UTF-8");
                    sendMessage(CMD_AUTH, AUTH_RSA_PUBLIC_KEY, 0, pub);
                } else {
                    throw new Exception("Unknown AUTH type: " + m.arg0);
                }
            } else {
                throw new Exception("Unexpected ADB message during connect: " + Integer.toHexString(m.cmd));
            }
        }
        throw new Exception("Timed out waiting for the phone to accept the connection. Check the phone screen for the 'Allow USB debugging?' prompt and tap Allow.");
    }

    // ---------- shell streams ----------

    /**
     * Run a shell command on the target phone and return its stdout.
     * Returns whatever output arrived before the stream closed or timed out.
     */
    public String execShell(String command, int timeoutMs) throws Exception {
        int localId = nextLocalId++;
        byte[] payload = ("shell:" + command + "\0").getBytes("UTF-8");
        sendMessage(CMD_OPEN, localId, 0, payload);
        int remoteId = -1;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            int remain = (int) (deadline - System.currentTimeMillis());
            if (remain <= 0) break;
            Msg m;
            try {
                m = readMessage(Math.min(remain, 10000));
            } catch (Exception e) {
                break; // timeout: return what we have
            }
            if (m.cmd == CMD_OKAY && remoteId == -1) {
                remoteId = m.arg0;
            } else if (m.cmd == CMD_WRTE) {
                if (m.data != null && m.data.length > 0) out.write(m.data, 0, m.data.length);
                sendMessage(CMD_OKAY, localId, m.arg0, null);
            } else if (m.cmd == CMD_CLSE) {
                break;
            }
        }
        try { sendMessage(CMD_CLSE, localId, Math.max(remoteId, 0), null); } catch (Exception ignored) {}
        return out.toString("UTF-8");
    }

    /** Run a command that reboots the phone (returns immediately; the stream will close). */
    public void execReboot(String command) throws Exception {
        try { execShell(command, 4000); } catch (Exception ignored) {}
    }

    /** Parse `getprop` output into a key/value map. */
    public Map<String, String> getProperties() throws Exception {
        String raw = execShell("getprop", 15000);
        Map<String, String> map = new HashMap<>();
        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.startsWith("[") && line.contains("]: [") && line.endsWith("]")) {
                int sep = line.indexOf("]: [");
                String k = line.substring(1, sep);
                String v = line.substring(sep + 4, line.length() - 1);
                map.put(k, v);
            }
        }
        return map;
    }

    public void close() {
        try { link.close(); } catch (Exception ignored) {}
    }
}
