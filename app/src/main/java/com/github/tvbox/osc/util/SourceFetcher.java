package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.github.tvbox.osc.bean.SourceItem;

import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 源订阅抓取：联网读取各来源的 README / 网页，解析出点播源与直播源地址，
 * 与内置清单合并后交给 {@link SourceStore} 持久化。仅由用户手动触发。
 */
public class SourceFetcher {

    public interface Callback {
        /**
         * @param ok      是否至少成功抓取到一个来源
         * @param message 展示给用户的提示
         * @param added   本次新增(去重后写入)的条目数
         */
        void onResult(boolean ok, String message, int added);
    }

    /** README 类来源：{展示名, raw README 地址模板(%s 为分支)} */
    private static final String[][] README_SOURCES = {
            {"TVAPP", "https://raw.githubusercontent.com/youhunwl/TVAPP/%s/README.md"},
            {"qist/tvbox", "https://raw.githubusercontent.com/qist/tvbox/%s/README.md"},
            {"追剧免费", "https://raw.githubusercontent.com/laoma528/awesome-zhuiju-free/%s/README.md"},
            {"Tvbox-QingNing", "https://raw.githubusercontent.com/Zhou-Li-Bin/Tvbox-QingNing/%s/README.md"},
            {"noimank/tvbox", "https://raw.githubusercontent.com/noimank/tvbox/%s/README.md"},
    };

    /** 网页类来源：{展示名, 页面地址, 是否为直播聚合页} */
    private static final String[][] PAGE_SOURCES = {
            {"IPTV-API", "https://guovin.github.io/iptv-api/", "live"},
            {"iptv-sources", "https://m3u.ibert.me/", "live"},
    };

    /** IPTV-API 的固定订阅直链(页面抓取失败时兜底，且始终纳入清单) */
    private static final String[][] IPTV_API_FIXED = {
            {"IPTV-API 全量", "https://guovin.github.io/iptv-api/result.m3u"},
            {"IPTV-API IPv4", "https://guovin.github.io/iptv-api/ipv4.m3u"},
            {"IPTV-API IPv6", "https://guovin.github.io/iptv-api/ipv6.m3u"},
            {"IPTV-API 全量TXT", "https://guovin.github.io/iptv-api/result.txt"},
            {"IPTV-API IPv4TXT", "https://guovin.github.io/iptv-api/ipv4.txt"},
            {"IPTV-API IPv6TXT", "https://guovin.github.io/iptv-api/ipv6.txt"},
    };

    private static final String[] BRANCHES = {"main", "master"};

    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s\"'<>\\\\()\\[\\]，。；、]+");
    private static final Pattern HREF_PATTERN = Pattern.compile("href\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern MD_LINK_PATTERN = Pattern.compile("\\]\\(([^)\\s]+)\\)");

    private static final int MAX_ITEMS = 400;

    public static void refresh(final Callback callback) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<SourceItem> fetched = new ArrayList<>();
                final Map<String, SourceItem> seen = new LinkedHashMap<>();
                int successSources = 0;

                // 1. 直播聚合网页
                for (String[] page : PAGE_SOURCES) {
                    try {
                        String content = FileUtils.get(page[1]);
                        if (!TextUtils.isEmpty(content)) {
                            int before = fetched.size();
                            collectFromHtml(content, page[1], page[0], fetched, seen);
                            if (fetched.size() > before) {
                                successSources++;
                            }
                        }
                    } catch (Throwable th) {
                        LOG.e("SourceFetcher page " + page[0] + " error:" + th.getMessage());
                    }
                }

                // 2. IPTV-API 固定直链（保证直播源始终可用）
                for (String[] fixed : IPTV_API_FIXED) {
                    add(fetched, seen, fixed[0], fixed[1], SourceItem.TYPE_LIVE, "IPTV-API");
                }

                // 3. 各仓库 README
                for (String[] source : README_SOURCES) {
                    String name = source[0];
                    String content = null;
                    for (String branch : BRANCHES) {
                        try {
                            content = FileUtils.get(String.format(Locale.US, source[1], branch));
                        } catch (Throwable th) {
                            content = null;
                        }
                        if (!TextUtils.isEmpty(content) && !content.startsWith("404")) {
                            break;
                        }
                        content = null;
                    }
                    if (TextUtils.isEmpty(content)) {
                        LOG.e("SourceFetcher readme " + name + " failed");
                        continue;
                    }
                    int before = fetched.size();
                    collectFromText(content, name, fetched, seen);
                    if (fetched.size() > before) {
                        successSources++;
                    }
                }

                final int added = countNew(fetched);
                if (added > 0) {
                    SourceStore.saveFetched(fetched);
                }

                final int finalSuccess = successSources;
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback == null) {
                            return;
                        }
                        if (finalSuccess == 0) {
                            callback.onResult(false, "源更新失败，请检查网络后重试", 0);
                        } else {
                            callback.onResult(true, "源更新完成，共 " + added + " 条新来源", added);
                        }
                    }
                });
            }
        }, "source-fetcher").start();
    }

    private static int countNew(List<SourceItem> fetched) {
        if (fetched.isEmpty()) {
            return 0;
        }
        Map<String, SourceItem> existing = new LinkedHashMap<>();
        for (SourceItem item : SourceStore.getAll()) {
            existing.put(item.getUrl().toLowerCase(Locale.US), item);
        }
        int count = 0;
        for (SourceItem item : fetched) {
            if (!existing.containsKey(item.getUrl().toLowerCase(Locale.US))) {
                count++;
            }
        }
        return count;
    }

    /**
     * 从 README / 文本中提取 URL 并分类收集。
     */
    private static void collectFromText(String text, String sourceName, List<SourceItem> out, Map<String, SourceItem> seen) {
        List<String> candidates = new ArrayList<>();
        Matcher matcher = URL_PATTERN.matcher(text);
        while (matcher.find()) {
            candidates.add(matcher.group());
        }
        Matcher mdMatcher = MD_LINK_PATTERN.matcher(text);
        while (mdMatcher.find()) {
            candidates.add(mdMatcher.group(1));
        }
        Matcher hrefMatcher = HREF_PATTERN.matcher(text);
        while (hrefMatcher.find()) {
            candidates.add(hrefMatcher.group(1));
        }
        for (String candidate : candidates) {
            String url = normalize(candidate);
            if (url == null) {
                continue;
            }
            int type = classify(url);
            if (type < 0) {
                continue;
            }
            add(out, seen, nameFromUrl(url), url, type, sourceName);
        }
    }

    /**
     * 从网页 HTML 中提取链接（支持相对路径），并按页面类型归类。
     */
    private static void collectFromHtml(String html, String pageUrl, String sourceName, List<SourceItem> out, Map<String, SourceItem> seen) {
        String base = pageUrl;
        List<String> candidates = new ArrayList<>();
        Matcher hrefMatcher = HREF_PATTERN.matcher(html);
        while (hrefMatcher.find()) {
            candidates.add(hrefMatcher.group(1));
        }
        Matcher urlMatcher = URL_PATTERN.matcher(html);
        while (urlMatcher.find()) {
            candidates.add(urlMatcher.group());
        }
        for (String candidate : candidates) {
            String url = resolve(base, candidate);
            url = normalize(url);
            if (url == null) {
                continue;
            }
            int type = classify(url);
            if (type < 0) {
                continue;
            }
            add(out, seen, nameFromUrl(url), url, type, sourceName);
        }
    }

    private static String resolve(String base, String candidate) {
        String c = candidate.trim();
        if (c.startsWith("http://") || c.startsWith("https://")) {
            return c;
        }
        if (c.startsWith("//")) {
            return "https:" + c;
        }
        String origin = base;
        int scheme = base.indexOf("://");
        if (scheme >= 0) {
            int slash = base.indexOf('/', scheme + 3);
            origin = slash >= 0 ? base.substring(0, slash) : base;
        }
        if (c.startsWith("/")) {
            return origin + c;
        }
        return origin + "/" + c;
    }

    /**
     * 规范化候选地址：去掉尾部标点、把 github blob 链接转成 raw、过滤非源链接。
     */
    private static String normalize(String raw) {
        if (TextUtils.isEmpty(raw)) {
            return null;
        }
        String url = raw.trim();
        while (url.length() > 0 && ".,;:)]}>\"'，。；、）】".indexOf(url.charAt(url.length() - 1)) >= 0) {
            url = url.substring(0, url.length() - 1);
        }
        if (!url.startsWith("http://") && !url.startsWith("https://") && !url.startsWith("clan://")) {
            return null;
        }
        if (url.length() > 300) {
            return null;
        }
        String lower = url.toLowerCase(Locale.US);
        if (lower.contains("github.com/") && !lower.contains("githubusercontent.com")) {
            int blobIdx = lower.indexOf("/blob/");
            if (blobIdx > 0) {
                String converted = url.replace("github.com/", "raw.githubusercontent.com/").replace("/blob/", "/");
                return SourceStore.toAsciiUrl(converted);
            }
            // 仓库主页、release 页等不作为源
            return null;
        }
        return SourceStore.toAsciiUrl(url);
    }

    /**
     * 判断 URL 属于点播源还是直播源；无法判定返回 -1。
     */
    private static int classify(String url) {
        String u = url.toLowerCase(Locale.US);
        if (u.endsWith(".m3u") || u.endsWith(".m3u8") || u.contains(".m3u?") || u.contains(".m3u8?")) {
            return SourceItem.TYPE_LIVE;
        }
        if (u.endsWith(".txt") || u.endsWith(".list")) {
            if (containsAny(u, "iptv", "live", "channel", "result", "ipv4", "ipv6", "fmml", "m3u", "epg", "radio", "zb")) {
                return SourceItem.TYPE_LIVE;
            }
            return SourceItem.TYPE_VOD;
        }
        if (u.endsWith(".json") || u.contains(".json?") || u.contains(".json/")) {
            return SourceItem.TYPE_VOD;
        }
        if (u.startsWith("clan://")) {
            return SourceItem.TYPE_VOD;
        }
        // 无扩展名：仅当带有明显 TVBox 配置特征时才认为是点播源
        if (containsAny(u, "tvbox", "box.php", "/dc", "/jsm", "/xhz", "/tv", "api.php", "open_config")) {
            return SourceItem.TYPE_VOD;
        }
        return -1;
    }

    private static boolean containsAny(String text, String... keys) {
        for (String key : keys) {
            if (text.contains(key)) {
                return true;
            }
        }
        return false;
    }

    private static void add(List<SourceItem> out, Map<String, SourceItem> seen, String name, String url, int type, String sourceName) {
        if (out.size() >= MAX_ITEMS) {
            return;
        }
        String key = url.toLowerCase(Locale.US);
        if (seen.containsKey(key)) {
            return;
        }
        SourceItem item = new SourceItem(TextUtils.isEmpty(name) ? url : name, url, type, sourceName);
        seen.put(key, item);
        out.add(item);
    }

    /**
     * 用 URL 末段作为条目名称，便于用户识别。
     */
    private static String nameFromUrl(String url) {
        try {
            String path = url;
            int q = path.indexOf('?');
            if (q > 0) {
                path = path.substring(0, q);
            }
            if (path.endsWith("/")) {
                path = path.substring(0, path.length() - 1);
            }
            int slash = path.lastIndexOf('/');
            String name = slash >= 0 ? path.substring(slash + 1) : path;
            if (name.contains("%")) {
                name = URLDecoder.decode(name, "UTF-8");
            }
            if (TextUtils.isEmpty(name)) {
                int scheme = path.indexOf("://");
                String host = scheme >= 0 ? path.substring(scheme + 3) : path;
                int hx = host.indexOf('/');
                name = hx > 0 ? host.substring(0, hx) : host;
            }
            return name;
        } catch (Throwable th) {
            return url;
        }
    }

    private static void post(Runnable runnable) {
        new Handler(Looper.getMainLooper()).post(runnable);
    }
}
