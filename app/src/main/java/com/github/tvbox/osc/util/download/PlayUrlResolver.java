package com.github.tvbox.osc.util.download;

import android.text.TextUtils;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.parser.SuperParse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 把"某一集"的站点播放标识解析成可下载的直链。
 *
 * <p>解析链路与 {@code PlayFragment} 保持一致：
 * <ul>
 *     <li>type 3(爬虫 jar/js/py)：调用 {@link Spider#playerContent}</li>
 *     <li>type 0/1(api/json 源)：拼接 playUrl 前缀 + 播放标识</li>
 *     <li>type 4(播放接口)：请求 api?play=xx&amp;flag=xx</li>
 * </ul>
 * 若线路"需要解析"(parse/jx)，{@link #resolveForDownload} 会按播放端的规则：
 * 先试 JSON 解析接口(带上正确编码的页面地址)，再按解析配置/默认解析页用后台 WebView 嗅探，
 * 拿到真正的视频直链后再交给下载引擎。
 */
public class PlayUrlResolver {

    private static final String DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36";

    private static OkHttpClient fallbackClient;
    private static final ThreadLocal<String> LAST_ERROR = new ThreadLocal<String>();

    public static String getLastError() {
        String s = LAST_ERROR.get();
        return s == null ? "" : s;
    }

    public static class Target {
        public String url = "";
        public HashMap<String, String> headers = new HashMap<>();
        public boolean needParse;
        public String message = "";
        /** 原始播放标识(集页面地址，不含 playUrl 前缀) */
        public String rawUrl = "";
        /** 源返回的 playUrl 前缀(可能是 "json:xxx" / "parse:xxx" / 解析页前缀) */
        public String playUrlPrefix = "";
        /** 源返回的 parse / jx 标记 */
        public boolean parse;
        public boolean jx;
        /** 源返回的 flag(播放端用它选择解析配置；为空时用线路 flag) */
        public String flag = "";
    }

    private PlayUrlResolver() {
    }

    public static Target resolve(String sourceKey, String playFlag, String pageUrl) {
        Target target = new Target();
        try {
            SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
            if (sourceBean == null) {
                target.message = "未找到该播放源";
                return target;
            }
            int type = sourceBean.getType();
            if (type == 3) {
                Spider spider = ApiConfig.get().getCSP(sourceBean);
                if (spider == null) {
                    target.message = "该源爬虫未就绪";
                    return target;
                }
                String json = spider.playerContent(playFlag, pageUrl, ApiConfig.get().getVipParseFlags());
                if (TextUtils.isEmpty(json)) {
                    target.message = "该集未获取到播放地址";
                    return target;
                }
                JSONObject playerJson = new JSONObject(json);
                parsePlayerJson(target, playerJson);
                // 与播放端 SourceViewModel.getPlay(type3) 一致：爬虫返回的 url 为空时，
                // 若这一集地址是 http(s) 链接，播放端会直接把它当直链播放(parse=0)；
                // 下载端必须同样兜底，否则会误判成"需要解析"。
                if (TextUtils.isEmpty(target.url) && !TextUtils.isEmpty(pageUrl)
                        && (pageUrl.startsWith("http://") || pageUrl.startsWith("https://"))) {
                    LOG.i("echo-download-direct-fallback:" + pageUrl);
                    target.url = pageUrl;
                    target.rawUrl = pageUrl;
                    target.playUrlPrefix = "";
                    target.parse = false;
                    target.jx = false;
                    target.needParse = false;
                    target.message = "";
                    target.headers = new HashMap<String, String>();
                }
            } else if (type == 0 || type == 1) {
                String prefix = sourceBean.getPlayerUrl() == null ? "" : sourceBean.getPlayerUrl().trim();
                target.url = prefix + pageUrl;
                target.rawUrl = pageUrl;
                target.playUrlPrefix = prefix;
                target.parse = true;
                if (!looksDownloadable(target.url)) {
                    target.needParse = true;
                    target.message = "该线路需要解析后才能播放，暂不支持下载";
                }
            } else if (type == 4) {
                String json = requestPlayApi(sourceBean.getApi(), sourceBean.getExt(), pageUrl, playFlag);
                if (TextUtils.isEmpty(json)) {
                    target.message = "该集未获取到播放地址";
                    return target;
                }
                parsePlayerJson(target, new JSONObject(json));
            } else {
                target.message = "该类型播放源暂不支持下载";
            }
        } catch (Throwable th) {
            target.message = "解析播放地址失败：" + readableMessage(th);
        }
        // 不再在这里强塞桌面 UA：下载引擎会用 DEFAULT_UA，而 WebView 嗅探应使用源提供的 UA 或系统 WebView UA
        return target;
    }

    /**
     * 针对"需要解析"的线路，尽量拿到真正可下载的直链：
     * 1) 按播放端规则选择解析配置(json: / parse: / 默认解析 / jx 标记)；
     * 2) type1 等 JSON 解析接口：用正确编码的原始页面地址请求并解析响应；
     * 3) 其它情况用后台 WebView 嗅探解析页(m3u8/mp4 等)拿到直链。
     *
     * @param force true 表示即使 base.url 看起来像视频地址(比如 .m3u8 实际返回网页)也强制尝试解析/嗅探
     */
    public static Target resolveForDownload(Target base, String sourceKey, String playFlag, boolean force) {
        if (base == null) {
            return null;
        }
        LAST_ERROR.set("");
        if (!force && !base.needParse && !TextUtils.isEmpty(base.url)) {
            return base;
        }
        String parseFlag = TextUtils.isEmpty(base.flag) ? playFlag : base.flag;
        String raw = base.rawUrl;
        if (TextUtils.isEmpty(raw)) {
            raw = base.url;
        }
        String combined = base.url;
        String prefix = base.playUrlPrefix == null ? "" : base.playUrlPrefix;

        List<String> sniff = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();

        // 与 PlayFragment.initParse 一致的解析方式选择
        ParseBean chosen = null;
        String jsonEndpoint = null;
        if (prefix.startsWith("json:")) {
            jsonEndpoint = prefix.substring(5);
        } else if (prefix.startsWith("parse:")) {
            chosen = findBeanByName(prefix.substring(6));
        }
        List<String> vip = ApiConfig.get().getVipParseFlags();
        boolean useDefault = base.jx || (TextUtils.isEmpty(prefix) && vip != null && vip.contains(parseFlag));
        if (chosen == null && useDefault) {
            chosen = ApiConfig.get().getDefaultParse();
        }

        // 1) playUrl 前缀为 json:xxx
        if (!TextUtils.isEmpty(jsonEndpoint) && !TextUtils.isEmpty(raw)) {
            Target r = tryJsonEndpoint(jsonEndpoint, null, raw, sniff, seen);
            if (r != null) {
                return r;
            }
        }
        // 2) 指定/默认解析配置
        if (chosen != null) {
            Target r = tryParseBean(chosen, raw, parseFlag, sniff, seen);
            if (r != null) {
                return r;
            }
        }
        // playUrl 前缀本身就是解析页(PlayFragment 里 type0 解析配置 url=playUrl，加载 playUrl+webUrl)
        addSniffCandidate(sniff, seen, combined);
        addSniffCandidate(sniff, seen, prefix + raw);
        addSniffCandidate(sniff, seen, raw);
        // 3) 兜底：默认解析、所有 type1 解析接口、所有 type0 嗅探页
        ParseBean def = ApiConfig.get().getDefaultParse();
        if (def != null && def != chosen) {
            Target r = tryParseBean(def, raw, parseFlag, sniff, seen);
            if (r != null) {
                return r;
            }
        }
        List<ParseBean> beans = ApiConfig.get().getParseBeanList();
        if (beans != null) {
            int triedJson = 0;
            for (ParseBean p : beans) {
                if (p == null || p == chosen || p == def) {
                    continue;
                }
                if (p.getType() == 1) {
                    if (triedJson >= 3) {
                        break;
                    }
                    triedJson++;
                    Target r = tryJsonEndpoint(safeUrl(p), extHeaders(p), raw, sniff, seen);
                    if (r != null) {
                        return r;
                    }
                }
            }
            int triedPages = 0;
            for (ParseBean p : beans) {
                if (p == null || p == chosen || p == def) {
                    continue;
                }
                if (p.getType() == 0) {
                    if (triedPages >= 4) {
                        break;
                    }
                    triedPages++;
                    String page = safeUrl(p);
                    if (!TextUtils.isEmpty(page) && !TextUtils.isEmpty(raw)) {
                        addSniffCandidate(sniff, seen, page + raw);
                        addSniffCandidate(sniff, seen, page + encode(raw));
                    }
                }
            }
        }
        // 5) 后台 WebView 嗅探(逐个候选尝试)
        LOG.i("echo-download-parse-sniff candidates=" + sniff.size());
        String clickSelector = "";
        String sourceType = "";
        try {
            SourceBean sb = ApiConfig.get().getSource(sourceKey);
            if (sb != null) {
                clickSelector = sb.getClickSelector();
                sourceType = "type=" + sb.getType();
            }
        } catch (Throwable ignored) {
        }
        // 与播放端一致：解析配置 ext 里的请求头(UA/Referer/Cookie 等)也要带给 WebView
        HashMap<String, String> sniffHeaders = new HashMap<String, String>();
        if (base.headers != null) {
            sniffHeaders.putAll(base.headers);
        }
        mergeHeaderMap(sniffHeaders, extHeaders(chosen));
        mergeHeaderMap(sniffHeaders, extHeaders(def));
        if (beans != null) {
            for (ParseBean p : beans) {
                if (p != null && p.getType() == 0) {
                    mergeHeaderMap(sniffHeaders, extHeaders(p));
                }
            }
        }
        WebSniffHelper.Result sn = WebSniffHelper.sniffAny(sniff, sniffHeaders, 45000, clickSelector, sourceKey);
        if (sn != null && !TextUtils.isEmpty(sn.url)) {
            Target out = new Target();
            out.url = sn.url;
            out.headers = new HashMap<String, String>();
            if (base.headers != null) {
                out.headers.putAll(base.headers);
            }
            if (sn.headers != null) {
                for (Map.Entry<String, String> e : sn.headers.entrySet()) {
                    if (!TextUtils.isEmpty(e.getKey()) && !TextUtils.isEmpty(e.getValue())) {
                        out.headers.put(e.getKey(), e.getValue().trim());
                    }
                }
            }
            out.needParse = false;
            return out;
        }
        StringBuilder cand = new StringBuilder();
        for (int i = 0; i < Math.min(3, sniff.size()); i++) {
            if (i > 0) {
                cand.append(" ; ");
            }
            cand.append(shorten(sniff.get(i), 80));
        }
        String beanInfo = chosen == null ? "none" : (chosen.getName() + "/type" + chosen.getType());
        LAST_ERROR.set("解析/嗅探未拿到直链(" + sourceType
                + ", chosen=" + beanInfo
                + ", flag=" + parseFlag
                + ", raw=" + shorten(raw, 100)
                + ", prefix=" + shorten(prefix, 60)
                + ", 嗅探候选=" + sniff.size()
                + (sniff.isEmpty() ? "" : (": " + cand))
                + ")");
        LOG.i("echo-download-parse-failed " + LAST_ERROR.get());
        return null;
    }

    private static Target tryParseBean(ParseBean bean, String raw, String playFlag,
                                       List<String> sniff, Set<String> seen) {
        if (bean == null) {
            return null;
        }
        try {
            int type = bean.getType();
            if (type == 0) {
                String page = safeUrl(bean);
                if (!TextUtils.isEmpty(page) && !TextUtils.isEmpty(raw)) {
                    addSniffCandidate(sniff, seen, page + raw);
                    addSniffCandidate(sniff, seen, page + encode(raw));
                }
                return null;
            }
            if (type == 1) {
                return tryJsonEndpoint(safeUrl(bean), extHeaders(bean), raw, sniff, seen);
            }
            if (type == 2) {
                LinkedHashMap<String, String> jxs = allType1MixUrls();
                JSONObject rs = ApiConfig.get().jsonExt(safeUrl(bean), jxs, raw);
                return handleParseJson(rs, sniff, seen);
            }
            if (type == 3) {
                LinkedHashMap<String, HashMap<String, String>> jxsAll = allParseBeansMap();
                JSONObject rs = ApiConfig.get().jsonExtMix(playFlag + "111", safeUrl(bean),
                        bean.getName(), jxsAll, raw);
                return handleParseJson(rs, sniff, seen);
            }
            if (type == 4) {
                LinkedHashMap<String, HashMap<String, String>> jxsAll = allParseBeansMap();
                JSONObject rs = SuperParse.parse(jxsAll, playFlag + "123", raw);
                Target t = handleParseJson(rs, sniff, seen);
                if (t != null) {
                    return t;
                }
                LinkedHashMap<String, String> jxs1 = allType1MixUrls();
                if (!jxs1.isEmpty()) {
                    JSONObject rs2 = SuperParse.doJsonJx(jxs1, raw);
                    t = handleParseJson(rs2, sniff, seen);
                    if (t != null) {
                        return t;
                    }
                }
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        return null;
    }

    private static Target tryJsonEndpoint(String endpoint, HashMap<String, String> headers, String raw,
                                          List<String> sniff, Set<String> seen) {
        if (TextUtils.isEmpty(endpoint) || TextUtils.isEmpty(raw)) {
            return null;
        }
        String resp = httpGet(endpoint + encode(raw), headers);
        if (TextUtils.isEmpty(resp)) {
            resp = httpGet(endpoint + raw, headers);
        }
        if (TextUtils.isEmpty(resp)) {
            return null;
        }
        try {
            JSONObject rs = parsePlayJson(raw, resp);
            return handleParseJson(rs, sniff, seen);
        } catch (Throwable th) {
            return null;
        }
    }

    /** 解析 JSON 解析接口的响应，兼容 PlayFragment.jsonParse 的几种格式 */
    private static JSONObject parsePlayJson(String input, String json) throws Exception {
        JSONObject jsonPlayData = new JSONObject(json);
        JSONObject playData = jsonPlayData.optJSONObject("data");
        if (playData == null) {
            playData = jsonPlayData;
        }
        String url = playData.optString("url", jsonPlayData.optString("url", ""));
        if (url.startsWith("[")) {
            try {
                JSONArray arr = new JSONArray(url);
                url = arr.length() > 0 ? arr.optString(0, "") : "";
            } catch (Throwable ignored) {
            }
        }
        if (url.startsWith("//")) {
            url = "http:" + url;
        }
        boolean parse = false;
        if (url.startsWith("video://")) {
            url = url.substring(8);
            parse = true;
        }
        url = DefaultConfig.checkReplaceProxy(url);
        if (!url.startsWith("http") && !url.startsWith("data:application")) {
            return null;
        }
        parse = parse || playData.optInt("parse", jsonPlayData.optInt("parse", 0)) == 1;
        HashMap<String, String> headers = new HashMap<String, String>();
        HashMap<String, String> h1 = readHeaders(jsonPlayData);
        HashMap<String, String> h2 = readHeaders(playData);
        if (h1 != null) {
            headers.putAll(h1);
        }
        if (h2 != null) {
            headers.putAll(h2);
        }
        String ua = playData.optString("user-agent", jsonPlayData.optString("user-agent", ""));
        if (!TextUtils.isEmpty(ua.trim())) {
            headers.put("User-Agent", ua.trim());
        }
        String referer = playData.optString("referer", jsonPlayData.optString("referer", ""));
        if (!TextUtils.isEmpty(referer.trim())) {
            headers.put("Referer", referer.trim());
        }
        normalizeHeaders(headers);
        JSONObject out = new JSONObject();
        out.put("url", url);
        out.put("parse", parse ? 1 : 0);
        out.put("header", headersToJson(headers));
        return out;
    }

    /** 处理解析接口/混合解析返回的对象：直接视频则返回，需嗅探则加入候选 */
    private static Target handleParseJson(JSONObject rs, List<String> sniff, Set<String> seen) {
        if (rs == null) {
            return null;
        }
        try {
            String u = rs.optString("url", "");
            if (TextUtils.isEmpty(u)) {
                return null;
            }
            if (u.startsWith("//")) {
                u = "http:" + u;
            }
            boolean parse = rs.optInt("parse", 0) == 1;
            if (u.startsWith("video://")) {
                u = u.substring(8);
                parse = true;
            }
            u = DefaultConfig.checkReplaceProxy(u);
            if (!u.startsWith("http") && !u.startsWith("data:application")) {
                return null;
            }
            Target t = new Target();
            t.url = u;
            t.headers = readHeaders(rs);
            normalizeHeaders(t.headers);
            t.parse = parse;
            t.needParse = false;
            if (parse) {
                addSniffCandidate(sniff, seen, u);
                return null;
            }
            return t;
        } catch (Throwable th) {
            return null;
        }
    }

    private static HashMap<String, String> extHeaders(ParseBean bean) {
        HashMap<String, String> h = new HashMap<String, String>();
        if (bean == null) {
            return h;
        }
        try {
            String ext = bean.getExt();
            if (!TextUtils.isEmpty(ext)) {
                JSONObject o = new JSONObject(ext);
                appendHeaders(h, o.opt("header"));
                appendHeaders(h, o.opt("headers"));
            }
        } catch (Throwable ignored) {
        }
        normalizeHeaders(h);
        return h;
    }

    private static LinkedHashMap<String, String> allType1MixUrls() {
        LinkedHashMap<String, String> map = new LinkedHashMap<String, String>();
        List<ParseBean> beans = ApiConfig.get().getParseBeanList();
        if (beans != null) {
            for (ParseBean p : beans) {
                try {
                    if (p != null && p.getType() == 1 && !TextUtils.isEmpty(p.getUrl())) {
                        map.put(p.getName(), p.mixUrl());
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return map;
    }

    private static LinkedHashMap<String, HashMap<String, String>> allParseBeansMap() {
        LinkedHashMap<String, HashMap<String, String>> map = new LinkedHashMap<String, HashMap<String, String>>();
        List<ParseBean> beans = ApiConfig.get().getParseBeanList();
        if (beans != null) {
            for (ParseBean p : beans) {
                try {
                    if (p == null || TextUtils.isEmpty(p.getName())) {
                        continue;
                    }
                    HashMap<String, String> data = new HashMap<String, String>();
                    data.put("url", p.getUrl());
                    data.put("type", p.getType() + "");
                    data.put("ext", p.getExt());
                    map.put(p.getName(), data);
                } catch (Throwable ignored) {
                }
            }
        }
        return map;
    }

    private static ParseBean findBeanByName(String name) {
        if (TextUtils.isEmpty(name)) {
            return null;
        }
        List<ParseBean> beans = ApiConfig.get().getParseBeanList();
        if (beans != null) {
            for (ParseBean p : beans) {
                if (p != null && name.equals(p.getName())) {
                    return p;
                }
            }
        }
        return null;
    }

    private static String safeUrl(ParseBean bean) {
        try {
            return bean == null ? "" : bean.getUrl();
        } catch (Throwable th) {
            return "";
        }
    }

    private static void addSniffCandidate(List<String> sniff, Set<String> seen, String url) {
        if (TextUtils.isEmpty(url) || sniff == null || seen == null) {
            return;
        }
        String u = url.trim();
        if (u.startsWith("data:") || u.startsWith("blob:")) {
            return;
        }
        if (seen.add(u)) {
            sniff.add(u);
        }
    }

    private static String encode(String url) {
        try {
            return URLEncoder.encode(url, "UTF-8");
        } catch (Throwable th) {
            return url;
        }
    }

    private static String shorten(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static String httpGet(String url, HashMap<String, String> headers) {
        Response response = null;
        try {
            Request.Builder builder = new Request.Builder().url(url);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (TextUtils.isEmpty(e.getKey()) || e.getValue() == null) {
                        continue;
                    }
                    String v = e.getValue().trim();
                    if (TextUtils.isEmpty(v)) {
                        continue;
                    }
                    try {
                        builder.header(e.getKey().trim(), v);
                    } catch (Throwable ignored) {
                    }
                }
            }
            response = shortClient().newCall(builder.build()).execute();
            ResponseBody body = response.body();
            return body == null ? "" : body.string();
        } catch (Throwable th) {
            return "";
        } finally {
            if (response != null) {
                try {
                    response.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static OkHttpClient shortClient() {
        OkHttpClient base = client();
        try {
            return base.newBuilder()
                    .connectTimeout(8, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .build();
        } catch (Throwable th) {
            return base;
        }
    }

    public static String headersToJson(HashMap<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return "";
        }
        JSONObject object = new JSONObject();
        for (String key : headers.keySet()) {
            try {
                object.put(key, headers.get(key));
            } catch (Throwable ignored) {
            }
        }
        return object.toString();
    }

    public static HashMap<String, String> jsonToHeaders(String json) {
        HashMap<String, String> headers = new HashMap<>();
        if (TextUtils.isEmpty(json)) {
            return headers;
        }
        try {
            JSONObject object = new JSONObject(json);
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                headers.put(key, object.optString(key, ""));
            }
        } catch (Throwable ignored) {
        }
        return headers;
    }

    private static void parsePlayerJson(Target target, JSONObject object) {
        if (object == null) {
            target.message = "该集未获取到播放地址";
            return;
        }
        String playUrlPrefix = object.optString("playUrl", "");
        String url = object.optString("url", "");
        boolean urlArray = false;
        boolean forcedParse = false;
        if (url.startsWith("[")) {
            try {
                JSONArray array = new JSONArray(url);
                urlArray = true;
                String first = "";
                for (int i = 0; i < array.length(); i++) {
                    String str = array.optString(i, "");
                    if (str.startsWith("proxy://")) {
                        str = DefaultConfig.checkReplaceProxy(str);
                    } else if (str.startsWith("video://")) {
                        str = str.substring(8);
                    }
                    if (i == 0) {
                        first = str;
                    }
                }
                url = first;
            } catch (Throwable ignored) {
            }
        }
        if (url.startsWith("video://")) {
            url = url.substring(8);
            forcedParse = true;
        } else if (url.startsWith("proxy://")) {
            url = DefaultConfig.checkReplaceProxy(url);
        }
        target.rawUrl = url;
        target.playUrlPrefix = playUrlPrefix;
        target.flag = object.optString("flag", "");
        boolean parse;
        if (urlArray) {
            parse = false;
        } else if (forcedParse) {
            parse = true;
        } else if (object.has("parse")) {
            parse = object.optString("parse", "0").equals("1");
        } else if (TextUtils.isEmpty(playUrlPrefix) && DefaultConfig.isVideoFormat(url)) {
            parse = false;
        } else {
            parse = true;
        }
        boolean jx = object.optString("jx", "0").equals("1");
        target.parse = parse;
        target.jx = jx;
        String msg = object.optString("msg", "");
        if (TextUtils.isEmpty(url)) {
            target.needParse = true;
            target.message = TextUtils.isEmpty(msg) ? "该线路需要解析后才能播放，暂不支持下载" : msg;
            return;
        }
        target.url = playUrlPrefix + url;
        target.headers = readHeaders(object);
        normalizeHeaders(target.headers);
        if ((parse || jx) && !looksDownloadable(target.url)) {
            target.needParse = true;
            target.message = "该线路需要解析后才能播放，暂不支持下载";
        }
    }

    private static boolean looksDownloadable(String url) {
        if (TextUtils.isEmpty(url)) {
            return false;
        }
        return url.contains(".m3u8") || DefaultConfig.isVideoFormat(url);
    }

    /** 是否已经是可直接下载的视频直链(m3u8/mp4 等) */
    public static boolean isDirectVideo(String url) {
        return looksDownloadable(url);
    }

    private static HashMap<String, String> readHeaders(JSONObject object) {
        HashMap<String, String> headers = new HashMap<>();
        if (object == null) {
            return headers;
        }
        appendHeaders(headers, object.opt("header"));
        appendHeaders(headers, object.opt("headers"));
        return headers;
    }

    private static void appendHeaders(HashMap<String, String> headers, Object rawHeaders) {
        if (rawHeaders == null || rawHeaders == JSONObject.NULL) {
            return;
        }
        try {
            JSONObject json = null;
            if (rawHeaders instanceof JSONObject) {
                json = (JSONObject) rawHeaders;
            } else if (rawHeaders instanceof String) {
                String text = ((String) rawHeaders).trim();
                if (!TextUtils.isEmpty(text)) {
                    json = new JSONObject(text);
                }
            }
            if (json == null) {
                return;
            }
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (!TextUtils.isEmpty(key)) {
                    headers.put(key, json.optString(key, ""));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void normalizeHeaders(HashMap<String, String> headers) {
        if (headers == null) {
            return;
        }
        Iterator<Map.Entry<String, String>> it = headers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> e = it.next();
            if (e.getKey() == null || e.getValue() == null) {
                it.remove();
                continue;
            }
            e.setValue(e.getValue().trim());
        }
    }

    private static void mergeHeaderMap(HashMap<String, String> target, HashMap<String, String> src) {
        if (target == null || src == null || src.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> e : src.entrySet()) {
            if (!TextUtils.isEmpty(e.getKey()) && e.getValue() != null && !TextUtils.isEmpty(e.getValue().trim())) {
                target.put(e.getKey(), e.getValue().trim());
            }
        }
    }

    private static String requestPlayApi(String api, String ext, String pageUrl, String playFlag) {
        if (TextUtils.isEmpty(api)) {
            return "";
        }
        Response response = null;
        try {
            HttpUrl httpUrl = HttpUrl.parse(api);
            if (httpUrl == null) {
                return "";
            }
            HttpUrl.Builder builder = httpUrl.newBuilder()
                    .addQueryParameter("play", pageUrl)
                    .addQueryParameter("flag", playFlag);
            if (!TextUtils.isEmpty(ext)) {
                builder.addQueryParameter("extend", ext);
            }
            Request request = new Request.Builder().url(builder.build()).build();
            response = client().newCall(request).execute();
            ResponseBody body = response.body();
            return body == null ? "" : body.string();
        } catch (Throwable th) {
            th.printStackTrace();
            return "";
        } finally {
            if (response != null) {
                try {
                    response.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static OkHttpClient client() {
        OkHttpClient base = OkGoHelper.getDefaultClient();
        if (base != null) {
            return base;
        }
        if (fallbackClient == null) {
            fallbackClient = new OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .build();
        }
        return fallbackClient;
    }

    private static String readableMessage(Throwable th) {
        String message = th.getMessage();
        return TextUtils.isEmpty(message) ? th.toString() : message;
    }
}
