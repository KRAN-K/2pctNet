package com.twopct.net;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/** Job 1 = periodic widget refresh. Job 2 = one-tap fix started from the widget. */
public class NetJob extends JobService {

    @Override
    public boolean onStartJob(final JobParameters params) {
        final Context app = getApplicationContext();
        final boolean fix = "fix".equals(params.getExtras().getString("action"));
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (fix) {
                        final StringBuilder sb = new StringBuilder();
                        String res;
                        try {
                            res = Fixer.fixAll(app, new Fixer.Out() {
                                @Override public void line(String s) { sb.append(s).append('\n'); }
                            });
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
