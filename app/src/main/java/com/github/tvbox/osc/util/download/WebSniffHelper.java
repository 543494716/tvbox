package com.github.tvbox.osc.util.download;

import android.annotation.TargetApi;
import android.app.Activity;
import android.graphics.Bitmap;
import android.net.http.SslError;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.github.tvbox.osc.base.App;
import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.util.AdBlocker;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.VideoParseRuler;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.HttpUrl;

/**
 * 后台 WebView 嗅探：加载"解析页"，用 shouldInterceptRequest 拦截到 m3u8/mp4 等视频地址后回传。
 * 供"下载"在遇到需要嗅探的线路时拿到直链(参考通用做法：WebViewClient.shouldInterceptRequest 拦截媒体请求)。
 *
 * <p>除了拦截网络请求，还会注入 JS 钩住 XHR/fetch、扫描 performance 资源与 video/source 标签，
 * 这样"地址不直接带 .m3u8 后缀、由接口返回播放列表内容"的解析页也能抓到。
 *
 * <p>注意：WebView 必须在主线程创建/使用；本方法在调用线程阻塞等待，内部把工作 post 到主线程。
 */
public class WebSniffHelper {

    /** 同一时刻只跑一个嗅探 WebView，避免多个下载任务同时创建 WebView */
    private static final Object LOCK = new Object();

    private static final String JS_HOOK = "(function(){if(window.__tvboxSniffInstalled)return;window.__tvboxSniffInstalled=true;function rep(u){try{if(!u)return;var s=String(u);if(/(\\.m3u8|\\.mp4|\\.flv|\\.mkv|\\.m4v|\\.mov|\\.avi|\\.wmv|\\.mpd|type=m3u8|format=m3u8|m3u8\\?)/i.test(s)){if(window.SniffBridge&&window.SniffBridge.found)window.SniffBridge.found(s);}}catch(e){}}function repPlaylist(u){try{if(!u)return;var s=String(u);if(/^https?:/i.test(s)){if(window.SniffBridge&&window.SniffBridge.foundPlaylist)window.SniffBridge.foundPlaylist(s);}}catch(e){}}try{var oo=XMLHttpRequest.prototype.open;XMLHttpRequest.prototype.open=function(m,u){try{rep(u);this.__sniffUrl=u;}catch(e){}return oo.apply(this,arguments);};var os=XMLHttpRequest.prototype.send;XMLHttpRequest.prototype.send=function(){try{var x=this;x.addEventListener('load',function(){try{var t='';try{t=x.responseText||'';}catch(e){}var u=x.responseURL||x.__sniffUrl||'';if(t.indexOf('#EXTM3U')>=0){repPlaylist(u);var m=t.match(/https?:\\/\\/[^\\s\"'<>]+/i);if(m)rep(m[0]);}rep(u);}catch(e){}});}catch(e){}return os.apply(this,arguments);};}catch(e){}try{var of=window.fetch;if(of){window.fetch=function(i,n){var u=(typeof i==='string')?i:(i&&i.url);rep(u);var p=of.apply(this,arguments);try{if(p&&p.then){p.then(function(r){try{var ru=(r&&r.url)?r.url:u;rep(ru);if(r&&r.clone){r.clone().text().then(function(t){try{if(t&&t.indexOf('#EXTM3U')>=0){repPlaylist(ru);var m=t.match(/https?:\\/\\/[^\\s\"'<>]+/i);if(m)rep(m[0]);}}catch(e){}}).catch(function(){});}}catch(e){}}).catch(function(){});}}catch(e){}return p;};}}catch(e){}try{setInterval(function(){try{if(window.performance&&performance.getEntriesByType){var es=performance.getEntriesByType('resource')||[];for(var i=0;i<es.length;i++)rep(es[i].name);}if(document&&document.querySelectorAll){var v=document.querySelectorAll('video,source');for(var j=0;j<v.length;j++){try{if(v[j].currentSrc)rep(v[j].currentSrc);if(v[j].src)rep(v[j].src);}catch(e){}}}}catch(e){}},1000);}catch(e){}})();";

    public static class Result {
        public String url;
        public HashMap<String, String> headers = new HashMap<>();
    }

    /** 依次嗅探多个候选页面，返回第一个识别到的视频地址 */
    public static Result sniffAny(List<String> urls, HashMap<String, String> headers, long timeoutMs) {
        return sniffAny(urls, headers, timeoutMs, null);
    }

    /**
     * @param sourceClickSelector 源配置的自动点击脚本(PlayFragment 里会注入它来点开播放器/广告层)；
     *                            为空则尝试按页面域名规则 VideoParseRuler.getHostScript(url) 取
     */
    public static Result sniffAny(List<String> urls, HashMap<String, String> headers, long timeoutMs,
                                  String sourceClickSelector) {
        return sniffAny(urls, headers, timeoutMs, sourceClickSelector, null);
    }

    public static Result sniffAny(List<String> urls, HashMap<String, String> headers, long timeoutMs,
                                  String sourceClickSelector, String sourceKey) {
        if (urls == null || urls.isEmpty()) {
            return null;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (LOCK) {
            for (String u : urls) {
                if (TextUtils.isEmpty(u)) {
                    continue;
                }
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 1500) {
                    break;
                }
                // 与播放端 MSG_PARSE_TIMEOUT(20 秒)对齐：解析页常要先过广告/跳转，9 秒太短容易误杀
                long per = Math.min(20000L, remain);
                LOG.i("echo-websniff-try:" + u);
                Result r = sniff(u, headers, per, sourceClickSelector, sourceKey);
                if (r != null && !TextUtils.isEmpty(r.url)) {
                    return r;
                }
            }
        }
        return null;
    }

    public static Result sniff(final String loadUrl, long timeoutMs) {
        return sniff(loadUrl, null, timeoutMs, null, null);
    }

    /** 同步嗅探(需在非主线程调用)。返回首个识别到的视频直链，超时/失败返回 null。 */
    public static Result sniff(final String loadUrl, HashMap<String, String> headers, final long timeoutMs) {
        return sniff(loadUrl, headers, timeoutMs, null, null);
    }

    public static Result sniff(final String loadUrl, HashMap<String, String> headers, final long timeoutMs,
                               final String sourceClickSelector) {
        return sniff(loadUrl, headers, timeoutMs, sourceClickSelector, null);
    }

    public static Result sniff(final String loadUrl, HashMap<String, String> headers, final long timeoutMs,
                               final String sourceClickSelector, final String sourceKey) {
        if (TextUtils.isEmpty(loadUrl)) {
            return null;
        }
        final HashMap<String, String> initHeaders = new HashMap<>();
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (!TextUtils.isEmpty(e.getKey()) && e.getValue() != null && !TextUtils.isEmpty(e.getValue().trim())) {
                    initHeaders.put(e.getKey(), e.getValue().trim());
                }
            }
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final Result[] out = new Result[1];
        final Handler main = new Handler(Looper.getMainLooper());

        main.post(new Runnable() {
            @Override
            public void run() {
                Activity act = App.getInstance().getCurrentActivity();
                if (act == null || act.isFinishing()) {
                    LOG.i("echo-websniff-no-activity");
                    latch.countDown();
                    return;
                }
                final WebView wv;
                try {
                    wv = new WebView(act);
                } catch (Throwable th) {
                    th.printStackTrace();
                    latch.countDown();
                    return;
                }
                final Session session = new Session(loadUrl, initHeaders, latch, out, main, sourceKey);
                session.destroy[0] = new Runnable() {
                    @Override
                    public void run() {
                        if (!session.done.compareAndSet(false, true)) {
                            return;
                        }
                        try {
                            wv.stopLoading();
                        } catch (Throwable ignored) {
                        }
                        try {
                            if (wv.getParent() instanceof ViewGroup) {
                                ((ViewGroup) wv.getParent()).removeView(wv);
                            }
                        } catch (Throwable ignored) {
                        }
                        try {
                            wv.removeJavascriptInterface("SniffBridge");
                        } catch (Throwable ignored) {
                        }
                        try {
                            wv.destroy();
                        } catch (Throwable ignored) {
                        }
                        latch.countDown();
                    }
                };
                try {
                    WebSettings s = wv.getSettings();
                    s.setJavaScriptEnabled(true);
                    s.setDomStorageEnabled(true);
                    s.setDatabaseEnabled(true);
                    s.setAllowContentAccess(true);
                    s.setAllowFileAccess(true);
                    s.setJavaScriptCanOpenWindowsAutomatically(true);
                    s.setUseWideViewPort(true);
                    s.setLoadWithOverviewMode(true);
                    s.setSupportMultipleWindows(false);
                    s.setLoadsImagesAutomatically(false);
                    s.setMediaPlaybackRequiresUserGesture(false);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                    }
                    String ua = getHeader(initHeaders, "User-Agent");
                    if (!TextUtils.isEmpty(ua)) {
                        s.setUserAgentString(ua);
                    } else {
                        s.setUserAgentString("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");
                    }
                } catch (Throwable ignored) {
                }
                wv.setAlpha(0f);
                wv.setWebChromeClient(new WebChromeClient() {
                    @Override
                    public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                        return true;
                    }

                    @Override
                    public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                        return true;
                    }

                    @Override
                    public boolean onJsPrompt(WebView view, String url, String message,
                                              String defaultValue, JsPromptResult result) {
                        return true;
                    }
                });
                try {
                    wv.addJavascriptInterface(new Bridge(session), "SniffBridge");
                } catch (Throwable ignored) {
                }
                wv.setWebViewClient(new WebViewClient() {
                    @Override
                    public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                        try {
                            handler.proceed();
                        } catch (Throwable ignored) {
                        }
                    }

                    @Override
                    public void onPageStarted(WebView view, String url, Bitmap favicon) {
                        super.onPageStarted(view, url, favicon);
                        try {
                            view.evaluateJavascript(JS_HOOK, null);
                        } catch (Throwable ignored) {
                        }
                    }

                    @Override
                    public void onPageFinished(WebView view, String url) {
                        super.onPageFinished(view, url);
                        try {
                            view.evaluateJavascript(JS_HOOK, null);
                        } catch (Throwable ignored) {
                        }
                        final String clickScript = buildClickScript(url, sourceClickSelector);
                        if (!TextUtils.isEmpty(clickScript)) {
                            try {
                                view.evaluateJavascript(clickScript, null);
                                view.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            view.evaluateJavascript(clickScript, null);
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }, 1000);
                            } catch (Throwable ignored) {
                            }
                        }
                    }

                    @Override
                    public void onLoadResource(WebView view, String url) {
                        super.onLoadResource(view, url);
                        try {
                            if (isVideoUrl(url, session.sourceKey)) {
                                session.postFound(url, null, false);
                            }
                        } catch (Throwable ignored) {
                        }
                    }

                    @Override
                    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
                    public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                        try {
                            String u = request.getUrl().toString();
                            if (AdBlocker.isAd(u)) {
                                return AdBlocker.createEmptyResource();
                            }
                            if (isVideoUrl(u, session.sourceKey)) {
                                session.postFound(u, request.getRequestHeaders(), false);
                            }
                        } catch (Throwable ignored) {
                        }
                        return null;
                    }

                    @Override
                    public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                        try {
                            if (AdBlocker.isAd(url)) {
                                return AdBlocker.createEmptyResource();
                            }
                            if (isVideoUrl(url, session.sourceKey)) {
                                session.postFound(url, null, false);
                            }
                        } catch (Throwable ignored) {
                        }
                        return null;
                    }
                });
                try {
                    act.addContentView(wv, new ViewGroup.LayoutParams(1, 1));
                } catch (Throwable ignored) {
                }
                try {
                    String cookie = getHeader(initHeaders, "Cookie");
                    if (!TextUtils.isEmpty(cookie)) {
                        CookieManager.getInstance().setCookie(loadUrl, cookie);
                    }
                    CookieManager.getInstance().setAcceptCookie(true);
                } catch (Throwable ignored) {
                }
                HashMap<String, String> extra = new HashMap<>();
                for (Map.Entry<String, String> e : initHeaders.entrySet()) {
                    String k = e.getKey();
                    if (k.equalsIgnoreCase("User-Agent") || k.equalsIgnoreCase("Cookie")) {
                        continue;
                    }
                    extra.put(k, e.getValue());
                }
                try {
                    if (!extra.isEmpty()) {
                        wv.loadUrl(loadUrl, extra);
                    } else {
                        wv.loadUrl(loadUrl);
                    }
                } catch (Throwable th) {
                    try {
                        wv.loadUrl(loadUrl);
                    } catch (Throwable ignored) {
                    }
                }
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (session.destroy[0] != null) {
                            session.destroy[0].run();
                        }
                    }
                }, Math.max(1000L, timeoutMs));
            }
        });

        try {
            latch.await(timeoutMs + 3000, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
        return out[0];
    }

    private static String getHeader(HashMap<String, String> headers, String name) {
        if (headers == null || name == null) {
            return null;
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    /** 与 PlayFragment 的 evaluateScript 一致：源配置优先，其次按域名规则 */
    private static String buildClickScript(String url, String sourceClickSelector) {
        try {
            String script = sourceClickSelector == null ? "" : sourceClickSelector.trim();
            if (script.isEmpty()) {
                script = VideoParseRuler.getHostScript(url);
            }
            if (script == null) {
                return "";
            }
            script = script.trim();
            if (script.isEmpty()) {
                return "";
            }
            if (script.contains(";") && !script.endsWith(";")) {
                String[] parts = script.split(";", 2);
                if (parts.length == 2 && url != null && !url.contains(parts[0])) {
                    return "";
                }
                script = parts.length == 2 ? parts[1].trim() : "";
            }
            return script;
        } catch (Throwable th) {
            return "";
        }
    }

    private static boolean isVideoUrl(String url) {
        if (TextUtils.isEmpty(url)) {
            return false;
        }
        String lower = url.toLowerCase();
        if (lower.startsWith("data:") || lower.startsWith("blob:") || lower.startsWith("javascript:")) {
            return false;
        }
        // 与播放端 PlayFragment.checkVideoFormat 一致：解析页地址(含 url=http / .html)不是视频地址
        if (lower.contains("url=http") || lower.contains(".html")) {
            return false;
        }
        // 只看路径部分，避免把 ...?url=https://xxx.m3u8 这种解析页误判成视频直链
        String path = lower;
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        if (path.contains(".m3u8") || path.contains(".mp4") || path.contains(".flv")
                || path.contains(".mkv") || path.contains(".m4v") || path.contains(".mov")
                || path.contains(".avi") || path.contains(".wmv") || path.contains(".mpd")) {
            return true;
        }
        if (lower.contains("m3u8") && (lower.contains("?m3u8") || lower.contains("&m3u8")
                || lower.contains("type=m3u8") || lower.contains("format=m3u8")) && !lower.contains("url=")) {
            return true;
        }
        try {
            return DefaultConfig.isVideoFormat(url);
        } catch (Throwable th) {
            return false;
        }
    }

    /** 在基础判定外，若源是爬虫且实现了自定义判定，也按播放端的逻辑问一下爬虫 */
    private static boolean isVideoUrl(String url, String sourceKey) {
        if (isVideoUrl(url)) {
            return true;
        }
        if (TextUtils.isEmpty(sourceKey) || TextUtils.isEmpty(url)) {
            return false;
        }
        try {
            SourceBean sb = ApiConfig.get().getSource(sourceKey);
            if (sb != null && sb.getType() == 3) {
                Spider sp = ApiConfig.get().getCSP(sb);
                if (sp != null && sp.manualVideoCheck() && sp.isVideoFormat(url)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String resolveUrl(String base, String url) {
        if (TextUtils.isEmpty(url)) {
            return "";
        }
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        if (url.startsWith("//")) {
            return "https:" + url;
        }
        try {
            HttpUrl b = HttpUrl.parse(base);
            if (b == null) {
                return url;
            }
            HttpUrl r = b.resolve(url);
            return r == null ? url : r.toString();
        } catch (Throwable th) {
            return url;
        }
    }

    /** 一次嗅探会话的状态（所有方法都在主线程调用） */
    private static final class Session {
        final String loadUrl;
        final HashMap<String, String> initHeaders;
        final CountDownLatch latch;
        final Result[] out;
        final Handler main;
        final String sourceKey;
        final Runnable[] destroy = new Runnable[1];
        final AtomicBoolean done = new AtomicBoolean(false);

        Session(String loadUrl, HashMap<String, String> initHeaders,
                CountDownLatch latch, Result[] out, Handler main, String sourceKey) {
            this.loadUrl = loadUrl;
            this.initHeaders = initHeaders;
            this.latch = latch;
            this.out = out;
            this.main = main;
            this.sourceKey = sourceKey;
        }

        void postFound(final String url, final Map<String, String> reqHeaders, final boolean playlist) {
            try {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        found(url, reqHeaders, playlist);
                    }
                });
            } catch (Throwable ignored) {
            }
        }

        void found(String rawUrl, Map<String, String> reqHeaders, boolean playlist) {
            if (done.get() || TextUtils.isEmpty(rawUrl)) {
                return;
            }
            String resolved = resolveUrl(loadUrl, rawUrl);
            if (TextUtils.isEmpty(resolved) || !resolved.startsWith("http")) {
                return;
            }
            if (!playlist) {
                if (!isVideoUrl(resolved, sourceKey)) {
                    return;
                }
                try {
                    if (VideoParseRuler.isFilter(loadUrl, resolved)) {
                        return;
                    }
                    if (AdBlocker.isAd(resolved)) {
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
            Result r = new Result();
            r.url = resolved;
            r.headers = new HashMap<>(initHeaders);
            if (reqHeaders != null) {
                for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) {
                        continue;
                    }
                    String k = e.getKey();
                    if (k.equalsIgnoreCase("user-agent") || k.equalsIgnoreCase("referer")
                            || k.equalsIgnoreCase("origin") || k.equalsIgnoreCase("cookie")) {
                        // 大小写不敏感地替换已有同名头，避免重复
                        String oldKey = null;
                        for (String exist : new java.util.ArrayList<String>(r.headers.keySet())) {
                            if (exist != null && exist.equalsIgnoreCase(k)) {
                                oldKey = exist;
                                break;
                            }
                        }
                        if (oldKey != null) {
                            r.headers.remove(oldKey);
                        }
                        r.headers.put(k, e.getValue().trim());
                    }
                }
            }
            try {
                String ck = CookieManager.getInstance().getCookie(resolved);
                if (!TextUtils.isEmpty(ck)) {
                    for (String exist : new java.util.ArrayList<String>(r.headers.keySet())) {
                        if (exist != null && exist.equalsIgnoreCase("cookie")) {
                            r.headers.remove(exist);
                        }
                    }
                    r.headers.put("Cookie", ck);
                }
            } catch (Throwable ignored) {
            }
            out[0] = r;
            LOG.i("echo-websniff-found:" + resolved);
            if (destroy[0] != null) {
                main.post(destroy[0]);
            }
        }
    }

    /** JS 钩子回调 */
    public static class Bridge {
        private final Session session;

        Bridge(Session session) {
            this.session = session;
        }

        @JavascriptInterface
        public void found(String url) {
            session.postFound(url, null, false);
        }

        @JavascriptInterface
        public void foundPlaylist(String url) {
            session.postFound(url, null, true);
        }
    }
}
