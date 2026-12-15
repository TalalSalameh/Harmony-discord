package com.talal.harmony;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Asks GitHub for the newest release and shows a popup if it's newer than this app.
 * Harmony's own traffic is not inside the VPN (only Discord is), so this is a normal web request.
 */
public final class UpdateChecker {
    private static final String API = "https://api.github.com/repos/TalalSalameh/Harmony-discord/releases/latest";
    private static final long AUTO_INTERVAL_MS = 12 * 60 * 60 * 1000L; // automatic check at most every 12 hours

    private UpdateChecker() {}

    /** Called when the main screen opens. Quiet: no message if there's nothing new or no internet. */
    public static void autoCheck(Activity a) {
        SharedPreferences sp = sp(a);
        if (System.currentTimeMillis() - sp.getLong("lastCheck", 0) < AUTO_INTERVAL_MS) return;
        sp.edit().putLong("lastCheck", System.currentTimeMillis()).apply();
        check(a, false);
    }

    /** manual = the user pressed "Check for updates", so always say what happened. */
    public static void check(Activity a, boolean manual) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            Release r;
            try {
                r = fetchLatest();
            } catch (Exception e) {
                if (manual) main.post(() -> toast(a, "Couldn't check for updates. Are you online?"));
                return;
            }
            String current = currentVersion(a);
            boolean newer = r != null && compare(r.version, current) > 0;
            main.post(() -> {
                if (a.isFinishing()) return;
                if (!newer) {
                    if (manual) toast(a, "You're on the latest version (" + current + ")");
                    return;
                }
                if (!manual && r.version.equals(sp(a).getString("skipped", ""))) return;
                showDialog(a, r, current);
            });
        }, "update-check").start();
    }

    private static final class Release {
        String version, pageUrl, apkUrl, notes;
    }

    /** Downloads and reads GitHub's JSON. Returns null if the repo has no releases. */
    private static Release fetchLatest() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(10_000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "Harmony-app"); // GitHub rejects requests without one
        try {
            if (c.getResponseCode() == 404) return null;
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            JSONObject j = new JSONObject(readAll(c.getInputStream()));
            Release r = new Release();
            r.version = j.getString("tag_name").replaceFirst("^[vV]", "");
            r.pageUrl = j.getString("html_url");
            r.notes = j.optString("body", "").trim();
            JSONArray assets = j.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject as = assets.getJSONObject(i);
                    if (as.getString("name").toLowerCase().endsWith(".apk")) {
                        r.apkUrl = as.getString("browser_download_url");
                        break;
                    }
                }
            }
            return r;
        } finally {
            c.disconnect();
        }
    }

    private static void showDialog(Activity a, Release r, String current) {
        String notes = r.notes.length() > 600 ? r.notes.substring(0, 600) + "…" : r.notes;
        String msg = "You have " + current + "." + (notes.isEmpty() ? "" : "\n\n" + notes);
        new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Harmony " + r.version + " is available")
                .setMessage(msg)
                .setPositiveButton("Download", (d, w) -> {
                    String url = r.apkUrl != null ? r.apkUrl : r.pageUrl; // the APK itself, or the release page
                    a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                })
                .setNegativeButton("Later", null)
                .setNeutralButton("Skip this version", (d, w) -> sp(a).edit().putString("skipped", r.version).apply())
                .show();
    }

    public static String currentVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** Compares "1.10" vs "1.2" number by number (so 1.10 is newer). */
    static int compare(String a, String b) {
        String[] x = a.split("[^0-9]+"), y = b.split("[^0-9]+");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("updates", Context.MODE_PRIVATE); }

    private static void toast(Context c, String s) { Toast.makeText(c, s, Toast.LENGTH_LONG).show(); }
}
