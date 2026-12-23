package com.twopct.net;

import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.PersistableBundle;
import android.widget.RemoteViews;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;

/** Builds and pushes the three home-screen widgets. */
final class Widgets {
    private Widgets() {}

    static final String ACT_FIX = "com.twopct.net.FIX";
    static final String ACT_SPEED = "com.twopct.net.SPEED";
    static final String ACT_REFRESH = "com.twopct.net.REFRESH";

    static final int GREEN = 0xFF2ECC71, AMBER = 0xFFF5B041, RED = 0xFFE74C3C, BLUE = 0xFF3FA9F5,
            TXT = 0xFFE6EDF3, MUTED = 0xFF8FA1B3;

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("net", Context.MODE_PRIVATE);
    }

    static void updateAll(Context ctx) {
        Context c = ctx.getApplicationContext();
        AppWidgetManager am = AppWidgetManager.getInstance(c);
        try {
            int[] ids = am.getAppWidgetIds(new ComponentName(c, EthWidget.class));
            if (ids != null && ids.length > 0) {
                RemoteViews v = eth(c);
                for (int id : ids) am.updateAppWidget(id, v);
            }
            ids = am.getAppWidgetIds(new ComponentName(c, WifiWidget.class));
            if (ids != null && ids.length > 0) {
                RemoteViews v = wifi(c);
                for (int id : ids) am.updateAppWidget(id, v);
            }
            ids = am.getAppWidgetIds(new ComponentName(c, FixWidget.class));
            if (ids != null && ids.length > 0) {
                RemoteViews v = fix(c);
                for (int id : ids) am.updateAppWidget(id, v);
            }
        } catch (Throwable ignored) { }
    }

    static PendingIntent open(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static PendingIntent bcast(Context c, String action, int rc) {
        Intent i = new Intent(c, ActionReceiver.class).setAction(action);
        return PendingIntent.getBroadcast(c, rc, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static RemoteViews eth(Context c) {
        NetInfo.Eth e = NetInfo.eth(c, false);
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_eth);
        int col;
        String status;
        if (!e.present) { status = "No Ethernet"; col = RED; }
        else if (!e.linkUp) { status = "No link"; col = RED; }
        else if (!e.hasNetwork) { status = "Link up, no IP"; col = AMBER; }
        else {
            status = e.speedText() + (e.duplexText().equals("unknown") ? "" : " " + e.duplexText());
            col = e.validated ? GREEN : AMBER;
        }
        v.setTextViewText(R.id.w_status, status);
        v.setTextColor(R.id.w_status, col);
        v.setProgressBar(R.id.w_bar, 100, e.score, false);
        v.setTextViewText(R.id.w_l1, "Quality " + e.score + "/100 - " + e.grade + (e.hasNetwork && !e.validated ? " (no internet)" : ""));
        String ip = e.ipv4();
        v.setTextViewText(R.id.w_l2, ip == null ? "No IPv4 address" : "IP " + ip + (e.gateway.isEmpty() ? "" : "  GW " + e.gateway));
        v.setTextViewText(R.id.w_l3, "PoE: " + e.poeState + (e.underVoltage ? "  LOW VOLTAGE" : ""));
        v.setTextColor(R.id.w_l3, e.underVoltage ? RED : (e.poeState.startsWith("ACTIVE") ? GREEN : MUTED));
        v.setOnClickPendingIntent(R.id.w_root, open(c));
        v.setOnClickPendingIntent(R.id.w_refresh, bcast(c, ACT_REFRESH, 1));
        return v;
    }

    static RemoteViews wifi(Context c) {
        NetInfo.Wifi w = NetInfo.wifi(c, false);
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_wifi);
        String title;
        int col;
        if (!w.enabled) { title = "Wi-Fi is off"; col = MUTED; }
        else if (!w.connected) { title = "Not connected"; col = AMBER; }
        else {
            title = w.ssid.isEmpty() ? "Connected (name hidden)" : w.ssid;
            col = w.level >= 3 ? GREEN : w.level == 2 ? AMBER : RED;
        }
        v.setTextViewText(R.id.w_status, title);
        v.setTextColor(R.id.w_status, col);
        if (w.connected) {
            v.setProgressBar(R.id.w_bar, 100, w.percent, false);
            v.setTextViewText(R.id.w_l1, w.signalText());
            String sp = w.linkMbps > 0 ? w.linkMbps + " Mbps" : "n/a";
            v.setTextViewText(R.id.w_l2, sp + "  " + w.band + (w.channel > 0 ? " ch " + w.channel : "") + (w.standard.isEmpty() ? "" : "  " + w.standard.replaceAll(" \\(.*\\)", "")));
            v.setTextViewText(R.id.w_l3, w.ip.isEmpty() ? "No IP" : "IP " + w.ip);
        } else {
            v.setProgressBar(R.id.w_bar, 100, 0, false);
            v.setTextViewText(R.id.w_l1, "");
            v.setTextViewText(R.id.w_l2, "");
            v.setTextViewText(R.id.w_l3, "");
        }
        v.setOnClickPendingIntent(R.id.w_root, open(c));
        v.setOnClickPendingIntent(R.id.w_refresh, bcast(c, ACT_REFRESH, 2));
        return v;
    }

    static RemoteViews fix(Context c) {
        SharedPreferences p = prefs(c);
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_fix);
        boolean fixing = p.getBoolean("fixing", false);
        v.setTextViewText(R.id.w_btn, fixing ? "WORKING..." : "FIX");
        String last = p.getString("last_fix", "");
        long t = p.getLong("last_fix_t", 0);
        if (last.isEmpty()) last = "Tap to diagnose and repair Ethernet";
        else last = last + "\n" + DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()).format(new Date(t));
        v.setTextViewText(R.id.w_l1, last);
        v.setTextViewText(R.id.w_btn2, fixing ? "WORKING..." : "SPEED UP");
        v.setOnClickPendingIntent(R.id.w_btn, fixing ? open(c) : bcast(c, ACT_FIX, 3));
        v.setOnClickPendingIntent(R.id.w_btn2, fixing ? open(c) : bcast(c, ACT_SPEED, 4));
        v.setOnClickPendingIntent(R.id.w_root, open(c));
        return v;
    }

    // ------------------------------------------------------------------ jobs

    static void schedule(Context c) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null || js.getPendingJob(1) != null) return;
            JobInfo ji = new JobInfo.Builder(1, new ComponentName(c, NetJob.class))
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(true)
                    .build();
            js.schedule(ji);
        } catch (Throwable ignored) { }
    }

    static void startJob(Context ctx, String action) {
        Context c = ctx.getApplicationContext();
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        PersistableBundle b = new PersistableBundle();
        b.putString("action", action);
        int jid = "speed".equals(action) ? 4 : 2;
        prefs(c).edit().putBoolean("fixing", true).apply();
        updateAll(c);
        int r = JobScheduler.RESULT_FAILURE;
        try {
            JobInfo.Builder jb = new JobInfo.Builder(jid, new ComponentName(c, NetJob.class)).setExtras(b);
            if (Build.VERSION.SDK_INT >= 31) jb.setExpedited(true);
            else jb.setOverrideDeadline(0);
            r = js.schedule(jb.build());
        } catch (Throwable ignored) { }
        if (r != JobScheduler.RESULT_SUCCESS) {
            try {
                JobInfo.Builder jb = new JobInfo.Builder(jid, new ComponentName(c, NetJob.class)).setExtras(b).setOverrideDeadline(0);
                r = js.schedule(jb.build());
            } catch (Throwable ignored) { }
        }
        if (r != JobScheduler.RESULT_SUCCESS) {
            prefs(c).edit().putBoolean("fixing", false).putString("last_fix", "Could not start fix").apply();
            updateAll(c);
        }
    }
}
