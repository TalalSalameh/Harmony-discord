package com.talal.harmony.engine;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;

/** One UDP "connection" from Discord (local port -> server ip:port). */
final class UdpFlow {
    private final Engine engine;
    final long key;
    private final int appIp, appPort, dstIp, dstPort;
    final boolean isDns;
    private final DatagramSocket sock;
    private volatile boolean closed;
    private boolean firstSend = true;
    private int dnsIndex = 0;
    volatile long lastActive = System.currentTimeMillis();

    UdpFlow(Engine engine, long key, int appIp, int appPort, int dstIp, int dstPort, boolean isDns) throws IOException {
        this.engine = engine;
        this.key = key;
        this.appIp = appIp;
        this.appPort = appPort;
        this.dstIp = dstIp;
        this.dstPort = dstPort;
        this.isDns = isDns;
        sock = new DatagramSocket();
        if (!engine.host.protect(sock)) {
            sock.close();
            throw new IOException("protect() failed");
        }
        sock.setSoTimeout(2000);
        if (!isDns) {
            int real = engine.cfg.remapper.map(dstIp);
            sock.connect(new InetSocketAddress(InetAddress.getByAddress(Packets.ipBytes(real)), dstPort));
        }
    }

    boolean isClosed() { return closed; }

    void startReceiving() {
        Thread t = new Thread(this::receiveLoop, "udp-" + Packets.ipToString(dstIp) + ":" + dstPort);
        t.setDaemon(true);
        t.start();
    }

    private InetSocketAddress dnsTarget(int index) throws IOException {
        java.util.List<Integer> list = engine.cfg.upstreamDns;
        int ip = list.isEmpty() ? Packets.parseIp("1.1.1.1") : list.get(index % list.size());
        return new InetSocketAddress(InetAddress.getByAddress(Packets.ipBytes(ip)), 53);
    }

    /** Packet from Discord going out to the internet. Runs on the tun read thread. */
    void sendFromApp(byte[] data) {
        if (closed) return;
        lastActive = System.currentTimeMillis();
        try {
            if (isDns) {
                sock.send(new DatagramPacket(data, data.length, dnsTarget(dnsIndex)));
                return;
            }
            if (firstSend) {
                firstSend = false;
                engine.host.log("UDP " + Packets.ipToString(dstIp) + ":" + dstPort + " first packet " + data.length + " bytes");
                if (engine.cfg.trickEnabled && data.length == 74) {
                    applyTrick();
                }
            }
            sock.send(new DatagramPacket(data, data.length));
        } catch (IOException e) {
            engine.host.log("UDP send failed: " + e.getMessage());
        }
    }

    private static final SecureRandom RNG = new SecureRandom();

    private void sendJunk(int len) throws IOException {
        byte[] b = new byte[len];
        RNG.nextBytes(b);
        sock.send(new DatagramPacket(b, len));
    }

    /** The Drover "direct mode" trick. */
    private void applyTrick() throws IOException {
        byte[] custom = engine.cfg.customPacket;
        if (custom != null && custom.length > 0) sock.send(new DatagramPacket(custom, custom.length));
        switch (engine.cfg.trickMode) {
            case RANDOM:
                for (int i = 0; i < 2; i++) sendJunk(4 + RNG.nextInt(13)); // 4..16 bytes
                break;
            case BURST:
                for (int i = 0; i < 6; i++) sendJunk(1);
                break;
            default: // CLASSIC, the Drover way
                sock.send(new DatagramPacket(new byte[]{0}, 1));
                sock.send(new DatagramPacket(new byte[]{1}, 1));
        }
        engine.host.log("Voice connection to " + Packets.ipToString(dstIp) + ":" + dstPort
                + " - trick applied (" + engine.cfg.trickMode.name().toLowerCase() + ")");
        engine.host.onTrickApplied();
        if (engine.cfg.trickDelayMs > 0) Engine.sleepQuiet(engine.cfg.trickDelayMs);
    }

    private void receiveLoop() {
        byte[] buf = new byte[65535];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        int dnsTries = 0;
        while (!closed) {
            try {
                p.setLength(buf.length);
                sock.receive(p);
            } catch (SocketTimeoutException e) {
                if (isDns && engine.cfg.upstreamDns.size() > 1 && dnsTries++ < 2) {
                    dnsIndex++; // try the next DNS server next time Discord retries
                }
                if (System.currentTimeMillis() - lastActive > (isDns ? 15_000 : 180_000)) break;
                continue;
            } catch (IOException e) {
                break;
            }
            lastActive = System.currentTimeMillis();
            int len = p.getLength();
            if (isDns) engine.onDnsAnswer(buf, len);
            engine.writeTun(Packets.buildUdp(dstIp, dstPort, appIp, appPort, buf, 0, len));
        }
        close();
        engine.udpFlows.remove(key, this);
    }

    void close() {
        closed = true;
        sock.close();
    }
}
