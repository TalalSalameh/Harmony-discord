package com.talal.harmony;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.RadioGroup;
import android.widget.SeekBar;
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
    private RadioGroup trickMode;
    private SeekBar delayBar;
    private TextView delayLabel, batteryStatus;
    private View batteryBtn;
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
        trickMode = findViewById(R.id.trickMode);
        delayBar = findViewById(R.id.delayBar);
        delayLabel = findViewById(R.id.delayLabel);
        batteryStatus = findViewById(R.id.batteryStatus);
        batteryBtn = findViewById(R.id.batteryBtn);

        trickSw.setChecked(prefs.trick());
        learnSw.setChecked(prefs.learnDns());
        ipv6Sw.setChecked(prefs.blockIpv6());
        routeAllSw.setChecked(prefs.routeAll());
        customHex.setText(prefs.customPacketHex());
        switch (prefs.trickMode()) {
            case "RANDOM": trickMode.check(R.id.modeRandom); break;
            case "BURST": trickMode.check(R.id.modeBurst); break;
            default: trickMode.check(R.id.modeClassic);
        }
        // the bar goes 0..30 in steps of 10 ms, so 0..300 ms
        delayBar.setMax(30);
        delayBar.setProgress(prefs.trickDelay() / 10);
        showDelay();
        delayBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) { showDelay(); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });

        ((TextView) findViewById(R.id.versionText)).setText("You have version " + UpdateChecker.currentVersion(this));
        findViewById(R.id.checkUpdates).setOnClickListener(v -> UpdateChecker.check(this, true));
        batteryBtn.setOnClickListener(v -> askBatteryExemption());
        findViewById(R.id.resetVoice).setOnClickListener(v -> resetVoice());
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

        View addTile = findViewById(R.id.addTile);
        if (Build.VERSION.SDK_INT >= 33) {
            addTile.setOnClickListener(v -> askToAddTile());
        } else {
            // older Android has no popup for this; users add it from the shade's edit (pencil) button
            addTile.setVisibility(View.GONE);
            findViewById(R.id.addTileHint).setVisibility(View.VISIBLE);
        }
    }

    /** Android 13+: shows the system "Add Harmony to Quick Settings?" popup. */
    private void askToAddTile() {
        StatusBarManager sbm = getSystemService(StatusBarManager.class);
        sbm.requestAddTileService(
                new ComponentName(this, HarmonyTileService.class),
                "Harmony",
                Icon.createWithResource(this, R.drawable.ic_notif),
                getMainExecutor(),
                result -> {
                    if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                        Toast.makeText(this, "Harmony is already in your Quick Settings", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    @Override
    protected void onResume() {
        super.onResume();
        LogBuffer.setListener(this::showLog);
        showLog();
        showBattery(); // the user may have just come back from the battery popup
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
        for (View v : new View[]{trickSw, learnSw, ipv6Sw, routeAllSw, customHex, routes, delayBar,
                findViewById(R.id.modeClassic), findViewById(R.id.modeRandom), findViewById(R.id.modeBurst),
                findViewById(R.id.resetVoice)}) {
            v.setEnabled(editable);
            v.setAlpha(editable ? 1f : 0.45f);
        }
    }

    /** Puts the Voice settings back to how they come out of the box (saved when you leave the screen). */
    private void resetVoice() {
        trickSw.setChecked(true);
        trickMode.check(R.id.modeClassic);
        delayBar.setProgress(5); // 50 ms
        customHex.setText("");
        customHex.setError(null);
        Toast.makeText(this, "Voice settings back to default", Toast.LENGTH_SHORT).show();
    }

    private void showDelay() {
        delayLabel.setText("Wait after junk packets: " + delayBar.getProgress() * 10 + " ms");
    }

    // ---- battery ----

    private boolean batteryExempt() {
        PowerManager pm = getSystemService(PowerManager.class);
        return pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void showBattery() {
        boolean ok = batteryExempt();
        batteryStatus.setText(ok ? "✓  Harmony won't be closed by battery saving"
                : "Your phone may close Harmony in the background to save battery.");
        batteryStatus.setTextColor(getColor(ok ? R.color.gold : R.color.text_muted));
        batteryBtn.setVisibility(ok ? View.GONE : View.VISIBLE);
    }

    /** Shows Android's "Let Harmony always run in the background?" popup. */
    private void askBatteryExemption() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            // some phones hide that popup: open the full battery list instead
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            Toast.makeText(this, "Find Harmony and set it to \"Don't optimize\" / \"Unrestricted\"",
                    Toast.LENGTH_LONG).show();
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
        int m = trickMode.getCheckedRadioButtonId();
        prefs.setTrickMode(m == R.id.modeRandom ? "RANDOM" : m == R.id.modeBurst ? "BURST" : "CLASSIC");
        prefs.setTrickDelay(delayBar.getProgress() * 10);
        prefs.setLearnDns(learnSw.isChecked());
        prefs.setBlockIpv6(ipv6Sw.isChecked());
        prefs.setRouteAll(routeAllSw.isChecked());
        prefs.setRoutesText(routes.getText().toString().trim());
    }
}
