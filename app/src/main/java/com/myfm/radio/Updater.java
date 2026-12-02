package com.myfm.radio;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 从 GitHub Releases 检查更新：比对 tag 版本号 → 下载 APK → 拉起系统安装器。
 * 只依赖公开 Release API，无需 token。
 *
 * 注意：本文件内**不允许出现带 this$0 的内部类/匿名类**——d8 8.2.2 处理它们时会崩
 * （NullPointerException: Cannot invoke "String.length()"），所有后台任务都写成 static 类
 * 并通过显式字段持有 Activity/Handler 引用。
 */
public class Updater {

    private static final String TAG = "MyFMUpdater";
    private static final String OWNER = "Assen998";
    private static final String REPO = "myfm-radio";
    private static final String API = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest";
    private static final String REL_PAGE = "https://github.com/" + OWNER + "/" + REPO + "/releases";

    /** 版本号比较："1.2.3" 逐段比，a>b 返回 1，a<b 返回 -1。 */
    static int compareVersion(String a, String b) {
        String[] x = a.replaceAll("[^0-9.]", "").split("\\.");
        String[] y = b.replaceAll("[^0-9.]", "").split("\\.");
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length && !x[i].isEmpty() ? parseIntSafe(x[i]) : 0;
            int yi = i < y.length && !y[i].isEmpty() ? parseIntSafe(y[i]) : 0;
            if (xi != yi) return xi > yi ? 1 : -1;
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    static String currentVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** 检查结果回调（由 MainActivity 实现——顶层类实现接口不会生成 this$0）。 */
    public interface Listener {
        /** 有新版本可用：应显示更新按钮。 */
        void onUpdateAvailable(String tag, String notes, String apkUrl);
        /** 已是最新：保持按钮隐藏。 */
        void onUpToDate(String currentVersion);
        /** 检查失败：保持按钮隐藏，不误报。 */
        void onFailed(String error);
    }

    /** 主线程回调载体（static，无外部引用）。 */
    static final class Result {
        final Activity act;
        final boolean silent;
        final Listener listener;
        Result(Activity a, boolean s, Listener l) { act = a; silent = s; listener = l; }

        void fail(String msg) {
            if (!silent) Toast.makeText(act, "检查更新失败：" + msg, Toast.LENGTH_LONG).show();
        }
        void info(String msg) {
            if (!silent) Toast.makeText(act, msg, Toast.LENGTH_SHORT).show();
        }
    }

    /** 后台拉 release 元数据。 */
    static final class CheckTask implements Runnable {
        private final Result ctx;
        CheckTask(Result r) { ctx = r; }

        @Override public void run() {
            String err = null, tag = null, apkUrl = null, notes = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "myfm-radio-updater");
                int code = c.getResponseCode();
                if (code != 200) throw new RuntimeException("HTTP " + code);
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                }
                JSONObject o = new JSONObject(sb.toString());
                tag = o.optString("tag_name", "");
                notes = o.optString("body", "");
                JSONArray assets = o.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.getJSONObject(i);
                        if (a.optString("name", "").toLowerCase().endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", "");
                            break;
                        }
                    }
                }
            } catch (Exception e) {
                err = e.getMessage();
            }
            Log.i(TAG, "check done: err=" + err + " tag=" + tag + " apk=" + apkUrl);
            new Handler(Looper.getMainLooper()).post(
                    new OnChecked(ctx, err, tag, apkUrl, notes));
        }
    }

    /** 主线程处理检查结果。 */
    static final class OnChecked implements Runnable {
        private final Result ctx;
        private final String err, tag, apkUrl, notes;

        OnChecked(Result c, String e, String t, String u, String n) {
            ctx = c; err = e; tag = t; apkUrl = u; notes = n;
        }

        @Override public void run() {
            if (err != null) {
                if (ctx.listener != null) ctx.listener.onFailed(err);
                ctx.fail(err);
                return;
            }
            String cur = currentVersion(ctx.act);
            if (tag == null || tag.isEmpty()) {
                if (ctx.listener != null) ctx.listener.onFailed("无发布版本");
                ctx.info("没有找到发布版本");
                return;
            }
            int cmp = compareVersion(tag, cur);
            Log.i(TAG, "compare tag=" + tag + " cur=" + cur + " => " + cmp);
            if (cmp <= 0) {
                if (ctx.listener != null) ctx.listener.onUpToDate(cur);
                ctx.info("已是最新版本 v" + cur);
                return;
            }
            // 有新版：先点亮「⬆ 更新」按钮（无论是否弹窗都显示）
            if (ctx.listener != null) ctx.listener.onUpdateAvailable(tag, notes, apkUrl);

            // 弹窗去重：同一个版本只自动弹一次（记住已提示过的 tag）。
            // 用户点「稍后」后下次启动不再打扰，但按钮一直在，点按钮可随时更新。
            android.content.SharedPreferences sp =
                    ctx.act.getSharedPreferences("radio", Context.MODE_PRIVATE);
            if (tag.equals(sp.getString("prompted_tag", ""))) {
                Log.i(TAG, "已提示过 " + tag + "，跳过弹窗");
                return;
            }
            sp.edit().putString("prompted_tag", tag).apply();

            String msg = "发现新版本 " + tag + "（当前 v" + cur + "）";
            if (notes != null && !notes.trim().isEmpty()) {
                String n = notes.trim();
                if (n.length() > 400) n = n.substring(0, 400) + "…";
                msg += "\n\n" + n;
            }
            if (apkUrl == null || apkUrl.isEmpty()) {
                new AlertDialog.Builder(ctx.act)
                        .setTitle("发现新版本 " + tag)
                        .setMessage(msg + "\n\n该版本没有 APK 附件，将打开下载页。")
                        .setPositiveButton("打开页面", (d, w) -> ctx.act.startActivity(
                                new Intent(Intent.ACTION_VIEW, Uri.parse(REL_PAGE))))
                        .setNegativeButton("取消", null)
                        .show();
                return;
            }
            new AlertDialog.Builder(ctx.act)
                    .setTitle("发现新版本 " + tag)
                    .setMessage(msg)
                    .setPositiveButton("立即更新", (d, w) -> download(ctx.act, apkUrl, tag))
                    .setNegativeButton("稍后", null)
                    .show();
        }
    }

    /** 检查更新入口。silent=true 时无新版不打扰。 */
    public static void check(Activity act, boolean silent) {
        check(act, silent, null);
    }

    /** 带结果回调的检查（用于决定是否显示更新按钮）。 */
    public static void check(Activity act, boolean silent, Listener listener) {
        new Thread(new CheckTask(new Result(act, silent, listener))).start();
    }

    /** 检查是否允许「安装未知应用」；未授权则跳设置页并返回 false。 */
    static boolean ensureInstallPermission(Activity act) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
        try {
            if (act.getPackageManager().canRequestPackageInstalls()) return true;
        } catch (Exception ignored) { }
        // 未授权：引导到本应用的「安装未知应用」设置页
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + act.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            Toast.makeText(act,
                    "请在本页打开「允许安装应用」，返回后再点更新",
                    Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(act,
                    "请到「设置 → 应用 → 我的调频 → 安装未知应用」中允许",
                    Toast.LENGTH_LONG).show();
        }
        return false;
    }

    /** 用系统 DownloadManager 下载到 /sdcard/Download/（免存储权限、content:// 可直接安装）。 */
    static void download(Activity act, String url, String ver) {
        if (!ensureInstallPermission(act)) return;
        try {
            android.app.DownloadManager dm =
                    (android.app.DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) {
                Toast.makeText(act, "系统下载服务不可用", Toast.LENGTH_LONG).show();
                return;
            }
            String fileName = "MyFM-" + ver + ".apk";
            android.app.DownloadManager.Request req =
                    new android.app.DownloadManager.Request(Uri.parse(url));
            req.setTitle("我的调频 " + ver);
            req.setDescription("正在下载更新…");
            req.setNotificationVisibility(
                    android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            // 下载到公共 Download 目录 —— 用户可见、可手动安装
            req.setDestinationInExternalPublicDir(
                    android.os.Environment.DIRECTORY_DOWNLOADS, fileName);
            req.setMimeType("application/vnd.android.package-archive");
            long id = dm.enqueue(req);
            Log.i(TAG, "DownloadManager enqueued id=" + id + " file=" + fileName);

            // 注册完成广播（静态内部类，避免 this$0）
            DmDoneReceiver rec = new DmDoneReceiver(act, id, fileName);
            android.content.IntentFilter f = new android.content.IntentFilter(
                    android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE);
            if (Build.VERSION.SDK_INT >= 33) {
                act.registerReceiver(rec, f, Context.RECEIVER_EXPORTED);
            } else {
                act.registerReceiver(rec, f);
            }
            Toast.makeText(act,
                    "已开始下载到「下载」目录，完成后会提示安装",
                    Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(act, "启动下载失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 下载完成接收器（命名静态类）。 */
    static final class DmDoneReceiver extends android.content.BroadcastReceiver {
        private final Activity act;
        private final long id;
        private final String fileName;

        DmDoneReceiver(Activity a, long i, String n) { act = a; id = i; fileName = n; }

        @Override public void onReceive(Context c, Intent intent) {
            try {
                if (intent == null) return;
                long got = intent.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (got != id) return;
                try { c.unregisterReceiver(this); } catch (Exception ignored) { }
                Log.i(TAG, "download complete id=" + id);
                onDone(act, id, fileName);
            } catch (Exception ignored) { }
        }
    }

    /** 下载完成后尝试自动拉起安装器；失败则引导用户手动装。 */
    static void onDone(Activity act, long id, String fileName) {
        if (!ensureInstallPermission(act)) {
            // 未授权：文件已下载好，提示位置让用户手动装
            new AlertDialog.Builder(act)
                    .setTitle("安装包已下载")
                    .setMessage("已保存到：\nDownload/" + fileName
                            + "\n\n请授权后到「文件管理 → 下载」里点它安装。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        android.app.DownloadManager dm =
                (android.app.DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
        Uri uri = null;
        try {
            uri = dm == null ? null : dm.getUriForDownloadedFile(id);
        } catch (Exception ignored) { }

        if (uri != null) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                act.startActivity(i);
                return;
            } catch (Exception e) {
                Log.w(TAG, "auto install failed: " + e.getMessage());
            }
        }
        // 兜底：告诉用户文件在哪，让其手动打开
        new AlertDialog.Builder(act)
                .setTitle("下载完成")
                .setMessage("安装包已保存到：\n\nDownload/" + fileName
                        + "\n\n如未自动弹出安装界面，请到「文件管理 → 下载」里点它安装。")
                .setPositiveButton("知道了", null)
                .show();
    }
}
