package com.twopct.net;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {

    static final int BG = 0xFF0F1720, CARD = 0xFF18222E, TXT = 0xFFE6EDF3, MUTED = 0xFF8FA1B3,
            GREEN = 0xFF2ECC71, AMBER = 0xFFF5B041, RED = 0xFFE74C3C, BLUE = 0xFF3FA9F5,
            BTN = 0xFF2A3A4D, BTN_ON = 0xFF1F6FB2, BTN_GO = 0xFF1F8A4C;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService monitor = Executors.newSingleThreadExecutor();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final Map<String, TextView> V = new HashMap<String, TextView>();

    private boolean running;
    private int tab = 0;
    private long lastScan = 0;
    private FrameLayout host;
    private final View[] pages = new View[3];
    private final Button[] tabBtns = new Button[3];

    private TextView wifiAdvice, ethHdr, ethSub, ethScore, poeNote, wifiHdr, wifiSub, logView, speedRes;
    private ProgressBar ethBar, wifiBar;
    private LinearLayout nearbyBox;
    private Button permBtn;
    private ScrollView fixScroll;

    private volatile NetInfo.Eth lastEth;
    private volatile NetInfo.Wifi lastWifi;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        TextView title = text("2PctNet", 22, TXT, true);
        title.setPadding(dp(16), dp(12), dp(16), dp(4));
        root.addView(title);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(8), 0, dp(8), dp(4));
        String[] names = {"Ethernet", "Wi-Fi", "Fix-It"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            tabBtns[i] = btn(names[i], BTN, new View.OnClickListener() {
                @Override public void onClick(View v) { select(idx); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(4), 0, dp(4), 0);
            bar.addView(tabBtns[i], lp);
        }
        root.addView(bar);

        host = new FrameLayout(this);
        root.addView(host, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        pages[0] = buildEth();
        pages[1] = buildWifi();
        pages[2] = buildFix();
        setContentView(root);
        select(0);

        if (Build.VERSION.SDK_INT >= 23 && !hasLoc()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 7);
        }
        Widgets.schedule(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        running = true;
        loop();
    }

    @Override
    protected void onPause() {
        running = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        monitor.shutdownNow();
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        lastScan = 0;
    }

    private boolean hasLoc() {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void select(int i) {
        tab = i;
        host.removeAllViews();
        host.addView(pages[i], new FrameLayout.LayoutParams(-1, -1));
        for (int k = 0; k < 3; k++) styleBtn(tabBtns[k], k == i ? BTN_ON : BTN);
        if (lastEth != null) renderEth(lastEth);
        if (lastWifi != null) renderWifi(lastWifi);
    }

    /** Background monitor: collect, then render, then wait, then repeat. */
    private void loop() {
        if (!running) return;
        try {
            monitor.execute(new Runnable() {
                @Override public void run() {
                    final NetInfo.Eth e0 = NetInfo.eth(MainActivity.this, false);
                    NetInfo.sampleProbe(e0);
                    final NetInfo.Eth e = NetInfo.eth(MainActivity.this, true);
                    boolean scan = System.currentTimeMillis() - lastScan > 30000;
                    if (scan) lastScan = System.currentTimeMillis();
                    final NetInfo.Wifi w = NetInfo.wifi(MainActivity.this, scan);
                    lastEth = e;
                    lastWifi = w;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (!running) return;
                            renderEth(e);
                            renderWifi(w);
                        }
                    });
                    try { Thread.sleep(1500); } catch (InterruptedException ie) { return; }
                    ui.post(new Runnable() { @Override public void run() { loop(); } });
                    if (System.currentTimeMillis() % 5 == 0) Widgets.updateAll(MainActivity.this);
                }
            });
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ view helpers

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(14));
        l.setBackground(g);
        l.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(12), dp(6), dp(12), dp(6));
        l.setLayoutParams(lp);
        return l;
    }

    private TextView section(LinearLayout parent, String name) {
        TextView t = text(name.toUpperCase(Locale.US), 12, BLUE, true);
        t.setPadding(0, 0, 0, dp(4));
        parent.addView(t);
        return t;
    }

    private void kv(LinearLayout parent, String id, String key) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(3), 0, dp(3));
        TextView k = text(key, 13, MUTED, false);
        TextView v = text("-", 14, TXT, false);
        v.setGravity(Gravity.END);
        v.setTextIsSelectable(false);
        r.addView(k, new LinearLayout.LayoutParams(0, -2, 0.8f));
        r.addView(v, new LinearLayout.LayoutParams(0, -2, 1.4f));
        parent.addView(r);
        V.put(id, v);
    }

    private void set(String id, String s, int color) {
        TextView t = V.get(id);
        if (t == null) return;
        t.setText(s);
        t.setTextColor(color);
    }

    private void set(String id, String s) { set(id, s, TXT); }

    private Button btn(String label, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(TXT);
        b.setTextSize(14);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        styleBtn(b, color);
        b.setOnClickListener(l);
        return b;
    }

    private void styleBtn(Button b, int color) {
        StateListDrawable sl = new StateListDrawable();
        GradientDrawable f = new GradientDrawable();
        f.setColor(color);
        f.setCornerRadius(dp(12));
        f.setStroke(dp(3), 0xFFFFFFFF);
        GradientDrawable n = new GradientDrawable();
        n.setColor(color);
        n.setCornerRadius(dp(12));
        sl.addState(new int[]{android.R.attr.state_focused}, f);
        sl.addState(new int[]{android.R.attr.state_pressed}, f);
        sl.addState(new int[]{}, n);
        b.setBackground(sl);
    }

    private void pair(LinearLayout parent, Button a, Button b) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        r.addView(a, lp);
        if (b != null) r.addView(b, lp); else r.addView(new View(this), lp);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.setMargins(dp(8), 0, dp(8), 0);
        parent.addView(r, rp);
    }

    private ScrollView scroller(LinearLayout content) {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(content, new FrameLayout.LayoutParams(-1, -2));
        return sv;
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(0, dp(4), 0, dp(24));
        return c;
    }

    // ------------------------------------------------------------------ Ethernet tab

    private View buildEth() {
        LinearLayout col = column();

        LinearLayout h = card();
        ethHdr = text("...", 24, TXT, true);
        ethSub = text("", 14, MUTED, false);
        ethBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        ethBar.setMax(100);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(10));
        bp.setMargins(0, dp(8), 0, dp(4));
        ethScore = text("", 14, TXT, false);
        h.addView(ethHdr);
        h.addView(ethSub);
        h.addView(ethBar, bp);
        h.addView(ethScore);
        col.addView(h);

        LinearLayout c = card();
        section(c, "Link");
        kv(c, "e.link", "Link");
        kv(c, "e.speed", "Speed");
        kv(c, "e.duplex", "Duplex");
        kv(c, "e.iface", "Interface");
        kv(c, "e.mac", "MAC address");
        kv(c, "e.mtu", "MTU");
        col.addView(c);

        c = card();
        section(c, "PoE (best effort)");
        kv(c, "e.poe", "PoE state");
        poeNote = text("", 12, MUTED, false);
        c.addView(poeNote);
        col.addView(c);

        c = card();
        section(c, "Network");
        kv(c, "e.ip4", "IPv4");
        kv(c, "e.ip6", "IPv6");
        kv(c, "e.gw", "Gateway");
        kv(c, "e.dns", "DNS");
        kv(c, "e.inet", "Internet");
        kv(c, "e.def", "Default route");
        col.addView(c);

        c = card();
        section(c, "Live");
        kv(c, "e.rate", "Throughput");
        kv(c, "e.lat", "Gateway latency");
        kv(c, "e.jit", "Jitter");
        kv(c, "e.loss", "Packet loss");
        kv(c, "e.tot", "Total transferred");
        col.addView(c);

        c = card();
        section(c, "Error counters (since boot)");
        kv(c, "e.rxerr", "RX errors / CRC");
        kv(c, "e.txerr", "TX errors");
        kv(c, "e.drop", "Dropped RX / TX");
        kv(c, "e.coll", "Collisions");
        col.addView(c);

        speedRes = text("", 14, TXT, false);
        pair(col, btn("Run speed test", BTN_GO, new View.OnClickListener() {
            @Override public void onClick(View v) { runSpeed(); }
        }), btn("Copy report", BTN, new View.OnClickListener() {
            @Override public void onClick(View v) { copyReport(); }
        }));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.setMargins(dp(16), dp(4), dp(16), 0);
        col.addView(speedRes, sp);
        return scroller(col);
    }

    private static String bytes(long b) {
        if (b < 0) return "n/a";
        if (b < 1024) return b + " B";
        double v = b / 1024.0;
        String[] u = {"KB", "MB", "GB", "TB"};
        int i = 0;
        while (v >= 1024 && i < 3) { v /= 1024; i++; }
        return String.format(Locale.US, "%.1f %s", v, u[i]);
    }

    private static String rate(double mbps) {
        if (mbps < 0) return "n/a";
        if (mbps >= 1) return String.format(Locale.US, "%.1f Mbps", mbps);
        return String.format(Locale.US, "%.0f kbps", mbps * 1000);
    }

    private static String cnt(long v) { return v < 0 ? "n/a" : String.valueOf(v); }

    private void renderEth(NetInfo.Eth e) {
        if (ethHdr == null) return;
        int col;
        String hdr;
        if (!e.present) { hdr = "NO ETHERNET"; col = RED; }
        else if (!e.linkUp) { hdr = "NO LINK"; col = RED; }
        else if (!e.hasNetwork) { hdr = "LINK UP, NO IP"; col = AMBER; }
        else if (!e.validated) { hdr = "CONNECTED, NO INTERNET"; col = AMBER; }
        else { hdr = "CONNECTED"; col = GREEN; }
        ethHdr.setText(hdr);
        ethHdr.setTextColor(col);
        ethSub.setText(e.present && e.linkUp ? e.speedText() + "  |  " + e.duplexText() + " duplex  |  " + e.iface : (e.iface.isEmpty() ? "no interface" : e.iface));
        ethBar.setProgress(e.score);
        ethScore.setText("Link quality " + e.score + "/100 - " + e.grade);
        ethScore.setTextColor(e.score >= 75 ? GREEN : e.score >= 50 ? AMBER : RED);

        set("e.link", e.linkUp ? "Up" : "Down", e.linkUp ? GREEN : RED);
        set("e.speed", e.speedText(), e.speedMbps > 0 && e.speedMbps <= 100 ? AMBER : TXT);
        set("e.duplex", e.duplexText(), "half".equals(e.duplex) ? RED : TXT);
        set("e.iface", e.iface.isEmpty() ? "n/a" : e.iface);
        set("e.mac", e.mac.isEmpty() ? "hidden by Android" : e.mac, e.mac.isEmpty() ? MUTED : TXT);
        set("e.mtu", e.mtu > 0 ? String.valueOf(e.mtu) : "n/a");

        boolean poeOn = e.poeState.startsWith("ACTIVE");
        set("e.poe", e.poeState + (e.underVoltage ? "  (LOW VOLTAGE)" : ""), e.underVoltage ? RED : poeOn ? GREEN : MUTED);
        poeNote.setText(e.poeNote);

        set("e.ip4", e.ipv4Cidr());
        set("e.ip6", e.ipv6());
        set("e.gw", e.gateway.isEmpty() ? "none" : e.gateway);
        set("e.dns", e.dns.isEmpty() ? "none" : e.dns);
        set("e.inet", !e.hasNetwork ? "no network" : e.validated ? "Validated" : "Not validated", e.validated ? GREEN : AMBER);
        set("e.def", e.isDefault ? "Ethernet is default" : e.hasNetwork ? "Another network is default" : "n/a", e.isDefault ? GREEN : MUTED);

        set("e.rate", "down " + rate(e.rxMbps) + "   up " + rate(e.txMbps));
        set("e.lat", e.latAvg < 0 ? "measuring..." : String.format(Locale.US, "%.1f ms avg (last %.1f)", e.latAvg, Math.max(e.latLast, 0)),
                e.latAvg > 100 ? RED : e.latAvg > 30 ? AMBER : TXT);
        set("e.jit", e.jitter < 0 ? "-" : String.format(Locale.US, "%.1f ms", e.jitter), e.jitter > 30 ? AMBER : TXT);
        set("e.loss", e.lossPct < 0 ? "-" : String.format(Locale.US, "%.0f %%", e.lossPct), e.lossPct > 2 ? RED : e.lossPct > 0 ? AMBER : TXT);
        set("e.tot", "down " + bytes(e.rxBytes) + "   up " + bytes(e.txBytes));

        set("e.rxerr", cnt(e.rxErr) + " / " + cnt(e.crc), e.rxErr > 0 || e.crc > 0 ? AMBER : TXT);
        set("e.txerr", cnt(e.txErr), e.txErr > 0 ? AMBER : TXT);
        set("e.drop", cnt(e.rxDrop) + " / " + cnt(e.txDrop), e.rxDrop > 0 || e.txDrop > 0 ? AMBER : TXT);
        set("e.coll", cnt(e.coll), e.coll > 0 ? AMBER : TXT);
    }

    // ------------------------------------------------------------------ Wi-Fi tab

    private View buildWifi() {
        LinearLayout col = column();
        LinearLayout h = card();
        wifiHdr = text("...", 24, TXT, true);
        wifiSub = text("", 14, MUTED, false);
        wifiBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        wifiBar.setMax(100);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(10));
        bp.setMargins(0, dp(8), 0, dp(4));
        h.addView(wifiHdr);
        h.addView(wifiSub);
        h.addView(wifiBar, bp);
        col.addView(h);

        permBtn = btn("Allow location (needed to read the Wi-Fi name)", BTN_GO, new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 23) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 7);
            }
        });
        pair(col, permBtn, null);

        LinearLayout c = card();
        section(c, "Connection");
        kv(c, "w.sig", "Signal");
        kv(c, "w.speed", "Link speed");
        kv(c, "w.band", "Band / channel");
        kv(c, "w.std", "Standard");
        kv(c, "w.sec", "Security");
        kv(c, "w.bssid", "Access point (BSSID)");
        col.addView(c);

        c = card();
        section(c, "Network");
        kv(c, "w.ip", "IPv4");
        kv(c, "w.gw", "Gateway");
        kv(c, "w.dns", "DNS");
        kv(c, "w.inet", "Internet");
        kv(c, "w.def", "Default route");
        kv(c, "w.crowd", "Same-channel APs");
        col.addView(c);

        c = card();
        section(c, "Advice");
        wifiAdvice = text("", 13, TXT, false);
        c.addView(wifiAdvice);
        col.addView(c);

        c = card();
        section(c, "Nearby networks");
        nearbyBox = new LinearLayout(this);
        nearbyBox.setOrientation(LinearLayout.VERTICAL);
        c.addView(nearbyBox);
        col.addView(c);
        return scroller(col);
    }

    private void renderWifi(NetInfo.Wifi w) {
        if (wifiHdr == null) return;
        if (permBtn != null) permBtn.setVisibility(hasLoc() ? View.GONE : View.VISIBLE);
        int col;
        String hdr;
        if (!w.enabled) { hdr = "WI-FI OFF"; col = MUTED; }
        else if (!w.connected) { hdr = "NOT CONNECTED"; col = AMBER; }
        else {
            hdr = w.ssid.isEmpty() ? "CONNECTED" : w.ssid;
            col = w.level >= 3 ? GREEN : w.level == 2 ? AMBER : RED;
        }
        wifiHdr.setText(hdr);
        wifiHdr.setTextColor(col);
        wifiSub.setText(w.connected ? w.signalText() + (w.needsLocation ? "\nName hidden: allow Location permission and turn Location on." : "") : "");
        wifiBar.setProgress(w.connected ? w.percent : 0);

        set("w.sig", w.connected ? w.rssi + " dBm" : "-", col);
        String sp = w.linkMbps > 0 ? w.linkMbps + " Mbps" : "n/a";
        if (w.txMbps > 0 && w.rxMbps > 0) sp += "  (tx " + w.txMbps + " / rx " + w.rxMbps + ")";
        set("w.speed", w.connected ? sp : "-");
        set("w.band", w.connected ? w.band + (w.channel > 0 ? ", ch " + w.channel : "") + (w.freq > 0 ? " (" + w.freq + " MHz)" : "") : "-");
        set("w.std", w.standard.isEmpty() ? "n/a" : w.standard);
        set("w.sec", w.security.isEmpty() ? "n/a" : w.security, w.security.startsWith("WEP") || w.security.equals("Open") ? AMBER : TXT);
        set("w.bssid", w.bssid.isEmpty() ? "hidden by Android" : w.bssid, w.bssid.isEmpty() ? MUTED : TXT);
        set("w.ip", w.ip.isEmpty() ? "-" : w.ip);
        set("w.gw", w.gateway.isEmpty() ? "-" : w.gateway);
        set("w.dns", w.dns.isEmpty() ? "-" : w.dns);
        set("w.inet", !w.connected ? "-" : w.validated ? "Validated" : "Not validated", w.validated ? GREEN : AMBER);
        set("w.def", !w.connected ? "-" : w.isDefault ? "Wi-Fi is default" : "Another network is default", MUTED);
        set("w.crowd", !w.connected ? "-" : w.sameChannel + (w.sameChannel >= 4 ? "  (crowded)" : ""), w.sameChannel >= 4 ? AMBER : TXT);

        wifiAdvice.setText(w.advice.isEmpty() ? "-" : w.advice);
        nearbyBox.removeAllViews();
        if (w.nearby.isEmpty()) {
            nearbyBox.addView(text(hasLoc() ? "No scan results yet (Android limits scans). Pull again in 30 s." : "Allow Location to list nearby networks.", 13, MUTED, false));
        } else {
            int n = 0;
            for (NetInfo.Scan s : w.nearby) {
                if (n++ >= 14) break;
                boolean me = w.connected && s.bssid.equalsIgnoreCase(w.bssid);
                String line = (me ? "> " : "  ") + s.ssid + "   " + s.rssi + " dBm   " + NetInfo.bandOf(s.freq).replace(" GHz", "G") + " ch" + s.channel + "   " + NetInfo.secOf(s.caps);
                nearbyBox.addView(text(line, 12, me ? GREEN : TXT, me));
            }
        }
    }

    // ------------------------------------------------------------------ Fix-It tab

    private static final int T_FIX = 1, T_DIAG = 2, T_WAKE = 3, T_REVAL = 4, T_DNS = 5, T_RESET = 6, T_SPEED = 7,
            T_SPEEDUP = 8, T_DNSBENCH = 9, T_DNSAPPLY = 10, T_DNSRESET = 11, T_BOOST = 12;
    private String bestDnsHost;

    private Button taskBtn(String label, int color, final int what) {
        return btn(label, color, new View.OnClickListener() {
            @Override public void onClick(View v) { runTask(what); }
        });
    }

    private View buildFix() {
        LinearLayout col = column();

        Button go = taskBtn("FIX MY NETWORK  (one click)", BTN_GO, T_FIX);
        go.setTextSize(18);
        go.setPadding(dp(8), dp(18), dp(8), dp(18));
        pair(col, go, null);

        Button su = taskBtn("SPEED UP  (DNS + boost + test)", BTN_ON, T_SPEEDUP);
        su.setTextSize(16);
        su.setPadding(dp(8), dp(14), dp(8), dp(14));
        pair(col, su, null);

        pair(col, taskBtn("Diagnose", BTN, T_DIAG), taskBtn("Wake Ethernet", BTN, T_WAKE));
        pair(col, taskBtn("Re-validate connection", BTN, T_REVAL), taskBtn("Flush DNS", BTN, T_DNS));
        pair(col, taskBtn("Reset Ethernet link (root)", BTN, T_RESET), btn("Prefer wired (Wi-Fi off)", BTN, new View.OnClickListener() {
            @Override public void onClick(View v) { preferWired(); }
        }));
        pair(col, taskBtn("DNS benchmark", BTN, T_DNSBENCH), taskBtn("Use fastest DNS", BTN, T_DNSAPPLY));
        pair(col, taskBtn("DNS back to automatic", BTN, T_DNSRESET), taskBtn("TCP boost (root)", BTN, T_BOOST));
        final Button heal = btn("", BTN, null);
        heal.setText(Widgets.prefs(this).getBoolean("autoheal", false) ? "Auto-heal: ON" : "Auto-heal: OFF");
        heal.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean on = !Widgets.prefs(MainActivity.this).getBoolean("autoheal", false);
                Widgets.prefs(MainActivity.this).edit().putBoolean("autoheal", on).apply();
                heal.setText(on ? "Auto-heal: ON" : "Auto-heal: OFF");
                Widgets.schedule(MainActivity.this);
                toast(on ? "Every ~15 min: if Ethernet has no internet, it will wake, re-validate and reset it" : "Auto-heal off");
            }
        });
        pair(col, heal, null);
        pair(col, btn("Ethernet settings", BTN, new View.OnClickListener() {
            @Override public void onClick(View v) { openEthSettings(); }
        }), taskBtn("Speed test", BTN, T_SPEED));
        pair(col, btn("Copy report", BTN, new View.OnClickListener() {
            @Override public void onClick(View v) { copyReport(); }
        }), btn("Clear log", BTN, new View.OnClickListener() {
            @Override public void onClick(View v) { logView.setText(""); }
        }));

        logView = text("", 12, TXT, false);
        logView.setTypeface(Typeface.MONOSPACE);
        LinearLayout lc = card();
        section(lc, "Log");
        lc.addView(logView);
        col.addView(lc);
        String last = Widgets.prefs(this).getString("last_fix_log", "");
        if (!last.isEmpty()) logView.setText("Last widget fix:\n" + last);
        fixScroll = scroller(col);
        return fixScroll;
    }

    private final Fixer.Out logOut = new Fixer.Out() {
        @Override public void line(String s) { log(s); }
    };

    private void log(final String s) {
        ui.post(new Runnable() {
            @Override public void run() { appendLog(s); }
        });
    }

    private void appendLog(String s) {
        logView.append(s + "\n");
        fixScroll.post(new Runnable() {
            @Override public void run() { fixScroll.smoothScrollTo(0, logView.getBottom() + dp(600)); }
        });
    }

    private void toast(final String s) {
        ui.post(new Runnable() {
            @Override public void run() { Toast.makeText(MainActivity.this, s, Toast.LENGTH_LONG).show(); }
        });
    }

    private void runTask(final int what) {
        select(2);
        if (!busy.compareAndSet(false, true)) {
            log("Busy, wait for the current task to finish.");
            return;
        }
        worker.execute(new Runnable() {
            @Override public void run() { execTask(what); }
        });
    }

    private void execTask(int what) {
        try {
            switch (what) {
                case T_FIX: {
                    String res = Fixer.fixAll(this, logOut);
                    log(">> " + res);
                    toast(res);
                    break;
                }
                case T_DIAG: {
                    Fixer.Diag d = Fixer.diagnose(this, logOut);
                    log(">> " + d.suggestion);
                    break;
                }
                case T_WAKE: Fixer.wake(this, logOut); break;
                case T_REVAL: Fixer.revalidate(this, logOut); break;
                case T_DNS: Fixer.flushDns(this, logOut); break;
                case T_RESET: Fixer.cycleLink(this, logOut); break;
                case T_SPEED: {
                    showSpeed(Fixer.fullSpeedTest(this, logOut));
                    break;
                }
                case T_SPEEDUP: {
                    String r = Fixer.speedUp(this, logOut);
                    showSpeed(r);
                    log(">> " + r);
                    toast(r);
                    break;
                }
                case T_DNSBENCH: {
                    String[] b = Fixer.dnsBenchmark(this, logOut);
                    if (b != null) bestDnsHost = b[1];
                    break;
                }
                case T_DNSAPPLY: {
                    if (bestDnsHost == null) {
                        String[] b = Fixer.dnsBenchmark(this, logOut);
                        if (b != null) bestDnsHost = b[1];
                    }
                    if (bestDnsHost != null) Fixer.applyDns(this, bestDnsHost, logOut);
                    break;
                }
                case T_DNSRESET: Fixer.resetDns(this, logOut); break;
                case T_BOOST: Fixer.boost(this, logOut); break;
                default: break;
            }
        } catch (Throwable e) {
            log("[FAIL] " + e);
        } finally {
            busy.set(false);
            Widgets.updateAll(this);
        }
    }

    private void runSpeed() { runTask(T_SPEED); }

    private void showSpeed(final String r) {
        ui.post(new Runnable() {
            @Override public void run() { speedRes.setText("Last speed test: " + r); }
        });
    }

    private void preferWired() {
        select(2);
        final String r = Fixer.wifiOff(this);
        if (r != null) { log(r); return; }
        log("Android does not let apps switch Wi-Fi off. Opening the Wi-Fi switch, turn it off there.");
        try {
            Intent i = Build.VERSION.SDK_INT >= 29 ? new Intent(Settings.Panel.ACTION_WIFI) : new Intent(Settings.ACTION_WIFI_SETTINGS);
            startActivity(i);
        } catch (Throwable t) {
            startAny(new Intent(Settings.ACTION_WIRELESS_SETTINGS), new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void openEthSettings() {
        Intent a = new Intent("android.settings.ETHERNET_SETTINGS");
        Intent b = new Intent(Settings.ACTION_WIRELESS_SETTINGS);
        Intent c = new Intent(Settings.ACTION_SETTINGS);
        startAny(a, b, c);
    }

    private void startAny(Intent... intents) {
        for (Intent i : intents) {
            try {
                if (i.resolveActivity(getPackageManager()) != null) {
                    startActivity(i);
                    return;
                }
            } catch (Throwable ignored) { }
        }
        toast("No settings screen found on this device");
    }

    // ------------------------------------------------------------------ report

    private String buildReport() {
        NetInfo.Eth e = lastEth;
        NetInfo.Wifi w = lastWifi;
        StringBuilder sb = new StringBuilder("2PctNet report\n");
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ").append(Build.VERSION.RELEASE).append('\n');
        if (e != null) {
            sb.append("\n[Ethernet]\n");
            sb.append("Present: ").append(e.present).append("  Link: ").append(e.linkUp ? "up" : "down").append("  Iface: ").append(e.iface).append('\n');
            sb.append("Speed: ").append(e.speedText()).append("  Duplex: ").append(e.duplexText()).append("  MTU: ").append(e.mtu).append('\n');
            sb.append("IPv4: ").append(e.ipv4Cidr()).append("  GW: ").append(e.gateway).append("  DNS: ").append(e.dns.replace('\n', ' ')).append('\n');
            sb.append("Validated: ").append(e.validated).append("  Default route: ").append(e.isDefault).append('\n');
            sb.append("Quality: ").append(e.score).append("/100 ").append(e.grade).append('\n');
            sb.append(String.format(Locale.US, "Latency avg %.1f ms, jitter %.1f ms, loss %.0f%%%n", e.latAvg, e.jitter, e.lossPct));
            sb.append("Errors rx/tx/crc: ").append(e.rxErr).append('/').append(e.txErr).append('/').append(e.crc)
                    .append("  drops rx/tx: ").append(e.rxDrop).append('/').append(e.txDrop).append("  collisions: ").append(e.coll).append('\n');
            sb.append("PoE: ").append(e.poeState).append(" - ").append(e.poeNote.replace('\n', ' ')).append('\n');
        }
        if (w != null) {
            sb.append("\n[Wi-Fi]\n");
            sb.append("Connected: ").append(w.connected).append("  SSID: ").append(w.ssid).append("  BSSID: ").append(w.bssid).append('\n');
            sb.append("Signal: ").append(w.rssi).append(" dBm  Link: ").append(w.linkMbps).append(" Mbps  ").append(w.band)
                    .append(" ch ").append(w.channel).append("  ").append(w.standard).append('\n');
            sb.append("IP: ").append(w.ip).append("  GW: ").append(w.gateway).append("  DNS: ").append(w.dns).append('\n');
        }
        return sb.toString();
    }

    private void copyReport() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("2PctNet report", buildReport()));
        toast("Report copied to clipboard");
    }
}
