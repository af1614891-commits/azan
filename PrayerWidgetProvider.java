package com.example.prayerwidget;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.widget.RemoteViews;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

public class PrayerWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_REFRESH = "com.example.prayerwidget.ACTION_REFRESH";
    public static final String PREFS_NAME = "PrayerWidgetPrefs";
    public static final String KEY_ONGOING_NOTIF = "ongoing_notif";
    private static final String CHANNEL_ID = "azan_persistent_card";
    private static final int NOTIFICATION_ID = 9001;

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, appWidgetId);
        }
        updatePersistentNotification(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (ACTION_REFRESH.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || Intent.ACTION_DATE_CHANGED.equals(action)) {
            refreshAllWidgets(context);
        }
    }

    public static void refreshAllWidgets(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(context, PrayerWidgetProvider.class));
        if (ids != null && ids.length > 0) {
            for (int id : ids) {
                updateSingleWidget(context, mgr, id);
            }
        }
        updatePersistentNotification(context);
    }

    public static void updateSingleWidget(Context context, AppWidgetManager appWidgetManager, int appWidgetId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String city = prefs.getString("city", "بني سويف");
        double lat = Double.longBitsToDouble(
                prefs.getLong("lat", Double.doubleToRawLongBits(PrayerCalculator.DEFAULT_LAT))
        );
        double lng = Double.longBitsToDouble(
                prefs.getLong("lng", Double.doubleToRawLongBits(PrayerCalculator.DEFAULT_LNG))
        );

        PrayerCalculator.DayPrayers prayers = PrayerCalculator.calculateForToday(city, lat, lng);

        String row1 = "الفجر: " + prayers.fajr + "  |  الظهر: " + prayers.dhuhr + "  |  العصر: " + prayers.asr;
        String row2 = "المغرب: " + prayers.maghrib + "  |  العشاء: " + prayers.isha;

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_prayer_times);
        views.setTextViewText(R.id.tv_city, prayers.cityName);
        views.setTextViewText(R.id.tv_next_prayer, prayers.nextPrayerLabel);
        views.setTextViewText(R.id.tv_prayers_row1, row1);
        views.setTextViewText(R.id.tv_prayers_row2, row2);

        Intent openAppIntent = new Intent(context, MainActivity.class);
        PendingIntent openPendingIntent = PendingIntent.getActivity(
                context,
                appWidgetId,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_root, openPendingIntent);

        Intent refreshIntent = new Intent(context, PrayerWidgetProvider.class);
        refreshIntent.setAction(ACTION_REFRESH);
        PendingIntent refreshPendingIntent = PendingIntent.getBroadcast(
                context,
                appWidgetId + 1000,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.btn_refresh, refreshPendingIntent);

        appWidgetManager.updateAppWidget(appWidgetId, views);
    }

    public static void updatePersistentNotification(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean enabled = prefs.getBoolean(KEY_ONGOING_NOTIF, true);
        if (!enabled) {
            nm.cancel(NOTIFICATION_ID);
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "بطاقة مواقيت الأذان الدائمة",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("عرض مواقيت الصلاة والصلاة القادمة على شاشة القفل وستارة الإشعارات");
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(channel);
        }

        String city = prefs.getString("city", "بني سويف");
        double lat = Double.longBitsToDouble(
                prefs.getLong("lat", Double.doubleToRawLongBits(PrayerCalculator.DEFAULT_LAT))
        );
        double lng = Double.longBitsToDouble(
                prefs.getLong("lng", Double.doubleToRawLongBits(PrayerCalculator.DEFAULT_LNG))
        );

        PrayerCalculator.DayPrayers prayers = PrayerCalculator.calculateForToday(city, lat, lng);

        String title = prayers.cityName + " • " + prayers.nextPrayerLabel;
        String compact = "الفجر " + prayers.fajr + " | الظهر " + prayers.dhuhr + " | العصر " + prayers.asr
                + " | المغرب " + prayers.maghrib + " | العشاء " + prayers.isha;
        String expanded = "الفجر: " + prayers.fajr + "   •   الظهر: " + prayers.dhuhr + "\n"
                + "العصر: " + prayers.asr + "   •   المغرب: " + prayers.maghrib + "\n"
                + "العشاء: " + prayers.isha;

        Intent openAppIntent = new Intent(context, MainActivity.class);
        PendingIntent openPendingIntent = PendingIntent.getActivity(
                context,
                3001,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent refreshIntent = new Intent(context, PrayerWidgetProvider.class);
        refreshIntent.setAction(ACTION_REFRESH);
        PendingIntent refreshPendingIntent = PendingIntent.getBroadcast(
                context,
                3002,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(compact)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(expanded))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(openPendingIntent)
                .addAction(0, "تحديث المواقيت", refreshPendingIntent);

        nm.notify(NOTIFICATION_ID, builder.build());
    }
}
