package top.izuna.foliamajor;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import androidx.core.content.FileProvider;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * AppUpdater：Folia Android 容器的 APK 自更新插件。
 *
 * 更新源默认是 GitHub Releases API（仓库 ladaran6566/folia-android 的最新发布）：
 *   - 发布里带 update.json 附件时读取其中的 versionCode / versionName / apkUrl / sha256 / notes；
 *   - 否则取第一个 .apk 附件，版本号取自 tag_name。
 * 也接受直接指向同一格式 JSON 清单的地址。发现 versionCode 大于当前安装包时提示更新，
 * 下载完成后校验 SHA-256，再经 FileProvider 拉起系统安装界面（Android 需要用户确认安装）。
 */
@CapacitorPlugin(name = "AppUpdater")
public class AppUpdaterPlugin extends Plugin {

    private static final String TAG = "FoliaUpdater";
    private static final String PREFS = "folia_updater";
    private static final String KEY_FEED_URL = "feed_url";
    /** 默认更新源：用户 GitHub 仓库的 releases 最新发布。 */
    public static final String DEFAULT_FEED_URL = "https://api.github.com/repos/ladaran6566/folia-android/releases/latest";
    /** 备用更新源：仓库 main 分支的 latest.json（jsDelivr CDN，GitHub API 不可达时使用）。 */
    private static final String FALLBACK_FEED_URL = "https://cdn.jsdelivr.net/gh/ladaran6566/folia-android@main/latest.json";
    /** GitHub Release 下载失败时的镜像前缀（仅用于 github.com 的下载地址）。 */
    private static final String DOWNLOAD_MIRROR_PREFIX = "https://ghfast.top/";
    /** 上游 folia-major 的最新发布，仅用于提示「上游有新版本」。 */
    private static final String UPSTREAM_RELEASE_URL = "https://api.github.com/repos/chthollyphile/folia-major/releases/latest";

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private int currentVersionCode() {
        try {
            PackageInfo info = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return (int) (info.getLongVersionCode() & 0x7fffffffL);
            }
            return info.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private String currentVersionName() {
        try {
            PackageInfo info = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    @PluginMethod
    public void getInfo(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("versionName", currentVersionName());
        ret.put("versionCode", currentVersionCode());
        ret.put("feedUrl", prefs().getString(KEY_FEED_URL, DEFAULT_FEED_URL));
        call.resolve(ret);
    }

    @PluginMethod
    public void setFeedUrl(PluginCall call) {
        String url = call.getString("feedUrl", "");
        if (url == null) url = "";
        prefs().edit().putString(KEY_FEED_URL, url.trim().isEmpty() ? DEFAULT_FEED_URL : url.trim()).apply();
        JSObject ret = new JSObject();
        ret.put("feedUrl", prefs().getString(KEY_FEED_URL, DEFAULT_FEED_URL));
        call.resolve(ret);
    }

    @PluginMethod
    public void checkForUpdate(PluginCall call) {
        final String override = call.getString("feedUrl", null);
        new Thread(() -> {
            JSObject ret = new JSObject();
            try {
                java.util.List<String> feeds = new java.util.ArrayList<>();
                if (override != null && !override.trim().isEmpty()) {
                    feeds.add(override.trim());
                } else {
                    feeds.add(prefs().getString(KEY_FEED_URL, DEFAULT_FEED_URL));
                    feeds.add(FALLBACK_FEED_URL);
                }
                JSONObject latest = null;
                String lastErr = null;
                for (String feedUrl : feeds) {
                    if (feedUrl == null || feedUrl.trim().isEmpty()) continue;
                    try {
                        latest = resolveLatest(feedUrl.trim());
                        lastErr = null;
                        break;
                    } catch (Exception e) {
                        lastErr = e.getMessage() == null ? e.toString() : e.getMessage();
                        Log.w(TAG, "更新源不可用(" + feedUrl + "): " + lastErr);
                    }
                }
                int myCode = currentVersionCode();
                if (lastErr != null) {
                    ret.put("available", false);
                    ret.put("error", lastErr);
                } else if (latest != null && latest.optInt("versionCode", 0) > myCode) {
                    ret.put("available", true);
                    ret.put("latest", latest);
                } else {
                    ret.put("available", false);
                }
            } catch (Exception e) {
                Log.w(TAG, "检查更新失败: " + e.getMessage());
                ret.put("available", false);
                ret.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
            }
            // 上游版本提示不应影响主流程：失败静默。
            try {
                JSONObject upstream = fetchJson(UPSTREAM_RELEASE_URL);
                String tag = upstream.optString("tag_name", "");
                if (!tag.isEmpty() && compareSemver(tag, currentVersionName()) > 0) {
                    JSObject up = new JSObject();
                    up.put("versionName", stripPrefix(tag));
                    up.put("htmlUrl", upstream.optString("html_url", ""));
                    ret.put("upstream", up);
                }
            } catch (Exception ignored) {
                // 忽略：仅用于提示
            }
            call.resolve(ret);
        }, "folia-update-check").start();
    }

    /** 把更新源解析成 {versionName, versionCode, apkUrl, sha256, size, notes}，没有可用更新时返回 null。 */
    private JSONObject resolveLatest(String feedUrl) throws Exception {
        JSONObject feed = fetchJson(feedUrl);
        // 1) 直接就是清单 JSON
        if (feed.has("apkUrl") && feed.has("versionCode")) {
            return sanitizeManifest(feed);
        }
        // 2) GitHub Releases API
        JSONArray assets = feed.optJSONArray("assets");
        String tag = feed.optString("tag_name", "");
        String htmlUrl = feed.optString("html_url", "");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                if (name.equals("update.json") || name.endsWith("/update.json")) {
                    JSONObject manifest = fetchJson(asset.optString("browser_download_url", ""));
                    JSONObject sanitized = sanitizeManifest(manifest);
                    if (sanitized != null) return sanitized;
                }
            }
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                if (name.toLowerCase().endsWith(".apk")) {
                    JSObject manifest = new JSObject();
                    String versionName = stripPrefix(tag);
                    manifest.put("versionName", versionName);
                    manifest.put("versionCode", versionCodeFromName(versionName));
                    manifest.put("apkUrl", asset.optString("browser_download_url", ""));
                    manifest.put("size", asset.optLong("size", 0));
                    manifest.put("notes", feed.optString("body", ""));
                    manifest.put("htmlUrl", htmlUrl);
                    return sanitizeManifest(manifest);
                }
            }
        }
        return null;
    }

    private JSONObject sanitizeManifest(JSONObject raw) {
        if (raw == null) return null;
        String apkUrl = raw.optString("apkUrl", "");
        if (apkUrl.isEmpty()) return null;
        JSObject out = new JSObject();
        String versionName = raw.optString("versionName", "");
        out.put("versionName", versionName);
        int code = raw.optInt("versionCode", 0);
        if (code <= 0) code = versionCodeFromName(versionName);
        out.put("versionCode", code);
        out.put("apkUrl", apkUrl);
        out.put("sha256", raw.optString("sha256", ""));
        out.put("size", raw.optLong("size", 0));
        out.put("notes", raw.optString("notes", ""));
        out.put("htmlUrl", raw.optString("htmlUrl", ""));
        return out;
    }

    @PluginMethod
    public void downloadAndInstall(PluginCall call) {
        final String apkUrl = call.getString("apkUrl", "");
        final String expectedSha = call.getString("sha256", "");
        final String versionName = call.getString("versionName", "");
        if (apkUrl == null || apkUrl.isEmpty()) {
            call.reject("缺少 APK 下载地址");
            return;
        }
        final Context context = getContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !context.getPackageManager().canRequestPackageInstalls()) {
            // 未授予「安装未知应用」：跳到本应用的授权页，用户返回后点重试即可。
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            } catch (Exception e) {
                Log.w(TAG, "无法打开安装权限设置页: " + e.getMessage());
            }
            JSObject ret = new JSObject();
            ret.put("status", "permission_required");
            call.resolve(ret);
            return;
        }
        new Thread(() -> downloadAndStartInstaller(call, apkUrl, expectedSha, versionName), "folia-update-download").start();
    }

    private void downloadAndStartInstaller(PluginCall call, String apkUrl, String expectedSha, String versionName) {
        try {
            File dir = new File(getContext().getFilesDir(), "updates");
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("无法创建更新目录");
            File apkFile = new File(dir, "update.apk");
            if (apkFile.exists() && !apkFile.delete()) throw new IllegalStateException("无法清理旧的更新包");

            java.util.List<String> urls = new java.util.ArrayList<>();
            urls.add(apkUrl);
            if (apkUrl.startsWith("https://github.com/") || apkUrl.startsWith("https://raw.githubusercontent.com/")) {
                urls.add(DOWNLOAD_MIRROR_PREFIX + apkUrl);
            }
            Exception lastError = null;
            boolean downloaded = false;
            for (String url : urls) {
                try {
                    downloadOnce(url, apkFile);
                    downloaded = true;
                    break;
                } catch (Exception e) {
                    lastError = e;
                    Log.w(TAG, "下载源不可用: " + url + " -> " + e.getMessage());
                    //noinspection ResultOfMethodCallIgnored
                    apkFile.delete();
                }
            }
            if (!downloaded) throw (lastError != null ? lastError : new IllegalStateException("下载失败"));

            if (expectedSha != null && !expectedSha.isEmpty()) {
                String actual = sha256(apkFile);
                if (!actual.equalsIgnoreCase(expectedSha.trim())) {
                    //noinspection ResultOfMethodCallIgnored
                    apkFile.delete();
                    throw new IllegalStateException("更新包校验失败（SHA-256 不匹配）");
                }
            }
            startInstaller(call, apkFile, versionName);
        } catch (Exception e) {
            Log.w(TAG, "下载更新失败", e);
            call.reject(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** 从单个地址下载到 apkFile，过程中上报进度；HTTP 出错、超时或长度不符时抛异常。 */
    private void downloadOnce(String url, File apkFile) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = openConnection(url, 20000, 30000);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("下载失败：HTTP " + code);
            long total = conn.getContentLengthLong();
            long received = 0;
            long lastNotify = 0;
            byte[] buffer = new byte[64 * 1024];
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(apkFile)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    received += read;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify > 250 || (total > 0 && received >= total)) {
                        lastNotify = now;
                        notifyProgress(received, total);
                    }
                }
                out.flush();
                out.getFD().sync();
            } finally {
                //noinspection UnusedAssignment
                conn.disconnect();
            }
            if (total > 0 && received != total) {
                throw new IllegalStateException("下载不完整：" + received + "/" + total);
            }
            notifyProgress(received, total);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void notifyProgress(long received, long total) {
        JSObject progress = new JSObject();
        progress.put("received", received);
        progress.put("total", total);
        progress.put("percent", total > 0 ? Math.min(100.0, received * 100.0 / total) : (received > 0 ? 50.0 : 0.0));
        notifyListeners("downloadProgress", progress);
    }

    private String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private void startInstaller(PluginCall call, File apkFile, String versionName) {
        Activity activity = getActivity();
        if (activity == null) {
            call.reject("界面不可用");
            return;
        }
        activity.runOnUiThread(() -> {
            try {
                Uri uri = FileProvider.getUriForFile(getContext(), getContext().getPackageName() + ".fileprovider", apkFile);
                Intent intent = new Intent(Intent.ACTION_VIEW);
                intent.setDataAndType(uri, "application/vnd.android.package-archive");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
                JSObject ret = new JSObject();
                ret.put("status", "installer_started");
                ret.put("versionName", versionName == null ? "" : versionName);
                call.resolve(ret);
            } catch (Exception e) {
                Log.w(TAG, "拉起安装界面失败", e);
                call.reject("无法拉起安装界面：" + e.getMessage());
            }
        });
    }

    // ---------- 网络与版本号工具 ----------

    private HttpURLConnection openConnection(String url, int connectTimeout, int readTimeout) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(connectTimeout);
        conn.setReadTimeout(readTimeout);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Folia-Android-Updater");
        conn.setRequestProperty("Accept", "application/json, */*");
        return conn;
    }

    private JSONObject fetchJson(String url) throws Exception {
        HttpURLConnection conn = openConnection(url, 15000, 15000);
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
            StringBuilder body = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) body.append(line).append('\n');
            }
            return new JSONObject(body.toString());
        } finally {
            conn.disconnect();
        }
    }

    private static String stripPrefix(String tag) {
        if (tag == null) return "";
        String t = tag.trim();
        if (t.startsWith("v") || t.startsWith("V")) t = t.substring(1);
        return t;
    }

    /** 版本号 → versionCode：major*10000 + minor*100 + patch（如 0.8.4 → 80400），与 Gradle 的算法一致。 */
    static int versionCodeFromName(String versionName) {
        try {
            String[] parts = stripPrefix(versionName).split("[-+]")[0].split("\\.");
            int major = parts.length > 0 ? Integer.parseInt(parts[0].replaceAll("[^0-9]", "0")) : 0;
            int minor = parts.length > 1 ? Integer.parseInt(parts[1].replaceAll("[^0-9]", "0")) : 0;
            int patch = parts.length > 2 ? Integer.parseInt(parts[2].replaceAll("[^0-9]", "0")) : 0;
            return major * 10000 + minor * 100 + patch;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 比较语义化版本号：a > b 返回正数。 */
    static int compareSemver(String a, String b) {
        int[] pa = semverParts(a);
        int[] pb = semverParts(b);
        for (int i = 0; i < 3; i++) {
            if (pa[i] != pb[i]) return pa[i] > pb[i] ? 1 : -1;
        }
        return 0;
    }

    private static int[] semverParts(String version) {
        int[] out = new int[]{0, 0, 0};
        if (version == null) return out;
        String[] parts = stripPrefix(version).split("[-+]")[0].split("\\.");
        for (int i = 0; i < 3 && i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", "0"));
            } catch (Exception ignored) {
                out[i] = 0;
            }
        }
        return out;
    }
}
