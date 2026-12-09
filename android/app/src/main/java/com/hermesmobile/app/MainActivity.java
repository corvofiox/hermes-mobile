package com.hermesmobile.app;

import android.app.DownloadManager;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.WebViewListener;

import androidx.activity.OnBackPressedCallback;

/**
 * Webapp 壳化的原生补充层。
 *
 * 远端 SPA（http://<host>:<port>/）里没有注入 Capacitor 桥，所以浏览器自己做不了的三件事
 * 必须在这层实现：
 *
 * 1. 返回键：能后退就后退；远端根页「连按两次退出、连按三次回服务器设置页」。
 *    壳化后本地引导页是唯一能改服务器地址的入口，远端页面必须留一条回去的路。
 * 2. http(s) 下载：Capacitor 的 WebView 从未注册 DownloadListener（已核实源码），
 *    <a download href="http..."> 点了没反应。这里接管并交给系统 DownloadManager，
 *    顺带把 WebView 的 cookie 和 UA 带过去（服务端鉴权需要）。
 * 3. blob: 下载：DownloadManager 只认 http/https，而官方 Webapp 的所有导出/另存
 *    （会话导出、消息导出 markdown、CSV/JSON 另存、zip 导出）都是
 *    Blob → createObjectURL → a.download → click → revokeObjectURL 这条路，
 *    在 WebView 里必然静默失败。解决方式是注入 JS 垫片把 Blob 交给
 *    {@link BlobDownloadBridge} 分块落盘（见 SHIM_LINES）。
 */
public class MainActivity extends BridgeActivity {

    /** 本地引导页地址（cap: androidScheme=http + hostname=hermes.local） */
    private static final String LOCAL_URL = "http://hermes.local/";
    /** 连按判定窗口（毫秒） */
    private static final long BACK_WINDOW_MS = 2000L;

    private long lastBackAt = 0L;
    private int backStreak = 0;

    /**
     * 被信任的远端 origin（blob 下载只接受来自它的调用）。
     * 由 onPageLoaded 用 WebView 真实 URL 记下——不是 JS 自称的地址，无法伪造。
     * 回到本地引导页时清空，重新进入时按新地址重新建立。
     */
    private String trustedOrigin = null;

    /**
     * 上次因渲染进程崩溃而自动重启的时间（elapsedRealtime）。
     * 用时间窗而不是布尔标志：重启后新实例会先加载本地引导页，若用"页面加载成功即复位"的布尔标志，
     * 确定性崩溃的页面会导致无限重启；时间窗既能防抖又能让久后的偶发崩溃恢复。
     */
    private static long lastRendererRestartAt = 0L;
    private static final long RENDERER_RESTART_MIN_GAP_MS = 60_000L;

    /** 取 URL 的 scheme://host[:port]，非 http(s) 返回 null */
    static String originOf(String url) {
        if (url == null) {
            return null;
        }
        int schemeEnd = url.indexOf("://");
        if (schemeEnd <= 0) {
            return null;
        }
        String scheme = url.substring(0, schemeEnd).toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return null;
        }
        int pathStart = url.indexOf('/', schemeEnd + 3);
        return pathStart < 0 ? url : url.substring(0, pathStart);
    }

    String getTrustedOrigin() {
        return trustedOrigin;
    }

    /**
     * 注入到远端页面的 blob 下载垫片。
     *
     * 两条拦截路径缺一不可：
     * 1) HTMLAnchorElement.prototype.click —— 官方 SPA 的导出代码几乎都不把 <a> 挂到 DOM
     *    就调用 a.click()（会话导出 JSON、消息导出 markdown、CSV/JSON 另存、zip 导出、
     *    配置导出都是这样）。游离节点不冒泡，document 上的 click 监听**收不到**这类点击，
     *    所以必须在方法层拦截。
     * 2) document 上的 capture click 监听 —— 用户真实点击页面上渲染出来的
     *    <a download href="blob:…"> 时走的是事件流，方法层不会有调用。
     *
     * 另外：SPA 在 a.click() 之后立刻 URL.revokeObjectURL()，所以不能等到点击后再
     * fetch(blobUrl)（那时已失效）。这里包住 createObjectURL 把 Blob 自己留住，
     * 点击时直接取原 Blob，再按 512KB 分块 base64 送原生，避免几十 MB 文件在 JS 里
     * 拼成一个巨大字符串。
     */
    private static final String[] SHIM_LINES = {
        "(function(){",
        "  if (window.__hermesBlobHooked) return;",
        "  window.__hermesBlobHooked = true;",
        "  var blobs = new Map();",
        "  var origCreate = URL.createObjectURL;",
        "  var origRevoke = URL.revokeObjectURL;",
        "  URL.createObjectURL = function(obj){",
        "    var url = origCreate.call(URL, obj);",
        "    try { if (obj instanceof Blob) blobs.set(url, obj); } catch (e) {}",
        "    return url;",
        "  };",
        "  URL.revokeObjectURL = function(url){",
        "    setTimeout(function(){ blobs.delete(url); }, 60000);",
        "    return origRevoke.call(URL, url);",
        "  };",
        "  function sendBlob(blob, name){",
        "    var CHUNK = 512 * 1024;",
        "    var off = 0;",
        "    try { window.HermesBlob.start(name, blob.type || 'application/octet-stream'); }",
        "    catch (e) { return; }",
        "    function step(){",
        "      if (off >= blob.size) { try { window.HermesBlob.finish(); } catch (e) {} return; }",
        "      var part = blob.slice(off, Math.min(off + CHUNK, blob.size));",
        "      off += CHUNK;",
        "      var reader = new FileReader();",
        "      reader.onloadend = function(){",
        "        var s = String(reader.result || '');",
        "        var b64 = s.slice(s.indexOf(',') + 1);",
        "        try { window.HermesBlob.append(b64); } catch (e) { return; }",
        "        step();",
        "      };",
        "      reader.onerror = function(){ try { window.HermesBlob.abort(); } catch (e) {} };",
        "      reader.readAsDataURL(part);",
        "    }",
        "    step();",
        "  }",
        "  function takeOver(anchor){",
        "    try {",
        "      if (!anchor.hasAttribute('download')) return false;",
        "      var href = anchor.href || '';",
        "      if (href.indexOf('blob:') !== 0) return false;",
        "      var blob = blobs.get(href);",
        "      if (!blob) return false;",
        "      sendBlob(blob, anchor.getAttribute('download') || 'download.bin');",
        "      return true;",
        "    } catch (e) { return false; }",
        "  }",
        "  var origAnchorClick = HTMLAnchorElement.prototype.click;",
        "  HTMLAnchorElement.prototype.click = function(){",
        "    if (takeOver(this)) return;",
        "    return origAnchorClick.apply(this, arguments);",
        "  };",
        "  document.addEventListener('click', function(ev){",
        "    var t = ev.target;",
        "    var el = t && t.closest ? t.closest('a[download]') : null;",
        "    if (!el) return;",
        "    if (!takeOver(el)) return;",
        "    ev.preventDefault();",
        "    ev.stopPropagation();",
        "  }, true);",
        "  document.addEventListener('click', function(ev){",
        "    var t = ev.target;",
        "    var el = t && t.closest ? t.closest('a[target]') : null;",
        "    if (!el) return;",
        "    var tg = el.getAttribute('target');",
        "    if (tg !== '_blank') return;",
        "    var href = el.href || '';",
        "    if (!/^https?:\\/\\//i.test(href)) return;",
        "    ev.preventDefault();",
        "    ev.stopPropagation();",
        "    if (window.HermesNav) { try { window.HermesNav.openExternal(href); } catch (e) {} }",
        "  }, true);",
        "  try {",
        "    var origOpen = window.open;",
        "    window.open = function(u){",
        "      var s = (u == null) ? '' : String(u);",
        "      if (/^https?:\\/\\//i.test(s) && window.HermesNav) {",
        "        try { window.HermesNav.openExternal(s); return null; } catch (e) {}",
        "      }",
        "      return origOpen.apply(window, arguments);",
        "    };",
        "  } catch (e) {}",
        "})();",
    };

    private static String shim() {
        StringBuilder sb = new StringBuilder();
        for (String line : SHIM_LINES) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installWebViewHooks();
        installBackHandler();
    }

    /**
     * 返回键走 OnBackPressedDispatcher，不用 onBackPressed() 覆写。
     *
     * 原因：本项目 targetSdk 36，Android 16（API 36）起「预测性返回」系统动画默认开启，
     * onBackPressed() 不再被调用、KEYCODE_BACK 也不再派发——直接覆写 onBackPressed
     * 会让整套返回逻辑在新机上静默失效（连按退出、连按三次回设置页全都不响应）。
     * OnBackPressedDispatcher 会桥接到平台 OnBackInvokedCallback，新旧系统行为一致。
     */
    private void installBackHandler() {
        getOnBackPressedDispatcher().addCallback(
            this,
            new OnBackPressedCallback(true) {
                @Override
                public void handleOnBackPressed() {
                    handleBack();
                }
            }
        );
    }

    /**
     * 页面进入可交互阶段（onPageCommitVisible / onPageLoaded 都会调用）：
     * 用 WebView 真实 URL 建立或清空信任 origin，并注入垫片。注入本身由 __hermesBlobHooked 保证幂等。
     */
    private void settlePage(String url, WebView view) {
        if (url != null && url.startsWith(LOCAL_URL)) {
            trustedOrigin = null;
        } else {
            String origin = originOf(url);
            if (origin != null) {
                trustedOrigin = origin;
            }
        }
        if (view != null) {
            view.evaluateJavascript(shim(), null);
        }
    }

    private void installWebViewHooks() {
        if (getBridge() == null) {
            return;
        }
        WebView webView = getBridge().getWebView();
        if (webView == null) {
            return;
        }
        final Context ctx = this;

        // blob 落盘通道 + 每次页面加载后重新注入垫片
        // （SPA 客户端路由不重载文档，注入一次即可长期生效；整页刷新时靠本监听补回）
        webView.addJavascriptInterface(new BlobDownloadBridge(ctx, webView, this), "HermesBlob");
        // 外部链接通道：WebView 未开多窗口，window.open 默认是静默 no-op，由垫片转到这里
        webView.addJavascriptInterface(new NavBridge(ctx, webView, this), "HermesNav");
        getBridge().addWebViewListener(
            new WebViewListener() {
                @Override
                public void onPageCommitVisible(WebView view, String url) {
                    // 页面已可见即建立信任并注入垫片：SPA 的 54MB 资源可能还在加载，
                    // 等到 progress==100 才注入会让"加载期间的点击"落空。
                    settlePage(url, view);
                }

                @Override
                public void onPageLoaded(WebView view) {
                    settlePage(view.getUrl(), view);
                }

                /**
                 * 渲染进程被系统回收（大页面 + 长时间运行时的 OOM 很常见）。
                 * 返回 true = 已处理，避免系统把整个 App 进程杀掉；随后重建界面。
                 * 60 秒内只允许自动重启一次，避免确定性崩溃时无限重启。
                 */
                @Override
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    // 该回调可能不在主线程：Toast / finish / startActivity 都切回 UI 线程执行
                    runOnUiThread(
                        new Runnable() {
                            @Override
                            public void run() {
                                long now = SystemClock.elapsedRealtime();
                                if (now - lastRendererRestartAt < RENDERER_RESTART_MIN_GAP_MS) {
                                    Toast.makeText(
                                        MainActivity.this,
                                        "界面进程反复崩溃，请重启应用",
                                        Toast.LENGTH_LONG
                                    ).show();
                                    finish();
                                    return;
                                }
                                lastRendererRestartAt = now;
                                Toast.makeText(
                                    MainActivity.this,
                                    "界面进程已重启，正在重新加载",
                                    Toast.LENGTH_SHORT
                                ).show();
                                finish();
                                startActivity(getIntent());
                            }
                        }
                    );
                    return true;
                }
            }
        );

        // http(s) 下载：交给系统下载管理器，带上 WebView 的 cookie 与 UA
        webView.setDownloadListener(
            new DownloadListener() {
                @Override
                public void onDownloadStart(
                    String url,
                    String userAgent,
                    String contentDisposition,
                    String mimeType,
                    long contentLength
                ) {
                    if (url == null || url.startsWith("blob:") || url.startsWith("data:")) {
                        // blob 由注入的垫片处理；data: 无文件名且体积小，不接管
                        return;
                    }
                    try {
                        DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                        String cookie = CookieManager.getInstance().getCookie(url);
                        if (cookie != null && !cookie.isEmpty()) {
                            req.addRequestHeader("Cookie", cookie);
                        }
                        if (userAgent != null && !userAgent.isEmpty()) {
                            req.addRequestHeader("User-Agent", userAgent);
                        }
                        req.setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        );
                        String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
                        req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                        if (dm == null) {
                            Toast.makeText(ctx, "下载服务不可用", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        dm.enqueue(req);
                        Toast.makeText(ctx, "开始下载", Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(ctx, "下载失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                }
            }
        );
    }

    /** 返回键逻辑：能后退则后退；远端根页双击退出、三连按回服务器设置页 */
    private void handleBack() {
        WebView webView = getBridge() != null ? getBridge().getWebView() : null;
        if (webView == null) {
            finish();
            return;
        }
        if (webView.canGoBack()) {
            backStreak = 0;
            webView.goBack();
            return;
        }

        String url = webView != null && webView.getUrl() != null ? webView.getUrl() : "";
        long now = System.currentTimeMillis();
        if (now - lastBackAt > BACK_WINDOW_MS) {
            backStreak = 0;
        }
        backStreak++;
        lastBackAt = now;

        boolean onLocalPage = url.startsWith(LOCAL_URL);

        if (!onLocalPage) {
            // 远端 SPA 根页：三连按回服务器设置页，双击退出
            if (backStreak >= 3) {
                backStreak = 0;
                webView.loadUrl(LOCAL_URL + "?setup=1");
                return;
            }
            if (backStreak == 2) {
                finish();
                return;
            }
            Toast.makeText(this, "连按两次退出 · 连按三次修改服务器地址", Toast.LENGTH_SHORT).show();
            return;
        }

        // 本地引导页：双击退出
        if (backStreak == 2) {
            finish();
            return;
        }
        Toast.makeText(this, "再按一次退出", Toast.LENGTH_SHORT).show();
    }
}
