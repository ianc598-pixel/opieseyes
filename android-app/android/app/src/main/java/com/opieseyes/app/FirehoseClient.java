package com.opieseyes.app;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Qualcomm Firehose protocol client. Used after the Sahara handshake has
 * loaded a programmer (Firehose) binary into a device in EDL mode. The
 * programmer speaks Firehose: the host sends XML commands and the device
 * answers with XML (log messages, then a final response with value="ACK"
 * or value="NAK").
 *
 * Commands implemented: configure, getstorageinfo, program (write a
 * partition), read (dump a partition), erase, power/reset, and a generic
 * raw-XML sender for advanced use.
 *
 * The partition data (firmware) is supplied by the caller as bytes — the
 * app does not bundle firmware. Flashing the wrong file to the wrong
 * partition can brick a phone, so callers must use the correct firmware
 * for the exact phone model.
 */
public class FirehoseClient {

    private final UsbStream stream;
    private int maxPayloadSize = 4096;

    public FirehoseClient(UsbStream stream) {
        this.stream = stream;
    }

    /** Send an XML command to the programmer. */
    public void sendXml(String xml) throws Exception {
        byte[] data = xml.getBytes(StandardCharsets.UTF_8);
        stream.write(data, 5000);
    }

    /**
     * Read XML responses until a final <response .../> element arrives
     * (value="ACK" or "NAK"). Returns the whole accumulated XML text.
     */
    public String readResponse(int timeoutMs) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            int remain = (int) (deadline - System.currentTimeMillis());
            int n = stream.read(chunk, Math.max(remain, 1000));
            if (n > 0) {
                out.write(chunk, 0, n);
                String text = out.toString("UTF-8");
                if (text.contains("<response")) {
                    return text;
                }
            }
        }
        throw new Exception("Timed out waiting for the programmer to answer. Got so far: " + out.toString("UTF-8"));
    }

    /** True if the response XML contains an ACK. */
    public static boolean isAck(String xml) {
        return xml != null && xml.contains("value=\"ACK\"");
    }

    private static String responseValue(String xml) {
        if (xml == null) return "no response";
        int i = xml.indexOf("value=\"");
        if (i < 0) return xml.length() > 200 ? xml.substring(0, 200) : xml;
        int j = xml.indexOf("\"", i + 7);
        return j > 0 ? xml.substring(i + 7, j) : "unknown";
    }

    private void requireAck(String xml, String action) throws Exception {
        if (!isAck(xml)) {
            throw new Exception("The programmer refused to " + action + " (response: " + responseValue(xml) + ").");
        }
    }

    /** Configure the programmer for eMMC/UFS access. Returns the raw response XML. */
    public String configure() throws Exception {
        sendXml("<data><configure MemoryName=\"emmc\" ZlpAwareHost=\"1\" SkipStorageInit=\"0\" SkipWrite=\"0\" Verbose=\"0\" AlwaysValidate=\"0\" MaxPayloadSizeToTargetInBytes=\"4096\" /></data>");
        String resp = readResponse(15000);
        requireAck(resp, "configure the storage");
        // The device may report a larger max payload size; honour it for later transfers.
        int i = resp.indexOf("MaxPayloadSizeToTargetInBytes=\"");
        if (i >= 0) {
            int j = resp.indexOf("\"", i + 31);
            try {
                int v = Integer.parseInt(resp.substring(i + 31, j));
                if (v > 0 && v <= 1024 * 1024) maxPayloadSize = v;
            } catch (Exception ignored) {}
        }
        return resp;
    }

    /** Ask the programmer for storage info. Returns the raw response XML. */
    public String getStorageInfo() throws Exception {
        sendXml("<data><getstorageinfo physical_partition_number=\"0\" /></data>");
        return readResponse(15000);
    }

    /** Send any Firehose XML command and return the response XML. */
    public String sendRawXml(String xml) throws Exception {
        sendXml(xml);
        return readResponse(20000);
    }

    /**
     * Write data to a partition. label/startSector/numSectors describe the
     * destination; data is the partition image bytes (already the right size:
     * numSectors * 512).
     */
    public String program(String label, long startSector, long numSectors, byte[] data) throws Exception {
        String xml = "<data><program SECTOR_SIZE_IN_BYTES=\"512\" file_sector_offset=\"0\" filename=\"\" label=\"" + label
                + "\" num_partition_sectors=\"" + numSectors + "\" physical_partition_number=\"0\" start_sector=\"" + startSector + "\" /></data>";
        sendXml(xml);
        String ack = readResponse(15000);
        requireAck(ack, "start writing partition " + label);
        // Send the raw partition data in chunks.
        int sent = 0;
        while (sent < data.length) {
            int chunk = Math.min(data.length - sent, maxPayloadSize);
            stream.write(data, sent, chunk, 10000);
            sent += chunk;
        }
        String done = readResponse(60000);
        requireAck(done, "finish writing partition " + label);
        return done;
    }

    /**
     * Dump a partition. Returns the raw bytes (numSectors * 512).
     */
    public byte[] read(String label, long startSector, long numSectors) throws Exception {
        String xml = "<data><read SECTOR_SIZE_IN_BYTES=\"512\" file_sector_offset=\"0\" filename=\"\" label=\"" + label
                + "\" num_partition_sectors=\"" + numSectors + "\" physical_partition_number=\"0\" start_sector=\"" + startSector + "\" /></data>";
        sendXml(xml);
        String ack = readResponse(15000);
        requireAck(ack, "start reading partition " + label);
        int total = (int) (numSectors * 512L);
        byte[] data = new byte[total];
        stream.readExact(data, 0, total, 60000);
        String done = readResponse(15000);
        requireAck(done, "finish reading partition " + label);
        return data;
    }

    /** Erase a partition range. */
    public String erase(String label, long startSector, long numSectors) throws Exception {
        String xml = "<data><erase SECTOR_SIZE_IN_BYTES=\"512\" label=\"" + label
                + "\" num_partition_sectors=\"" + numSectors + "\" physical_partition_number=\"0\" start_sector=\"" + startSector + "\" /></data>";
        sendXml(xml);
        String resp = readResponse(30000);
        requireAck(resp, "erase partition " + label);
        return resp;
    }

    /** Reset / reboot the phone. */
    public void reset() throws Exception {
        sendXml("<data><power value=\"reset\" /></data>");
        try { readResponse(10000); } catch (Exception ignored) {}
    }
}
