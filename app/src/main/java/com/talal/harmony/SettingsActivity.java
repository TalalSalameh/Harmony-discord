package com.talal.harmony;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/** Settings and log, behind the gear button. Changes are saved when you leave the screen. */
public class SettingsActivity extends Activity {
    private Prefs prefs;
    private Switch trickSw, learnSw, ipv6Sw, routeAllSw;
    private EditText customHex, routes;
    private TextView learnedText, logText, lockedNote;
    private ScrollView logScroll;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable refresher = new Runnable() {
        @Override public void run() {
            refreshLock();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        prefs = new Prefs(this);

        trickSw = findViewById(R.id.trick);
        learnSw = findViewById(R.id.learnDns);
        ipv6Sw = findViewById(R.id.blockIpv6);
        routeAllSw = findViewById(R.id.routeAll);
        customHex = findViewById(R.id.customHex);
        routes = findViewById(R.id.routes);
        learnedText = findViewById(R.id.learned);
        logText = findViewById(R.id.log);
        logScroll = findViewById(R.id.logScroll);
        lockedNote = findViewById(R.id.lockedNote);

        trickSw.setChecked(prefs.trick());
        learnSw.setChecked(prefs.learnDns());
        ipv6Sw.setChecked(prefs.blockIpv6());
        routeAllSw.setChecked(prefs.routeAll());
        customHex.setText(prefs.customPacketHex());
        routes.setText(prefs.routesText());

        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.resetRoutes).setOnClickListener(v -> routes.setText(Prefs.DEFAULT_ROUTES));
        findViewById(R.id.clearLearned).setOnClickListener(v -> {
            prefs.clearLearned();
            showLearned();
        });
        findViewById(R.id.clearLog).setOnClickListener(v -> LogBuffer.clear());
        findViewById(R.id.copyLog).setOnClickListener(v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("Harmony log", LogBuffer.text()));
            Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
        });
        showLearned();
    }

    @Override
    protected void onResume() {
        super.onResume();
        LogBuffer.setListener(this::showLog);
        showLog();
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        LogBuffer.setListener(null);
        handler.removeCallbacks(refresher);
        save();
    }

    private void refreshLock() {
        boolean editable = !DroverVpnService.running;
        lockedNote.setVisibility(editable ? View.GONE : View.VISIBLE);
        for (View v : new View[]{trickSw, learnSw, ipv6Sw, routeAllSw, customHex, routes}) {
            v.setEnabled(editable);
            v.setAlpha(editable ? 1f : 0.45f);
        }
    }

    private void showLearned() {
        String learned = String.join("\n", prefs.learned());
        learnedText.setText(learned.isEmpty() ? "None yet" : learned);
    }

    private void showLog() {
        String t = LogBuffer.text();
        logText.setText(t.isEmpty() ? "Nothing yet." : t);
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void save() {
        if (DroverVpnService.running) return; // locked while running
        String hex = customHex.getText().toString().trim();
        try {
            Prefs.parseHex(hex);
            prefs.setCustomPacketHex(hex);
        } catch (RuntimeException e) {
            Toast.makeText(this, "Custom packet is not valid hex, not saved", Toast.LENGTH_LONG).show();
        }
        prefs.setTrick(trickSw.isChecked());
        prefs.setLearnDns(learnSw.isChecked());
        prefs.setBlockIpv6(ipv6Sw.isChecked());
        prefs.setRouteAll(routeAllSw.isChecked());
        prefs.setRoutesText(routes.getText().toString().trim());
    }
}
