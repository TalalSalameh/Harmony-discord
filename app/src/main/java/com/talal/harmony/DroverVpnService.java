package com.talal.harmony;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import com.talal.harmony.engine.Cidr;
import com.talal.harmony.engine.Engine;
import com.talal.harmony.engine.EngineConfig;
import com.talal.harmony.engine.EngineHost;
import com.talal.harmony.engine.Packets;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Socket;
import java.util.List;

/**
 * The local "VPN". Only Discord goes through it, and only traffic to Discord's voice servers.
 * Nothing is sent to any VPN server: packets go straight out from the phone.
 */
public class DroverVpnService extends VpnService implements EngineHost {
    public static final String ACTION_START = "com.talal.harmony.START";
    public static final String ACTION_STOP = "com.talal.harmony.STOP";
    private static final String CHANNEL = "status";
    private static final int NOTIF_ID = 1;

    /** For the screen to show the status. */
    public static volatile boolean running = false;

    private final Object tunLock = new Object();
    private ParcelFileDescriptor tun;
    private Engine engine;
    private EngineConfig cfg;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopTunnel();
            return START_NOT_STICKY;
        }
        // ACTION_START, or started by the system ("Always-on VPN")
        startForegroundNotification();
        if (!running) startTunnel();
        return START_STICKY;
    }

    private void startTunnel() {
        Prefs prefs = new Prefs(this);
        cfg = new EngineConfig();
        cfg.trickEnabled = prefs.trick();
        try {
            cfg.trickMode = EngineConfig.TrickMode.valueOf(prefs.trickMode());
        } catch (IllegalArgumentException e) {
            cfg.trickMode = EngineConfig.TrickMode.CLASSIC;
        }
        cfg.trickDelayMs = prefs.trickDelay();
        LogBuffer.add("Trick: " + cfg.trickMode.name().toLowerCase() + ", " + cfg.trickDelayMs + " ms wait");
        cfg.learnFromDns = prefs.learnDns();
        cfg.blockVoiceIpv6 = prefs.blockIpv6();
        try {
            cfg.customPacket = Prefs.parseHex(prefs.customPacketHex());
        } catch (RuntimeException e) {
            LogBuffer.add("Custom packet is not valid hex, ignoring it");
            cfg.customPacket = new byte[0];
        }
        cfg.routes.addAll(prefs.allRoutes());
        cfg.upstreamDns.addAll(systemDnsServers());
        cfg.upstreamDns.add(Packets.parseIp("1.1.1.1"));
        cfg.upstreamDns.add(Packets.parseIp("8.8.8.8"));

        try {
            synchronized (tunLock) {
                tun = buildTun();
                if (tun == null) {
                    LogBuffer.add("Could not start: VPN permission missing. Open the app and press Start.");
                    stopTunnel();
                    return;
                }
                engine = new Engine(cfg, this);
                engine.start(new FileInputStream(tun.getFileDescriptor()), new FileOutputStream(tun.getFileDescriptor()));
            }
        } catch (Exception e) {
            LogBuffer.add("Could not start: " + e.getMessage());
            stopTunnel();
            return;
        }
        running = true;
        HarmonyTileService.refresh(this);
        LogBuffer.add("Started. Routes: " + cfg.routes + ". Now open Discord and join a voice channel.");
    }

    private ParcelFileDescriptor buildTun() throws PackageManager.NameNotFoundException {
        Builder b = new Builder();
        b.setSession("Harmony");
        b.addAddress(Packets.ipToString(cfg.tunIp), 32);
        String fakeDns = Packets.ipToString(cfg.fakeDnsIp);
        b.addRoute(fakeDns, 32);
        b.addDnsServer(fakeDns);
        synchronized (cfg.routes) {
            for (Cidr c : cfg.routes) b.addRoute(c.address(), c.prefix);
        }
        b.setMtu(1500);
        b.setBlocking(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) b.setMetered(false);

        int added = 0;
        for (String pkg : Prefs.TARGET_APPS) {
            try {
                b.addAllowedApplication(pkg);
                added++;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        if (added == 0) throw new PackageManager.NameNotFoundException("Discord is not installed");
        return b.establish();
    }

    /** DNS servers of the real network (Wi-Fi / mobile data). */
    private List<Integer> systemDnsServers() {
        List<Integer> out = new java.util.ArrayList<>();
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            Network n = cm.getActiveNetwork();
            LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
            if (lp != null) {
                for (InetAddress a : lp.getDnsServers()) {
                    if (a instanceof Inet4Address) out.add(Packets.ipFromBytes(a.getAddress()));
                }
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    /** Called from the engine when Discord looks up a voice server we don't route yet. */
    @Override
    public void onNewRoutes(List<Cidr> newRoutes) {
        new Prefs(this).addLearned(newRoutes);
        synchronized (tunLock) {
            if (!running || engine == null) return;
            try {
                ParcelFileDescriptor fresh = buildTun();
                if (fresh == null) return;
                engine.swapTun(new FileInputStream(fresh.getFileDescriptor()), new FileOutputStream(fresh.getFileDescriptor()));
                ParcelFileDescriptor old = tun;
                tun = fresh;
                try { old.close(); } catch (IOException ignored) {}
            } catch (Exception e) {
                LogBuffer.add("Could not add route: " + e.getMessage());
            }
        }
    }

    private void stopTunnel() {
        running = false;
        synchronized (tunLock) {
            if (engine != null) engine.stop();
            engine = null;
            if (tun != null) {
                try { tun.close(); } catch (IOException ignored) {}
            }
            tun = null;
        }
        HarmonyTileService.refresh(this);
        LogBuffer.add("Stopped.");
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onRevoke() {
        LogBuffer.add("VPN was turned off by the system or another VPN app.");
        stopTunnel();
    }

    @Override
    public void onDestroy() {
        if (running) stopTunnel();
        super.onDestroy();
    }

    private void startForegroundNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Status", NotificationManager.IMPORTANCE_LOW));

        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, DroverVpnService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);

        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle("Harmony is on")
                .setContentText("Discord voice is unlocked. Tap to open.")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    // ---- EngineHost ----

    @Override public boolean protect(Socket s) { return super.protect(s); }

    @Override public boolean protect(DatagramSocket s) { return super.protect(s); }

    @Override public void log(String msg) { LogBuffer.add(msg); }
}
