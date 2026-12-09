package com.hermesmobile.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.JavascriptInterface;

/**
 * 服务器地址的原生副本 + 本地引导页用的 JS 接口。
 *
 * 为什么地址要在原生侧再存一份：壳化后本地页面（React）要等 JS 包下载、执行、探测完才
 * 能跳转，这段时间用户看到的就是「Hermes Mobile / 正在连接 …」这一屏。要把这一屏从
 * 启动路径上彻底去掉，只能由 {@link MainActivity#onCreate} 在原生侧直接读地址并导航——
 * 而原生读不到 WebView 的 localStorage，所以地址必须另存到 SharedPreferences。
 *
 * 写入只允许发生在本地引导页上（{@link MainActivity#isLocalPageVisible()}）：
 * 远端 webapp 的页面不该能改壳的配置。
 */
public class ShellBridge {

    static final String PREFS = "hermes_shell";
    static final String KEY_SERVER_URL = "server_url";

    private final MainActivity activity;

    ShellBridge(MainActivity activity) {
        this.activity = activity;
    }

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 原生侧保存的地址，未配置返回 null */
    static String savedServer(Context ctx) {
        String value = prefs(ctx).getString(KEY_SERVER_URL, null);
        if (value == null) {
            return null;
        }
        String clean = value.trim();
        return clean.isEmpty() ? null : clean;
    }

    /**
     * 由原生观察到的远端 origin 直接落盘（不经过 JS）。
     *
     * 这是启动直达 webapp 的真正来源：只要 WebView 成功打开过某个远端页面，
     * 下次启动 {@link MainActivity#openSavedServer()} 就能直接导航过去，
     * 不依赖本地引导页的 JS 有没有调过 saveServer——JS 通道可能因为注入时机、
     * 页面还没执行到而错过，原生观察不会。
     */
    static void remember(Context ctx, String origin) {
        if (origin == null) {
            return;
        }
        String clean = origin.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            return;
        }
        if (clean.equals(savedServer(ctx))) {
            return;
        }
        prefs(ctx).edit().putString(KEY_SERVER_URL, clean).apply();
    }

    /** 本地引导页保存地址（与 localStorage 双写）。只接受 http/https。 */
    @JavascriptInterface
    public void saveServer(String url) {
        if (url == null || !activity.isLocalPageVisible()) {
            return;
        }
        String clean = url.trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            return;
        }
        prefs(activity).edit().putString(KEY_SERVER_URL, clean).apply();
    }

    /** 用户显式清除已保存地址（探测失败不调用——见 App.tsx） */
    @JavascriptInterface
    public void clearServer() {
        if (!activity.isLocalPageVisible()) {
            return;
        }
        prefs(activity).edit().remove(KEY_SERVER_URL).apply();
    }

    /** localStorage 被清空时的兜底：让引导页仍能预填上次的地址 */
    @JavascriptInterface
    public String savedServer() {
        String value = savedServer(activity);
        return value == null ? "" : value;
    }
}
