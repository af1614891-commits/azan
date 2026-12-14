package com.example.prayerwidget;

import android.Manifest;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.widget.RemoteViews;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public class PrayerWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_REFRESH = "com.example.prayerwidget.ACTION_REFRESH";
    public static final String ACTION_TRIGGER_AZAN = "com.example.prayerwidget.ACTION_TRIGGER_AZAN";
    public static final String ACTION_STOP_AZAN = "com.example.prayerwidget.ACTION_STOP_AZAN";
    public static final String ACTION_RESTORE_RINGER = "com.example.prayerwidget.ACTION_RESTORE_RINGER";

    public static final String PREFS_NAME = "PrayerWidgetPrefs";
    public static final String KEY_ONGOING_NOTIF = "ongoing_notif";
    public static final String KEY_AZAN_SOUND = "azan_sound_enabled";
    public static final String KEY_AUTO_SILENT = "auto_silent_enabled";
    public static final String KEY_PREV_RINGER = "prev_ringer_mode";

    private static final String CHANNEL_PERSISTENT = "azan_persistent_card";
    private static final String CHANNEL_ALERT = "azan_alert_call";
    private static final int NOTIFICATION_PERSISTENT_ID = 9001;
    private static final int NOTIFICATION_AZAN_ALERT_ID = 9002;
    private static final int ALARM_REQUEST_CODE = 7001;
    private static final int RESTORE_RINGER_REQ_CODE = 7002;

    private static MediaPlayer activePlayer;
    private static ContentObserver volumeObserver;
    private static BroadcastReceiver volumeReceiver;
    private static Context registeredVolumeContext;

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, appWidgetId);
        }
        updatePersistentNotification(context);
        scheduleNextPrayerAlarm(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        String action = intent.getAction();
        if (ACTION_TRIGGER_AZAN.equals(action)) {
            String prayerName = intent.getStringExtra("prayer_name");
            if (prayerName == null || prayerName.isEmpty()) prayerName = "الصلاة";
            triggerAzanCall(context, prayerName);
            refreshAllWidgets(context);
        } else if (ACTION_STOP_AZAN.equals(action)) {
            stopAzanAudio(context);
        } else if (ACTION_RESTORE_RINGER.equals(action)) {
            restoreRingerMode(context);
        } else if (ACTION_REFRESH.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || Intent.ACTION_DATE_CHANGED.equals(action)
                || Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            refreshAllWidgets(context);
        }
    }

    public static PrayerCalculator.DayPrayers getTodayPrayersFromPrefs(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String city = prefs.getString("city", "بني سويف");
        double lat = Double.longBitsToDouble(
                prefs.getLong("lat", Double.doubleToRawLongBits(PrayerCalculator.DEFAULT_LAT))
        );
        double lng = Double.longBitsToDouble(
                prefs.getLong("lng", Double.doubleToRawLongBits(PrayerCalculator.DEFAULT_LNG))
        );
        return PrayerCalculator.calculateForToday(city, lat, lng);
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
        scheduleNextPrayerAlarm(context);
    }

    public static void updateSingleWidget(Context context, AppWidgetManager appWidgetManager, int appWidgetId) {
        PrayerCalculator.DayPrayers prayers = getTodayPrayersFromPrefs(context);

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_prayer_times);
        views.setTextViewText(R.id.tv_city, "📍 " + prayers.cityName);
        views.setTextViewText(R.id.tv_next_prayer, prayers.nextPrayerLabel);

        long remainingMillis = Math.max(1000L, prayers.nextPrayerTimestampMillis - System.currentTimeMillis());
        long targetElapsed = SystemClock.elapsedRealtime() + remainingMillis;
        views.setChronometerCountDown(R.id.widget_countdown, true);
        views.setChronometer(R.id.widget_countdown, targetElapsed, "باقي %s", true);

        views.setTextViewText(R.id.val_fajr, prayers.fajrShort);
        views.setTextViewText(R.id.val_dhuhr, prayers.dhuhrShort);
        views.setTextViewText(R.id.val_asr, prayers.asrShort);
        views.setTextViewText(R.id.val_maghrib, prayers.maghribShort);
        views.setTextViewText(R.id.val_isha, prayers.ishaShort);

        int[] colIds = {R.id.col_fajr, R.id.col_dhuhr, R.id.col_asr, R.id.col_maghrib, R.id.col_isha};
        int[] lblIds = {R.id.lbl_fajr, R.id.lbl_dhuhr, R.id.lbl_asr, R.id.lbl_maghrib, R.id.lbl_isha};
        int[] valIds = {R.id.val_fajr, R.id.val_dhuhr, R.id.val_asr, R.id.val_maghrib, R.id.val_isha};

        for (int i = 0; i < colIds.length; i++) {
            boolean isNext = (i == prayers.nextPrayerIndex);
            views.setInt(colIds[i], "setBackgroundResource", isNext ? R.drawable.btn_refresh_bg : 0);
            views.setTextColor(lblIds[i], isNext ? Color.parseColor("#FBBF24") : Color.parseColor("#E9D5FF"));
            views.setTextColor(valIds[i], isNext ? Color.parseColor("#FBBF24") : Color.parseColor("#FFFFFF"));
        }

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

    public static void scheduleNextPrayerAlarm(Context context) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) return;

        PrayerCalculator.DayPrayers prayers = getTodayPrayersFromPrefs(context);
        long triggerAtMillis = prayers.nextPrayerTimestampMillis;
        if (triggerAtMillis <= System.currentTimeMillis()) {
            triggerAtMillis = System.currentTimeMillis() + 60_000L;
        }

        Intent alarmIntent = new Intent(context, PrayerWidgetProvider.class);
        alarmIntent.setAction(ACTION_TRIGGER_AZAN);
        alarmIntent.putExtra("prayer_name", prayers.nextPrayerName);

        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                context,
                ALARM_REQUEST_CODE,
                alarmIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
            }
        } catch (Exception e) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent);
        }
    }

    public static void triggerAzanCall(Context context, String prayerName) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean soundEnabled = prefs.getBoolean(KEY_AZAN_SOUND, true);
        boolean autoSilent = prefs.getBoolean(KEY_AUTO_SILENT, false);

        showAzanAlertNotification(context, prayerName);
        if (soundEnabled) {
            playAzanAudio(context);
        }
        if (autoSilent) {
            activateAutoSilentForPrayer(context);
        }
    }

    private static void activateAutoSilentForPrayer(Context context) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && nm != null && !nm.isNotificationPolicyAccessGranted()) {
                return;
            }
            int currentMode = am.getRingerMode();
            if (currentMode != AudioManager.RINGER_MODE_SILENT) {
                SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                prefs.edit().putInt(KEY_PREV_RINGER, currentMode).apply();
                am.setRingerMode(AudioManager.RINGER_MODE_SILENT);

                AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
                if (alarmManager != null) {
                    Intent restoreIntent = new Intent(context, PrayerWidgetProvider.class);
                    restoreIntent.setAction(ACTION_RESTORE_RINGER);
                    PendingIntent pi = PendingIntent.getBroadcast(
                            context,
                            RESTORE_RINGER_REQ_CODE,
                            restoreIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    );
                    long restoreAt = System.currentTimeMillis() + (20L * 60L * 1000L);
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, restoreAt, pi);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void restoreRingerMode(Context context) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            AudioManager am = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && nm != null && !nm.isNotificationPolicyAccessGranted()) {
                return;
            }
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int prevMode = prefs.getInt(KEY_PREV_RINGER, AudioManager.RINGER_MODE_NORMAL);
            am.setRingerMode(prevMode);
        } catch (Exception ignored) {
        }
    }

    private static void showAzanAlertNotification(Context context, String prayerName) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ALERT,
                    "تنبيه وقت الأذان",
                    NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("تنبيه دخول وقت الصلاة وتشغيل الأذان");
            channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(channel);
        }

        Intent openIntent = new Intent(context, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(
                context, 4001, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(context, PrayerWidgetProvider.class);
        stopIntent.setAction(ACTION_STOP_AZAN);
        PendingIntent stopPending = PendingIntent.getBroadcast(
                context, 4002, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("🕌 حان الآن موعد أذان " + prayerName)
                .setContentText("اضغط لإيقاف الأذان أو استخدم أزرار الصوت بالهاتف")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .addAction(0, "⏹ إيقاف الأذان", stopPending);

        nm.notify(NOTIFICATION_AZAN_ALERT_ID, builder.build());
    }

    public static File getSavedAzanFile(Context context) {
        return new File(context.getFilesDir(), "custom_azan_audio.m4a");
    }

    public static File getBuiltinDefaultAzanFile(Context context) {
        File outFile = new File(context.getFilesDir(), "builtin_default_azan_v7.m4a");
        if (outFile.exists() && outFile.length() > 100_000L) {
            return outFile;
        }
        try (InputStream in = context.getAssets().open("default_azan.m4a");
             FileOutputStream fos = new FileOutputStream(outFile)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
            if (outFile.exists() && outFile.length() > 100_000L) {
                return outFile;
            }
        } catch (Exception ignored) {
        }

        try (InputStream in = context.getAssets().open("index.html");
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
             FileOutputStream fos = new FileOutputStream(outFile)) {
            String line;
            boolean inBlock = false;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if ("<!--AZAN_M4A_BASE64_START-->".equals(trimmed)) {
                    inBlock = true;
                    continue;
                }
                if ("<!--AZAN_M4A_BASE64_END-->".equals(trimmed)) {
                    break;
                }
                if (inBlock && !trimmed.isEmpty()) {
                    byte[] decoded = Base64.decode(trimmed, Base64.DEFAULT);
                    fos.write(decoded);
                }
            }
            if (outFile.exists() && outFile.length() > 100_000L) {
                return outFile;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static synchronized boolean isAzanPlaying() {
        try {
            return activePlayer != null && activePlayer.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    public static void playAzanAudio(Context context) {
        stopAzanAudio(context);
        Context appCtx = context.getApplicationContext();

        File savedFile = getSavedAzanFile(appCtx);
        if (savedFile.exists() && savedFile.length() > 4096) {
            if (startMediaPlayerFromSource(appCtx, savedFile.getAbsolutePath())) {
                return;
            }
        }

        File builtinFile = getBuiltinDefaultAzanFile(appCtx);
        if (builtinFile != null && builtinFile.exists()) {
            startMediaPlayerFromSource(appCtx, builtinFile.getAbsolutePath());
        }
    }

    private static synchronized boolean startMediaPlayerFromSource(Context context, String path) {
        try {
            stopAzanAudio(context);
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            mp.setDataSource(path);
            mp.setOnCompletionListener(player -> {
                unregisterVolumeStopListeners();
                player.release();
                if (activePlayer == player) activePlayer = null;
            });
            mp.prepare();
            mp.start();
            activePlayer = mp;
            registerVolumeStopListeners(context.getApplicationContext());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static synchronized void registerVolumeStopListeners(Context appCtx) {
        unregisterVolumeStopListeners();
        registeredVolumeContext = appCtx;

        final AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        final int initialMusicVol = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : -1;
        final int initialRingVol = am != null ? am.getStreamVolume(AudioManager.STREAM_RING) : -1;

        volumeObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange) {
                super.onChange(selfChange);
                if (!isAzanPlaying()) return;
                if (am != null) {
                    int nowMusic = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    int nowRing = am.getStreamVolume(AudioManager.STREAM_RING);
                    if (nowMusic != initialMusicVol || nowRing != initialRingVol) {
                        stopAzanAudio(appCtx);
                    }
                } else {
                    stopAzanAudio(appCtx);
                }
            }
        };
        try {
            appCtx.getContentResolver().registerContentObserver(
                    Settings.System.CONTENT_URI, true, volumeObserver
            );
        } catch (Exception ignored) {
        }

        volumeReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                if ("android.media.VOLUME_CHANGED_ACTION".equals(intent.getAction()) && isAzanPlaying()) {
                    stopAzanAudio(appCtx);
                }
            }
        };
        try {
            IntentFilter filter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                appCtx.registerReceiver(volumeReceiver, filter);
            }
        } catch (Exception ignored) {
        }
    }

    private static synchronized void unregisterVolumeStopListeners() {
        if (registeredVolumeContext != null) {
            if (volumeObserver != null) {
                try {
                    registeredVolumeContext.getContentResolver().unregisterContentObserver(volumeObserver);
                } catch (Exception ignored) {
                }
                volumeObserver = null;
            }
            if (volumeReceiver != null) {
                try {
                    registeredVolumeContext.unregisterReceiver(volumeReceiver);
                } catch (Exception ignored) {
                }
                volumeReceiver = null;
            }
            registeredVolumeContext = null;
        }
    }

    public static synchronized void stopAzanAudio(Context context) {
        unregisterVolumeStopListeners();
        if (activePlayer != null) {
            try {
                if (activePlayer.isPlaying()) activePlayer.stop();
                activePlayer.release();
            } catch (Exception ignored) {
            }
            activePlayer = null;
        }
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(NOTIFICATION_AZAN_ALERT_ID);
        }
    }

    public static void updatePersistentNotification(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean enabled = prefs.getBoolean(KEY_ONGOING_NOTIF, true);
        if (!enabled) {
            nm.cancel(NOTIFICATION_PERSISTENT_ID);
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
                    CHANNEL_PERSISTENT,
                    "بطاقة مواقيت الصلاة الدائمة",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("عرض مواقيت الصلاة والصلاة القادمة على شاشة القفل وستارة الإشعارات");
            channel.setShowBadge(false);
            channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(channel);
        }

        PrayerCalculator.DayPrayers prayers = getTodayPrayersFromPrefs(context);

        String title = "📍 " + prayers.cityName + " • " + prayers.nextPrayerLabel;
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

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_PERSISTENT)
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
                .addAction(0, "↻ تحديث", refreshPendingIntent);

        nm.notify(NOTIFICATION_PERSISTENT_ID, builder.build());
    }
}
