package com.talal.harmony.engine;

/** An IPv4 range like 66.22.192.0/18. */
public final class Cidr {
    public final int network;
    public final int prefix;

    public Cidr(int ip, int prefix) {
        if (prefix < 0 || prefix > 32) throw new IllegalArgumentException("Bad prefix: " + prefix);
        this.prefix = prefix;
        this.network = ip & mask(prefix);
    }

    public static Cidr parse(String s) {
        s = s.trim();
        int slash = s.indexOf('/');
        if (slash < 0) return new Cidr(Packets.parseIp(s), 32);
        return new Cidr(Packets.parseIp(s.substring(0, slash)), Integer.parseInt(s.substring(slash + 1).trim()));
    }

    private static int mask(int prefix) { return prefix == 0 ? 0 : (int) (0xffffffffL << (32 - prefix)); }

    public boolean contains(int ip) { return (ip & mask(prefix)) == network; }

    public String address() { return Packets.ipToString(network); }

    @Override public String toString() { return address() + "/" + prefix; }

    @Override public boolean equals(Object o) {
        return o instanceof Cidr && ((Cidr) o).network == network && ((Cidr) o).prefix == prefix;
    }

    @Override public int hashCode() { return network * 31 + prefix; }
}
