package com.twopct.net;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.provider.Settings;

import android.content.SharedPreferences;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Diagnostics and one-click repairs. Everything here blocks, so call from a background thread. */
final class Fixer {
    private Fixer() {}

    interface Out { void line(String s); }

    static final class Diag {
        boolean link, ip, gw, inet, dns, http;
        String suggestion = "";
        boolean allGood() { return link && ip && gw && inet && dns && http; }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    static int httpCheck(Network n) {
        HttpURLConnection h = null;
        try {
            URL u = new URL("https://www.google.com/generate_204");
            h = (HttpURLConnection) (n != null ? n.openConnection(u) : u.openConnection());
            h.setConnectTimeout(5000);
            h.setReadTimeout(5000);
            h.setUseCaches(false);
            h.setInstanceFollowRedirects(false);
            return h.getResponseCode();
        } catch (Throwable t) {
            return -1;
        } finally {
            if (h != null) h.disconnect();
        }
    }

    static boolean dnsCheck(Network n) {
        try {
            InetAddress[] a = n != null ? n.getAllByName("www.google.com") : InetAddress.getAllByName("www.google.com");
            return a != null && a.length > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean ping(String iface, String host, int tries) {
        for (int i = 0; i < tries; i++) {
            if (NetInfo.pingOnce(iface, host) >= 0) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ diagnose

    static Diag diagnose(Context c, Out out) {
        Diag d = new Diag();
        NetInfo.Eth e = NetInfo.eth(c, false);
        if (!e.present) {
            out.line("[FAIL] No Ethernet interface found. The device has none, or the USB adapter is not recognised.");
            d.suggestion = "No Ethernet hardware is visible to Android.";
            return d;
        }
        out.line("Interface: " + e.iface);
        d.link = e.linkUp;
        if (!d.link) {
            out.line("[FAIL] No link. Cable unplugged, bad cable/connector, dead switch port, or no PoE power.");
            d.suggestion = "Physical problem: reseat or replace the cable, try another switch port. Software cannot fix this.";
            return d;
        }
        out.line("[ OK ] Link up at " + e.speedText() + ", " + e.duplexText() + " duplex");
        if ("half".equals(e.duplex)) out.line("[ !! ] Half duplex: duplex mismatch with the switch. Set both ends to auto-negotiate.");
        if (e.speedMbps > 0 && e.speedMbps <= 100) out.line("[ !! ] Only " + e.speedMbps + " Mbps negotiated. A damaged cable pair or a 100M-only port/device causes this.");
        if (e.underVoltage) out.line("[ !! ] Under-voltage flag is set. Power supply or PoE budget is too low.");

        String ip = e.ipv4();
        if (ip == null) {
            out.line("[FAIL] Link is up but there is no IPv4 address. DHCP is not answering.");
            d.suggestion = "DHCP failed. Try Wake Ethernet / Reset link, then check the router's DHCP server.";
            return d;
        }
        if (ip.startsWith("169.254.")) {
            out.line("[FAIL] Self-assigned address " + ip + ": DHCP failed.");
            d.suggestion = "DHCP failed (169.254.x.x). Try Reset link, then check the router's DHCP server and VLAN.";
            return d;
        }
        d.ip = true;
        out.line("[ OK ] IP address " + e.ipv4Cidr());

        Network en = NetInfo.ethNet(c);
        if (e.gateway.isEmpty()) {
            out.line("[FAIL] No default gateway.");
        } else if (ping(e.iface, e.gateway, 3)) {
            d.gw = true;
            out.line("[ OK ] Gateway " + e.gateway + " answers ping");
        } else {
            out.line("[FAIL] Gateway " + e.gateway + " does not answer ping (some routers block ping; the checks below decide).");
        }

        if (ping(e.iface, "1.1.1.1", 3)) { d.inet = true; out.line("[ OK ] Internet reachable (1.1.1.1)"); }
        else out.line("[FAIL] Cannot reach 1.1.1.1 over Ethernet");

        if (dnsCheck(en)) { d.dns = true; out.line("[ OK ] DNS resolves names"); }
        else out.line("[FAIL] DNS lookup failed");

        int code = httpCheck(en);
        if (code == 204) { d.http = true; out.line("[ OK ] HTTPS test passed"); }
        else if (code > 0) out.line("[FAIL] HTTPS test returned " + code + " (captive portal or proxy?)");
        else out.line("[FAIL] HTTPS test could not connect");

        // A router that blocks ping but passes real traffic is fine.
        if (!d.gw && d.inet && d.dns && d.http) d.gw = true;

        if (!e.validated) out.line("[ !! ] Android has not marked Ethernet as validated (internet check pending or failed).");
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network wn = NetInfo.findNet(cm, NetworkCapabilities.TRANSPORT_WIFI);
        if (wn != null && !e.isDefault) out.line("[ !! ] Wi-Fi is also connected and Ethernet is NOT the default route. Turn Wi-Fi off to force wired.");

        if (d.allGood()) d.suggestion = "No problems found.";
        else if (!d.gw) d.suggestion = "Gateway unreachable: check the switch/router, VLAN and cable. Try Reset link.";
        else if (!d.inet) d.suggestion = "Router reachable but no internet: the router's WAN/ISP side is the likely problem.";
        else if (!d.dns) d.suggestion = "DNS failing: run Flush DNS, or change the router's DNS server.";
        else d.suggestion = "Internet works but HTTPS check failed: captive portal, proxy, firewall or wrong system clock.";
        return d;
    }

    // ------------------------------------------------------------------ individual fixes

    /** Ask Android to bring up / keep an Ethernet network, which can wake a stuck interface. */
    static boolean wake(Context ctx, Out out) {
        Context c = ctx.getApplicationContext();
        out.line("Waking Ethernet (requesting the network)...");
        final ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        final CountDownLatch latch = new CountDownLatch(1);
        ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { latch.countDown(); }
        };
        boolean ok = false;
        try {
            NetworkRequest rq = new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build();
            cm.requestNetwork(rq, cb);
            ok = latch.await(8, TimeUnit.SECONDS);
        } catch (Throwable t) {
            out.line("[ !! ] Request failed: " + t.getMessage());
        } finally {
            try { cm.unregisterNetworkCallback(cb); } catch (Throwable ignored) { }
        }
        out.line(ok ? "[ OK ] Ethernet network is available" : "[ !! ] Ethernet network did not come up within 8 s");
        return ok;
    }

    /** Tell Android the connection may be broken so it re-runs its internet validation. */
    static void revalidate(Context c, Out out) {
        Network n = NetInfo.ethNet(c);
        if (n == null) { out.line("[ !! ] No Ethernet network to re-validate"); return; }
        ConnectivityManager cm = (ConnectivityManager) c.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        try {
            cm.reportNetworkConnectivity(n, false);
            out.line("[ OK ] Asked Android to re-validate Ethernet");
        } catch (Throwable t) {
            out.line("[ !! ] Re-validate failed: " + t.getMessage());
        }
        sleep(3500);
    }

    static boolean flushDns(Context ctx, Out out) {
        Context c = ctx.getApplicationContext();
        Network n = NetInfo.ethNet(c);
        out.line("Flushing DNS cache...");
        if (Sys.hasRoot()) {
            String id = n != null ? n.toString().replaceAll("[^0-9]", "") : "";
            Sys.Result r = Sys.su("ndc resolver flushdefaultif; " + (id.isEmpty() ? "" : "ndc resolver flushnet " + id), 8000);
            out.line("[ OK ] Flushed through root (ndc). " + shorten(r.out));
            return true;
        }
        if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED) {
            try {
                String old = Settings.Global.getString(c.getContentResolver(), "private_dns_mode");
                Settings.Global.putString(c.getContentResolver(), "private_dns_mode", "off");
                sleep(800);
                Settings.Global.putString(c.getContentResolver(), "private_dns_mode", old == null ? "opportunistic" : old);
                out.line("[ OK ] Reset the resolver by cycling Private DNS (setting restored)");
                return true;
            } catch (Throwable t) {
                out.line("[ !! ] Could not change Private DNS: " + t.getMessage());
            }
        }
        out.line("[ !! ] Needs root or a one-time ADB grant:");
        out.line("       adb shell pm grant com.twopct.net android.permission.WRITE_SECURE_SETTINGS");
        return false;
    }

    /** Drop and re-raise the Ethernet link so the device does a fresh DHCP. Needs root. */
    static boolean cycleLink(Context c, Out out) {
        NetInfo.Eth e = NetInfo.eth(c, false);
        String iface = e.iface;
        if (iface.isEmpty() || !iface.matches("[A-Za-z0-9_.-]+")) { out.line("[ !! ] No Ethernet interface name"); return false; }
        if (!Sys.hasRoot()) {
            out.line("[ !! ] Reset link needs root (su). Not available on this device, skipped.");
            return false;
        }
        out.line("Resetting " + iface + " (down, wait, up)...");
        Sys.Result r = Sys.su("ip link set " + iface + " down; sleep 2; ip link set " + iface + " up", 15000);
        if (!r.out.isEmpty()) out.line(shorten(r.out));
        for (int i = 0; i < 20; i++) {
            sleep(1000);
            NetInfo.Eth x = NetInfo.eth(c, false);
            if (x.hasNetwork && x.ipv4() != null) {
                out.line("[ OK ] Link is back after " + (i + 1) + " s with " + x.ipv4Cidr());
                return true;
            }
        }
        out.line("[ !! ] Link did not come back with an IP within 20 s");
        return false;
    }

    /** Turn Wi-Fi off so traffic uses Ethernet. Non-system apps usually cannot do this directly. */
    static String wifiOff(Context ctx) {
        Context c = ctx.getApplicationContext();
        try {
            WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.setWifiEnabled(false)) return "Wi-Fi turned off.";
        } catch (Throwable ignored) { }
        if (Sys.hasRoot()) {
            Sys.su("svc wifi disable", 6000);
            return "Wi-Fi turned off (root).";
        }
        return null; // caller opens the Wi-Fi settings panel
    }

    static double speedTest(Context c, Out out) {
        Network n = NetInfo.ethNet(c);
        out.line(n != null ? "Speed test over Ethernet..." : "No Ethernet network, testing the default network...");
        String[] urls = {"https://speed.cloudflare.com/__down?bytes=30000000", "https://proof.ovh.net/files/10Mb.dat"};
        for (String u : urls) {
            HttpURLConnection h = null;
            try {
                URL url = new URL(u);
                h = (HttpURLConnection) (n != null ? n.openConnection(url) : url.openConnection());
                h.setConnectTimeout(6000);
                h.setReadTimeout(8000);
                h.setUseCaches(false);
                InputStream in = h.getInputStream();
                byte[] buf = new byte[65536];
                int r = in.read(buf);
                if (r < 0) continue;
                long total = r;
                long t0 = System.nanoTime();
                long deadline = t0 + 10000000000L;
                while (System.nanoTime() < deadline && (r = in.read(buf)) >= 0) total += r;
                double secs = (System.nanoTime() - t0) / 1e9;
                if (secs <= 0.05) continue;
                double mbps = total * 8.0 / secs / 1e6;
                out.line(String.format(Locale.US, "[ OK ] Download: %.1f Mbps (%.1f MB in %.1f s)", mbps, total / 1048576.0, secs));
                return mbps;
            } catch (Throwable t) {
                out.line("[ !! ] " + u.substring(8, u.indexOf('/', 8)) + ": " + t.getMessage());
            } finally {
                if (h != null) h.disconnect();
            }
        }
        out.line("[FAIL] Speed test could not complete");
        return -1;
    }

    // ------------------------------------------------------------------ one click

    private static boolean quickOk(Context c) {
        Network en = NetInfo.ethNet(c);
        return en != null && dnsCheck(en) && httpCheck(en) == 204;
    }

    static String fixAll(Context ctx, Out out) {
        Context c = ctx.getApplicationContext();
        Sys.rootCache = null;
        out.line("=== One-click fix ===");
        Diag d = diagnose(c, out);
        if (d.allGood()) {
            out.line("Nothing to fix.");
            return "OK - no problems found";
        }
        out.line("");
        out.line("Step 1/3: wake Ethernet");
        wake(c, out);
        out.line("Step 2/3: re-validate");
        revalidate(c, out);
        if (quickOk(c)) {
            out.line("[ OK ] Connection restored.");
            return "Fixed (re-validated)";
        }
        out.line("Step 3/3: hard reset");
        boolean root = Sys.hasRoot();
        if (root) {
            cycleLink(c, out);
            flushDns(c, out);
        } else {
            out.line("No root: skipping link reset.");
            flushDns(c, out);
        }
        sleep(2500);
        if (quickOk(c)) {
            out.line("[ OK ] Connection restored.");
            return root ? "Fixed (link reset)" : "Fixed";
        }
        out.line("");
        Diag d2 = diagnose(c, out);
        out.line("Result: " + d2.suggestion);
        return "Not fixed: " + d2.suggestion;
    }

    // ------------------------------------------------------------------ speed-ups

    static final String[][] DNS = {
        {"Cloudflare", "1.1.1.1", "one.one.one.one"},
        {"Google", "8.8.8.8", "dns.google"},
        {"Quad9", "9.9.9.9", "dns.quad9.net"},
        {"OpenDNS", "208.67.222.222", "dns.opendns.com"}
    };

    private static byte[] dnsQuery(String name) {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.write(0x12); b.write(0x34); b.write(0x01); b.write(0x00);
        b.write(0); b.write(1); b.write(0); b.write(0); b.write(0); b.write(0); b.write(0); b.write(0);
        for (String part : name.split("\\.")) {
            b.write(part.length());
            for (int i = 0; i < part.length(); i++) b.write(part.charAt(i));
        }
        b.write(0); b.write(0); b.write(1); b.write(0); b.write(1);
        return b.toByteArray();
    }

    /** Round-trip time of one DNS query to a resolver, in ms, or -1. */
    static double dnsRtt(Network n, String ip) {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            if (n != null) n.bindSocket(s);
            s.setSoTimeout(1500);
            s.connect(new InetSocketAddress(InetAddress.getByName(ip), 53));
            byte[] q = dnsQuery("www.google.com");
            long t0 = System.nanoTime();
            s.send(new DatagramPacket(q, q.length));
            DatagramPacket p = new DatagramPacket(new byte[512], 512);
            s.receive(p);
            return (System.nanoTime() - t0) / 1e6;
        } catch (Throwable t) {
            return -1;
        } finally {
            if (s != null) s.close();
        }
    }

    private static double median(String ip, Network n) {
        List<Double> v = new ArrayList<Double>();
        for (int i = 0; i < 5; i++) {
            double d = dnsRtt(n, ip);
            if (d >= 0) v.add(d);
        }
        if (v.size() < 3) return -1;
        Collections.sort(v);
        return v.get(v.size() / 2);
    }

    /** Times the current DNS servers against public ones. Returns {name, host, ms, currentMs} for the best public one, or null. */
    static String[] dnsBenchmark(Context c, Out out) {
        Network n = NetInfo.ethNet(c);
        NetInfo.Eth e = NetInfo.eth(c, false);
        out.line("DNS benchmark (median of 5 lookups each)...");
        double cur = -1;
        if (!e.dns.isEmpty()) {
            for (String ip : e.dns.split("\n")) {
                if (ip.indexOf(':') >= 0) continue;
                double m = median(ip, n);
                out.line(String.format(Locale.US, "  Current %-16s %s", ip, m < 0 ? "no answer" : String.format(Locale.US, "%.0f ms", m)));
                if (m >= 0 && (cur < 0 || m < cur)) cur = m;
            }
        }
        String[] best = null;
        double bestMs = -1;
        for (String[] d : DNS) {
            double m = median(d[1], n);
            out.line(String.format(Locale.US, "  %-10s %-16s %s", d[0], d[1], m < 0 ? "no answer" : String.format(Locale.US, "%.0f ms", m)));
            if (m >= 0 && (bestMs < 0 || m < bestMs)) { bestMs = m; best = new String[]{d[0], d[2], String.valueOf(Math.round(m)), String.valueOf(Math.round(cur))}; }
        }
        if (best == null) { out.line("[ !! ] No public DNS answered. Port 53 may be blocked."); return null; }
        if (cur >= 0 && bestMs >= cur * 0.85) out.line("[ OK ] Your current DNS is already about as fast as the best public one.");
        else out.line("[ OK ] Fastest: " + best[0] + " (" + best[2] + " ms)" + (cur >= 0 ? " vs current " + best[3] + " ms" : ""));
        return best;
    }

    static boolean canSetDns(Context c) {
        return c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED || Sys.hasRoot();
    }

    private static boolean putDns(Context c, String mode, String host) {
        if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED) {
            try {
                if (host != null) Settings.Global.putString(c.getContentResolver(), "private_dns_specifier", host);
                Settings.Global.putString(c.getContentResolver(), "private_dns_mode", mode);
                return true;
            } catch (Throwable ignored) { }
        }
        if (Sys.hasRoot()) {
            String cmd = (host != null ? "settings put global private_dns_specifier " + host + "; " : "") + "settings put global private_dns_mode " + mode;
            Sys.su(cmd, 6000);
            return true;
        }
        return false;
    }

    /** Switch the system to encrypted DNS with a fast provider; reverts itself if names stop resolving. */
    static boolean applyDns(Context ctx, String host, Out out) {
        Context c = ctx.getApplicationContext();
        boolean known = false;
        for (String[] d : DNS) if (d[2].equals(host)) known = true;
        if (!known) { out.line("[ !! ] Unknown DNS provider"); return false; }
        if (!putDns(c, "hostname", host)) {
            out.line("[ !! ] Changing DNS needs a one-time ADB grant (or root):");
            out.line("       adb shell pm grant com.twopct.net android.permission.WRITE_SECURE_SETTINGS");
            return false;
        }
        sleep(2500);
        if (dnsCheck(NetInfo.ethNet(c)) || dnsCheck(null)) {
            out.line("[ OK ] Private DNS set to " + host);
            return true;
        }
        putDns(c, "opportunistic", null);
        out.line("[ !! ] Names stopped resolving (port 853 blocked?), reverted to automatic DNS.");
        return false;
    }

    static boolean resetDns(Context ctx, Out out) {
        if (putDns(ctx.getApplicationContext(), "opportunistic", null)) { out.line("[ OK ] DNS back to automatic"); return true; }
        out.line("[ !! ] Needs the ADB grant or root (see Flush DNS).");
        return false;
    }

    /** Root only: kernel TCP settings that help throughput. They reset at reboot. */
    static boolean boost(Context c, Out out) {
        if (!Sys.hasRoot()) { out.line("[ !! ] TCP boost needs root (su). Skipped."); return false; }
        NetInfo.Eth e = NetInfo.eth(c, false);
        String q = e.iface.matches("[A-Za-z0-9_.-]+") && !e.iface.isEmpty() ? "ip link set " + e.iface + " txqueuelen 1000; " : "";
        String cmd = "if grep -qw bbr /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null; then echo bbr > /proc/sys/net/ipv4/tcp_congestion_control; fi; "
                + "echo 4194304 > /proc/sys/net/core/rmem_max; echo 4194304 > /proc/sys/net/core/wmem_max; "
                + "echo '4096 131072 4194304' > /proc/sys/net/ipv4/tcp_rmem; echo '4096 65536 4194304' > /proc/sys/net/ipv4/tcp_wmem; "
                + q + "echo congestion=$(cat /proc/sys/net/ipv4/tcp_congestion_control)";
        Sys.Result r = Sys.su(cmd, 8000);
        out.line("[ OK ] TCP buffers raised. " + shorten(r.out) + " (resets at reboot)");
        return true;
    }

    static double uploadTest(Network n, Out out) {
        HttpURLConnection h = null;
        try {
            URL u = new URL("https://speed.cloudflare.com/__up");
            h = (HttpURLConnection) (n != null ? n.openConnection(u) : u.openConnection());
            h.setDoOutput(true);
            h.setRequestMethod("POST");
            h.setConnectTimeout(6000);
            h.setReadTimeout(20000);
            int size = 6 * 1024 * 1024;
            h.setFixedLengthStreamingMode(size);
            byte[] buf = new byte[65536];
            long t0 = System.nanoTime();
            OutputStream os = h.getOutputStream();
            int sent = 0;
            while (sent < size) {
                int k = Math.min(buf.length, size - sent);
                os.write(buf, 0, k);
                sent += k;
            }
            os.flush();
            h.getResponseCode();
            double mbps = size * 8.0 / ((System.nanoTime() - t0) / 1e9) / 1e6;
            out.line(String.format(Locale.US, "[ OK ] Upload: %.1f Mbps", mbps));
            return mbps;
        } catch (Throwable t) {
            out.line("[ !! ] Upload test failed: " + t.getMessage());
            return -1;
        } finally {
            if (h != null) h.disconnect();
        }
    }

    /** Download + upload + latency under load (bufferbloat). Returns a one-line summary. */
    static String fullSpeedTest(Context c, Out out) {
        Network n = NetInfo.ethNet(c);
        final String iface = NetInfo.eth(c, false).iface;
        double idle = 0; int k = 0;
        for (int i = 0; i < 4; i++) { double m = NetInfo.pingOnce(iface, "1.1.1.1"); if (m >= 0) { idle += m; k++; } }
        idle = k > 0 ? idle / k : -1;
        final List<Double> loaded = Collections.synchronizedList(new ArrayList<Double>());
        final boolean[] stop = {false};
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                while (!stop[0]) {
                    double m = NetInfo.pingOnce(iface, "1.1.1.1");
                    if (m >= 0) loaded.add(m);
                    sleep(150);
                }
            }
        });
        t.start();
        double down = speedTest(c, out);
        stop[0] = true;
        double up = uploadTest(n, out);
        double load = 0;
        synchronized (loaded) { for (double d : loaded) load += d; if (!loaded.isEmpty()) load /= loaded.size(); else load = -1; }
        StringBuilder sb = new StringBuilder();
        sb.append(down < 0 ? "down n/a" : String.format(Locale.US, "down %.0f Mbps", down));
        sb.append(up < 0 ? ", up n/a" : String.format(Locale.US, ", up %.0f Mbps", up));
        if (idle >= 0 && load >= 0) {
            double extra = load - idle;
            String g = extra < 30 ? "good" : extra < 100 ? "some bufferbloat" : "heavy bufferbloat";
            out.line(String.format(Locale.US, "Latency idle %.0f ms, under load %.0f ms (+%.0f ms): %s", idle, load, extra, g));
            if (extra >= 100) out.line("[ !! ] Big latency under load: enable SQM / Smart Queue (fq_codel or CAKE) on the router to fix lag while downloading.");
            sb.append(String.format(Locale.US, ", +%.0f ms under load", extra));
        }
        return sb.toString();
    }

    /** One click: faster DNS, TCP boost (root), then measure. */
    static String speedUp(Context ctx, Out out) {
        Context c = ctx.getApplicationContext();
        Sys.rootCache = null;
        out.line("=== Speed up ===");
        String[] b = dnsBenchmark(c, out);
        if (b != null) {
            double best = Double.parseDouble(b[2]), cur = Double.parseDouble(b[3]);
            if (cur < 0 || best < cur * 0.85) {
                if (canSetDns(c)) applyDns(c, b[1], out);
                else out.line("[ !! ] Faster DNS found (" + b[0] + "), but changing it needs the ADB grant:\n       adb shell pm grant com.twopct.net android.permission.WRITE_SECURE_SETTINGS");
            }
        }
        boost(c, out);
        String res = fullSpeedTest(c, out);
        return res;
    }

    /** Called from the periodic job when Auto-heal is on. Returns a result, or null if nothing was needed. */
    static String autoHeal(Context ctx) {
        Context c = ctx.getApplicationContext();
        NetInfo.Eth e = NetInfo.eth(c, false);
        if (!e.present || !e.linkUp) return null;
        if (e.hasNetwork && e.validated) return null;
        SharedPreferences p = Widgets.prefs(c);
        long now = System.currentTimeMillis();
        if (now - p.getLong("heal_t", 0) < 20 * 60 * 1000L) return null;
        p.edit().putLong("heal_t", now).apply();
        final StringBuilder sb = new StringBuilder();
        Out o = new Out() { @Override public void line(String s) { sb.append(s).append('\n'); } };
        wake(c, o);
        revalidate(c, o);
        boolean ok = quickOk(c);
        if (!ok && Sys.hasRoot()) { cycleLink(c, o); flushDns(c, o); sleep(2500); ok = quickOk(c); }
        String res = "Auto-heal: " + (ok ? "connection restored" : "could not fix");
        p.edit().putString("last_fix", res).putString("last_fix_log", sb.toString()).putLong("last_fix_t", System.currentTimeMillis()).apply();
        return res;
    }

    private static String shorten(String s) {
        if (s == null) return "";
        s = s.trim();
        return s.length() > 160 ? s.substring(0, 160) + "..." : s;
    }
}
