package com.talal.harmony.engine;

/**
 * Small helpers to read and build raw IPv4 / UDP / TCP packets.
 * IPs are stored as int (big-endian, like on the wire).
 */
public final class Packets {
    private Packets() {}

    public static final int PROTO_TCP = 6;
    public static final int PROTO_UDP = 17;

    public static final int TCP_FIN = 0x01;
    public static final int TCP_SYN = 0x02;
    public static final int TCP_RST = 0x04;
    public static final int TCP_PSH = 0x08;
    public static final int TCP_ACK = 0x10;

    private static int ipId = 1;

    public static int u8(byte[] b, int off) { return b[off] & 0xff; }

    public static int u16(byte[] b, int off) { return ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff); }

    public static int s32(byte[] b, int off) {
        return ((b[off] & 0xff) << 24) | ((b[off + 1] & 0xff) << 16) | ((b[off + 2] & 0xff) << 8) | (b[off + 3] & 0xff);
    }

    public static void put16(byte[] b, int off, int v) { b[off] = (byte) (v >>> 8); b[off + 1] = (byte) v; }

    public static void put32(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24); b[off + 1] = (byte) (v >>> 16); b[off + 2] = (byte) (v >>> 8); b[off + 3] = (byte) v;
    }

    public static String ipToString(int ip) {
        return ((ip >>> 24) & 0xff) + "." + ((ip >>> 16) & 0xff) + "." + ((ip >>> 8) & 0xff) + "." + (ip & 0xff);
    }

    public static int parseIp(String s) {
        String[] p = s.trim().split("\\.");
        if (p.length != 4) throw new IllegalArgumentException("Bad IP: " + s);
        int ip = 0;
        for (String x : p) {
            int v = Integer.parseInt(x);
            if (v < 0 || v > 255) throw new IllegalArgumentException("Bad IP: " + s);
            ip = (ip << 8) | v;
        }
        return ip;
    }

    public static byte[] ipBytes(int ip) { return new byte[]{(byte) (ip >>> 24), (byte) (ip >>> 16), (byte) (ip >>> 8), (byte) ip}; }

    public static int ipFromBytes(byte[] a) { return s32(a, 0); }

    /** Standard internet checksum, with an optional starting sum (for pseudo headers). */
    public static int checksum(long sum, byte[] b, int off, int len) {
        int i = off, end = off + len;
        while (i + 1 < end) { sum += ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff); i += 2; }
        if (i < end) sum += (b[i] & 0xff) << 8;
        while ((sum >> 16) != 0) sum = (sum & 0xffff) + (sum >> 16);
        return (int) (~sum & 0xffff);
    }

    private static long pseudoSum(int src, int dst, int proto, int len) {
        return ((src >>> 16) & 0xffff) + (src & 0xffff) + ((dst >>> 16) & 0xffff) + (dst & 0xffff) + proto + len;
    }

    private static void writeIpHeader(byte[] p, int totalLen, int proto, int src, int dst) {
        p[0] = 0x45; p[1] = 0;
        put16(p, 2, totalLen);
        int id;
        synchronized (Packets.class) { id = ipId++ & 0xffff; }
        put16(p, 4, id);
        put16(p, 6, 0x4000); // don't fragment
        p[8] = 64; p[9] = (byte) proto;
        put16(p, 10, 0);
        put32(p, 12, src); put32(p, 16, dst);
        put16(p, 10, checksum(0, p, 0, 20));
    }

    public static byte[] buildUdp(int src, int srcPort, int dst, int dstPort, byte[] data, int off, int len) {
        int total = 20 + 8 + len;
        byte[] p = new byte[total];
        writeIpHeader(p, total, PROTO_UDP, src, dst);
        put16(p, 20, srcPort); put16(p, 22, dstPort); put16(p, 24, 8 + len); put16(p, 26, 0);
        System.arraycopy(data, off, p, 28, len);
        int c = checksum(pseudoSum(src, dst, PROTO_UDP, 8 + len), p, 20, 8 + len);
        put16(p, 26, c == 0 ? 0xffff : c);
        return p;
    }

    /** Builds a TCP segment. If mss > 0 an MSS option is added (used on SYN-ACK). */
    public static byte[] buildTcp(int src, int srcPort, int dst, int dstPort, int seq, int ack, int flags, int window,
                                  int mss, byte[] data, int off, int len) {
        int optLen = mss > 0 ? 4 : 0;
        int tcpLen = 20 + optLen + len;
        int total = 20 + tcpLen;
        byte[] p = new byte[total];
        writeIpHeader(p, total, PROTO_TCP, src, dst);
        int t = 20;
        put16(p, t, srcPort); put16(p, t + 2, dstPort);
        put32(p, t + 4, seq); put32(p, t + 8, ack);
        p[t + 12] = (byte) (((20 + optLen) / 4) << 4);
        p[t + 13] = (byte) flags;
        put16(p, t + 14, window);
        put16(p, t + 16, 0); put16(p, t + 18, 0);
        if (mss > 0) { p[t + 20] = 2; p[t + 21] = 4; put16(p, t + 22, mss); }
        if (len > 0) System.arraycopy(data, off, p, t + 20 + optLen, len);
        put16(p, t + 16, checksum(pseudoSum(src, dst, PROTO_TCP, tcpLen), p, t, tcpLen));
        return p;
    }
}
