package com.twopct.net;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;

public abstract class BaseWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        final Context app = context.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override public void run() {
                try { Widgets.updateAll(app); } finally { pr.finish(); }
            }
        }).start();
    }

    @Override
    public void onEnabled(Context context) {
        Widgets.schedule(context.getApplicationContext());
    }
}
