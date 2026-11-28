package com.talal.harmony.engine;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads packets from the tun, relays them through normal (protected) sockets,
 * and does the Drover voice trick on the way out.
 */
public final class Engine {
    final EngineConfig cfg;
    final EngineHost host;

    private volatile FileInputStream tunIn;
    private volatile FileOutputStream tunOut;
    private final Object outLock = new Object();
    private final Object swapLock = new Object();

    private volatile boolean running;
    private Thread readThread;
    private Thread sweepThread;

    final ConcurrentHashMap<Long, UdpFlow> udpFlows = new ConcurrentHashMap<>();
    final ConcurrentHashMap<Long, TcpFlow> tcpFlows = new ConcurrentHashMap<>();

    public Engine(EngineConfig cfg, EngineHost host) {
        this.cfg = cfg;
        this.host = host;
    }

    static long key(int dstIp, int srcPort, int dstPort) {
        return ((dstIp & 0xffffffffL) << 32) | ((long) srcPort << 16) | dstPort;
    }

    public void start(FileInputStream in, FileOutputStream out) {
        tunIn = in;
        tunOut = out;
        running = true;
        readThread = new Thread(this::readLoop, "tun-read");
        readThread.start();
        sweepThread = new Thread(this::sweepLoop, "flow-sweep");
        sweepThread.setDaemon(true);
        sweepThread.start();
    }

    /** Switch to a new tun (after routes changed). Flows keep running. */
    public void swapTun(FileInputStream in, FileOutputStream out) {
        synchronized (swapLock) {
            synchronized (outLock) {
                tunIn = in;
                tunOut = out;
            }
        }
    }

    public void stop() {
        running = false;
        if (readThread != null) readThread.interrupt();
        if (sweepThread != null) sweepThread.interrupt();
        for (UdpFlow f : udpFlows.values()) f.close();
        for (TcpFlow f : tcpFlows.values()) f.abort(false);
        udpFlows.clear();
        tcpFlows.clear();
    }

    public boolean isRunning() { return running; }

    void writeTun(byte[] pkt) {
        synchronized (outLock) {
            try {
                tunOut.write(pkt);
            } catch (IOException e) {
                // tun may be in the middle of a swap; the packet is lost, TCP/apps will retry
            }
        }
    }

    private void readLoop() {
        byte[] buf = new byte[65535];
        while (running) {
            FileInputStream in = tunIn;
            int n;
            try {
                n = in.read(buf);
            } catch (IOException e) {
                if (!running) break;
                if (in != tunIn) continue; // tun was swapped, read from the new one
                host.log("Tun read error: " + e.getMessage());
                sleepQuiet(100);
                continue;
            }
            if (n < 0) {
                if (!running) break;
                if (in != tunIn) continue;
                sleepQuiet(100);
                continue;
            }
            if (n == 0) continue;
            try {
                handlePacket(buf, n);
            } catch (RuntimeException e) {
                host.log("Packet error: " + e);
            }
        }
    }

    private void handlePacket(byte[] b, int n) {
        if (n < 20 || (b[0] >> 4 & 0xf) != 4) return; // IPv4 only
        int ihl = (b[0] & 0xf) * 4;
        int total = Math.min(Packets.u16(b, 2), n);
        if (ihl < 20 || total < ihl) return;
        int fragInfo = Packets.u16(b, 6);
        if ((fragInfo & 0x3fff) != 0) return; // fragmented, ignore
        int proto = b[9] & 0xff;
        int src = Packets.s32(b, 12);
        int dst = Packets.s32(b, 16);
        if (proto == Packets.PROTO_UDP) handleUdp(b, ihl, total, src, dst);
        else if (proto == Packets.PROTO_TCP) handleTcp(b, ihl, total, src, dst);
    }

    // ---------------- UDP ----------------

    private void handleUdp(byte[] b, int ihl, int total, int src, int dst) {
        if (total < ihl + 8) return;
        int srcPort = Packets.u16(b, ihl);
        int dstPort = Packets.u16(b, ihl + 2);
        int dataOff = ihl + 8;
        int dataLen = Math.min(Packets.u16(b, ihl + 4) - 8, total - dataOff);
        if (dataLen < 0) return;
        byte[] data = new byte[dataLen];
        System.arraycopy(b, dataOff, data, 0, dataLen);

        boolean isDns = dst == cfg.fakeDnsIp;
        if (isDns && dstPort != 53) return;

        if (isDns && cfg.blockVoiceIpv6) {
            Dns.Question q = Dns.question(data, dataLen);
            if (q != null && q.type == Dns.TYPE_AAAA && cfg.isVoiceHost(q.name)) {
                byte[] reply = Dns.emptyReply(data, q);
                writeTun(Packets.buildUdp(dst, dstPort, src, srcPort, reply, 0, reply.length));
                return;
            }
        }

        long k = key(dst, srcPort, dstPort);
        UdpFlow f = udpFlows.get(k);
        if (f == null || f.isClosed()) {
            try {
                f = new UdpFlow(this, k, src, srcPort, dst, dstPort, isDns);
            } catch (IOException e) {
                host.log("UDP open failed to " + Packets.ipToString(dst) + ":" + dstPort + " - " + e.getMessage());
                return;
            }
            udpFlows.put(k, f);
            f.startReceiving();
        }
        f.sendFromApp(data);
    }

    /** Called by DNS flows with the upstream answer, before it is given to Discord. */
    void onDnsAnswer(byte[] data, int len) {
        if (!cfg.learnFromDns) return;
        Dns.Question q = Dns.question(data, len);
        if (q == null || !cfg.isVoiceHost(q.name)) return;
        List<Integer> ips = Dns.answerIpv4(data, len);
        List<Cidr> fresh = new ArrayList<>();
        synchronized (cfg.routes) {
            for (int ip : ips) {
                if (covered(ip) || covered(fresh, ip)) continue;
                fresh.add(new Cidr(ip, 24));
            }
        }
        if (fresh.isEmpty()) return;
        host.log("New voice server " + q.name + " -> adding " + fresh);
        synchronized (cfg.routes) { cfg.routes.addAll(fresh); }
        host.onNewRoutes(fresh); // host rebuilds the tun; we wait so Discord's first voice packet is caught
    }

    private boolean covered(int ip) { return covered(cfg.routes, ip); }

    private static boolean covered(List<Cidr> list, int ip) {
        for (Cidr c : list) if (c.contains(ip)) return true;
        return false;
    }

    // ---------------- TCP ----------------

    private void handleTcp(byte[] b, int ihl, int total, int src, int dst) {
        if (total < ihl + 20) return;
        int srcPort = Packets.u16(b, ihl);
        int dstPort = Packets.u16(b, ihl + 2);
        int seq = Packets.s32(b, ihl + 4);
        int ack = Packets.s32(b, ihl + 8);
        int dataOffset = ((b[ihl + 12] >> 4) & 0xf) * 4;
        int flags = b[ihl + 13] & 0x3f;
        int window = Packets.u16(b, ihl + 14);
        if (dataOffset < 20 || ihl + dataOffset > total) return;
        int payloadOff = ihl + dataOffset;
        int payloadLen = total - payloadOff;

        long k = key(dst, srcPort, dstPort);
        TcpFlow f = tcpFlows.get(k);

        if (f == null) {
            if ((flags & Packets.TCP_RST) != 0) return;
            // TCP to the fake DNS (Android "Private DNS" probes on port 853) is refused right away
            if ((flags & Packets.TCP_SYN) != 0 && (flags & Packets.TCP_ACK) == 0 && dst != cfg.fakeDnsIp) {
                int mss = parseMss(b, ihl + 20, ihl + dataOffset);
                f = new TcpFlow(this, k, src, srcPort, dst, dstPort, seq, window, mss);
                tcpFlows.put(k, f);
                f.connect();
            } else {
                // unknown connection: tell the app to give up on it
                int rseq = (flags & Packets.TCP_ACK) != 0 ? ack : 0;
                int rack = seq + payloadLen + ((flags & Packets.TCP_SYN) != 0 ? 1 : 0) + ((flags & Packets.TCP_FIN) != 0 ? 1 : 0);
                writeTun(Packets.buildTcp(dst, dstPort, src, srcPort, rseq, rack, Packets.TCP_RST | Packets.TCP_ACK, 0, 0, null, 0, 0));
            }
            return;
        }
        f.onAppSegment(seq, ack, flags, window, b, payloadOff, payloadLen);
    }

    private static int parseMss(byte[] b, int off, int end) {
        while (off < end) {
            int kind = b[off] & 0xff;
            if (kind == 0) break;
            if (kind == 1) { off++; continue; }
            if (off + 1 >= end) break;
            int len = b[off + 1] & 0xff;
            if (len < 2) break;
            if (kind == 2 && len == 4 && off + 3 < end) return Packets.u16(b, off + 2);
            off += len;
        }
        return 536;
    }

    // ---------------- housekeeping ----------------

    private void sweepLoop() {
        while (running) {
            sleepQuiet(10_000);
            long now = System.currentTimeMillis();
            for (UdpFlow f : udpFlows.values()) {
                if (f.isClosed() || now - f.lastActive > (f.isDns ? 15_000 : 180_000)) {
                    f.close();
                    udpFlows.remove(f.key, f);
                }
            }
            for (TcpFlow f : tcpFlows.values()) {
                if (f.isDone() || now - f.lastActive > 30 * 60_000L) {
                    f.abort(!f.isDone());
                    tcpFlows.remove(f.key, f);
                }
            }
        }
    }

    static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    public int activeFlows() { return udpFlows.size() + tcpFlows.size(); }
}
