package com.example.prayerwidget;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {

    private static final int LOCATION_REQ_CODE = 101;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                    LOCATION_REQ_CODE);
        }

        PrayerWidgetProvider.refreshAllWidgets(this);

        WebView webView = findViewById(R.id.webview_prayers);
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
    protected void onResume() {
        super.onResume();
        PrayerWidgetProvider.refreshAllWidgets(this);
    }

    private static class WidgetBridge {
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
    }
}
