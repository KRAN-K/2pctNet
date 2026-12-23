package com.twopct.net;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/** Job 1 = periodic refresh (+ auto-heal). Job 2 = one-tap fix. Job 4 = one-tap speed up. */
public class NetJob extends JobService {

    @Override
    public boolean onStartJob(final JobParameters params) {
        final Context app = getApplicationContext();
        final String action = params.getExtras().getString("action");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if ("fix".equals(action) || "speed".equals(action)) {
                        final StringBuilder sb = new StringBuilder();
                        Fixer.Out out = new Fixer.Out() {
                            @Override public void line(String s) { sb.append(s).append('\n'); }
                        };
                        String res;
                        try {
                            res = "fix".equals(action) ? Fixer.fixAll(app, out) : "Speed: " + Fixer.speedUp(app, out);
                        } catch (Throwable t) {
                            res = "Error: " + t.getMessage();
                        }
                        Widgets.prefs(app).edit()
                                .putBoolean("fixing", false)
                                .putString("last_fix", res)
                                .putString("last_fix_log", sb.toString())
                                .putLong("last_fix_t", System.currentTimeMillis())
                                .apply();
                        final String msg = "2PctNet: " + res;
                        new Handler(Looper.getMainLooper()).post(new Runnable() {
                            @Override public void run() { Toast.makeText(app, msg, Toast.LENGTH_LONG).show(); }
                        });
                    } else if (Widgets.prefs(app).getBoolean("autoheal", false)) {
                        try { Fixer.autoHeal(app); } catch (Throwable ignored) { }
                    }
                    Widgets.updateAll(app);
                } finally {
                    jobFinished(params, false);
                }
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        Widgets.prefs(getApplicationContext()).edit().putBoolean("fixing", false).apply();
        return false;
    }
}
