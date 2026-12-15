package com.talal.harmony;

import android.content.Context;
import android.content.SharedPreferences;

import com.talal.harmony.engine.Cidr;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Saved settings. */
public final class Prefs {
    /** Discord's own voice/media network. More servers are learned from DNS. */
    public static final String DEFAULT_ROUTES = "66.22.192.0/18";

    /** Apps that go through the tunnel. */
    public static final String[] TARGET_APPS = {"com.discord"};

    private final SharedPreferences sp;

    public Prefs(Context c) { sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    public boolean trick() { return sp.getBoolean("trick", true); }
    public void setTrick(boolean v) { sp.edit().putBoolean("trick", v).apply(); }

    // v2 key: learning is now off by default (it grabbed Cloudflare ranges that Discord chat also uses)
    public boolean learnDns() { return sp.getBoolean("learnDns_v2", false); }
    public void setLearnDns(boolean v) { sp.edit().putBoolean("learnDns_v2", v).apply(); }

    /** Send ALL of Discord's IPv4 traffic through the tunnel, so every voice server is caught. */
    public boolean routeAll() { return sp.getBoolean("routeAll", true); }
    public void setRouteAll(boolean v) { sp.edit().putBoolean("routeAll", v).apply(); }

    public boolean blockIpv6() { return sp.getBoolean("blockIpv6", true); }
    public void setBlockIpv6(boolean v) { sp.edit().putBoolean("blockIpv6", v).apply(); }

    /** "CLASSIC", "RANDOM" or "BURST" (see EngineConfig.TrickMode). */
    public String trickMode() { return sp.getString("trickMode", "CLASSIC"); }
    public void setTrickMode(String v) { sp.edit().putString("trickMode", v).apply(); }

    /** Wait after the junk packets, in ms. Drover uses 50. */
    public int trickDelay() { return sp.getInt("trickDelay", 50); }
    public void setTrickDelay(int v) { sp.edit().putInt("trickDelay", v).apply(); }

    public String customPacketHex() { return sp.getString("customHex", ""); }
    public void setCustomPacketHex(String v) { sp.edit().putString("customHex", v).apply(); }

    public String routesText() { return sp.getString("routes", DEFAULT_ROUTES); }
    public void setRoutesText(String v) { sp.edit().putString("routes", v).apply(); }

    public Set<String> learned() { return new LinkedHashSet<>(sp.getStringSet("learned", new LinkedHashSet<>())); }

    public void addLearned(List<Cidr> list) {
        Set<String> s = learned();
        for (Cidr c : list) s.add(c.toString());
        sp.edit().putStringSet("learned", s).apply();
    }

    public void clearLearned() { sp.edit().remove("learned").apply(); }

    /** Routes typed by the user plus learned ones. Bad lines are skipped. */
    public List<Cidr> allRoutes() {
        List<Cidr> out = new ArrayList<>();
        if (routeAll()) {
            out.add(Cidr.parse("0.0.0.0/0"));
            return out;
        }
        for (String line : routesText().split("[\\s,]+")) addParsed(out, line);
        if (learnDns()) for (String line : learned()) addParsed(out, line);
        return out;
    }

    private static void addParsed(List<Cidr> out, String s) {
        if (s.trim().isEmpty()) return;
        try {
            Cidr c = Cidr.parse(s);
            if (!out.contains(c)) out.add(c);
        } catch (RuntimeException ignored) {
        }
    }

    /** "de ad be ef" or "deadbeef" -> bytes. Throws on bad input. */
    public static byte[] parseHex(String hex) {
        String h = hex.replaceAll("[\\s:]", "");
        if (h.startsWith("0x") || h.startsWith("0X")) h = h.substring(2);
        if (h.length() % 2 != 0) throw new IllegalArgumentException("Odd number of hex digits");
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
