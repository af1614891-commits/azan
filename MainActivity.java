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
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity {

    private static final int PERMISSIONS_REQ_CODE = 101;
    private static final String OTA_FILE_NAME = "ota_index.html";
    private static final String[] OTA_REMOTE_URLS = {
            "https://raw.githubusercontent.com/af1614891-commits/azan/main/index.html",
            "https://af1614891-commits.github.io/azan/index.html"
    };

    private WebView webView;
    private volatile String currentLoadedHtmlHash = "";
    private volatile int currentLoadedUiVersion = 0;
    private volatile boolean otaCheckInProgress = false;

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

        loadInitialHtml();
        checkForOtaUpdate(false);

        requestNeededPermissions();
        PrayerWidgetProvider.refreshAllWidgets(this);
    }

    private void loadInitialHtml() {
        String bundledHtml = readBundledAssetHtml();
        int bundledVer = extractUiVersion(bundledHtml);

        File otaFile = new File(getFilesDir(), OTA_FILE_NAME);
        String activeHtml = bundledHtml;

        if (otaFile.exists() && otaFile.length() > 10_000L) {
            String otaHtml = readFileUtf8(otaFile);
            if (isValidAppHtml(otaHtml)) {
                int otaVer = extractUiVersion(otaHtml);
                if (otaVer >= bundledVer) {
                    activeHtml = otaHtml;
                } else {
                    // Bundled APK is newer than cached OTA file; discard stale cache
                    //noinspection ResultOfMethodCallIgnored
                    otaFile.delete();
                }
            } else {
                //noinspection ResultOfMethodCallIgnored
                otaFile.delete();
            }
        }

        currentLoadedUiVersion = extractUiVersion(activeHtml);
        currentLoadedHtmlHash = sha256(activeHtml);

        if (activeHtml != null && !activeHtml.isEmpty()) {
            webView.loadDataWithBaseURL(
                    "file:///android_asset/index.html",
                    activeHtml,
                    "text/html",
                    "UTF-8",
                    null
            );
        } else {
            webView.loadUrl("file:///android_asset/index.html");
        }
    }

    private void checkForOtaUpdate(final boolean userInitiated) {
        if (otaCheckInProgress) return;
        otaCheckInProgress = true;

        new Thread(() -> {
            try {
                String remoteHtml = null;
                for (String baseUrl : OTA_REMOTE_URLS) {
                    remoteHtml = downloadTextWithTimeout(baseUrl + "?t=" + System.currentTimeMillis());
                    if (isValidAppHtml(remoteHtml)) {
                        break;
                    }
                    remoteHtml = null;
                }

                if (!isValidAppHtml(remoteHtml)) {
                    if (userInitiated) {
                        runOnUiThread(() -> Toast.makeText(
                                MainActivity.this,
                                "تعذر الاتصال بـ GitHub حالياً — تأكد من الإنترنت",
                                Toast.LENGTH_SHORT
                        ).show());
                    }
                    return;
                }

                int remoteVer = extractUiVersion(remoteHtml);
                String remoteHash = sha256(remoteHtml);

                if (remoteVer >= currentLoadedUiVersion && !remoteHash.equals(currentLoadedHtmlHash)) {
                    File tmpFile = new File(getFilesDir(), OTA_FILE_NAME + ".tmp");
                    File targetFile = new File(getFilesDir(), OTA_FILE_NAME);
                    try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                        fos.write(remoteHtml.getBytes(StandardCharsets.UTF_8));
                    }
                    if (targetFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        targetFile.delete();
                    }
                    boolean renamed = tmpFile.renameTo(targetFile);
                    if (!renamed) {
                        try (FileOutputStream fos = new FileOutputStream(targetFile)) {
                            fos.write(remoteHtml.getBytes(StandardCharsets.UTF_8));
                        }
                    }

                    final String finalHtml = remoteHtml;
                    currentLoadedUiVersion = remoteVer;
                    currentLoadedHtmlHash = remoteHash;

                    runOnUiThread(() -> {
                        if (webView != null && !isFinishing()) {
                            webView.loadDataWithBaseURL(
                                    "file:///android_asset/index.html",
                                    finalHtml,
                                    "text/html",
                                    "UTF-8",
                                    null
                            );
                            Toast.makeText(
                                    MainActivity.this,
                                    "✨ تم تحديث التطبيق تلقائياً بأحدث تعديلات GitHub",
                                    Toast.LENGTH_LONG
                            ).show();
                        }
                    });
                } else if (userInitiated) {
                    runOnUiThread(() -> Toast.makeText(
                            MainActivity.this,
                            "التطبيق محدّث بالفعل على أحدث إصدار ✓",
                            Toast.LENGTH_SHORT
                    ).show());
                }
            } catch (Exception ignored) {
                if (userInitiated) {
                    runOnUiThread(() -> Toast.makeText(
                            MainActivity.this,
                            "تعذر التحقق من التحديثات حالياً",
                            Toast.LENGTH_SHORT
                    ).show());
                }
            } finally {
                otaCheckInProgress = false;
            }
        }).start();
    }

    private String downloadTextWithTimeout(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(20000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            try (InputStream is = conn.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[4096];
                int n;
                while ((n = reader.read(buf)) != -1) {
                    sb.append(buf, 0, n);
                }
                return sb.toString();
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String readBundledAssetHtml() {
        try (InputStream is = getAssets().open("index.html");
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) != -1) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private String readFileUtf8(File file) {
        try (InputStream is = new FileInputStream(file);
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) != -1) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private boolean isValidAppHtml(String html) {
        if (html == null || html.length() < 10_000) return false;
        String lower = html.toLowerCase();
        return (lower.contains("<!doctype html") || lower.contains("<html"))
                && lower.contains("</html>")
                && html.contains("مواقيت الصلاة");
    }

    private int extractUiVersion(String html) {
        if (html == null) return 0;
        try {
            Matcher m = Pattern.compile("app-ui-version[^0-9]{1,20}([0-9]+)").matcher(html);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
        } catch (Exception ignored) {
        }
        return 12;
    }

    private String sha256(String text) {
        if (text == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            return String.valueOf(text.trim().hashCode());
        }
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
                SharedPreferences prefs = getSharedPreferences(
                        PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
                prefs.edit().putString(
                        PrayerWidgetProvider.KEY_SELECTED_AZAN,
                        PrayerWidgetProvider.AZAN_ID_CUSTOM
                ).apply();
                runOnUiThread(() -> {
                    Toast.makeText(this, "تم حفظ وتفعيل صوت الأذان المخصص ✓", Toast.LENGTH_LONG).show();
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
        public void checkOtaUpdateNow() {
            checkForOtaUpdate(true);
        }

        @JavascriptInterface
        public void openUrlExternal(String url) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    startActivity(i);
                } catch (Exception ignored) {
                }
            });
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
        public String getSelectedAzanId() {
            return PrayerWidgetProvider.getSelectedAzanId(appContext);
        }

        @JavascriptInterface
        public boolean syncOtaAzanBase64(String azanId, String base64Audio) {
            try {
                if (azanId == null || azanId.trim().isEmpty() || base64Audio == null || base64Audio.length() < 4096) {
                    return false;
                }
                String safeId = azanId.replaceAll("[^a-zA-Z0-9_-]", "");
                if (safeId.isEmpty()) return false;
                File outFile = PrayerWidgetProvider.getOtaAzanFile(appContext, safeId);
                byte[] decoded = android.util.Base64.decode(base64Audio, android.util.Base64.DEFAULT);
                if (decoded == null || decoded.length < 4096) return false;
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(decoded);
                }
                return outFile.exists() && outFile.length() > 4096L;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void selectBuiltInAzan(String azanId) {
            String normalized = PrayerWidgetProvider.AZAN_ID_DEFAULT;
            String label = "أذان الشيخ محمد قصاص (الكامل)";
            if (PrayerWidgetProvider.AZAN_ID_AKHER_NEDAA.equals(azanId)) {
                normalized = PrayerWidgetProvider.AZAN_ID_AKHER_NEDAA;
                label = "أذان آخر نداء";
            } else if (PrayerWidgetProvider.AZAN_ID_CUSTOM.equals(azanId)) {
                File f = PrayerWidgetProvider.getSavedAzanFile(appContext);
                if (f.exists() && f.length() > 4096L) {
                    normalized = PrayerWidgetProvider.AZAN_ID_CUSTOM;
                    label = "صوت مخصص من الهاتف";
                }
            } else if (azanId != null && !azanId.isEmpty() && !PrayerWidgetProvider.AZAN_ID_DEFAULT.equals(azanId)) {
                File ota = PrayerWidgetProvider.getOtaAzanFile(appContext, azanId);
                if (ota.exists() && ota.length() > 4096L) {
                    normalized = azanId.replaceAll("[^a-zA-Z0-9_-]", "");
                    label = "أذان محمّل تلقائياً";
                }
            }

            SharedPreferences prefs = appContext.getSharedPreferences(
                    PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(PrayerWidgetProvider.KEY_SELECTED_AZAN, normalized).apply();

            final String finalLabel = label;
            runOnUiThread(() -> {
                Toast.makeText(MainActivity.this, "تم اختيار: " + finalLabel + " ✓", Toast.LENGTH_SHORT).show();
                if (webView != null) {
                    webView.evaluateJavascript("if(window.onAzanFileUpdated) window.onAzanFileUpdated();", null);
                }
            });
        }

        @JavascriptInterface
        public void previewBuiltInAzan(String azanId) {
            selectBuiltInAzan(azanId);
            PrayerWidgetProvider.playAzanAudio(appContext);
        }

        @JavascriptInterface
        public boolean hasCustomAzanFile() {
            File f = PrayerWidgetProvider.getSavedAzanFile(appContext);
            return f.exists() && f.length() > 4096;
        }

        @JavascriptInterface
        public void restoreDefaultAzan() {
            SharedPreferences prefs = appContext.getSharedPreferences(
                    PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(
                    PrayerWidgetProvider.KEY_SELECTED_AZAN,
                    PrayerWidgetProvider.AZAN_ID_DEFAULT
            ).apply();
            runOnUiThread(() -> {
                Toast.makeText(MainActivity.this, "تم تفعيل أذان الشيخ محمد قصاص (الكامل) ✓", Toast.LENGTH_SHORT).show();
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
