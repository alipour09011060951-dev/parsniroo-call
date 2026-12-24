package com.parsniroo.marketer;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    private static final int CALL_PERMISSION_REQUEST = 701;
    private WebView webView;
    private String pendingPhone = null;
    private File webDir;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private WebViewAssetLoader assetLoader;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        setContentView(webView);

        webDir = new File(getFilesDir(), "web");
        if (!webDir.exists()) webDir.mkdirs();
        copySeedIfNeeded();

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.InternalStoragePathHandler(this, webDir))
                .build();

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        webView.addJavascriptInterface(new AndroidBridge(), "PARSNIROO_ANDROID");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if ("tel".equalsIgnoreCase(uri.getScheme())) {
                    requestCall(uri.getSchemeSpecificPart());
                    return true;
                }
                return false;
            }
        });

        loadLocalApp();
        checkForUpdate();
    }

    private void copySeedIfNeeded() {
        File index = new File(webDir, AppConfig.HTML_FILE);
        if (index.exists()) return;
        try (InputStream in = getAssets().open("index.html"); FileOutputStream out = new FileOutputStream(index)) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception ignored) {}
    }

    private void loadLocalApp() {
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    private void checkForUpdate() {
        if (AppConfig.WEB_BASE_URL.contains("YOUR-USERNAME")) return;
        executor.execute(() -> {
            try {
                String manifestText = downloadText(AppConfig.WEB_BASE_URL + AppConfig.VERSION_FILE);
                JSONObject manifest = new JSONObject(manifestText);
                String remoteVersion = manifest.optString("version", "");
                String localVersion = readLocalVersion();
                if (!remoteVersion.isEmpty() && !remoteVersion.equals(localVersion)) {
                    byte[] html = downloadBytes(AppConfig.WEB_BASE_URL + AppConfig.HTML_FILE);
                    if (html.length < 1000) throw new IllegalStateException("Downloaded HTML is unexpectedly small");
                    File temp = new File(webDir, "index.html.tmp");
                    try (FileOutputStream out = new FileOutputStream(temp)) { out.write(html); out.getFD().sync(); }
                    File target = new File(webDir, AppConfig.HTML_FILE);
                    File backup = new File(webDir, "index.html.previous");
                    if (backup.exists()) backup.delete();
                    boolean hadOld = target.exists();
                    if (hadOld && !target.renameTo(backup)) throw new IllegalStateException("Cannot back up old HTML");
                    if (!temp.renameTo(target)) {
                        if (hadOld) backup.renameTo(target);
                        throw new IllegalStateException("Cannot activate new HTML");
                    }
                    if (backup.exists()) backup.delete();
                    File version = new File(webDir, "version.txt");
                    try (FileOutputStream out = new FileOutputStream(version)) { out.write(remoteVersion.getBytes(StandardCharsets.UTF_8)); }
                    runOnUiThread(() -> {
                        if (!isFinishing()) {
                            webView.evaluateJavascript("location.reload()", null);
                            Toast.makeText(this, "نسخه جدید برنامه دریافت شد", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            } catch (Exception ignored) {
                // اگر اینترنت/سرور در دسترس نباشد، آخرین نسخه محلی بدون وقفه اجرا می‌شود.
            }
        });
    }

    private String readLocalVersion() {
        try {
            File f = new File(webDir, "version.txt");
            if (f.exists()) {
                try (InputStream in = new java.io.FileInputStream(f);
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[256]; int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    return out.toString("UTF-8");
                }
            }
        } catch (Exception ignored) {}
        return "0.1.1";
    }

    private String downloadText(String address) throws Exception {
        return new String(downloadBytes(address), StandardCharsets.UTF_8);
    }

    private byte[] downloadBytes(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(15000);
        c.setRequestProperty("Cache-Control", "no-cache");
        try {
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally { c.disconnect(); }
    }

    private void requestCall(String raw) {
        String phone = raw == null ? "" : raw.replaceAll("[^0-9+*#,;]", "");
        if (phone.isEmpty()) return;
        pendingPhone = phone;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            placeCall();
        } else {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CALL_PHONE}, CALL_PERMISSION_REQUEST);
        }
    }

    private void placeCall() {
        if (pendingPhone == null) return;
        try {
            Intent intent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + pendingPhone));
            startActivity(intent);
        } catch (Exception e) {
            Intent dial = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + pendingPhone));
            startActivity(dial);
        }
        pendingPhone = null;
    }

    @Override public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == CALL_PERMISSION_REQUEST) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) placeCall();
            else if (pendingPhone != null) {
                startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + pendingPhone)));
                pendingPhone = null;
            }
        }
    }

    public class AndroidBridge {
        @JavascriptInterface public String getPlatform() { return "android"; }
        @JavascriptInterface public String getAppVersion() { return "0.1.1"; }
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        executor.shutdownNow();
        if (webView != null) { webView.destroy(); webView = null; }
        super.onDestroy();
    }
}
