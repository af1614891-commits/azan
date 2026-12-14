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
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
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
import java.util.Locale;

public class MainActivity extends AppCompatActivity implements SensorEventListener {

    private static final int PERMISSIONS_REQ_CODE = 101;
    private WebView webView;

    private SensorManager sensorManager;
    private Sensor rotationVectorSensor;
    private Sensor accelerometer;
    private Sensor magnetometer;
    private final float[] filteredAccel = new float[3];
    private final float[] filteredMag = new float[3];
    private boolean hasAccel = false;
    private boolean hasMag = false;
    private boolean usingRotationVector = false;
    private int sensorAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH;
    private long lastCompassPushMillis = 0L;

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

        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            rotationVectorSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            magnetometer = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        }

        requestNeededPermissions();
        PrayerWidgetProvider.refreshAllWidgets(this);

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
        if (sensorManager != null) {
            if (rotationVectorSensor != null) {
                usingRotationVector = sensorManager.registerListener(
                        this, rotationVectorSensor, SensorManager.SENSOR_DELAY_GAME
                );
            }
            if (!usingRotationVector) {
                if (accelerometer != null) {
                    sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME);
                }
                if (magnetometer != null) {
                    sensorManager.registerListener(this, magnetometer, SensorManager.SENSOR_DELAY_GAME);
                }
            }
        }
        if (webView != null) {
            webView.evaluateJavascript("if(window.onNativeResumed) window.onNativeResumed();", null);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
    }

    private double getMagneticDeclination() {
        try {
            SharedPreferences prefs = getSharedPreferences(PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            double lat = Double.longBitsToDouble(
                    prefs.getLong("lat", Double.doubleToRawLongBits(PrayerCalculator.DEFAULT_LAT))
            );
            double lng = Double.longBitsToDouble(
                    prefs.getLong("lng", Double.doubleToRawLongBits(PrayerCalculator.DEFAULT_LNG))
            );
            GeomagneticField geo = new GeomagneticField(
                    (float) lat, (float) lng, 0f, System.currentTimeMillis()
            );
            return geo.getDeclination();
        } catch (Exception e) {
            return 4.5; // متوسط الانحراف المغناطيسي في مصر
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (webView == null) return;

        float[] rotationMatrix = new float[9];
        boolean matrixReady = false;

        if (event.sensor.getType() == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values);
            matrixReady = true;
        } else if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            final float alpha = 0.15f;
            if (!hasAccel) {
                System.arraycopy(event.values, 0, filteredAccel, 0, 3);
                hasAccel = true;
            } else {
                for (int i = 0; i < 3; i++) {
                    filteredAccel[i] += alpha * (event.values[i] - filteredAccel[i]);
                }
            }
        } else if (event.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
            final float alpha = 0.15f;
            if (!hasMag) {
                System.arraycopy(event.values, 0, filteredMag, 0, 3);
                hasMag = true;
            } else {
                for (int i = 0; i < 3; i++) {
                    filteredMag[i] += alpha * (event.values[i] - filteredMag[i]);
                }
            }
        }

        if (!matrixReady && hasAccel && hasMag) {
            float[] inc = new float[9];
            matrixReady = SensorManager.getRotationMatrix(rotationMatrix, inc, filteredAccel, filteredMag);
        }

        if (matrixReady) {
            long now = System.currentTimeMillis();
            if (now - lastCompassPushMillis < 50L) return;
            lastCompassPushMillis = now;

            // حساب الاتجاه المقاوم للميلان (Tilt-compensated azimuth)
            double azimuthRad;
            if (Math.abs(rotationMatrix[8]) > 0.65f) {
                // الهاتف في وضع أفقي: إسقاط الحافة العلوية للهاتف (محور Y)
                azimuthRad = Math.atan2(rotationMatrix[1], rotationMatrix[4]);
            } else {
                // الهاتف مائل بزاوية حادة: إسقاط ظهر الهاتف (-محور Z)
                azimuthRad = Math.atan2(-rotationMatrix[2], -rotationMatrix[5]);
            }

            double magneticHeading = Math.toDegrees(azimuthRad);
            double trueHeading = (magneticHeading + getMagneticDeclination() + 360.0) % 360.0;

            String js = String.format(Locale.US,
                    "if(window.onNativeCompass) window.onNativeCompass(%.2f, %d);",
                    trueHeading, sensorAccuracy);
            webView.evaluateJavascript(js, null);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        if (sensor.getType() == Sensor.TYPE_ROTATION_VECTOR || sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
            sensorAccuracy = accuracy;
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
