package com.hermesmobile.app;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.Locale;

/**
 * 外部链接打开通道。
 *
 * 为什么必须有：官方 Webapp 里所有「在新窗口打开」都是
 *   window.open(url, '_blank', 'noopener,noreferrer')
 *（外链、文档、OAuth 授权页、「在浏览器预览」都是这条路，共 18 处）。
 * 而 Capacitor 的 WebView 没有开多窗口支持（未调用 setSupportMultipleWindows），
 * 于是 window.open 在壳里是**静默 no-op**——点了完全没反应，用户以为界面卡了。
 *
 * 方案：注入的垫片把 window.open 转到这里（见 MainActivity 的 SHIM_LINES），
 * 由系统浏览器接管。这样外链和 OAuth 授权页至少能真的打开；桌面端的
 * window.hermesDesktop.openExternal 在 WebView 里不存在，SPA 会自动回退到 window.open。
 *
 * 安全：只接受 http/https 绝对地址，且调用方页面必须是被信任的 SPA 原点
 * （与会话无关的 javascript:/intent:/file: 一律拒绝），避免把任意页面变成 intent 发射器。
 */
public class NavBridge {

    private final Context ctx;
    private final WeakReference<WebView> webViewRef;
    private final WeakReference<MainActivity> activityRef;
    private final Handler main = new Handler(Looper.getMainLooper());

    public NavBridge(Context ctx, WebView webView, MainActivity activity) {
        this.ctx = ctx;
        this.webViewRef = new WeakReference<>(webView);
        this.activityRef = new WeakReference<>(activity);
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

    /** 只接受来自被信任原点的调用 */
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

    @JavascriptInterface
    public void openExternal(String url) {
        if (url == null) {
            return;
        }
        String target = url.trim();
        if (target.isEmpty()) {
            return;
        }
        String lower = target.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            // javascript:/intent:/file:/data: 等一律不打开，避免被当成任意 intent 通道
            toast("已拦截不支持的链接");
            return;
        }
        if (!fromTrustedPage()) {
            toast("来源校验失败，已拒绝打开");
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(target));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            toast("没有可打开该链接的应用");
        } catch (Exception e) {
            toast("打开失败：" + e.getMessage());
        }
    }
}
