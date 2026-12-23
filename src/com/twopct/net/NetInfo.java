package com.twopct.net;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Collects Ethernet, PoE and Wi-Fi information. All calls are quick except pingOnce(). */
final class NetInfo {
    private NetInfo() {}

    // ------------------------------------------------------------------ Ethernet

    static final class Eth {
        boolean present, linkUp, hasNetwork, validated, internet, isDefault;
        String iface = "", oper = "", duplex = "", mac = "", gateway = "", dns = "", domains = "";
        List<String> addrs = new ArrayList<String>();
        int speedMbps = -1, mtu = -1, reportedDownKbps = -1, reportedUpKbps = -1;
        long rxBytes = -1, txBytes = -1, rxPk = -1, txPk = -1, rxErr = -1, txErr = -1;
        long rxDrop = -1, txDrop = -1, coll = -1, crc = -1;
        double rxMbps = -1, txMbps = -1;
        double latAvg = -1, latLast = -1, jitter = -1, lossPct = -1;
        String poeState = "Unknown", poeNote = "";
        boolean poeHardware, underVoltage;
        int score;
        String grade = "";

        String ipv4() {
            for (String a : addrs) {
                if (a.indexOf('.') > 0 && a.indexOf(':') < 0) return a.substring(0, a.indexOf('/') > 0 ? a.indexOf('/') : a.length());
            }
            return null;
        }

        String ipv4Cidr() {
            for (String a : addrs) if (a.indexOf('.') > 0 && a.indexOf(':') < 0) return a;
            return "none";
        }

        String ipv6() {
            StringBuilder sb = new StringBuilder();
            for (String a : addrs) {
                if (a.indexOf(':') >= 0) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(a);
                }
            }
            return sb.length() == 0 ? "none" : sb.toString();
        }

        String speedText() {
            if (speedMbps > 0) return fmtSpeed(speedMbps);
            if (reportedDownKbps > 0) return "~" + fmtSpeed(reportedDownKbps / 1000) + " (reported)";
            return "unknown";
        }

        String duplexText() {
            if (duplex == null || duplex.isEmpty() || duplex.equals("unknown")) return "unknown";
            return duplex.substring(0, 1).toUpperCase(Locale.US) + duplex.substring(1);
        }
    }

    static String fmtSpeed(int mbps) {
        if (mbps >= 1000) {
            double g = mbps / 1000.0;
            return (g == Math.floor(g) ? String.valueOf((int) g) : String.format(Locale.US, "%.1f", g)) + " Gbps";
        }
        return mbps + " Mbps";
    }

    static Network findNet(ConnectivityManager cm, int transport) {
        try {
            Network best = null;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(transport)) {
                    best = n;
                    if (nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return n;
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    static Network ethNet(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        return findNet(cm, NetworkCapabilities.TRANSPORT_ETHERNET);
    }

    private static String guessIface() {
        try {
            String[] names = new File("/sys/class/net").list();
            if (names != null) {
                java.util.Arrays.sort(names);
                for (String n : names) if (n.startsWith("eth") || n.startsWith("en")) return n;
            }
        } catch (Throwable ignored) { }
        try {
            for (java.util.Enumeration<java.net.NetworkInterface> en = java.net.NetworkInterface.getNetworkInterfaces(); en != null && en.hasMoreElements(); ) {
                String n = en.nextElement().getName();
                if (n.startsWith("eth") || n.startsWith("en")) return n;
            }
        } catch (Throwable ignored) { }
        return "";
    }

    private static long lRx = -1, lTx = -1, lT = 0;

    static synchronized Eth eth(Context ctx, boolean live) {
        Context c = ctx.getApplicationContext();
        Eth e = new Eth();
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        Network en = findNet(cm, NetworkCapabilities.TRANSPORT_ETHERNET);
        if (en != null) {
            e.hasNetwork = true;
            e.present = true;
            try {
                NetworkCapabilities nc = cm.getNetworkCapabilities(en);
                if (nc != null) {
                    e.validated = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                    e.internet = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                    e.reportedDownKbps = nc.getLinkDownstreamBandwidthKbps();
                    e.reportedUpKbps = nc.getLinkUpstreamBandwidthKbps();
                }
                LinkProperties lp = cm.getLinkProperties(en);
                if (lp != null) {
                    if (lp.getInterfaceName() != null) e.iface = lp.getInterfaceName();
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        e.addrs.add(la.getAddress().getHostAddress() + "/" + la.getPrefixLength());
                    }
                    String gw4 = null, gw6 = null;
                    for (RouteInfo r : lp.getRoutes()) {
                        if (!r.isDefaultRoute()) continue;
                        InetAddress g = r.getGateway();
                        if (g == null || g.isAnyLocalAddress()) continue;
                        if (g instanceof Inet4Address) { if (gw4 == null) gw4 = g.getHostAddress(); }
                        else if (gw6 == null) gw6 = g.getHostAddress();
                    }
                    e.gateway = gw4 != null ? gw4 : (gw6 != null ? gw6 : "");
                    StringBuilder d = new StringBuilder();
                    for (InetAddress a : lp.getDnsServers()) {
                        if (d.length() > 0) d.append("\n");
                        d.append(a.getHostAddress());
                    }
                    e.dns = d.toString();
                    e.domains = lp.getDomains() == null ? "" : lp.getDomains();
                    if (Build.VERSION.SDK_INT >= 29) e.mtu = lp.getMtu();
                }
                Network def = cm.getActiveNetwork();
                e.isDefault = en.equals(def);
            } catch (Throwable ignored) { }
        }
        if (e.iface.isEmpty()) e.iface = guessIface();
        if (!e.iface.isEmpty()) e.present = true;

        if (e.present && !e.iface.isEmpty()) {
            String b = "/sys/class/net/" + e.iface + "/";
            String carrier = Sys.read(b + "carrier");
            e.oper = nz(Sys.read(b + "operstate"));
            if (carrier != null) e.linkUp = carrier.equals("1");
            else if (!e.oper.isEmpty()) e.linkUp = e.oper.equals("up") || e.hasNetwork;
            else e.linkUp = e.hasNetwork;
            long sp = Sys.readLong(b + "speed", -1);
            if (sp > 0 && sp < 400000) e.speedMbps = (int) sp;
            e.duplex = nz(Sys.read(b + "duplex"));
            e.mac = nz(Sys.read(b + "address"));
            if (e.mtu <= 0) e.mtu = (int) Sys.readLong(b + "mtu", -1);
            String s = b + "statistics/";
            e.rxBytes = Sys.readLong(s + "rx_bytes", -1);
            e.txBytes = Sys.readLong(s + "tx_bytes", -1);
            e.rxPk = Sys.readLong(s + "rx_packets", -1);
            e.txPk = Sys.readLong(s + "tx_packets", -1);
            e.rxErr = Sys.readLong(s + "rx_errors", -1);
            e.txErr = Sys.readLong(s + "tx_errors", -1);
            e.rxDrop = Sys.readLong(s + "rx_dropped", -1);
            e.txDrop = Sys.readLong(s + "tx_dropped", -1);
            e.coll = Sys.readLong(s + "collisions", -1);
            e.crc = Sys.readLong(s + "rx_crc_errors", -1);
        }
        if (e.hasNetwork && !e.linkUp && !e.oper.equals("down")) e.linkUp = true;

        if (live && e.rxBytes >= 0) {
            long now = SystemClock.elapsedRealtime();
            if (lRx >= 0 && now > lT && e.rxBytes >= lRx && e.txBytes >= lTx) {
                double dt = (now - lT) / 1000.0;
                e.rxMbps = (e.rxBytes - lRx) * 8.0 / dt / 1e6;
                e.txMbps = (e.txBytes - lTx) * 8.0 / dt / 1e6;
            }
            lRx = e.rxBytes;
            lTx = e.txBytes;
            lT = now;
        }

        double[] st = Probe.stats();
        e.latAvg = st[0];
        e.jitter = st[1];
        e.lossPct = st[2];
        e.latLast = st[3];

        detectPoe(e);
        score(e);
        return e;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    // ------------------------------------------------------------------ PoE

    /**
     * Android has no API for PoE. This looks for evidence of a PoE HAT / PoE hardware that the
     * kernel or Raspberry Pi firmware exposes, plus an under-voltage flag. It is best effort.
     */
    private static void detectPoe(Eth e) {
        String product = Sys.read("/proc/device-tree/hat/product");
        String vendor = Sys.read("/proc/device-tree/hat/vendor");
        String model = Sys.read("/proc/device-tree/model");
        boolean hat = product != null && product.toLowerCase(Locale.US).contains("poe");
        boolean named = false;
        try {
            File[] hw = new File("/sys/class/hwmon").listFiles();
            if (hw != null) {
                for (File f : hw) {
                    String n = Sys.read(new File(f, "name").getPath());
                    if (n == null) continue;
                    String l = n.toLowerCase(Locale.US);
                    if (l.contains("poe")) named = true;
                    if (l.contains("rpi_volt") || l.contains("volt")) {
                        String a = Sys.read(new File(f, "in0_lcrit_alarm").getPath());
                        if ("1".equals(a)) e.underVoltage = true;
                    }
                }
            }
            File[] cd = new File("/sys/class/thermal").listFiles();
            if (cd != null) {
                for (File f : cd) {
                    String t = Sys.read(new File(f, "type").getPath());
                    if (t != null && t.toLowerCase(Locale.US).contains("poe")) named = true;
                }
            }
        } catch (Throwable ignored) { }
        e.poeHardware = hat || named;

        StringBuilder note = new StringBuilder();
        if (e.poeHardware && e.linkUp) {
            e.poeState = "ACTIVE (likely)";
            note.append("PoE hardware detected");
            if (product != null && !product.isEmpty()) note.append(" (").append(product).append(")");
            note.append(" and the Ethernet link is up, so the board can be powered over PoE.");
        } else if (e.poeHardware) {
            e.poeState = "Not active";
            note.append("PoE hardware detected, but there is no Ethernet link, so no PoE power is arriving.");
        } else if (!e.present) {
            e.poeState = "N/A";
            note.append("No Ethernet interface.");
        } else if (!e.linkUp) {
            e.poeState = "No link";
            note.append("No Ethernet link, so no PoE power can be arriving over this port.");
        } else {
            e.poeState = "Not detected";
            note.append("No PoE hardware is reported by this device. Android cannot read the switch's power negotiation, "
                    + "so a passive/active PoE splitter, or a board powered over PoE without a HAT, is invisible to apps.");
        }
        if (model != null && !model.isEmpty()) note.append("\nDevice: ").append(model);
        if (vendor != null && !vendor.isEmpty()) note.append(" | HAT vendor: ").append(vendor);
        if (e.underVoltage) {
            note.append("\nWARNING: under-voltage flag is set. The power source (PoE budget, cable or splitter) is not delivering enough.");
        }
        e.poeNote = note.toString();
    }

    // ------------------------------------------------------------------ quality score

    private static void score(Eth e) {
        if (!e.present) { e.score = 0; e.grade = "No Ethernet"; return; }
        if (!e.linkUp) { e.score = 0; e.grade = "No link"; return; }
        int s = 100;
        if (e.speedMbps > 0) {
            if (e.speedMbps <= 10) s -= 60;
            else if (e.speedMbps <= 100) s -= 30;
            else if (e.speedMbps < 1000) s -= 10;
        }
        if ("half".equals(e.duplex)) s -= 20;
        if (!e.hasNetwork) s -= 35;
        else if (!e.validated) s -= 25;
        if (e.underVoltage) s -= 10;
        long pk = Math.max(0, e.rxPk) + Math.max(0, e.txPk);
        long bad = Math.max(0, e.rxErr) + Math.max(0, e.txErr) + Math.max(0, e.rxDrop) + Math.max(0, e.txDrop) + Math.max(0, e.crc);
        if (pk > 1000 && bad > 0) {
            double r = bad * 100.0 / pk;
            if (r > 1) s -= 25; else if (r > 0.1) s -= 10; else s -= 3;
        }
        if (e.lossPct >= 0) {
            if (e.lossPct > 10) s -= 40; else if (e.lossPct > 2) s -= 20; else if (e.lossPct > 0) s -= 8;
        }
        if (e.latAvg >= 0) {
            if (e.latAvg > 100) s -= 20; else if (e.latAvg > 30) s -= 10; else if (e.latAvg > 10) s -= 3;
        }
        s = Math.max(0, Math.min(100, s));
        e.score = s;
        e.grade = s >= 90 ? "Excellent" : s >= 75 ? "Good" : s >= 50 ? "Fair" : s >= 25 ? "Poor" : "Bad";
    }

    // ------------------------------------------------------------------ gateway probe

    static final class Probe {
        private static final List<Double> samples = new ArrayList<Double>();
        private static String target = "";

        static synchronized void add(String tgt, double ms) {
            if (!tgt.equals(target)) { samples.clear(); target = tgt; }
            samples.add(ms);
            while (samples.size() > 30) samples.remove(0);
        }

        static synchronized void clear() { samples.clear(); target = ""; }

        /** returns {avg ms, jitter ms, loss %, last ms}; -1 when unknown */
        static synchronized double[] stats() {
            int n = samples.size();
            if (n == 0) return new double[]{-1, -1, -1, -1};
            int lost = 0, ok = 0;
            double sum = 0, jit = 0, prev = -1;
            int jn = 0;
            for (double d : samples) {
                if (d < 0) { lost++; continue; }
                ok++;
                sum += d;
                if (prev >= 0) { jit += Math.abs(d - prev); jn++; }
                prev = d;
            }
            double avg = ok > 0 ? sum / ok : -1;
            double j = jn > 0 ? jit / jn : (ok > 0 ? 0 : -1);
            double last = samples.get(n - 1);
            return new double[]{avg, j, lost * 100.0 / n, last};
        }
    }

    private static final Pattern TIME = Pattern.compile("time[=<]([0-9.]+)\\s*ms");

    /** One ICMP echo through the ethernet interface when possible. Returns ms, or -1 on loss. */
    static double pingOnce(String iface, String host) {
        if (host == null || !host.matches("[0-9a-fA-F:.]+")) return -1;
        List<String> cmds = new ArrayList<String>();
        if (iface != null && iface.matches("[A-Za-z0-9_.-]+") && !iface.isEmpty()) {
            cmds.add("ping -c 1 -W 1 -I " + iface + " " + host);
        }
        cmds.add("ping -c 1 -W 1 " + host);
        for (String cmd : cmds) {
            Sys.Result r = Sys.sh(cmd, 4000);
            Matcher m = TIME.matcher(r.out);
            if (m.find()) {
                try { return Double.parseDouble(m.group(1)); } catch (Throwable ignored) { }
            }
            if (r.out.contains("packet loss") || r.out.contains("0 received")) return -1;
        }
        return -1;
    }

    static void sampleProbe(Eth e) {
        String gw = e.gateway;
        if (gw == null || gw.isEmpty() || gw.indexOf(':') >= 0 || !e.linkUp) return;
        double ms = pingOnce(e.iface, gw);
        Probe.add(gw, ms);
    }

    // ------------------------------------------------------------------ Wi-Fi

    static final class Scan {
        String ssid = "", bssid = "", caps = "";
        int rssi, freq, channel;
    }

    static final class Wifi {
        boolean enabled, connected, needsLocation, validated, isDefault;
        String ssid = "", bssid = "", standard = "", band = "", ip = "", gateway = "", dns = "", security = "";
        int rssi = -127, level, percent, linkMbps = -1, txMbps = -1, rxMbps = -1, freq, channel, sameChannel;
        List<Scan> nearby = new ArrayList<Scan>();
        String advice = "";

        String signalText() {
            if (!connected) return "not connected";
            String[] names = {"Very weak", "Weak", "Fair", "Good", "Excellent"};
            return rssi + " dBm  (" + percent + "%, " + names[Math.max(0, Math.min(4, level))] + ")";
        }
    }

    static int levelOf(int rssi) {
        return rssi >= -50 ? 4 : rssi >= -60 ? 3 : rssi >= -70 ? 2 : rssi >= -80 ? 1 : 0;
    }

    static int channelOf(int f) {
        if (f >= 2412 && f <= 2484) return f == 2484 ? 14 : (f - 2407) / 5;
        if (f >= 5000 && f < 5925) return (f - 5000) / 5;
        if (f >= 5925) return (f - 5950) / 5;
        return 0;
    }

    static String bandOf(int f) {
        if (f <= 0) return "";
        return f < 3000 ? "2.4 GHz" : f < 5925 ? "5 GHz" : "6 GHz";
    }

    static Wifi wifi(Context ctx, boolean wantScan) {
        Context c = ctx.getApplicationContext();
        Wifi w = new Wifi();
        try {
            WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (wm == null) return w;
            w.enabled = wm.isWifiEnabled();
            Network wn = findNet(cm, NetworkCapabilities.TRANSPORT_WIFI);
            w.connected = wn != null;
            if (wn != null) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(wn);
                if (nc != null) w.validated = nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                w.isDefault = wn.equals(cm.getActiveNetwork());
                LinkProperties lp = cm.getLinkProperties(wn);
                if (lp != null) {
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        if (la.getAddress() instanceof Inet4Address) { w.ip = la.getAddress().getHostAddress(); break; }
                    }
                    for (RouteInfo r : lp.getRoutes()) {
                        if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address) { w.gateway = r.getGateway().getHostAddress(); break; }
                    }
                    StringBuilder d = new StringBuilder();
                    for (InetAddress a : lp.getDnsServers()) {
                        if (d.length() > 0) d.append(", ");
                        d.append(a.getHostAddress());
                    }
                    w.dns = d.toString();
                }
            }
            WifiInfo wi = wm.getConnectionInfo();
            if (wi != null && w.connected) {
                String s = wi.getSSID();
                if (s == null || s.equals("<unknown ssid>") || s.equals("0x")) { w.needsLocation = true; s = ""; }
                if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
                w.ssid = s;
                w.bssid = nz(wi.getBSSID());
                if (w.bssid.equals("02:00:00:00:00:00")) w.bssid = "";
                w.rssi = wi.getRssi();
                w.level = levelOf(w.rssi);
                w.percent = Math.max(0, Math.min(100, 2 * (w.rssi + 100)));
                w.linkMbps = wi.getLinkSpeed();
                if (Build.VERSION.SDK_INT >= 29) {
                    w.txMbps = wi.getTxLinkSpeedMbps();
                    w.rxMbps = wi.getRxLinkSpeedMbps();
                }
                w.freq = wi.getFrequency();
                w.channel = channelOf(w.freq);
                w.band = bandOf(w.freq);
                if (Build.VERSION.SDK_INT >= 30) {
                    switch (wi.getWifiStandard()) {
                        case 1: w.standard = "Legacy (802.11a/b/g)"; break;
                        case 4: w.standard = "Wi-Fi 4 (802.11n)"; break;
                        case 5: w.standard = "Wi-Fi 5 (802.11ac)"; break;
                        case 6: w.standard = "Wi-Fi 6 (802.11ax)"; break;
                        case 7: w.standard = "802.11ad"; break;
                        case 8: w.standard = "Wi-Fi 7 (802.11be)"; break;
                        default: w.standard = ""; break;
                    }
                }
            }
            if (wantScan && w.enabled) {
                try { wm.startScan(); } catch (Throwable ignored) { }
            }
            try {
                List<ScanResult> rs = wm.getScanResults();
                if (rs != null) {
                    Set<String> seen = new HashSet<String>();
                    List<Scan> list = new ArrayList<Scan>();
                    for (ScanResult r : rs) {
                        if (r.BSSID == null || !seen.add(r.BSSID)) continue;
                        Scan s = new Scan();
                        s.ssid = r.SSID == null || r.SSID.isEmpty() ? "(hidden)" : r.SSID;
                        s.bssid = r.BSSID;
                        s.rssi = r.level;
                        s.freq = r.frequency;
                        s.channel = channelOf(r.frequency);
                        s.caps = r.capabilities == null ? "" : r.capabilities;
                        list.add(s);
                        if (w.connected && r.BSSID.equalsIgnoreCase(w.bssid)) w.security = secOf(s.caps);
                    }
                    Collections.sort(list, new Comparator<Scan>() {
                        @Override public int compare(Scan a, Scan b) { return b.rssi - a.rssi; }
                    });
                    w.nearby = list;
                    for (Scan s : list) {
                        if (w.connected && s.channel == w.channel && bandOf(s.freq).equals(w.band)
                                && !s.bssid.equalsIgnoreCase(w.bssid)) w.sameChannel++;
                    }
                }
            } catch (SecurityException se) {
                w.needsLocation = true;
            }
        } catch (Throwable ignored) { }
        advise(w);
        return w;
    }

    static void advise(Wifi w) {
        if (!w.connected) return;
        StringBuilder sb = new StringBuilder();
        if (w.rssi <= -75) sb.append("Weak signal: move closer, or use Ethernet. ");
        if ("2.4 GHz".equals(w.band)) {
            for (Scan s : w.nearby) {
                if (!w.ssid.isEmpty() && s.ssid.equals(w.ssid) && s.freq >= 5000) {
                    sb.append("This network also broadcasts on 5 GHz (ch ").append(s.channel).append("): switch to it for more speed. ");
                    break;
                }
            }
            int[] load = new int[3];
            for (Scan s : w.nearby) {
                if (s.freq < 3000) load[s.channel <= 3 ? 0 : s.channel <= 8 ? 1 : 2] += Math.max(1, s.rssi + 100);
            }
            int cur = w.channel <= 3 ? 0 : w.channel <= 8 ? 1 : 2;
            int best = 0;
            for (int i = 1; i < 3; i++) if (load[i] < load[best]) best = i;
            int[] chs = {1, 6, 11};
            if (best != cur && load[best] * 10 < load[cur] * 7) {
                sb.append("Channel ").append(chs[best]).append(" is much quieter than yours: change it in the router. ");
            }
        } else if (w.sameChannel >= 4) {
            sb.append("Crowded channel (").append(w.sameChannel).append(" other APs): pick another channel in the router. ");
        }
        if (sb.length() == 0) sb.append(w.level >= 3 ? "Wi-Fi looks healthy." : "Signal is only fair: a closer spot or 5 GHz would help.");
        w.advice = sb.toString().trim();
    }

    static String secOf(String caps) {
        String c = caps == null ? "" : caps.toUpperCase(Locale.US);
        if (c.contains("SAE")) return c.contains("PSK") ? "WPA2/WPA3" : "WPA3";
        if (c.contains("WPA2")) return c.contains("WPA-") || c.contains("[WPA]") ? "WPA/WPA2" : "WPA2";
        if (c.contains("WPA")) return "WPA";
        if (c.contains("WEP")) return "WEP (insecure)";
        if (c.contains("OWE")) return "Enhanced Open";
        return "Open";
    }
}
