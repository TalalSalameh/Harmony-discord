package com.talal.harmony.engine;

import java.util.ArrayList;
import java.util.List;

/** Just enough DNS parsing to read the question and the IPv4 answers. */
public final class Dns {
    private Dns() {}

    public static final int TYPE_A = 1;
    public static final int TYPE_AAAA = 28;

    public static final class Question {
        public final String name;
        public final int type;
        /** Offset right after the question section. */
        public final int end;

        Question(String name, int type, int end) { this.name = name; this.type = type; this.end = end; }
    }

    /** Reads the first question, or null if the message looks broken. */
    public static Question question(byte[] m, int len) {
        try {
            if (len < 12 || Packets.u16(m, 4) < 1) return null;
            StringBuilder sb = new StringBuilder();
            int end = readName(m, len, 12, sb, 0);
            if (end < 0 || end + 4 > len) return null;
            return new Question(sb.toString(), Packets.u16(m, end), end + 4);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Reads a (possibly compressed) name at off. Returns the offset after it, or -1. */
    private static int readName(byte[] m, int len, int off, StringBuilder out, int depth) {
        if (depth > 10) return -1;
        while (true) {
            if (off >= len) return -1;
            int l = m[off] & 0xff;
            if (l == 0) return off + 1;
            if ((l & 0xc0) == 0xc0) {
                if (off + 1 >= len) return -1;
                int ptr = ((l & 0x3f) << 8) | (m[off + 1] & 0xff);
                if (readName(m, len, ptr, out, depth + 1) < 0) return -1;
                return off + 2;
            }
            if (off + 1 + l > len) return -1;
            if (out.length() > 0) out.append('.');
            for (int i = 0; i < l; i++) out.append((char) (m[off + 1 + i] & 0xff));
            off += 1 + l;
        }
    }

    /** All IPv4 addresses in the answer section. */
    public static List<Integer> answerIpv4(byte[] m, int len) {
        List<Integer> ips = new ArrayList<>();
        try {
            Question q = question(m, len);
            if (q == null) return ips;
            int an = Packets.u16(m, 6);
            int off = q.end;
            for (int i = 0; i < an; i++) {
                off = readName(m, len, off, new StringBuilder(), 0);
                if (off < 0 || off + 10 > len) break;
                int type = Packets.u16(m, off);
                int rdlen = Packets.u16(m, off + 8);
                off += 10;
                if (off + rdlen > len) break;
                if (type == TYPE_A && rdlen == 4) ips.add(Packets.s32(m, off));
                off += rdlen;
            }
        } catch (RuntimeException ignored) {
        }
        return ips;
    }

    /** Builds an empty "no records" answer to a query (used to hide IPv6 for voice hosts). */
    public static byte[] emptyReply(byte[] query, Question q) {
        byte[] r = new byte[q.end];
        System.arraycopy(query, 0, r, 0, q.end);
        r[2] = (byte) (0x80 | (query[2] & 0x79)); // QR=1, keep opcode and RD
        r[3] = (byte) 0x80;                       // RA=1, RCODE=0
        Packets.put16(r, 4, 1);
        Packets.put16(r, 6, 0);
        Packets.put16(r, 8, 0);
        Packets.put16(r, 10, 0);
        return r;
    }
}
