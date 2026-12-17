package com.twopct.net;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class ActionReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        final Context app = context.getApplicationContext();
        String a = intent.getAction();
        if (Widgets.ACT_FIX.equals(a)) {
            Widgets.startFix(app);
            return;
        }
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override public void run() {
                try { Widgets.updateAll(app); } finally { pr.finish(); }
            }
        }).start();
    }
}
