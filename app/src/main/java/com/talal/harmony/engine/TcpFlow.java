package com.talal.harmony.engine;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.Random;

/**
 * A tiny TCP "stack" for one connection: it talks TCP to Discord on the tun side
 * and uses a normal Java Socket to the real server. Nothing is changed in TCP traffic;
 * this only exists because voice servers also get a TCP (websocket) connection.
 */
final class TcpFlow {
    private static final int OUR_WINDOW = 65535;
    private static final int OUR_MSS = 1460;
    private static final Random RNG = new Random();

    private enum State { CONNECTING, SYN_RCVD, ESTABLISHED }

    private final Engine engine;
    final long key;
    private final int appIp, appPort, dstIp, dstPort;
    private final int appMss;

    private final Object lock = new Object();
    private State state = State.CONNECTING;
    private Socket sock;
    private OutputStream out;

    private int appNext;      // next byte we expect from Discord
    private final int myIsn;
    private int myNext;       // next sequence number we will send
    private int appAcked;     // everything before this was acked by Discord
    private int appWindow;
    private long lastAckProgress = System.currentTimeMillis();
    private long rto = 1000;

    // bytes sent to Discord but not acked yet (starts at appAcked)
    private byte[] unacked = new byte[8192];
    private int unackedLen = 0;

    private boolean appFin, finSent, finAcked;
    private volatile boolean done;
    volatile long lastActive = System.currentTimeMillis();

    TcpFlow(Engine engine, long key, int appIp, int appPort, int dstIp, int dstPort, int appSeq, int window, int mss) {
        this.engine = engine;
        this.key = key;
        this.appIp = appIp;
        this.appPort = appPort;
        this.dstIp = dstIp;
        this.dstPort = dstPort;
        this.appNext = appSeq + 1;
        this.appWindow = window;
        this.appMss = Math.max(100, Math.min(mss, OUR_MSS));
        this.myIsn = RNG.nextInt();
        this.myNext = myIsn + 1;
        this.appAcked = myIsn + 1;
    }

    boolean isDone() { return done; }

    private void send(int flags, byte[] data, int off, int len, int seq) {
        int mss = (flags & Packets.TCP_SYN) != 0 ? OUR_MSS : 0;
        engine.writeTun(Packets.buildTcp(dstIp, dstPort, appIp, appPort, seq, appNext, flags, OUR_WINDOW, mss, data, off, len));
    }

    private void sendAck() { send(Packets.TCP_ACK, null, 0, 0, myNext); }

    private void sendSynAck() { send(Packets.TCP_SYN | Packets.TCP_ACK, null, 0, 0, myIsn); }

    void connect() {
        Thread t = new Thread(() -> {
            Socket s = new Socket();
            try {
                // A new Socket has no file descriptor until bind/connect, and protect() needs one.
                s.bind(new InetSocketAddress(0));
                if (!engine.host.protect(s)) throw new IOException("protect() failed");
                int real = engine.cfg.remapper.map(dstIp);
                s.connect(new InetSocketAddress(InetAddress.getByAddress(Packets.ipBytes(real)), dstPort), 10_000);
                s.setTcpNoDelay(true);
                s.setSoTimeout(500);
            } catch (IOException e) {
                engine.host.log("TCP connect failed " + Packets.ipToString(dstIp) + ":" + dstPort + " - " + e.getMessage());
                try { s.close(); } catch (IOException ignored) {}
                synchronized (lock) {
                    done = true;
                    engine.writeTun(Packets.buildTcp(dstIp, dstPort, appIp, appPort, 0, appNext,
                            Packets.TCP_RST | Packets.TCP_ACK, 0, 0, null, 0, 0));
                }
                engine.tcpFlows.remove(key, this);
                return;
            }
            InputStream in;
            synchronized (lock) {
                if (done) { try { s.close(); } catch (IOException ignored) {} return; }
                sock = s;
                try {
                    out = s.getOutputStream();
                    in = s.getInputStream();
                } catch (IOException e) {
                    abortLocked(true);
                    return;
                }
                state = State.SYN_RCVD;
                sendSynAck();
            }
            readLoop(in);
        }, "tcp-" + Packets.ipToString(dstIp) + ":" + dstPort);
        t.setDaemon(true);
        t.start();
    }

    /** Server -> Discord. */
    private void readLoop(InputStream in) {
        byte[] buf = new byte[OUR_MSS];
        boolean eof = false;
        try {
            while (!done) {
                int allowed;
                synchronized (lock) {
                    maybeRetransmit();
                    int inflight = myNext - appAcked;
                    allowed = Math.min(appWindow, OUR_WINDOW) - inflight;
                    if (eof) {
                        if (finAcked && appFin) { finish(); return; }
                        lock.wait(200);
                        continue;
                    }
                    if (allowed <= 0) {
                        lock.wait(200);
                        continue;
                    }
                }
                int n;
                try {
                    n = in.read(buf, 0, Math.min(allowed, appMss));
                } catch (SocketTimeoutException e) {
                    continue;
                }
                synchronized (lock) {
                    if (done) return;
                    lastActive = System.currentTimeMillis();
                    if (n < 0) {
                        eof = true;
                        send(Packets.TCP_FIN | Packets.TCP_ACK, null, 0, 0, myNext);
                        myNext += 1;
                        finSent = true;
                        if (appFin && finAcked) { finish(); return; }
                        continue;
                    }
                    if (myNext == appAcked) lastAckProgress = System.currentTimeMillis();
                    addUnacked(buf, n);
                    send(Packets.TCP_ACK | Packets.TCP_PSH, buf, 0, n, myNext);
                    myNext += n;
                }
            }
        } catch (IOException e) {
            synchronized (lock) { abortLocked(true); }
        } catch (InterruptedException e) {
            synchronized (lock) { abortLocked(false); }
        }
    }

    private void addUnacked(byte[] data, int n) {
        if (unackedLen + n > unacked.length) {
            byte[] bigger = new byte[Math.max(unacked.length * 2, unackedLen + n)];
            System.arraycopy(unacked, 0, bigger, 0, unackedLen);
            unacked = bigger;
        }
        System.arraycopy(data, 0, unacked, unackedLen, n);
        unackedLen += n;
    }

    /** Resend unacked data if Discord has not acked anything for a while. Call with lock held. */
    private void maybeRetransmit() {
        int inflight = myNext - appAcked;
        if (inflight <= 0) { rto = 1000; return; }
        long now = System.currentTimeMillis();
        if (now - lastAckProgress < rto) return;
        lastAckProgress = now;
        rto = Math.min(rto * 2, 16_000);
        int off = 0;
        int limit = Math.min(unackedLen, Math.max(appWindow, appMss));
        while (off < limit) {
            int n = Math.min(appMss, limit - off);
            send(Packets.TCP_ACK | Packets.TCP_PSH, unacked, off, n, appAcked + off);
            off += n;
        }
        if (finSent && !finAcked) {
            send(Packets.TCP_FIN | Packets.TCP_ACK, null, 0, 0, myNext - 1);
        }
    }

    /** Discord -> server. Runs on the tun read thread. */
    void onAppSegment(int seq, int ack, int flags, int window, byte[] b, int off, int len) {
        byte[] toWrite = null;
        boolean shutdownOut = false;
        OutputStream o;
        synchronized (lock) {
            if (done) return;
            lastActive = System.currentTimeMillis();
            if ((flags & Packets.TCP_RST) != 0) { abortLocked(false); return; }
            if ((flags & Packets.TCP_SYN) != 0) {
                if (state == State.SYN_RCVD) sendSynAck();
                return;
            }
            if (state == State.CONNECTING) return;

            if ((flags & Packets.TCP_ACK) != 0) {
                int advance = ack - appAcked;
                if (advance > 0 && ack - myNext <= 0) {
                    int dataAcked = Math.min(advance, unackedLen);
                    System.arraycopy(unacked, dataAcked, unacked, 0, unackedLen - dataAcked);
                    unackedLen -= dataAcked;
                    appAcked = ack;
                    lastAckProgress = System.currentTimeMillis();
                    rto = 1000;
                }
                if (finSent && ack == myNext) finAcked = true;
                state = State.ESTABLISHED;
                appWindow = window;
                lock.notifyAll();
            }

            if (len > 0) {
                if (seq == appNext && !appFin) {
                    toWrite = new byte[len];
                    System.arraycopy(b, off, toWrite, 0, len);
                    appNext += len;
                }
                // in-order data is acked after it is written; old or out-of-order data gets a duplicate ack
                if (toWrite == null) sendAck();
            }
            if ((flags & Packets.TCP_FIN) != 0 && !appFin && seq + len == appNext) {
                appFin = true;
                appNext += 1;
                shutdownOut = true;
            }
            o = out;
        }

        if (toWrite != null) {
            try {
                o.write(toWrite);
                o.flush();
            } catch (IOException e) {
                synchronized (lock) { abortLocked(true); }
                return;
            }
        }
        synchronized (lock) {
            if (done) return;
            if (toWrite != null || shutdownOut) sendAck();
            if (shutdownOut) {
                try { sock.shutdownOutput(); } catch (IOException ignored) {}
            }
            if (appFin && finAcked) finish();
        }
    }

    private void finish() {
        done = true;
        try { if (sock != null) sock.close(); } catch (IOException ignored) {}
        engine.tcpFlows.remove(key, this);
        lock.notifyAll();
    }

    private void abortLocked(boolean sendRst) {
        if (done) return;
        if (sendRst) {
            engine.writeTun(Packets.buildTcp(dstIp, dstPort, appIp, appPort, myNext, appNext,
                    Packets.TCP_RST | Packets.TCP_ACK, 0, 0, null, 0, 0));
        }
        finish();
    }

    void abort(boolean sendRst) {
        synchronized (lock) { abortLocked(sendRst); }
    }
}
