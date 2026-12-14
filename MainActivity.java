package com.example.prayerwidget;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.KeyEvent;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    private static final int PERMISSIONS_REQ_CODE = 101;
    private WebView webView;

    private final ActivityResultLauncher<Intent> audioPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        copySelectedAzanFile(uri);
                    }
                }
            });

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        requestNeededPermissions();
        PrayerWidgetProvider.refreshAllWidgets(this);

        new Thread(() -> PrayerWidgetProvider.getBuiltinDefaultAzanFile(getApplicationContext())).start();

        webView = findViewById(R.id.webview_prayers);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setGeolocationEnabled(true);

        webView.addJavascriptInterface(new WidgetBridge(this), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                callback.invoke(origin, true, false);
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (PrayerWidgetProvider.isAzanPlaying()) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    PrayerWidgetProvider.stopAzanAudio(this);
                    Toast.makeText(this, "تم إيقاف صوت الأذان", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void copySelectedAzanFile(Uri uri) {
        new Thread(() -> {
            try {
                File dest = PrayerWidgetProvider.getSavedAzanFile(this);
                try (InputStream in = getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(dest)) {
                    if (in == null) return;
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
                runOnUiThread(() -> {
                    Toast.makeText(this, "تم حفظ صوت الأذان بنجاح ✓", Toast.LENGTH_LONG).show();
                    if (webView != null) {
                        webView.evaluateJavascript("if(window.onAzanFileUpdated) window.onAzanFileUpdated();", null);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() ->
                        Toast.makeText(this, "تعذر قراءة الملف الصوتي المختار.", Toast.LENGTH_SHORT).show()
                );
            }
        }).start();
    }

    private void requestNeededPermissions() {
        List<String> needed = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), PERMISSIONS_REQ_CODE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSIONS_REQ_CODE) {
            PrayerWidgetProvider.refreshAllWidgets(this);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        PrayerWidgetProvider.refreshAllWidgets(this);
        if (webView != null) {
            webView.evaluateJavascript("if(window.onNativeResumed) window.onNativeResumed();", null);
        }
    }

    private class WidgetBridge {
        private final Context appContext;

        WidgetBridge(Context context) {
            this.appContext = context.getApplicationContext();
        }

        @JavascriptInterface
        public void saveCity(String cityName, double lat, double lng) {
            SharedPreferences prefs = appContext.getSharedPreferences(
                    PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit()
                    .putString("city", cityName)
                    .putLong("lat", Double.doubleToRawLongBits(lat))
                    .putLong("lng", Double.doubleToRawLongBits(lng))
                    .apply();
            PrayerWidgetProvider.refreshAllWidgets(appContext);
        }

        @JavascriptInterface
        public void pinWidget() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    AppWidgetManager appWidgetManager = AppWidgetManager.getInstance(MainActivity.this);
                    ComponentName myProvider = new ComponentName(MainActivity.this, PrayerWidgetProvider.class);
                    if (appWidgetManager.isRequestPinAppWidgetSupported()) {
                        Intent callbackIntent = new Intent(MainActivity.this, PrayerWidgetProvider.class);
                        callbackIntent.setAction(PrayerWidgetProvider.ACTION_REFRESH);
                        PendingIntent successCallback = PendingIntent.getBroadcast(
                                MainActivity.this,
                                2001,
                                callbackIntent,
                                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                        );
                        boolean ok = appWidgetManager.requestPinAppWidget(myProvider, null, successCallback);
                        if (!ok) {
                            Toast.makeText(MainActivity.this,
                                    "اللانشر منع التثبيت المباشر؛ فعّل بطاقة شاشة القفل من الإعدادات.",
                                    Toast.LENGTH_LONG).show();
                        }
                    } else {
                        Toast.makeText(MainActivity.this,
                                "لانشر الجهاز لا يدعم التثبيت المباشر؛ استخدم بطاقة شاشة القفل.",
                                Toast.LENGTH_LONG).show();
                    }
                } else {
                    Toast.makeText(MainActivity.this, "يتطلب أندرويد 8 أو أحدث", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public boolean isOngoingNotificationEnabled() {
            SharedPreferences prefs = appContext.getSharedPreferences(
                    PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getBoolean(PrayerWidgetProvider.KEY_ONGOING_NOTIF, true);
        }

        @JavascriptInterface
        public void setOngoingNotification(boolean enabled) {
            SharedPreferences prefs = appContext.getSharedPreferences(
                    PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putBoolean(PrayerWidgetProvider.KEY_ONGOING_NOTIF, enabled).apply();

            runOnUiThread(() -> {
                if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                        ActivityCompat.requestPermissions(
                                MainActivity.this,
                                new String[]{Manifest.permission.POST_NOTIFICATIONS},
                                PERMISSIONS_REQ_CODE
                        );
                        return;
                    }
                }
                PrayerWidgetProvider.updatePersistentNotification(appContext);
                Toast.makeText(MainActivity.this,
                        enabled ? "تم تفعيل بطاقة شاشة القفل والإشعارات" : "تم إيقاف بطاقة شاشة القفل",
                        Toast.LENGTH_SHORT).show();
            });
        }

        @JavascriptInterface
        public boolean isAzanSoundEnabled() {
            SharedPreferences prefs = appContext.getSharedPreferences(
                    PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getBoolean(PrayerWidgetProvider.KEY_AZAN_SOUND, true);
        }

        @JavascriptInterface
        public void setAzanSoundEnabled(boolean enabled) {
            SharedPreferences prefs = appContext.getSharedPreferences(
                    PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putBoolean(PrayerWidgetProvider.KEY_AZAN_SOUND, enabled).apply();
            PrayerWidgetProvider.scheduleNextPrayerAlarm(appContext);
            runOnUiThread(() -> Toast.makeText(MainActivity.this,
                    enabled ? "تم تفعيل الأذان التلقائي لكل صلاة" : "تم كتم الأذان التلقائي",
                    Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public void testAzanSound() {
            PrayerWidgetProvider.playAzanAudio(appContext);
            runOnUiThread(() -> Toast.makeText(MainActivity.this,
                    "جاري تشغيل صوت الأذان (اضغط أزرار الصوت للإيقاف)...",
                    Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public void stopAzanSound() {
            PrayerWidgetProvider.stopAzanAudio(appContext);
            runOnUiThread(() -> Toast.makeText(MainActivity.this,
                    "تم إيقاف صوت الأذان",
                    Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public boolean hasCustomAzanFile() {
            File f = PrayerWidgetProvider.getSavedAzanFile(appContext);
            return f.exists() && f.length() > 4096;
        }

        @JavascriptInterface
        public void restoreDefaultAzan() {
            File f = PrayerWidgetProvider.getSavedAzanFile(appContext);
            if (f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            runOnUiThread(() -> {
                Toast.makeText(MainActivity.this, "تم تفعيل صوت الأذان الأساسي المدمج ✓", Toast.LENGTH_SHORT).show();
                if (webView != null) {
                    webView.evaluateJavascript("if(window.onAzanFileUpdated) window.onAzanFileUpdated();", null);
                }
            });
        }

        @JavascriptInterface
        public void pickAzanAudioFile() {
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("audio/*");
                audioPickerLauncher.launch(intent);
            });
        }

        @JavascriptInterface
        public boolean isAutoSilentEnabled() {
            SharedPreferences prefs = appContext.getSharedPreferences(
                    PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getBoolean(PrayerWidgetProvider.KEY_AUTO_SILENT, false);
        }

        @JavascriptInterface
        public void setAutoSilentEnabled(boolean enabled) {
            runOnUiThread(() -> {
                if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm != null && !nm.isNotificationPolicyAccessGranted()) {
                        Toast.makeText(MainActivity.this,
                                "امنح إذن عدم الإزعاج لتفعيل الصامت التلقائي وقت الصلاة",
                                Toast.LENGTH_LONG).show();
                        startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
                        return;
                    }
                }
                SharedPreferences prefs = appContext.getSharedPreferences(
                        PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
                prefs.edit().putBoolean(PrayerWidgetProvider.KEY_AUTO_SILENT, enabled).apply();
                Toast.makeText(MainActivity.this,
                        enabled ? "تم تفعيل وضع الصامت التلقائي (20 دقيقة) عند الأذان"
                                : "تم إيقاف وضع الصامت التلقائي",
                        Toast.LENGTH_SHORT).show();
            });
        }

        @JavascriptInterface
        public void vibrateTick() {
            try {
                Vibrator v = (Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
                if (v != null && v.hasVibrator()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        v.vibrate(VibrationEffect.createOneShot(22, VibrationEffect.DEFAULT_AMPLITUDE));
                    } else {
                        v.vibrate(22);
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }
}
