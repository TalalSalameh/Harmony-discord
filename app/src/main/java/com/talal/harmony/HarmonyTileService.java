package com.talal.harmony;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** The Harmony tile in the Quick Settings shade (swipe down from the top). */
public class HarmonyTileService extends TileService {
    private static HarmonyTileService visible;
    /** Ask Android to redraw the tile (call when Harmony turns on or off). */
    public static void refresh(Context c) {
        if (visible != null) {
            visible.updateTile();           // shade open: update it directly
            return;
        }
        try {                               // shade closed: ask Android to update it next time
            TileService.requestListeningState(c, new ComponentName(c, HarmonyTileService.class));
        } catch (RuntimeException ignored) {
        }
    }

    /** Called when the shade is pulled down and the tile becomes visible. */
    @Override
    public void onStartListening() {
        visible = this;
        updateTile();
    }
    @Override
    public void onStopListening() {      // shade closed
        visible = null;
    }
    private void updateTile() {
        Tile t = getQsTile();
        if (t == null) return;
        boolean on = DroverVpnService.running;
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel("Harmony");
        if (Build.VERSION.SDK_INT >= 29) t.setSubtitle(on ? "On" : "Off");
        t.updateTile();
    }

    @Override
    public void onClick() {
        if (DroverVpnService.running) {
            startService(new Intent(this, DroverVpnService.class).setAction(DroverVpnService.ACTION_STOP));
            DroverVpnService.running = false; // show "off" right away, the service catches up
            updateTile();
            return;
        }

        if (VpnService.prepare(this) != null) {
            // VPN permission not given yet. That popup can only come from an app screen,
            // so open Harmony and let it ask.
            openApp();
            return;
        }

        try {
            startForegroundService(new Intent(this, DroverVpnService.class).setAction(DroverVpnService.ACTION_START));
        } catch (IllegalStateException e) {
            // Some Android versions / phone makers don't allow this from a tile. Fall back to the app.
            openApp();
        }
    }

    /** Opens Harmony and closes the shade. The app starts the VPN by itself. */
    private void openApp() {
        Intent i = new Intent(this, MainActivity.class)
                .putExtra(MainActivity.EXTRA_START, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        } else {
            startActivityAndCollapseOld(i);
        }
    }

    @SuppressWarnings("deprecation")
    private void startActivityAndCollapseOld(Intent i) {
        startActivityAndCollapse(i);
    }
}
