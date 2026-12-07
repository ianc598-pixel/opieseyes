package com.opieseyes.app;

/**
 * Buffered byte stream over a USB bulk link. Shared by the Sahara and
 * Firehose clients so no bytes are lost when the protocol switches from
 * Sahara (loading the programmer) to Firehose (talking to the programmer).
 */
public class UsbStream {
    private final UsbIo.Link link;
    private final byte[] buf = new byte[16384];
    private int pos = 0;
    private int len = 0;

    public UsbStream(UsbIo.Link link) {
        this.link = link;
    }

    public int getMaxPacketSize() {
        return link.maxPacketSize;
    }

    private int fillBuffer(int timeoutMs) throws Exception {
        if (pos < len) return len - pos;
        int n = link.read(buf, timeoutMs);
        if (n < 0) throw new Exception("USB read failed");
        pos = 0;
        len = n;
        return n;
    }

    /** Read exactly len bytes, waiting up to timeoutMs. Throws on timeout. */
    public void readExact(byte[] dst, int off, int len, int timeoutMs) throws Exception {
        int got = 0;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (got < len) {
            if (pos < this.len) {
                int take = Math.min(len - got, this.len - pos);
                System.arraycopy(buf, pos, dst, off + got, take);
                pos += take;
                got += take;
            } else {
                int remain = (int) (deadline - System.currentTimeMillis());
                if (remain <= 0) throw new Exception("Timed out reading from the phone");
                fillBuffer(remain);
            }
        }
    }

    /** Read up to dst.length bytes (one bulk transfer worth). Returns bytes read. */
    public int read(byte[] dst, int timeoutMs) throws Exception {
        if (pos < len) {
            int take = Math.min(dst.length, len - pos);
            System.arraycopy(buf, pos, dst, 0, take);
            pos += take;
            return take;
        }
        int n = link.read(dst, timeoutMs);
        if (n < 0) throw new Exception("USB read failed");
        return n;
    }

    /** Write all bytes (chunked to the endpoint max packet size). */
    public void write(byte[] data, int timeoutMs) throws Exception {
        write(data, 0, data.length, timeoutMs);
    }

    public void write(byte[] data, int off, int len, int timeoutMs) throws Exception {
        int sent = 0;
        while (sent < len) {
            int chunk = Math.min(len - sent, link.maxPacketSize);
            int n = link.write(data, off + sent, chunk, timeoutMs);
            if (n < 0) throw new Exception("USB write failed");
            sent += n;
        }
    }
}
