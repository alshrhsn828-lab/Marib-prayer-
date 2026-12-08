package com.marib.prayer;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

public class MainActivity extends Activity {

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private String pendingAudioTargetKey = null;
    private static final int FILE_CHOOSER_REQ = 1001;
    private static final int NOTIF_PERM_REQ = 1002;
    private static final int AUDIO_PICK_REQ = 1003;

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        getWindow().getDecorView().setBackgroundColor(0xFF07291E);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            webView.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets sb = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
                return insets;
            });
        } else {
            webView.setFitsSystemWindows(true);
        }

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setMediaPlaybackRequiresUserGesture(false);

        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCb,
                                             FileChooserParams fileChooserParams) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = filePathCb;
                try {
                    startActivityForResult(fileChooserParams.createIntent(), FILE_CHOOSER_REQ);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });

        webView.addJavascriptInterface(new Bridge(), "AndroidBridge");
        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");

        requestNeededPermissions();
        AlarmScheduler.rescheduleAll(this);
    }

    private void requestNeededPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIF_PERM_REQ);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == AUDIO_PICK_REQ) {
            String targetKey = pendingAudioTargetKey;
            pendingAudioTargetKey = null;
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null && targetKey != null) {
                savePickedAudioToInternal(data.getData(), targetKey);
            }
            return;
        }
        if (requestCode == FILE_CHOOSER_REQ && filePathCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    private String destFileNameForKey(String targetKey) {
        return "prayer_custom".equals(targetKey) ? "custom_prayer.audio" : "custom_" + targetKey + ".audio";
    }

    private String getFileNameFromUri(Uri uri) {
        String name = "ملف صوتي";
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String val = c.getString(idx);
                    if (val != null && !val.trim().isEmpty()) name = val.trim();
                }
            }
        } catch (Exception ignored) {}
        return name;
    }

    private void savePickedAudioToInternal(Uri uri, String targetKey) {
        String destName = destFileNameForKey(targetKey);
        String displayName = getFileNameFromUri(uri);
        File outFile = new File(getFilesDir(), destName);
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(outFile)) {
            if (in == null) return;
            byte[] buf = new byte[8192];
            int len;
            while ((len = in.read(buf)) > 0) out.write(buf, 0, len);
            out.flush();

            getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE)
                    .edit().putString("name_" + targetKey, displayName).apply();

            final String js = "if(window.onNativeAudioPicked) window.onNativeAudioPicked("
                    + JSONObject.quote(targetKey) + "," + JSONObject.quote(displayName) + ");";
            runOnUiThread(() -> webView.evaluateJavascript(js, null));
        } catch (Exception ignored) {}
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    public class Bridge {
        @JavascriptInterface
        public boolean isNativeApp() { return true; }

        @JavascriptInterface
        public void syncConfig(String jsonStr) {
            AlarmScheduler.saveConfigFromJson(MainActivity.this, jsonStr);
        }

        @JavascriptInterface
        public void testDhikrIdx(int idx, String phrase) {
            AlarmReceiver.triggerDhikrNow(MainActivity.this, idx, phrase);
        }

        @JavascriptInterface
        public void testDhikr(String phrase) {
            AlarmReceiver.triggerDhikrNow(MainActivity.this, -1, phrase);
        }

        @JavascriptInterface
        public void testPrayer() {
            AlarmReceiver.triggerPrayerNow(MainActivity.this, "الظهر (تجربة)");
        }

        @JavascriptInterface
        public void stopAlarm() {
            AlarmReceiver.stopCurrentSound(MainActivity.this);
        }

        @JavascriptInterface
        public void pickAudioFile(String targetKey) {
            runOnUiThread(() -> {
                pendingAudioTargetKey = targetKey;
                try {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("audio/*");
                    startActivityForResult(intent, AUDIO_PICK_REQ);
                } catch (Exception e) {
                    try {
                        Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                        fallback.setType("audio/*");
                        startActivityForResult(fallback, AUDIO_PICK_REQ);
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void clearCustomAudio(String targetKey) {
            try {
                File f = new File(getFilesDir(), destFileNameForKey(targetKey));
                if (f.exists()) f.delete();
                getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE)
                        .edit().remove("name_" + targetKey).apply();
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public String getSavedAudioNamesJson() {
            JSONObject obj = new JSONObject();
            SharedPreferences sp = getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
            String[] keys = {"prayer_custom", "dhikr_0", "dhikr_1", "dhikr_2", "dhikr_3", "dhikr_4"};
            for (String k : keys) {
                File f = new File(getFilesDir(), destFileNameForKey(k));
                if (f.exists() && f.length() > 0) {
                    try { obj.put(k, sp.getString("name_" + k, "ملف صوتي محفوظ")); } catch (Exception ignored) {}
                }
            }
            return obj.toString();
        }

        @JavascriptInterface
        public void requestPermissionsAndAlarms() {
            runOnUiThread(() -> {
                requestNeededPermissions();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                    if (am != null && !am.canScheduleExactAlarms()) {
                        try {
                            Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                            i.setData(Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        } catch (Exception ignored) {}
                    }
                }
            });
        }

        @JavascriptInterface
        public void openBatterySettings() {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                } catch (Exception ignored) {}
            });
        }
    }
}
