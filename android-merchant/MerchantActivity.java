package cn.jinxiangchu.merchant;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipFile;

public final class MerchantActivity extends Activity {
    private static final String HOST = "springboot-y1m0-346826-8-1531473053.sh.run.tcloudbase.com";
    private static final String WEB_PATH = "/__jxc_merchant__/";
    private static final String ENTRY = "https://" + HOST + WEB_PATH + "index.html";
    private static final int PICK_IMAGE = 1;
    private WebView web;
    private ValueCallback<Uri[]> upload;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().setNavigationBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                return trusted(uri) && "GET".equals(request.getMethod()) ? asset(uri.getPath()) : null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!request.isForMainFrame()) return false;
                if (trusted(uri) && uri.getPath() != null && uri.getPath().startsWith(WEB_PATH)) return false;
                if (request.hasGesture() && "https".equals(uri.getScheme())) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (ActivityNotFoundException ignored) {
                        Toast.makeText(MerchantActivity.this, "设备上没有可用的浏览器", Toast.LENGTH_SHORT).show();
                    }
                }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> result, FileChooserParams params) {
                if (upload != null) upload.onReceiveValue(null);
                upload = result;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT)
                            .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK_IMAGE);
                } catch (ActivityNotFoundException ignored) {
                    upload.onReceiveValue(null);
                    upload = null;
                }
                return true;
            }
        });
        setContentView(web);
        loadBundledPage();
    }

    private void loadBundledPage() {
        try (InputStream input = openWebAsset("index.html")) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            String html = new String(output.toByteArray(), StandardCharsets.UTF_8);
            web.loadDataWithBaseURL(ENTRY, html, "text/html", null, ENTRY);
        } catch (IOException e) {
            Log.e("JxcMerchant", "Cannot open bundled homepage", e);
            web.loadDataWithBaseURL(ENTRY, "<meta charset=utf-8><p>安装包缺少页面资源，请重新安装商家端。</p>",
                    "text/html", null, ENTRY);
        }
    }

    private static boolean trusted(Uri uri) {
        return "https".equals(uri.getScheme()) && HOST.equals(uri.getHost()) && uri.getPort() == -1;
    }

    private WebResourceResponse asset(String path) {
        if (path == null || path.contains("..") || path.contains("\\")) return null;
        String file;
        if (path.startsWith(WEB_PATH)) {
            file = path.substring(WEB_PATH.length());
        } else if (path.matches("/(brand-logo\\.jpg|poster\\.jpg|system-error\\.(jpg|svg)|favicon\\.ico)")
                || path.startsWith("/tinymce4.7.5/")) {
            file = path.substring(1);
        } else {
            return null;
        }
        try {
            String type = mime(file);
            String encoding = type.startsWith("text/") || type.equals("application/javascript") ? "UTF-8" : null;
            return new WebResourceResponse(type, encoding, openWebAsset(file));
        } catch (IOException ignored) {
            if (path.startsWith(WEB_PATH)) {
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", null,
                        new ByteArrayInputStream(new byte[0]));
            }
            return null;
        }
    }

    private InputStream openWebAsset(String file) throws IOException {
        String path = "web/" + file;
        try {
            return getAssets().open(path);
        } catch (FileNotFoundException e) {
            ZipFile apk = new ZipFile(getApplicationInfo().sourceDir);
            try {
                var entry = apk.getEntry("assets/" + path);
                if (entry == null) throw e;
                return new FilterInputStream(apk.getInputStream(entry)) {
                    @Override
                    public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            apk.close();
                        }
                    }
                };
            } catch (IOException | RuntimeException failure) {
                apk.close();
                throw failure;
            }
        }
    }

    private static String mime(String name) {
        String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "js" -> "application/javascript";
            case "css" -> "text/css";
            case "html" -> "text/html";
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "ico" -> "image/x-icon";
            case "svg" -> "image/svg+xml";
            case "woff" -> "font/woff";
            case "woff2" -> "font/woff2";
            case "ttf" -> "font/ttf";
            default -> "application/octet-stream";
        };
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_IMAGE && upload != null) {
            upload.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            upload = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (upload != null) upload.onReceiveValue(null);
        setContentView(new View(this));
        web.destroy();
        super.onDestroy();
    }
}
