package com.talal.harmony.engine;

import java.util.ArrayList;
import java.util.List;

public final class EngineConfig {
    /** Our address on the tun interface. */
    public int tunIp = Packets.parseIp("10.111.0.1");
    /** Fake DNS server address. Discord sends DNS here, we forward it upstream. */
    public int fakeDnsIp = Packets.parseIp("10.111.0.2");
    /** Real DNS servers to forward to. */
    public List<Integer> upstreamDns = new ArrayList<>();

    /** Do the Drover trick (send 0x00 and 0x01 before the 74-byte voice discovery packet). */
    public boolean trickEnabled = true;
    /**
     * Which junk packets to send before the voice packet:
     * CLASSIC = 0x00 then 0x01 (exactly like Drover)
     * RANDOM  = 2 packets of random bytes (4-16 bytes each)
     * BURST   = 6 one-byte packets with random values
     */
    public enum TrickMode { CLASSIC, RANDOM, BURST }
    public TrickMode trickMode = TrickMode.CLASSIC;

    /** Optional extra packet sent first (like drover-packet.bin). Empty = none. */
    public byte[] customPacket = new byte[0];
    /** Delay after the fake packets, in ms (Drover uses 50). */
    public int trickDelayMs = 50;

    /** Learn voice server IPs from Discord's DNS lookups. */
    public boolean learnFromDns = true;
    /** Hide IPv6 answers for voice hosts, so Discord uses IPv4 (which we route). */
    public boolean blockVoiceIpv6 = true;
    /** Host names that count as Discord voice servers. */
    public String[] voiceHostSuffixes = {".discord.media"};

    /** Routes currently going through the tun (used to know what is new). */
    public final List<Cidr> routes = new ArrayList<>();

    /** Test hook: rewrite the real destination IP. Identity on Android. */
    public IpRemapper remapper = ip -> ip;

    public interface IpRemapper { int map(int ip); }

    public boolean isVoiceHost(String name) {
        String n = name.toLowerCase();
        for (String s : voiceHostSuffixes) {
            if (n.endsWith(s) || n.equals(s.substring(1))) return true;
        }
        return false;
    }
}
