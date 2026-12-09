package com.hermesmobile.app;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * blob: 下载的原生落盘通道。
 *
 * 为什么必须有：官方 Webapp 的所有导出/另存（会话导出 JSON、消息导出 markdown、
 * CSV/JSON 另存、zip 导出）都是同一个形状——
 *   new Blob([...]) → URL.createObjectURL → a.download + a.click() → revokeObjectURL
 * WebView 对 blob: 链接不会触发 DownloadListener（系统 DownloadManager 只认 http/https），
 * 于是点了完全没反应。桌面 Chrome 能存盘，所以这个问题只在壳里暴露。
 *
 * 方案：注入的 JS 垫片（见 MainActivity 的 SHIM_LINES）把 Blob 分块转 base64 调到这里，
 * 这里落临时文件，finish() 时发布到系统「下载」目录（API 29+ 走 MediaStore，
 * 更老的走公共 Downloads 目录）。分块是为了避免几十 MB 的文件在 JS 里拼成一个巨大字符串。
 *
 * 由于 JS 接口对整个 WebView 可见，start() 会校验调用方页面是否就是被信任的 SPA 原点
 * （trustedOrigin 由 MainActivity 用 WebView 真实 URL 记录，JS 无法伪造），
 * 避免用户导航到第三方页面后该页面能任意往「下载」目录写文件。
 */
public class BlobDownloadBridge {

    /** 单次下载体积上限，超过直接拒绝，避免异常页面把手机写满 */
    private static final long MAX_BYTES = 512L * 1024 * 1024;

    private final Context ctx;
    private final java.lang.ref.WeakReference<WebView> webViewRef;
    private final java.lang.ref.WeakReference<MainActivity> activityRef;
    private final Handler main = new Handler(Looper.getMainLooper());

    private File tmpFile;
    private OutputStream tmpOut;
    private String pendingName;
    private String pendingMime;
    private long written;

    public BlobDownloadBridge(Context ctx, WebView webView, MainActivity activity) {
        this.ctx = ctx;
        this.webViewRef = new java.lang.ref.WeakReference<>(webView);
        this.activityRef = new java.lang.ref.WeakReference<>(activity);
    }

    /** 只接受来自被信任原点的调用（trustedOrigin 由 MainActivity 用 WebView 真实 URL 记录） */
    private boolean fromTrustedPage() {
        MainActivity activity = activityRef.get();
        WebView webView = webViewRef.get();
        if (activity == null || webView == null) {
            return false;
        }
        String trusted = activity.getTrustedOrigin();
        String current = MainActivity.originOf(webView.getUrl());
        return trusted != null && trusted.equals(current);
    }

    /** 文件名净化：去掉路径分隔符，杜绝目录穿越 */
    private static String sanitize(String name, String fallback) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) {
            n = fallback;
        }
        n = n.replace('\\', '_').replace('/', '_').replace("\u0000", "");
        if (n.length() > 120) {
            n = n.substring(n.length() - 120);
        }
        if (n.equals(".") || n.equals("..")) {
            n = fallback;
        }
        return n;
    }

    private void toast(final String msg) {
        main.post(
            new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
                }
            }
        );
    }

    @JavascriptInterface
    public synchronized void start(String name, String mime) {
        if (!fromTrustedPage()) {
            toast("来源校验失败，已拒绝保存");
            return;
        }
        try {
            abortInternal();
            pendingName = sanitize(name, "download.bin");
            pendingMime = (mime == null || mime.isEmpty()) ? "application/octet-stream" : mime;
            tmpFile = new File(ctx.getCacheDir(), "blob-dl-" + System.currentTimeMillis() + ".part");
            tmpOut = new FileOutputStream(tmpFile);
            written = 0L;
        } catch (Exception e) {
            toast("无法创建临时文件：" + e.getMessage());
            abortInternal();
        }
    }

    @JavascriptInterface
    public synchronized void append(String base64) {
        if (tmpOut == null || base64 == null || base64.isEmpty()) {
            return;
        }
        try {
            byte[] chunk = Base64.decode(base64, Base64.DEFAULT);
            written += chunk.length;
            if (written > MAX_BYTES) {
                toast("文件过大，已取消下载");
                abortInternal();
                return;
            }
            tmpOut.write(chunk);
        } catch (Exception e) {
            toast("写入失败：" + e.getMessage());
            abortInternal();
        }
    }

    @JavascriptInterface
    public synchronized void finish() {
        if (tmpOut == null || tmpFile == null) {
            return;
        }
        final String name = pendingName;
        final String mime = pendingMime;
        final long size = written;
        try {
            tmpOut.flush();
            tmpOut.close();
        } catch (Exception ignored) {
            // 下面仍尝试发布已写入的部分
        }
        tmpOut = null;
        try {
            publish(tmpFile, name, mime);
            toast("已保存到下载：" + name + "（" + human(size) + "）");
        } catch (Exception e) {
            toast("保存失败：" + e.getMessage());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
            tmpFile = null;
            pendingName = null;
            pendingMime = null;
            written = 0L;
        }
    }

    @JavascriptInterface
    public synchronized void abort() {
        abortInternal();
    }

    private void abortInternal() {
        try {
            if (tmpOut != null) {
                tmpOut.close();
            }
        } catch (Exception ignored) {
            // ignore
        }
        tmpOut = null;
        if (tmpFile != null) {
            //noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
        }
        tmpFile = null;
        pendingName = null;
        pendingMime = null;
        written = 0L;
    }

    private static String human(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /** 发布到系统下载目录 */
    private void publish(File src, String name, String mime) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, name);
            values.put(MediaStore.Downloads.MIME_TYPE, mime);
            values.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri target = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (target == null) {
                throw new Exception("MediaStore 拒绝写入");
            }
            try (OutputStream out = ctx.getContentResolver().openOutputStream(target)) {
                if (out == null) {
                    throw new Exception("无法打开目标文件");
                }
                copy(src, out);
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            ctx.getContentResolver().update(target, values, null, null);
            return;
        }
        // API 24-28：写公共 Downloads 目录（需 WRITE_EXTERNAL_STORAGE，manifest 已按 maxSdkVersion=28 声明）
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new Exception("下载目录不可写");
        }
        File dst = new File(dir, name);
        try (OutputStream out = new FileOutputStream(dst)) {
            copy(src, out);
        }
        android.media.MediaScannerConnection.scanFile(
            ctx,
            new String[] { dst.getAbsolutePath() },
            new String[] { mime },
            null
        );
    }

    private static void copy(File src, OutputStream out) throws Exception {
        try (java.io.InputStream in = new java.io.FileInputStream(src)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        }
    }
}
