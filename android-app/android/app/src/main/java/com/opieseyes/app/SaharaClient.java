package com.opieseyes.app;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Qualcomm Sahara protocol client (EDL mode, USB VID 0x05c6 PID 0x9008).
 * Implements the Sahara handshake used to load a programmer (Firehose) binary
 * into a Qualcomm device that is in Emergency Download (EDL / 9008) mode.
 *
 * Protocol flow (publicly documented in the edl project and the Sahara spec):
 *   host sends HELLO -> device sends HELLO_RESP (mode 0 = wants an image)
 *   device sends READ_DATA (image id, offset, length) -> host sends those raw bytes
 *   ...repeat until the image is fully sent...
 *   device sends END_IMAGE_TX (status 0 = ok) -> host sends DONE -> device sends DONE_RESP
 *   the programmer is now running and the device speaks the Firehose protocol.
 *
 * The programmer file itself (.mbn / .elf) is device-specific, signed by
 * Qualcomm/the OEM, and is NOT bundled with this app. The caller must supply
 * a legitimate programmer file for the exact phone model. Without it, the
 * handshake cannot complete — this class only implements the protocol.
 */
public class SaharaClient {

    // Sahara commands
    private static final int CMD_HELLO = 0x01;
    private static final int CMD_HELLO_RESP = 0x02;
    private static final int CMD_READ_DATA = 0x03;
    private static final int CMD_END_IMAGE_TX = 0x04;
    private static final int CMD_DONE = 0x05;
    private static final int CMD_DONE_RESP = 0x06;
    private static final int CMD_RESET = 0x07;

    private static final int MODE_IMAGE_TX_PENDING = 0x00;

    private final UsbStream stream;

    public SaharaClient(UsbStream stream) {
        this.stream = stream;
    }

    private static int leInt(byte[] b, int off) {
        return ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    private static void putLeInt(byte[] b, int off, int v) {
        ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(v);
    }

    private static class Packet {
        int cmd;
        byte[] payload;
    }

    private Packet readPacket(int timeoutMs) throws Exception {
        byte[] header = new byte[8];
        stream.readExact(header, 0, 8, timeoutMs);
        Packet p = new Packet();
        p.cmd = leInt(header, 0);
        int len = leInt(header, 4);
        if (len < 8 || len > 1024 * 1024) throw new Exception("Bad Sahara packet length: " + len);
        int payloadLen = len - 8;
        p.payload = new byte[payloadLen];
        if (payloadLen > 0) stream.readExact(p.payload, 0, payloadLen, timeoutMs);
        return p;
    }

    private void sendPacket(int cmd, byte[] payload) throws Exception {
        int len = 8 + (payload == null ? 0 : payload.length);
        byte[] pkt = new byte[len];
        putLeInt(pkt, 0, cmd);
        putLeInt(pkt, 4, len);
        if (payload != null) System.arraycopy(payload, 0, pkt, 8, payload.length);
        stream.write(pkt, 5000);
    }

    /**
     * Send the Sahara HELLO and read the device's HELLO_RESP.
     * Returns the device Sahara version. Throws if the device does not
     * answer or reports a mode we cannot serve.
     */
    public int hello() throws Exception {
        byte[] payload = new byte[32]; // version, min, mode, reserved[6]
        putLeInt(payload, 0, 2);   // version
        putLeInt(payload, 4, 1);   // version_min
        putLeInt(payload, 8, 0);   // mode: image transfer pending
        sendPacket(CMD_HELLO, payload);
        Packet resp = readPacket(10000);
        if (resp.cmd != CMD_HELLO_RESP) {
            throw new Exception("Expected a Sahara hello response, got command " + resp.cmd);
        }
        if (resp.payload.length < 12) throw new Exception("Sahara hello response too short");
        int version = leInt(resp.payload, 0);
        int mode = leInt(resp.payload, 8);
        if (mode != MODE_IMAGE_TX_PENDING) {
            throw new Exception("This phone is in Sahara mode " + mode + ", not image-transfer mode. Only mode 0 (load a programmer) is supported.");
        }
        return version;
    }

    /**
     * Upload a programmer binary (e.g. a Firehose .mbn/.elf) via Sahara.
     * The programmer bytes must come from a legitimate file for this exact
     * phone model, supplied by the user. Returns true when the device
     * accepted the image and answered DONE.
     */
    public boolean uploadProgrammer(byte[] programmer) throws Exception {
        long deadline = System.currentTimeMillis() + 120000;
        while (System.currentTimeMillis() < deadline) {
            int remain = (int) (deadline - System.currentTimeMillis());
            Packet p = readPacket(Math.max(remain, 1000));
            if (p.cmd == CMD_READ_DATA) {
                if (p.payload.length < 12) throw new Exception("Bad READ_DATA packet");
                int offset = leInt(p.payload, 4);
                int length = leInt(p.payload, 8);
                if (offset < 0 || length < 0 || offset + length > programmer.length) {
                    throw new Exception("The phone asked for data outside the programmer file (offset " + offset + ", length " + length + ", file size " + programmer.length + "). The programmer file is wrong for this phone.");
                }
                stream.write(programmer, offset, length, 5000);
            } else if (p.cmd == CMD_END_IMAGE_TX) {
                int status = p.payload.length >= 8 ? leInt(p.payload, 4) : -1;
                if (status != 0) throw new Exception("The phone rejected the programmer image (status " + status + "). The programmer file is wrong for this phone.");
                sendPacket(CMD_DONE, null);
                Packet done = readPacket(10000);
                if (done.cmd != CMD_DONE_RESP) {
                    throw new Exception("Expected DONE_RESP after finishing the upload, got command " + done.cmd);
                }
                return true;
            } else if (p.cmd == CMD_DONE) {
                sendPacket(CMD_DONE_RESP, null);
                return true;
            } else if (p.cmd == CMD_DONE_RESP) {
                return true;
            } else {
                throw new Exception("Unexpected Sahara command " + p.cmd + " while uploading the programmer.");
            }
        }
        throw new Exception("Timed out uploading the programmer to the phone.");
    }

    /** Ask the phone to reset. */
    public void reset() throws Exception {
        sendPacket(CMD_RESET, null);
    }
}
