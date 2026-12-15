package com.talal.harmony.engine;

import java.net.DatagramSocket;
import java.net.Socket;
import java.util.List;

/** What the engine needs from the outside world (the Android VpnService, or a test harness). */
public interface EngineHost {
    /** Make this socket skip the VPN (VpnService.protect). Return false if it failed. */
    boolean protect(Socket s);

    boolean protect(DatagramSocket s);

    /**
     * Discord looked up voice servers that are not routed through us yet.
     * The host should add these routes and swap in the new tun before returning
     * (the DNS answer is held until this returns, so Discord uses the new route right away).
     */
    void onNewRoutes(List<Cidr> newRoutes);

    void log(String msg);

    /** A voice connection got the trick. */
    default void onTrickApplied() {}
}
