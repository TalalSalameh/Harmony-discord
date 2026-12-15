package com.talal.harmony;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.widget.TextView;
import android.widget.Toast;

/** Main screen: the orb (on/off) and a gear button for settings. */
public class MainActivity extends Activity {
    private static final int REQ_VPN = 1;
    private static final int REQ_NOTIF = 2;
    /** Set by the Quick Settings tile: start Harmony as soon as the screen opens. */
    public static final String EXTRA_START = "start";

    private OrbView orb;
    private TextView status, subtitle, discordState;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            refresh(true);
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        orb = findViewById(R.id.orb);
        status = findViewById(R.id.status);
        subtitle = findViewById(R.id.subtitle);
        discordState = findViewById(R.id.discordState);

        orb.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK);
            if (DroverVpnService.running) stopVpn();
            else startVpnFlow();
        });
        findViewById(R.id.settings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));

        refresh(false);
        handleStartExtra(getIntent());

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleStartExtra(intent);
    }

    private void handleStartExtra(Intent intent) {
        if (intent != null && intent.getBooleanExtra(EXTRA_START, false)) {
            intent.removeExtra(EXTRA_START); // only once, not again after rotating the screen
            if (!DroverVpnService.running) startVpnFlow();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
        UpdateChecker.autoCheck(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }

    static boolean discordInstalled(Activity a) {
        for (String pkg : Prefs.TARGET_APPS) {
            try {
                a.getPackageManager().getPackageInfo(pkg, 0);
                return true;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        return false;
    }

    private void refresh(boolean animate) {
        boolean on = DroverVpnService.running;
        orb.setActive(on, animate);
        status.setText(on ? "HARMONY ACTIVE" : "OFF");
        status.setTextColor(getColor(on ? R.color.gold : R.color.violet));
        subtitle.setText(on ? "Discord voice is unlocked.\nJoin a call whenever you're ready."
                : "Tap the button to unlock Discord voice");
        boolean found = discordInstalled(this);
        discordState.setText(found ? "●  Discord found" : "●  Discord not installed");
        discordState.setTextColor(getColor(found ? R.color.text_muted : R.color.saffron));
    }

    private void startVpnFlow() {
        if (!discordInstalled(this)) {
            Toast.makeText(this, "Install Discord first", Toast.LENGTH_LONG).show();
            return;
        }
        Intent prepare = VpnService.prepare(this);
        if (prepare != null) {
            startActivityForResult(prepare, REQ_VPN); // Android asks "allow this VPN?" once
        } else {
            onActivityResult(REQ_VPN, RESULT_OK, null);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_VPN) return;
        if (resultCode == RESULT_OK) {
            startForegroundService(new Intent(this, DroverVpnService.class).setAction(DroverVpnService.ACTION_START));
            handler.postDelayed(() -> refresh(true), 400);
        } else {
            Toast.makeText(this, "Harmony needs the VPN permission to work", Toast.LENGTH_LONG).show();
        }
    }

    private void stopVpn() {
        startService(new Intent(this, DroverVpnService.class).setAction(DroverVpnService.ACTION_STOP));
        handler.postDelayed(() -> refresh(true), 300);
    }
}
