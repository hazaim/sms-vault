package com.haz.smsvault;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Home-screen widget: last backup time, tap to open SMS Vault. */
public class VaultWidgetProvider extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        SharedPreferences prefs = context.getSharedPreferences("sms_vault", Context.MODE_PRIVATE);
        long last = prefs.getLong("lastBackupAt", 0);
        String when = last > 0
                ? new SimpleDateFormat("d MMM, HH:mm", Locale.US).format(new Date(last))
                : "never";
        for (int id : ids) {
            RemoteViews views = new RemoteViews(context.getPackageName(),
                    R.layout.widget_vault);
            views.setTextViewText(R.id.widget_text, "SMS Vault\nLast backup: " + when);
            Intent open = new Intent(context, MainActivity.class);
            views.setOnClickPendingIntent(R.id.widget_text, PendingIntent.getActivity(
                    context, 0, open, PendingIntent.FLAG_IMMUTABLE));
            manager.updateAppWidget(id, views);
        }
    }
}
