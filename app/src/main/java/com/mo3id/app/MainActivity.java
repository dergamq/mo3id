package com.mo3id.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.Manifest;
import android.content.pm.PackageManager;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceResponse;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import org.json.JSONObject;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * مُعِدّ الدروس: يعرض البرنامج (assets/index.html) داخل WebView دون إنترنت.
 * البيانات تُحفظ في قاعدة بيانات IndexedDB داخل التطبيق.
 * AndroidBridge يربط زر الطباعة بخدمة الطباعة في أندرويد، وتصدير الأرشيف بملفات الهاتف.
 */
public class MainActivity extends Activity {
    private static final int REQ_SAVE = 1;
    private static final int REQ_OPEN = 2;
    private static final int REQ_CAM = 3;
    private static final int REQ_PERM = 4;
    private PermissionRequest pendingPerm;
    private byte[] pendingBytes;

    /** البرنامج يُعرض من هذا العنوان الثابت (ما يحتاج إنترنت): الملف يجي من التحديث المنزّل أو من داخل التطبيق */
    static final String HOST = "https://mo3id.local/";
    private WebView web;
    private SharedPreferences sp;
    private boolean checkedOnce = false;
    private ValueCallback<Uri[]> fileCallback;
    private String pendingText;
    private String pendingMime = "application/json";
    private Uri cameraUri;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences("mo3id", MODE_PRIVATE);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);   // localStorage
        s.setDatabaseEnabled(true);     // IndexedDB / قاعدة البيانات الداخلية
        s.setAllowFileAccess(true);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(false); // فيديو الكاميرا بالتصحيح المباشر

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String u = request.getUrl().toString();
                if (!u.startsWith(HOST)) return null;
                String path = request.getUrl().getPath();
                if (path == null || path.equals("/") || path.isEmpty()) path = "/index.html";
                String name = path.substring(1);
                if (!name.matches("[A-Za-z0-9._-]+")) return null;
                try {
                    String mime = name.endsWith(".html") ? "text/html" : name.endsWith(".js") ? "application/javascript" : name.endsWith(".json") ? "application/json" : "application/octet-stream";
                    return new WebResourceResponse(mime, "utf-8", openWeb(name));
                } catch (Exception e) {
                    // ملف غير موجود داخل التطبيق (مثل أيقونات نسخة الويب): رد فارغ بدل محاولة الإنترنت
                    return new WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream(new byte[0]));
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                // بعد فتح البرنامج: فحص هادئ للتحديثات مرة وحدة بكل تشغيل
                if (url.startsWith(HOST) && !checkedOnce) { checkedOnce = true; lastCheck = System.currentTimeMillis(); checkUpdate(false); }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request.getUrl().toString();
                if (u.startsWith("file:") || u.startsWith(HOST)) return false;
                // روابط واتساب (رسائل أولياء الأمور) تُفتح بتطبيق واتساب، وباقي الروابط لا تُفتح داخل البرنامج
                if (u.startsWith("tel:")) { try { startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse(u))); } catch (Exception ignored) { } return true; }
                if (u.startsWith("https://wa.me/") || u.startsWith("whatsapp:") || u.startsWith("https://api.whatsapp.com/")) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u))); }
                    catch (Exception e) { Toast.makeText(MainActivity.this, "واتساب غير مثبّت على الهاتف", Toast.LENGTH_LONG).show(); }
                }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            // «تصحيح مباشر»: الكاميرا داخل البرنامج
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    boolean cam = false;
                    for (String r : request.getResources()) if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) cam = true;
                    if (!cam) { request.deny(); return; }
                    if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                    } else {
                        pendingPerm = request;
                        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERM);
                    }
                });
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                // زر «صوّر ورقة»: يفتح الكاميرا مباشرة وتُحفظ الصورة في Pictures/Mo3id
                if (params.isCaptureEnabled() && Build.VERSION.SDK_INT >= 29) {
                    try {
                        ContentValues cv = new ContentValues();
                        cv.put(MediaStore.Images.Media.DISPLAY_NAME, "mo3id_" + System.currentTimeMillis() + ".jpg");
                        cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                        cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Mo3id");
                        cameraUri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                        Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                        cam.putExtra(MediaStore.EXTRA_OUTPUT, cameraUri);
                        startActivityForResult(cam, REQ_CAM);
                        return true;
                    } catch (Exception e) {
                        cameraUri = null; // إذا ما في كاميرا نكمل بفتح الملفات
                    }
                }
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                String type = "*/*";
                String[] accept = params.getAcceptTypes();
                if (accept != null && accept.length > 0 && accept[0] != null && accept[0].contains("/")) type = accept[0];
                i.setType(type);
                if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(i, REQ_OPEN);
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            if (!sp.getBoolean("migrated", false)) {
                // أول تشغيل لهذا الإصدار: البيانات القديمة محفوظة على عنوان file://، نفتحها مرة وحدة حتى ننقلها
                web.loadUrl("file:///android_asset/index.html#migrate");
                web.postDelayed(() -> { if (!sp.getBoolean("migrated", false)) { sp.edit().putBoolean("migrated", true).apply(); web.loadUrl(HOST + "index.html"); } }, 12000);
            } else {
                web.loadUrl(HOST + "index.html");
            }
        }
    }

    /* ---------- التحديث بدون إعادة بناء ---------- */
    private int assetVersion() {
        try (InputStream in = getAssets().open("web-version.txt")) { return Integer.parseInt(new String(readAll(in), StandardCharsets.UTF_8).trim()); }
        catch (Exception e) { return 0; }
    }
    private File webFile(String name) { return new File(new File(getFilesDir(), "web"), name); }
    private int downloadedVersion() { return webFile("index.html").exists() ? sp.getInt("webVersion", 0) : 0; }
    int currentVersion() { return Math.max(assetVersion(), downloadedVersion()); }
    private InputStream openWeb(String name) throws Exception {
        File f = webFile(name);
        if (f.exists() && downloadedVersion() > assetVersion()) return new FileInputStream(f);
        return getAssets().open(name);
    }
    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] b = new byte[65536]; int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n); return bo.toByteArray();
    }
    private String updateUrl() {
        String u = sp.getString("updateUrl", null);
        if (u == null) {
            try (InputStream in = getAssets().open("update-url.txt")) { u = new String(readAll(in), StandardCharsets.UTF_8).trim(); } catch (Exception e) { u = ""; }
        }
        if (!u.isEmpty() && !u.endsWith("/")) u += "/";
        return u;
    }
    private static byte[] httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url + (url.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis()).openConnection();
        c.setConnectTimeout(8000); c.setReadTimeout(60000); c.setUseCaches(false);
        try (InputStream in = c.getInputStream()) {
            if (c.getResponseCode() != 200) throw new Exception("http " + c.getResponseCode());
            return readAll(in);
        } finally { c.disconnect(); }
    }
    private static String sha256(byte[] b) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(b); StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x)); return sb.toString();
    }
    private void js(final String code) { runOnUiThread(() -> web.evaluateJavascript("window.mo3idUpdate&&window.mo3idUpdate(" + code + ")", null)); }
    @SuppressWarnings("deprecation")
    private int apkVersion() { try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; } catch (Exception e) { return 0; } }

    /** يقرأ version.json من رابط التحديثات، وإذا أكو إصدار أحدث ينزّله ويتأكد من سلامته ثم يخبر البرنامج */
    void checkUpdate(final boolean manual) {
        new Thread(() -> {
            String base = updateUrl();
            if (base.isEmpty() || !base.startsWith("https://")) { if (manual) js("{err:'nourl'}"); return; }
            try {
                JSONObject j = new JSONObject(new String(httpGet(base + "version.json"), StandardCharsets.UTF_8));
                int v = j.getInt("version"), cur = currentVersion();
                String notes = JSONObject.quote(j.optString("notes", ""));
                int apkV = j.optInt("apk_version", 0);
                String apkUrl = j.optString("apk", "");
                if (apkV > apkVersion() && !apkUrl.isEmpty())
                    js("{apk:true,url:" + JSONObject.quote(apkUrl.startsWith("http") ? apkUrl : base + apkUrl) + "}");
                if (v > cur) {
                    byte[] html = httpGet(base + j.optString("file", "index.html"));
                    if (!sha256(html).equalsIgnoreCase(j.getString("sha256"))) throw new Exception("sha");
                    File dir = new File(getFilesDir(), "web"); if (!dir.exists()) dir.mkdirs();
                    File tmp = new File(dir, "index.html.tmp");
                    try (OutputStream os = new FileOutputStream(tmp)) { os.write(html); }
                    File dst = new File(dir, "index.html");
                    if (dst.exists()) dst.delete();
                    if (!tmp.renameTo(dst)) throw new Exception("rename");
                    sp.edit().putInt("webVersion", v).apply();
                    js("{ready:true,version:" + v + ",notes:" + notes + "}");
                } else if (manual) js("{latest:true,version:" + cur + "}");
            } catch (Exception e) {
                if (manual) js("{err:'net'}");
            }
        }).start();
    }

    private long lastCheck = 0;
    @Override
    protected void onResume() {
        super.onResume();
        // كل ما يرجع المعلم للتطبيق: نتحقق من التحديثات (مرة كل ١٥ دقيقة كحد أقصى)
        long now = System.currentTimeMillis();
        if (checkedOnce && now - lastCheck > 15 * 60 * 1000L) { lastCheck = now; checkUpdate(false); }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        web.saveState(outState);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    /** دوال تستدعيها صفحة البرنامج */
    public class Bridge {
        @JavascriptInterface
        public String appInfo() {
            return "{\"web\":" + currentVersion() + ",\"apk\":" + apkVersion() + ",\"url\":" + JSONObject.quote(updateUrl()) + "}";
        }

        @JavascriptInterface
        public void checkUpdate() { MainActivity.this.checkUpdate(true); }

        /** يجدول تنبيهات الهاتف (قائمة JSON: at بالمللي ثانية، title، body) */
        @JavascriptInterface
        public void setReminders(String json) { try { ReminderReceiver.schedule(MainActivity.this, json); } catch (Exception e) { } }

        /** يطلب إذن الإشعارات في أندرويد ١٣ فأحدث */
        @JavascriptInterface
        public void askNotif() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 77);
            });
        }

        @JavascriptInterface
        public void exitApp() { runOnUiThread(() -> { try { finishAndRemoveTask(); } catch (Exception e) { finish(); } }); }

        @JavascriptInterface
        public void reload() { runOnUiThread(() -> web.loadUrl(HOST + "index.html")); }

        @JavascriptInterface
        public void setUpdateUrl(String u) { sp.edit().putString("updateUrl", u == null ? "" : u.trim()).apply(); }

        /** ينزّل نسخة التطبيق الجديدة داخل التطبيق ويفتح شاشة التثبيت مباشرة (بدون المتصفح) */
        @JavascriptInterface
        public void installApk(final String u) {
            if (u == null || !u.startsWith("https://")) return;
            if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                js("{apkst:'perm'}");
                runOnUiThread(() -> { try { startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); } catch (Exception e) { js("{apkst:'permfail'}"); } });
                return;
            }
            if (Build.VERSION.SDK_INT < 29) { openUrl(u); return; }
            js("{apkst:'dl'}");
            new Thread(() -> {
                try {
                    byte[] b = httpGet(u);
                    if (b.length < 100000) throw new Exception("small");
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, "mo3id-" + System.currentTimeMillis() + ".apk");
                    cv.put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive");
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, "Download/Mo3id");
                    final Uri f = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (f == null) throw new Exception("insert");
                    try (OutputStream os = getContentResolver().openOutputStream(f)) { if (os == null) throw new Exception("stream"); os.write(b); }
                    runOnUiThread(() -> {
                        try {
                            Intent i = new Intent(Intent.ACTION_VIEW);
                            i.setDataAndType(f, "application/vnd.android.package-archive");
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(i);
                            js("{apkst:'open'}");
                        } catch (Exception e) { js("{apkst:'fail'}"); }
                    });
                } catch (Exception e) { js("{apkst:'fail'}"); }
            }).start();
        }

        @JavascriptInterface
        public void openUrl(final String u) {
            if (u == null || !u.startsWith("https://")) return;
            runOnUiThread(() -> { try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u))); } catch (Exception ignored) { } });
        }

        /** نقل البيانات مرة وحدة من العنوان القديم (file://) إلى العنوان الثابت */
        @JavascriptInterface
        public void migrateOut(String json) {
            try {
                if (json != null && json.length() > 2) {
                    try (OutputStream os = new FileOutputStream(new File(getFilesDir(), "migrate.json"))) { os.write(json.getBytes(StandardCharsets.UTF_8)); }
                }
            } catch (Exception ignored) { }
            sp.edit().putBoolean("migrated", true).apply();
            runOnUiThread(() -> web.loadUrl(HOST + "index.html"));
        }

        @JavascriptInterface
        public String migrateIn() {
            File f = new File(getFilesDir(), "migrate.json");
            if (!f.exists()) return "";
            try (InputStream in = new FileInputStream(f)) { return new String(readAll(in), StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public void migrateDone() { new File(getFilesDir(), "migrate.json").delete(); }
        @JavascriptInterface
        public void print(final String title) {
            runOnUiThread(() -> {
                PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                PrintDocumentAdapter adapter = web.createPrintDocumentAdapter(title);
                PrintAttributes attrs = new PrintAttributes.Builder()
                        .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                        .build();
                pm.print(title, adapter, attrs);
            });
        }

        /** ملف ثنائي (Excel) يصل بصيغة base64 */
        @JavascriptInterface
        public void saveFileB64(final String name, final String mime, final String b64) {
            runOnUiThread(() -> {
                pendingBytes = Base64.decode(b64, Base64.DEFAULT);
                pendingText = null;
                pendingMime = mime;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType(mime);
                i.putExtra(Intent.EXTRA_TITLE, name);
                try { startActivityForResult(i, REQ_SAVE); }
                catch (Exception e) { pendingBytes = null; Toast.makeText(MainActivity.this, "تعذّر فتح نافذة الحفظ", Toast.LENGTH_LONG).show(); }
            });
        }

        /** مشاركة ملف (مثلاً النتائج إلى واتساب): يُحفظ في التنزيلات/Mo3id ثم تُفتح نافذة المشاركة */
        @JavascriptInterface
        public void shareFileB64(final String name, final String mime, final String b64) {
            runOnUiThread(() -> {
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                if (Build.VERSION.SDK_INT >= 29) shareQ(name, mime, bytes);
                else saveFileB64(name, mime, b64);
            });
        }

        /** نسخة احتياطية تلقائية للأرشيف والدرجات: ملف واحد يتحدّث بمجلد التنزيلات/Mo3id */
        @JavascriptInterface
        public void autoBackup(final String json) {
            final byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            new Thread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= 29) backupQ(bytes);
                    else {
                        java.io.File f = new java.io.File(getExternalFilesDir(null), "mo3id-backup.json");
                        try (OutputStream os = new java.io.FileOutputStream(f)) { os.write(bytes); }
                    }
                } catch (Exception ignored) { }
            }).start();
        }

        @JavascriptInterface
        public void saveFile(final String name, final String text) {
            saveFileType(name, "application/json", text);
        }

        @JavascriptInterface
        public void saveFileType(final String name, final String mime, final String text) {
            runOnUiThread(() -> {
                pendingBytes = null;
                pendingText = text;
                pendingMime = mime;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType(mime);
                i.putExtra(Intent.EXTRA_TITLE, name);
                try {
                    startActivityForResult(i, REQ_SAVE);
                } catch (Exception e) {
                    pendingText = null;
                    Toast.makeText(MainActivity.this, "تعذّر فتح نافذة الحفظ", Toast.LENGTH_LONG).show();
                }
            });
        }
    }

    @android.annotation.TargetApi(29)
    private void backupQ(byte[] bytes) throws Exception {
        android.content.SharedPreferences sp = getSharedPreferences("mo3id", MODE_PRIVATE);
        String saved = sp.getString("backupUri", null);
        if (saved != null) {
            try (OutputStream os = getContentResolver().openOutputStream(Uri.parse(saved), "wt")) {
                if (os != null) { os.write(bytes); return; }
            } catch (Exception e) { /* الملف انحذف: نسوي واحد جديد */ }
        }
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, "نسخة احتياطية - معد الدروس.json");
        cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
        cv.put(MediaStore.Downloads.RELATIVE_PATH, "Download/Mo3id");
        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (u == null) throw new Exception("insert");
        try (OutputStream os = getContentResolver().openOutputStream(u, "wt")) { if (os == null) throw new Exception("stream"); os.write(bytes); }
        sp.edit().putString("backupUri", u.toString()).apply();
    }

    @android.annotation.TargetApi(29)
    private void shareQ(String name, String mime, byte[] bytes) {
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, "Download/Mo3id");
            Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (u == null) throw new Exception("insert");
            try (OutputStream os = getContentResolver().openOutputStream(u)) { if (os == null) throw new Exception("stream"); os.write(bytes); }
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime);
            send.putExtra(Intent.EXTRA_STREAM, u);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "مشاركة النتائج"));
        } catch (Exception e) {
            Toast.makeText(this, "تعذّرت المشاركة، احفظ الملف بزر «تنزيل Excel»", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_PERM && pendingPerm != null) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED)
                pendingPerm.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            else pendingPerm.deny();
            pendingPerm = null;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Uri uri = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
        if (requestCode == REQ_OPEN) {
            if (fileCallback != null) {
                Uri[] result = null;
                ClipData clip = (resultCode == RESULT_OK && data != null) ? data.getClipData() : null;
                if (clip != null && clip.getItemCount() > 0) {
                    result = new Uri[clip.getItemCount()];
                    for (int k = 0; k < clip.getItemCount(); k++) result[k] = clip.getItemAt(k).getUri();
                } else if (uri != null) {
                    result = new Uri[]{uri};
                }
                fileCallback.onReceiveValue(result);
                fileCallback = null;
            }
        } else if (requestCode == REQ_CAM) {
            if (fileCallback != null) {
                if (resultCode == RESULT_OK && cameraUri != null) {
                    fileCallback.onReceiveValue(new Uri[]{cameraUri});
                } else {
                    if (cameraUri != null) {
                        try { getContentResolver().delete(cameraUri, null, null); } catch (Exception ignored) { }
                    }
                    fileCallback.onReceiveValue(null);
                }
                fileCallback = null;
            }
            cameraUri = null;
        } else if (requestCode == REQ_SAVE) {
            if (uri != null && pendingBytes != null) {
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new Exception("no stream");
                    os.write(pendingBytes);
                    Toast.makeText(this, "تم حفظ الملف", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "تعذّر حفظ الملف", Toast.LENGTH_LONG).show();
                }
                pendingBytes = null;
            } else if (uri != null && pendingText != null) {
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new Exception("no stream");
                    os.write(pendingText.getBytes(StandardCharsets.UTF_8));
                    Toast.makeText(this, "تم حفظ الملف", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "تعذّر حفظ الملف", Toast.LENGTH_LONG).show();
                }
            }
            pendingText = null;
        }
    }
}
